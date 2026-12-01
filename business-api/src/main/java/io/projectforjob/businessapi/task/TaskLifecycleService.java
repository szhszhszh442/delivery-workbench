package io.projectforjob.businessapi.task;

import static java.time.ZoneOffset.UTC;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import io.projectforjob.businessapi.api.ApiFailure;
import io.projectforjob.businessapi.directory.DirectoryCommands.Reply;
import io.projectforjob.businessapi.directory.DirectoryCommands.Saved;
import io.projectforjob.businessapi.directory.DirectoryService.ProjectAccess;
import io.projectforjob.businessapi.task.SubmissionData.ScopeViolation;
import io.projectforjob.businessapi.task.TaskData.Row;
import io.projectforjob.businessapi.task.TaskService.TaskAccess;

@Service
class TaskLifecycleService {

    enum ChildPolicy { REQUIRE_TERMINAL, CANCEL_ACTIVE }

    private final TaskService tasks;
    private final TaskMapper rows;
    private final SubmissionMapper submissions;
    private final TaskRelationService relations;
    private final ObjectMapper json;

    TaskLifecycleService(TaskService tasks, TaskMapper rows, SubmissionMapper submissions,
            TaskRelationService relations, ObjectMapper json) {
        this.tasks = tasks;
        this.rows = rows;
        this.submissions = submissions;
        this.relations = relations;
        this.json = json;
    }

    Reply cancel(String login, long projectId, long taskId, String key, int version, String reason, ChildPolicy policy) {
        return tasks.update(login, projectId, taskId, key, "POST", "cancel", List.of(version, reason, policy),
                (actor, context) -> {
                    var task = requireOwnerVersion(context, version);
                    if (!TaskService.isNonterminal(task.status())) {
                        throw ApiFailure.conflict("只有未完成且未取消的任务可以取消");
                    }
                    var children = rows.openChildren(projectId, taskId);
                    if (!children.isEmpty() && policy == ChildPolicy.REQUIRE_TERMINAL) {
                        var violations = children.stream().map(child -> new ScopeViolation("CHILD_ACTIVE",
                                Long.toString(child.id()), child.title(), child.status())).toList();
                        throw ApiFailure.precondition("请先处理仍在推进的子任务", Map.of("violations", violations));
                    }
                    var now = LocalDateTime.now(UTC).truncatedTo(ChronoUnit.MILLIS);
                    var cancelledChildren = new ArrayList<Saved>();
                    for (var child : children) {
                        cancelledChildren.add(cancelOne(actor, context.access(), child, reason, now, List.of()));
                    }
                    var childIds = children.stream().map(child -> Long.toString(child.id())).toList();
                    var result = cancelOne(actor, context.access(), task, reason, now, childIds);
                    return new Saved(result.workspaceId(), result.projectId(), result.httpStatus(), result.data(), commandId -> {
                        cancelledChildren.forEach(child -> child.recordActivity().accept(commandId));
                        result.recordActivity().accept(commandId);
                    });
                });
    }

    private Saved cancelOne(long actor, ProjectAccess access, Row task, String reason, LocalDateTime now,
            List<String> cancelledChildren) {
        var submission = task.currentSubmissionId();
        if (submission != null && submissions.finishSubmission(task.projectId(), task.id(), submission, "INVALIDATED",
                now, access.memberId(), reason) != 1) {
            throw new IllegalStateException("Could not invalidate the current submission");
        }
        tasks.requireUpdated(rows.cancel(task.projectId(), task.id(), task.status(), task.version(), reason, now),
                task.projectId(), task.id());
        var updated = tasks.find(task.projectId(), task.id());
        var payload = json.createObjectNode().put("fromStatus", task.status()).put("toStatus", "CANCELLED")
                .put("reason", reason).put("submissionId", TaskData.stringId(submission));
        payload.set("cancelledChildIds", json.valueToTree(cancelledChildren));
        return tasks.recorded(actor, access, updated, 200, "TASK_CANCELLED", payload, tasks.detail(updated, access),
                eventId -> notifyDuties(access, task, eventId));
    }

