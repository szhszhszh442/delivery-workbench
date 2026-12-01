package io.projectforjob.businessapi.task;

import java.util.Arrays;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import io.projectforjob.businessapi.api.ApiFailure;
import io.projectforjob.businessapi.api.InsertId;
import io.projectforjob.businessapi.api.Paging;
import io.projectforjob.businessapi.api.Paging.Page;
import io.projectforjob.businessapi.directory.DirectoryCommands;
import io.projectforjob.businessapi.directory.DirectoryCommands.Reply;
import io.projectforjob.businessapi.directory.DirectoryCommands.Saved;
import io.projectforjob.businessapi.directory.DirectoryService;
import io.projectforjob.businessapi.directory.DirectoryService.ProjectAccess;
import io.projectforjob.businessapi.task.TaskCommentData.Comment;
import io.projectforjob.businessapi.task.TaskCommentData.CommentRow;
import io.projectforjob.businessapi.task.TaskCommentData.Revision;
import io.projectforjob.businessapi.task.TaskCommentData.RevisionInfoRow;
import io.projectforjob.businessapi.task.TaskCommentData.RevisionSummary;

@Service
class TaskCommentService {

    private final TaskCommentMapper comments;
    private final TaskService tasks;
    private final DirectoryService directory;
    private final DirectoryCommands commands;
    private final ObjectMapper json;

    TaskCommentService(TaskCommentMapper comments, TaskService tasks, DirectoryService directory,
            DirectoryCommands commands, ObjectMapper json) {
        this.comments = comments;
        this.tasks = tasks;
        this.directory = directory;
        this.commands = commands;
        this.json = json;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page<Comment> list(String login, long projectId, long taskId, Paging paging) {
        directory.projectAccess(directory.user(login), projectId);
        tasks.find(projectId, taskId);
        var items = comments.list(projectId, taskId, paging.pageSize(), paging.offset()).stream()
                .map(CommentRow::view).toList();
        return paging.result(items, comments.count(projectId, taskId));
    }

    @Transactional(readOnly = true)
    public Comment get(String login, long projectId, long commentId) {
        directory.projectAccess(directory.user(login), projectId);
        return find(projectId, commentId).view();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page<RevisionSummary> history(String login, long projectId, long commentId, Paging paging) {
        directory.projectAccess(directory.user(login), projectId);
        find(projectId, commentId);
        var items = comments.history(projectId, commentId, paging.pageSize(), paging.offset()).stream()
                .map(RevisionInfoRow::view).toList();
        return paging.result(items, comments.countRevisions(projectId, commentId));
    }

    @Transactional(readOnly = true)
    public Revision revision(String login, long projectId, long commentId, long revisionId) {
        directory.projectAccess(directory.user(login), projectId);
        var revision = comments.revision(projectId, commentId, revisionId);
        if (revision == null) {
            throw ApiFailure.notFound();
        }
        return revision.view();
    }

    Reply create(String login, long projectId, long taskId, Long parentCommentId, String contentMarkdown, String key) {
        var actor = directory.user(login);
        return commands.execute(actor, key, path(projectId), Arrays.asList(taskId, parentCommentId, contentMarkdown),
                () -> directory.lockProjectAccess(actor, projectId), access -> {
                    requireWrite(access);
                    tasks.find(projectId, taskId);
                    if (parentCommentId != null && !comments.existsInTask(projectId, taskId, parentCommentId)) {
                        throw ApiFailure.invalidRelation("只能回复本任务下的评论");
                    }
                    var comment = new InsertId();
                    comments.create(projectId, taskId, parentCommentId, access.memberId(), comment);
                    return save(actor, access, comment.getId(), 1, null, contentMarkdown);
                });
    }

    Reply append(String login, long projectId, long commentId, int version, long baseRevisionId,
            String contentMarkdown, String key) {
        var actor = directory.user(login);
        return commands.execute(actor, key, path(projectId) + "/" + commentId + "/revisions",
                List.of(version, baseRevisionId, contentMarkdown), () -> directory.lockProjectAccess(actor, projectId),
                access -> {
                    requireWrite(access);
                    var comment = find(projectId, commentId);
                    if (comment.authorMemberId() != access.memberId()) {
                        throw ApiFailure.forbidden();
                    }
                    if (comment.version() != version || comment.revisionId() != baseRevisionId) {
                        throw versionConflict(comment);
                    }
                    return save(actor, access, commentId, version, baseRevisionId, contentMarkdown);
                });
    }

    private Saved save(long actor, ProjectAccess access, long commentId, int baseVersion, Long baseRevisionId,
            String contentMarkdown) {
        var projectId = access.projectId();
        var nextVersion = baseRevisionId == null ? 1 : baseVersion + 1;
        var revision = new InsertId();
        comments.append(projectId, commentId, nextVersion, contentMarkdown, access.memberId(), revision);
        if (comments.advance(projectId, commentId, baseVersion, baseRevisionId, nextVersion, revision.getId()) != 1) {
            throw versionConflict(find(projectId, commentId));
        }
        var saved = find(projectId, commentId).view();
        var event = baseRevisionId == null ? "COMMENT_CREATED" : "COMMENT_REVISION_CREATED";
        var activity = json.createObjectNode().put("taskId", saved.taskId())
                .put("parentCommentId", saved.parentCommentId()).put("revisionId", saved.revisionId())
                .put("version", saved.version());
        return new Saved(access.workspaceId(), projectId, 201, saved, commandId ->
                comments.recordActivity(projectId, actor, access.memberId(), event, commentId, commandId,
                        json.writeValueAsString(activity)));
    }

    private CommentRow find(long projectId, long commentId) {
        var comment = comments.find(projectId, commentId);
        if (comment == null) {
            throw ApiFailure.notFound();
        }
        return comment;
    }

    private void requireWrite(ProjectAccess access) {
        if (!access.canWork()) {
            throw ApiFailure.forbidden();
        }
        tasks.requireActive(access);
    }

    private ApiFailure versionConflict(CommentRow comment) {
        return ApiFailure.versionConflict("COMMENT", comment.id(), comment.version(), "评论已有新版本，请核对后再保存");
    }

    private String path(long projectId) {
        return "POST /api/v1/projects/" + projectId + "/comments";
    }
}
