package io.projectforjob.businessapi.task;

import static io.projectforjob.businessapi.api.RequestData.fields;
import static io.projectforjob.businessapi.api.RequestData.id;
import static io.projectforjob.businessapi.api.RequestData.requiredText;
import static io.projectforjob.businessapi.api.RequestData.version;

import java.util.Set;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.node.ObjectNode;

import io.projectforjob.businessapi.api.ApiFailure;
import io.projectforjob.businessapi.api.ApiResponse;

@RestController
@RequestMapping(path = "/api/v1/projects/{projectId}/tasks/{taskId}/document-references",
        produces = MediaType.APPLICATION_JSON_VALUE)
class TaskDocumentReferenceController {

    private static final Set<String> PURPOSES = Set.of("BASIS", "PLAN", "DELIVERY");
    private final TaskDocumentReferenceService references;

    TaskDocumentReferenceController(TaskDocumentReferenceService references) {
        this.references = references;
    }

    @GetMapping
    ApiResponse<?> list(Authentication user, @PathVariable String projectId, @PathVariable String taskId) {
        return ApiResponse.success(references.list(user.getName(), id(projectId), id(taskId)));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> add(Authentication user, @PathVariable String projectId, @PathVariable String taskId,
            @RequestBody ObjectNode body, @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        fields(body, "expectedVersion", "documentRevisionId", "purpose", "reason");
        var purpose = requiredText(body.get("purpose"), 16);
        if (!PURPOSES.contains(purpose)) {
            throw ApiFailure.invalid();
        }
        return references.add(user.getName(), id(projectId), id(taskId), key, version(body),
                id(requiredText(body.get("documentRevisionId"), 19)), purpose, requiredText(body.get("reason"), 500)).response();
    }

    @DeleteMapping(path = "/{referenceId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> remove(Authentication user, @PathVariable String projectId, @PathVariable String taskId,
            @PathVariable String referenceId, @RequestBody ObjectNode body,
            @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        fields(body, "expectedVersion", "reason");
        return references.remove(user.getName(), id(projectId), id(taskId), key, version(body), id(referenceId),
                requiredText(body.get("reason"), 500)).response();
    }
}
