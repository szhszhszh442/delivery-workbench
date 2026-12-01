package io.projectforjob.businessapi.task;

import static java.time.ZoneOffset.UTC;

import java.time.Instant;
import java.time.LocalDateTime;

final class TaskCommentData {

    private TaskCommentData() {
    }

    record CommentRow(long id, long taskId, Long parentCommentId, long authorMemberId, long revisionId,
            String contentMarkdown, int version, LocalDateTime createdAt, LocalDateTime updatedAt) {
        Comment view() {
            return new Comment(Long.toString(id), Long.toString(taskId), TaskData.stringId(parentCommentId),
                    Long.toString(authorMemberId), Long.toString(revisionId), contentMarkdown, version,
                    createdAt.toInstant(UTC), updatedAt.toInstant(UTC));
        }
    }

    record Comment(String id, String taskId, String parentCommentId, String authorMemberId, String revisionId,
            String contentMarkdown, int version, Instant createdAt, Instant updatedAt) {
    }

    record RevisionInfoRow(long id, long commentId, int revisionNo, long editorMemberId, LocalDateTime createdAt) {
        RevisionSummary view() {
            return new RevisionSummary(Long.toString(id), Long.toString(commentId), revisionNo,
                    Long.toString(editorMemberId), createdAt.toInstant(UTC));
        }
    }

    record RevisionRow(long id, long commentId, int revisionNo, long editorMemberId, LocalDateTime createdAt,
            String contentMarkdown) {
        Revision view() {
            return new Revision(Long.toString(id), Long.toString(commentId), revisionNo,
                    Long.toString(editorMemberId), createdAt.toInstant(UTC), contentMarkdown);
        }
    }

    record RevisionSummary(String id, String commentId, int revisionNo, String editorMemberId, Instant createdAt) {
    }

    record Revision(String id, String commentId, int revisionNo, String editorMemberId, Instant createdAt,
            String contentMarkdown) {
    }
}
