package io.projectforjob.businessapi.notification;

import static java.time.ZoneOffset.UTC;

import java.time.Instant;
import java.time.LocalDateTime;

final class NotificationData {

    private NotificationData() {
    }

    record Delivery(long id, long projectId, long eventId, int attempts) {
    }

    record Row(long id, long workspaceId, long projectId, String projectName, Long taskId, String taskTitle,
            String kind, LocalDateTime createdAt, LocalDateTime readAt) {
        Notice view() {
            return new Notice(Long.toString(id), Long.toString(workspaceId), Long.toString(projectId), projectName,
                    taskId == null ? null : taskId.toString(), taskTitle, kind, createdAt.toInstant(UTC),
                    readAt == null ? null : readAt.toInstant(UTC));
        }
    }

    record Notice(String id, String workspaceId, String projectId, String projectName, String taskId,
            String taskTitle, String kind, Instant createdAt, Instant readAt) {
    }

    record ReadState(String id, Instant readAt) {
    }
}
