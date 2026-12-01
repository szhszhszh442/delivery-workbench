package io.projectforjob.businessapi.task;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import io.projectforjob.businessapi.api.Paging.Page;

final class TaskData {

    static final Set<String> STATUSES = Set.of("DRAFT", "READY", "IN_PROGRESS", "IN_REVIEW", "DONE", "CANCELLED");

    private TaskData() {
    }

    static String stringId(Long id) {
        return id == null ? null : Long.toString(id);
    }

    record Entry(String key, String text) {
    }

    record Scope(String title, String goal, String expectedOutcome,
            List<Entry> acceptanceCriteria, List<Entry> openQuestions) {
        Scope apply(Scope changes) {
            return new Scope(
                    changes.title == null ? title : changes.title,
                    changes.goal == null ? goal : changes.goal,
                    changes.expectedOutcome == null ? expectedOutcome : changes.expectedOutcome,
                    changes.acceptanceCriteria == null ? acceptanceCriteria : changes.acceptanceCriteria,
                    changes.openQuestions == null ? openQuestions : changes.openQuestions);
        }
    }

    record Filters(String status, Long assigneeMemberId, Long reviewerMemberId, Long parentTaskId, String q) {
    }

    record StatusCount(String status, long count) {
    }

    record OverviewBlockerRow(long id, long taskId, String taskTitle, String taskStatus, String reason) {
        OverviewBlocker view() {
            return new OverviewBlocker(Long.toString(id), Long.toString(taskId), taskTitle, taskStatus, reason);
        }
    }

    record OverviewBlocker(String id, String taskId, String taskTitle, String taskStatus, String reason) {
    }

    record Overview(List<StatusCount> statusCounts, Page<OverviewBlocker> openBlockers) {
    }

    record Assignment(Long assigneeMemberId, Long reviewerMemberId, String reason) {
    }

    record Row(long id, long projectId, Long parentTaskId, String title, String goal, String expectedOutcome,
            String acceptanceCriteria, String openQuestions, String executionNotes, String status,
            long creatorMemberId, Long assigneeMemberId, Long reviewerMemberId, Long currentSubmissionId,
            int submissionSeq, int version, LocalDateTime createdAt, LocalDateTime updatedAt,
            String cancelledFromStatus, String terminalReason, String parentExclusionReason,
            Long parentExcludedByMemberId, LocalDateTime parentExcludedAt) {
        Detail detail(Scope scope, List<String> allowedActions) {
            return new Detail(Long.toString(id), Long.toString(projectId), stringId(parentTaskId), title,
                    goal, expectedOutcome, scope.acceptanceCriteria(), scope.openQuestions(), executionNotes,
                    status, Long.toString(creatorMemberId), stringId(assigneeMemberId), stringId(reviewerMemberId),
                    stringId(currentSubmissionId), submissionSeq, version, allowedActions, createdAt.toInstant(ZoneOffset.UTC),
                    updatedAt.toInstant(ZoneOffset.UTC), cancelledFromStatus, terminalReason, parentExclusionReason,
                    stringId(parentExcludedByMemberId), parentExcludedAt == null ? null : parentExcludedAt.toInstant(ZoneOffset.UTC));
        }
    }

    record SummaryRow(long id, long projectId, Long parentTaskId, String title, String status, long creatorMemberId,
            Long assigneeMemberId, Long reviewerMemberId, int version, String parentExclusionReason) {
        Summary view() {
            return new Summary(Long.toString(id), Long.toString(projectId), stringId(parentTaskId), title, status,
                    Long.toString(creatorMemberId), stringId(assigneeMemberId), stringId(reviewerMemberId), version,
                    parentExclusionReason);
        }
    }

    record Summary(String id, String projectId, String parentTaskId, String title, String status, String creatorMemberId,
            String assigneeMemberId, String reviewerMemberId, int version, String parentExclusionReason) {
    }

    record DutyRow(long workspaceId, long projectId, String projectName, long taskId, String taskTitle,
            String taskStatus, Long currentSubmissionId) {
        Duty view() {
            return new Duty(Long.toString(workspaceId), Long.toString(projectId), projectName, Long.toString(taskId),
                    taskTitle, taskStatus, stringId(currentSubmissionId));
        }
    }

    record Duty(String workspaceId, String projectId, String projectName, String taskId, String taskTitle,
            String taskStatus, String currentSubmissionId) {
    }

    record Detail(String id, String projectId, String parentTaskId, String title, String goal, String expectedOutcome,
            List<Entry> acceptanceCriteria, List<Entry> openQuestions, String executionNotes, String status,
            String creatorMemberId, String assigneeMemberId, String reviewerMemberId, String currentSubmissionId,
            int submissionCount, int version, List<String> allowedActions, Instant createdAt, Instant updatedAt,
            String cancelledFromStatus, String terminalReason, String parentExclusionReason,
            String parentExcludedByMemberId, Instant parentExcludedAt) {
    }
}
