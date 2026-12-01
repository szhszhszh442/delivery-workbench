package io.projectforjob.businessapi.task;

import static io.projectforjob.businessapi.api.RequestData.id;

import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.projectforjob.businessapi.api.ApiResponse;
import io.projectforjob.businessapi.api.Paging;

@RestController
@RequestMapping(path = "/api/v1/projects/{projectId}/tasks/{taskId}/handover-activities", produces = MediaType.APPLICATION_JSON_VALUE)
class HandoverActivityController {

    private final AiGenerationService generations;

    HandoverActivityController(AiGenerationService generations) {
        this.generations = generations;
    }

    @GetMapping
    ApiResponse<?> list(Authentication user, @PathVariable String projectId, @PathVariable String taskId,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.success(generations.handoverActivities(user.getName(), id(projectId), id(taskId), new Paging(page, pageSize)));
    }
}
