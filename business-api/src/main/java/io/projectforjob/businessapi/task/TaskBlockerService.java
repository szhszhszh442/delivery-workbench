package io.projectforjob.businessapi.task;

import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import io.projectforjob.businessapi.api.ApiFailure;
import io.projectforjob.businessapi.api.InsertId;
import io.projectforjob.businessapi.directory.DirectoryCommands.Reply;
import io.projectforjob.businessapi.directory.DirectoryCommands.Saved;
import io.projectforjob.businessapi.directory.DirectoryService;
import io.projectforjob.businessapi.task.TaskBlocker.Result;
import io.projectforjob.businessapi.task.TaskBlocker.Row;
import io.projectforjob.businessapi.task.TaskService.TaskAccess;

@Service
class TaskBlockerService {

    private final TaskBlockerMapper blockers;
    private final TaskService tasks;
    private final DirectoryService directory;
    private final ObjectMapper json;

    TaskBlockerService(TaskBlockerMapper blockers, TaskService tasks, DirectoryService directory, ObjectMapper json) {
        this.blockers = blockers;
        this.tasks = tasks;
        this.directory = directory;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public List<TaskBlocker> list(String login, long projectId, long taskId) {
        directory.projectAccess(directory.user(login), projectId);
        tasks.find(projectId, taskId);
        return blockers.list(projectId, taskId).stream().map(Row::view).toList();
    }

    Reply add(String login, long projectId, long taskId, String key, int taskVersion, String reason) {
        return tasks.update(login, projectId, taskId, key, "POST", "blockers", List.of(taskVersion, reason),
                (actor, context) -> {
                    tasks.requireBlockerChange(context, taskVersion);
                    var id = new InsertId();
                    blockers.add(projectId, taskId, context.access().memberId(), reason, id);
                    return recordChange(actor, context, find(projectId, taskId, id.getId()).view(), 201,
                            "TASK_BLOCKER_ADDED");
                });
    }

    Reply resolve(String login, long projectId, long taskId, String key, int taskVersion, long blockerId,
            int blockerVersion, String resolution) {
        return tasks.update(login, projectId, taskId, key, "POST", "blockers/" + blockerId + "/resolve",
                List.of(taskVersion, blockerVersion, resolution), (actor, context) -> {
                    tasks.requireBlockerChange(context, taskVersion);
                    var blocker = find(projectId, taskId, blockerId);
                    if (blocker.version() != blockerVersion) {
                        throw ApiFailure.versionConflict("TASK_BLOCKER", blocker.id(), blocker.version(),
                                "阻碍已更新，请核对最新记录");
                    }
                    if (!"OPEN".equals(blocker.status())) {
                        throw ApiFailure.conflict("此阻碍已解除");
                    }
                    if (blockers.resolve(projectId, taskId, blockerId, context.access().memberId(), blockerVersion,
                            resolution) != 1) {
                        throw new IllegalStateException("Could not resolve the locked task blocker");
                    }
                    return recordChange(actor, context, find(projectId, taskId, blockerId).view(), 200,
                            "TASK_BLOCKER_RESOLVED");
                });
    }

    private Row find(long projectId, long taskId, long blockerId) {
        var blocker = blockers.find(projectId, taskId, blockerId);
        if (blocker == null) {
            throw ApiFailure.notFound();
        }
        return blocker;
    }

    private Saved recordChange(long actor, TaskAccess context, TaskBlocker blocker, int status, String event) {
        var task = tasks.advanceScopeVersion(context.task());
        var payload = json.createObjectNode().put("blockerId", blocker.id()).put("severity", blocker.severity())
                .put("status", blocker.status()).put("blockerVersion", blocker.version()).put("reason", blocker.reason());
        if (blocker.resolution() != null) {
            payload.put("resolution", blocker.resolution());
        }
        return tasks.recorded(actor, context.access(), task, status, event, payload,
                new Result(tasks.detail(task, context.access()), blocker), eventId -> {});
    }
}