    Reply reactivate(String login, long projectId, long taskId, String key, int version, String reason, boolean restore) {
        return tasks.update(login, projectId, taskId, key, "POST", restore ? "restore" : "reopen", List.of(version, reason),
                (actor, context) -> {
                    var task = requireOwnerVersion(context, version);
                    var requiredStatus = restore ? "CANCELLED" : "DONE";
                    var targetStatus = restore ? "DRAFT" : "READY";
                    if (!requiredStatus.equals(task.status())) {
                        throw ApiFailure.conflict(restore ? "只有已取消的任务可以恢复" : "只有已完成的任务可以重新打开");
                    }
                    if (task.parentTaskId() != null) {
                        var parent = tasks.find(projectId, task.parentTaskId());
                        if (restore) {
                            tasks.requireScopeChange(parent, context.access());
                            if (task.parentExcludedAt() != null) {
                                if (relations.reaches(projectId, parent.id(), taskId)) {
                                    throw ApiFailure.invalidRelation("恢复子任务会形成循环依赖，请先调整前置关系");
                                }
                                tasks.advanceScopeVersion(parent);
                            }
                        } else if (!TaskService.isNonterminal(parent.status())) {
                            throw ApiFailure.conflict("请先重新打开或恢复父任务");
                        }
                    }
                    tasks.requireUpdated(rows.reactivate(projectId, taskId, requiredStatus, version, targetStatus),
                            projectId, taskId);
                    var updated = tasks.find(projectId, taskId);
                    var payload = json.createObjectNode().put("reason", reason)
                            .put("fromStatus", requiredStatus).put("toStatus", targetStatus)
                            .put("parentTaskId", TaskData.stringId(task.parentTaskId()));
                    var access = context.access();
                    return tasks.recorded(actor, access, updated, 200, restore ? "TASK_RESTORED" : "TASK_REOPENED",
                            payload, tasks.detail(updated, access), eventId -> notifyDuties(access, task, eventId));
                });
    }

    Reply exclude(String login, long projectId, long taskId, String key, int version, int parentVersion, String reason) {
        return tasks.update(login, projectId, taskId, key, "POST", "exclude-from-parent",
                List.of(version, parentVersion, reason), (actor, context) -> {
                    var task = requireOwnerVersion(context, version);
                    if (!"CANCELLED".equals(task.status()) || task.parentTaskId() == null || task.parentExcludedAt() != null) {
                        throw ApiFailure.conflict("只有仍在父任务范围内的已取消子任务可以排除");
                    }
                    var access = context.access();
                    var parent = tasks.find(projectId, task.parentTaskId());
                    tasks.requireScopeChange(parent, access);
                    tasks.requireVersion(parent, parentVersion);
                    tasks.requireUpdated(rows.exclude(projectId, taskId, version, access.memberId(), reason), projectId, taskId);
                    var updatedParent = tasks.advanceScopeVersion(parent);
                    var updated = tasks.find(projectId, taskId);
                    var payload = json.createObjectNode().put("reason", reason)
                            .put("parentTaskId", Long.toString(parent.id())).put("parentVersion", updatedParent.version());
                    return tasks.recorded(actor, access, updated, 200, "TASK_EXCLUDED_FROM_PARENT", payload,
                            tasks.detail(updated, access), eventId -> {});
                });
    }

    private Row requireOwnerVersion(TaskAccess context, int version) {
        if (!context.access().owner()) {
            throw ApiFailure.forbidden();
        }
        var task = context.task();
        tasks.requireVersion(task, version);
        return task;
    }

    private void notifyDuties(ProjectAccess access, Row task, long eventId) {
        var recipients = tasks.recipients(access, task.assigneeMemberId(), task.reviewerMemberId());
        if (!recipients.isEmpty()) {
            submissions.enqueue(access.projectId(), eventId, json.writeValueAsString(recipients));
        }
    }
}
