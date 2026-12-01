package io.projectforjob.businessapi.task;

import static io.projectforjob.businessapi.api.RequestData.fields;
import static io.projectforjob.businessapi.api.RequestData.id;
import static io.projectforjob.businessapi.api.RequestData.optionalText;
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
@RequestMapping(path = "/api/v1/projects/{projectId}/ai/generations", produces = MediaType.APPLICATION_JSON_VALUE)
class AiGenerationController {

    private final AiGenerationService generations;

    AiGenerationController(AiGenerationService generations) {
        this.generations = generations;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> create(Authentication user, @PathVariable String projectId, @RequestBody ObjectNode body,
            @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        return switch (requiredText(body.get("kind"), 20)) {
            case AiData.KIND -> {
                fields(body, "kind", "instructions", "sources");
                yield generations.create(user.getName(), id(projectId), key, optionalText(body.get("instructions"), 4_000),
                        AiInput.sources(body.get("sources"), false)).response();
            }
            case AiData.HANDOVER -> {
                fields(body, "kind", "instructions", "targetTaskId", "targetTaskVersion", "sources");
                yield generations.createHandover(user.getName(), id(projectId), key, optionalText(body.get("instructions"), 4_000),
                        id(requiredText(body.get("targetTaskId"), 19)), version(body, "targetTaskVersion"),
                        AiInput.sources(body.get("sources"), true)).response();
            }
            default -> throw ApiFailure.invalid();
        };
    }

    @GetMapping("/{generationId}")
    ApiResponse<?> get(Authentication user, @PathVariable String projectId, @PathVariable String generationId) {
        return ApiResponse.success(generations.get(user.getName(), id(projectId), id(generationId)));
    }

    @PostMapping(path = "/{generationId}/cancel", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> cancel(Authentication user, @PathVariable String projectId, @PathVariable String generationId,
            @RequestBody ObjectNode body, @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        fields(body, "attemptId");
        return generations.cancel(user.getName(), id(projectId), id(generationId), key,
                id(requiredText(body.get("attemptId"), 19))).response();
    }

    @PostMapping(path = "/{generationId}/retry", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> retry(Authentication user, @PathVariable String projectId, @PathVariable String generationId,
            @RequestBody ObjectNode body, @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        fields(body, "expectedVersion", "targetTaskVersion", "sources");
        Integer targetVersion = body.has("targetTaskVersion") ? version(body, "targetTaskVersion") : null;
        return generations.retry(user.getName(), id(projectId), id(generationId), key, version(body),
                targetVersion, AiInput.sources(body.get("sources"), targetVersion != null)).response();
    }
}
