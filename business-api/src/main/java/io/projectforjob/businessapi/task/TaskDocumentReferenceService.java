package io.projectforjob.businessapi.task;

import java.util.List;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import io.projectforjob.businessapi.api.ApiFailure;
import io.projectforjob.businessapi.api.InsertId;
import io.projectforjob.businessapi.directory.DirectoryCommands.Reply;
import io.projectforjob.businessapi.directory.DirectoryCommands.Saved;
import io.projectforjob.businessapi.directory.DirectoryService;
import io.projectforjob.businessapi.document.DocumentService;
import io.projectforjob.businessapi.task.TaskDocumentReference.Result;
import io.projectforjob.businessapi.task.TaskService.TaskAccess;

@Service
class TaskDocumentReferenceService {

    private final TaskDocumentReferenceMapper references;
    private final TaskService tasks;
    private final DirectoryService directory;
    private final DocumentService documents;
    private final SubmissionMapper deliveries;
    private final ObjectMapper json;

    TaskDocumentReferenceService(TaskDocumentReferenceMapper references, TaskService tasks, DirectoryService directory,
            DocumentService documents, SubmissionMapper deliveries, ObjectMapper json) {
        this.references = references;
        this.tasks = tasks;
        this.directory = directory;
        this.documents = documents;
        this.deliveries = deliveries;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public List<TaskDocumentReference> list(String login, long projectId, long taskId) {
        directory.projectAccess(directory.user(login), projectId);
        tasks.find(projectId, taskId);
        return forTask(projectId, taskId);
    }

    List<TaskDocumentReference> forTask(long projectId, long taskId) {
        return references.list(projectId, taskId).stream().map(TaskDocumentReference.Row::view).toList();
    }

    List<TaskDocumentReference> scopeForTask(long projectId, long taskId) {
        return references.listScope(projectId, taskId).stream().map(TaskDocumentReference.Row::view).toList();
    }

    long linkHandover(long projectId, long taskId, long revisionId, long memberId) {
        var referenceId = new InsertId();
        references.add(projectId, taskId, revisionId, "HANDOVER", memberId, "发布接手说明", referenceId);
        return referenceId.getId();
    }

    Reply add(String login, long projectId, long taskId, String key, int version, long revisionId, String purpose,
            String reason) {
        return tasks.update(login, projectId, taskId, key, "POST", "document-references",
                List.of(version, revisionId, purpose, reason), (actor, context) -> {
                    tasks.requireDocumentReferenceChange(context, version);
                    if (!documents.hasRevision(projectId, revisionId)) {
                        throw ApiFailure.invalidRelation("请选择本项目中的文档版本");
                    }
                    var referenceId = new InsertId();
                    try {
                        references.add(projectId, taskId, revisionId, purpose, context.access().memberId(), reason,
                                referenceId);
                    } catch (DuplicateKeyException duplicate) {
                        throw ApiFailure.conflict("任务已按此用途引用该文档版本");
                    }
                    var reference = find(projectId, taskId, referenceId.getId());
                    return recordChange(actor, context, reference, reason, 201, "TASK_DOCUMENT_REFERENCE_ADDED");
                });
    }

    Reply remove(String login, long projectId, long taskId, String key, int version, long referenceId, String reason) {
        return tasks.update(login, projectId, taskId, key, "DELETE", "document-references/" + referenceId,
                List.of(version, reason), (actor, context) -> {
                    tasks.requireDocumentReferenceChange(context, version);
                    var reference = find(projectId, taskId, referenceId);
                    if ("HANDOVER".equals(reference.purpose())) {
                        throw ApiFailure.invalidRelation("接手说明关联由发布流程维护");
                    }
                    if (references.remove(projectId, taskId, referenceId) != 1) {
                        throw ApiFailure.notFound();
                    }
                    return recordChange(actor, context, reference, reason, 200, "TASK_DOCUMENT_REFERENCE_REMOVED");
                });
    }

    private TaskDocumentReference find(long projectId, long taskId, long referenceId) {
        var reference = references.find(projectId, taskId, referenceId);
        if (reference == null) {
            throw ApiFailure.notFound();
        }
        return reference.view();
    }

    private Saved recordChange(long actor, TaskAccess context, TaskDocumentReference reference, String reason,
            int status, String event) {
        var previous = context.task();
        var access = context.access();
        var task = tasks.advanceScopeVersion(previous);
        var payload = json.createObjectNode().put("referenceId", reference.id()).put("documentId", reference.documentId())
                .put("documentRevisionId", reference.documentRevisionId()).put("purpose", reference.purpose())
                .put("previousVersion", previous.version()).put("reason", reason);
        var recipients = "IN_PROGRESS".equals(task.status())
                ? tasks.recipients(access, task.assigneeMemberId(), task.reviewerMemberId()) : List.<String>of();
        return tasks.recorded(actor, access, task, status, event, payload,
                new Result(tasks.detail(task, access), reference), eventId -> {
                    if (!recipients.isEmpty()) {
                        deliveries.enqueue(task.projectId(), eventId, json.writeValueAsString(recipients));
                    }
                });
    }
}
