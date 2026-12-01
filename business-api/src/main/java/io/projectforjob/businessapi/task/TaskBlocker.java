package io.projectforjob.businessapi.task;

import static java.time.ZoneOffset.UTC;

import java.time.Instant;
import java.time.LocalDateTime;

record TaskBlocker(String id, String taskId, String reason, String severity, String status, String createdByMemberId,
        Instant createdAt, String resolvedByMemberId, Instant resolvedAt, String resolution, int version) {

    record Row(long id, long taskId, String reason, String severity, String status, long createdByMemberId,
            LocalDateTime createdAt, Long resolvedByMemberId, LocalDateTime resolvedAt, String resolution, int version) {
        TaskBlocker view() {
            return new TaskBlocker(Long.toString(id), Long.toString(taskId), reason, severity, status,
                    Long.toString(createdByMemberId), createdAt.toInstant(UTC), TaskData.stringId(resolvedByMemberId),
                    resolvedAt == null ? null : resolvedAt.toInstant(UTC), resolution, version);
        }
    }

    record OpenHard(long id, String reason) {
    }

    record Result(TaskData.Detail task, TaskBlocker blocker) {
    }
}
