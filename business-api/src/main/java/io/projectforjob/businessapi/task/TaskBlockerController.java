package io.projectforjob.businessapi.task;

import static io.projectforjob.businessapi.api.RequestData.fields;
import static io.projectforjob.businessapi.api.RequestData.id;
import static io.projectforjob.businessapi.api.RequestData.requiredText;
import static io.projectforjob.businessapi.api.RequestData.version;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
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
@RequestMapping(path = "/api/v1/projects/{projectId}/tasks/{taskId}/blockers", produces = MediaType.APPLICATION_JSON_VALUE)
class TaskBlockerController {

    private final TaskBlockerService blockers;

    TaskBlockerController(TaskBlockerService blockers) {
        this.blockers = blockers;
    }

    @GetMapping
    ApiResponse<?> list(Authentication user, @PathVariable String projectId, @PathVariable String taskId) {
        return ApiResponse.success(blockers.list(user.getName(), id(projectId), id(taskId)));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> add(Authentication user, @PathVariable String projectId, @PathVariable String taskId,
            @RequestBody ObjectNode body, @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        fields(body, "expectedVersion", "reason", "severity");
        if (!"HARD".equals(requiredText(body.get("severity"), 16))) {
            throw ApiFailure.invalid();
        }
        return blockers.add(user.getName(), id(projectId), id(taskId), key, version(body),
                requiredText(body.get("reason"), 500)).response();
    }

    @PostMapping(path = "/{blockerId}/resolve", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> resolve(Authentication user, @PathVariable String projectId, @PathVariable String taskId,
            @PathVariable String blockerId, @RequestBody ObjectNode body,
            @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        fields(body, "expectedTaskVersion", "expectedVersion", "resolution");
        return blockers.resolve(user.getName(), id(projectId), id(taskId), key, version(body, "expectedTaskVersion"),
                id(blockerId), version(body), requiredText(body.get("resolution"), 500)).response();
    }
}
