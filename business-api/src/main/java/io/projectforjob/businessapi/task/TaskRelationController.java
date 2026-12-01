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
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.node.ObjectNode;

import io.projectforjob.businessapi.api.ApiFailure;
import io.projectforjob.businessapi.api.ApiResponse;
import io.projectforjob.businessapi.task.TaskRelation.Direction;

@RestController
@RequestMapping(path = "/api/v1/projects/{projectId}/tasks/{taskId}/relations", produces = MediaType.APPLICATION_JSON_VALUE)
class TaskRelationController {

    private final TaskRelationService relations;

    TaskRelationController(TaskRelationService relations) {
        this.relations = relations;
    }

    @GetMapping
    ApiResponse<?> list(Authentication user, @PathVariable String projectId, @PathVariable String taskId) {
        return ApiResponse.success(relations.list(user.getName(), id(projectId), id(taskId)));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> add(Authentication user, @PathVariable String projectId, @PathVariable String taskId,
            @RequestBody ObjectNode body, @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        fields(body, "expectedVersion", "otherTaskId", "expectedOtherVersion", "kind", "direction", "reason");
        if (!"PRECEDES".equals(requiredText(body.get("kind"), 16))) {
            throw ApiFailure.invalid();
        }
        var direction = switch (requiredText(body.get("direction"), 16)) {
            case "INCOMING" -> Direction.INCOMING;
            case "OUTGOING" -> Direction.OUTGOING;
            default -> throw ApiFailure.invalid();
        };
        return relations.add(user.getName(), id(projectId), id(taskId), key, version(body),
                id(requiredText(body.get("otherTaskId"), 19)), version(body, "expectedOtherVersion"), direction,
                requiredText(body.get("reason"), 500)).response();
    }

    @DeleteMapping(path = "/{relationId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> remove(Authentication user, @PathVariable String projectId, @PathVariable String taskId,
            @PathVariable String relationId, @RequestBody ObjectNode body,
            @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        fields(body, "expectedVersion", "expectedOtherVersion", "reason");
        return relations.remove(user.getName(), id(projectId), id(taskId), key, version(body), id(relationId),
                version(body, "expectedOtherVersion"), requiredText(body.get("reason"), 500)).response();
    }
}
