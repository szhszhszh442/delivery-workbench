package io.projectforjob.businessapi.task;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import io.projectforjob.businessapi.api.ApiFailure;
import io.projectforjob.businessapi.api.InsertId;
import io.projectforjob.businessapi.directory.DirectoryCommands.Reply;
import io.projectforjob.businessapi.directory.DirectoryCommands.Saved;
import io.projectforjob.businessapi.directory.DirectoryService;
import io.projectforjob.businessapi.task.TaskData.Row;
import io.projectforjob.businessapi.task.TaskRelation.Direction;
import io.projectforjob.businessapi.task.TaskRelation.Result;
import io.projectforjob.businessapi.task.TaskService.TaskAccess;

@Service
class TaskRelationService {

    private final TaskRelationMapper relations;
    private final TaskService tasks;
    private final DirectoryService directory;
    private final ObjectMapper json;

    TaskRelationService(TaskRelationMapper relations, TaskService tasks, DirectoryService directory, ObjectMapper json) {
        this.relations = relations;
        this.tasks = tasks;
        this.directory = directory;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public List<TaskRelation> list(String login, long projectId, long taskId) {
        directory.projectAccess(directory.user(login), projectId);
        tasks.find(projectId, taskId);
        return relations.list(projectId, taskId).stream().map(TaskRelation.Row::view).toList();
    }

    Reply add(String login, long projectId, long taskId, String key, int version, long otherTaskId,
            int otherVersion, Direction direction, String reason) {
        return tasks.update(login, projectId, taskId, key, "POST", "relations",
                List.of(version, otherTaskId, otherVersion, direction, reason), (actor, context) -> {
                    var task = context.task();
                    var other = tasks.findRelated(projectId, otherTaskId, "请选择本项目中的关联任务");
                    var incoming = direction == Direction.INCOMING;
                    var from = incoming ? other : task;
                    var to = incoming ? task : other;
                    requireChange(context, other, to, version, otherVersion);
                    if (from.id() == to.id()) {
                        throw ApiFailure.invalidRelation("任务不能依赖自身");
                    }
                    if (relations.precedes(projectId, from.id(), to.id())) {
                        throw ApiFailure.invalidRelation("此前置关系已存在");
                    }
                    if (reaches(projectId, to.id(), from.id())) {
                        throw ApiFailure.invalidRelation("此前置关系会形成循环依赖");
                    }
                    var keyId = new InsertId();
                    relations.add(projectId, from.id(), to.id(), context.access().memberId(), reason, keyId);
                    return recordChange(actor, context, other, find(projectId, taskId, keyId.getId()),
                            reason, 201, "TASK_RELATION_ADDED");
                });
    }

    Reply remove(String login, long projectId, long taskId, String key, int version, long relationId, int otherVersion,
            String reason) {
        return tasks.update(login, projectId, taskId, key, "DELETE", "relations/" + relationId,
                List.of(version, otherVersion, reason), (actor, context) -> {
                    var relation = find(projectId, taskId, relationId);
                    var taskIsDependent = relation.toTaskId() == taskId;
                    var other = tasks.find(projectId, taskIsDependent ? relation.fromTaskId() : relation.toTaskId());
                    requireChange(context, other, taskIsDependent ? context.task() : other, version, otherVersion);
                    if (relations.remove(projectId, relationId) != 1) {
                        throw ApiFailure.notFound();
                    }
                    return recordChange(actor, context, other, relation, reason, 200, "TASK_RELATION_REMOVED");
                });
    }

    private void requireChange(TaskAccess context, Row other, Row dependent, int version, int otherVersion) {
        if (!context.access().canWork()) {
            throw ApiFailure.forbidden();
        }
        tasks.requireVersion(context.task(), version);
        tasks.requireVersion(other, otherVersion);
        if ("IN_REVIEW".equals(context.task().status()) || "IN_REVIEW".equals(other.status())) {
            throw ApiFailure.conflict("待确认任务的前置关系暂不可修改");
        }
        tasks.requireScopeChange(dependent, context.access());
    }

    boolean reaches(long projectId, long start, long target) {
        var outgoing = new HashMap<Long, List<Long>>();
        for (var edge : relations.graph(projectId)) {
            outgoing.computeIfAbsent(edge.fromTaskId(), taskId -> new ArrayList<>()).add(edge.toTaskId());
        }
        var visited = new HashSet<Long>();
        var pending = new ArrayDeque<Long>();
        pending.add(start);
        while (!pending.isEmpty()) {
            var taskId = pending.pop();
            if (taskId == target) {
                return true;
            }
            if (visited.add(taskId)) {
                pending.addAll(outgoing.getOrDefault(taskId, List.of()));
            }
        }
        return false;
    }

    private TaskRelation.Row find(long projectId, long taskId, long relationId) {
        var relation = relations.find(projectId, taskId, relationId);
        if (relation == null) {
            throw ApiFailure.notFound();
        }
        return relation;
    }

    private Saved recordChange(long actor, TaskAccess context, Row other, TaskRelation.Row relation, String reason,
            int status, String event) {
        var access = context.access();
        var task = tasks.advanceScopeVersion(context.task());
        var updatedOther = tasks.advanceScopeVersion(other);
        var taskIsFrom = task.id() == relation.fromTaskId();
        var view = relation.view(taskIsFrom ? task.version() : updatedOther.version(),
                taskIsFrom ? updatedOther.version() : task.version());
        var payload = json.createObjectNode().put("relationId", view.id()).put("kind", view.kind())
                .put("fromTaskId", view.fromTaskId()).put("toTaskId", view.toTaskId())
                .put("fromVersion", view.fromVersion()).put("toVersion", view.toVersion()).put("reason", reason);
        return tasks.recorded(actor, access, task, status, event, payload,
                new Result(tasks.detail(task, access), tasks.detail(updatedOther, access), view), eventId -> {});
    }
}
