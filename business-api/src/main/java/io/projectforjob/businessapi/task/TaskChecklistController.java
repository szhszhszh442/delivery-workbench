package io.projectforjob.businessapi.task;

import static io.projectforjob.businessapi.api.RequestData.fields;
import static io.projectforjob.businessapi.api.RequestData.id;
import static io.projectforjob.businessapi.api.RequestData.requiredText;
import static io.projectforjob.businessapi.api.RequestData.version;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.node.ObjectNode;

import io.projectforjob.businessapi.api.ApiFailure;
import io.projectforjob.businessapi.api.ApiResponse;
import io.projectforjob.businessapi.task.TaskChecklistService.Change;

@RestController
@RequestMapping(path = "/api/v1/projects/{projectId}/tasks/{taskId}/checklist", produces = MediaType.APPLICATION_JSON_VALUE)
class TaskChecklistController {

    private final TaskChecklistService checklist;

    TaskChecklistController(TaskChecklistService checklist) {
        this.checklist = checklist;
    }

    @GetMapping
    ApiResponse<?> list(Authentication user, @PathVariable String projectId, @PathVariable String taskId) {
        return ApiResponse.success(checklist.list(user.getName(), id(projectId), id(taskId)));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> add(Authentication user, @PathVariable String projectId, @PathVariable String taskId,
            @RequestBody ObjectNode body, @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        fields(body, "text");
        return checklist.add(user.getName(), id(projectId), id(taskId), key, requiredText(body.get("text"), 500))
                .response();
    }

    @PatchMapping(path = "/{itemId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> update(Authentication user, @PathVariable String projectId, @PathVariable String taskId,
            @PathVariable String itemId, @RequestBody ObjectNode body,
            @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        fields(body, "expectedVersion", "text", "checked");
        var checked = body.get("checked");
        if ((checked == null && !body.has("text")) || (checked != null && !checked.isBoolean())) {
            throw ApiFailure.invalid();
        }
        var change = new Change(body.has("text") ? requiredText(body.get("text"), 500) : null,
                checked == null ? null : checked.asBoolean());
        return checklist.update(user.getName(), id(projectId), id(taskId), id(itemId), key, version(body), change)
                .response();
    }

    @DeleteMapping(path = "/{itemId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> delete(Authentication user, @PathVariable String projectId, @PathVariable String taskId,
            @PathVariable String itemId, @RequestBody ObjectNode body,
            @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        fields(body, "expectedVersion");
        return checklist.delete(user.getName(), id(projectId), id(taskId), id(itemId), key, version(body)).response();
    }
}
