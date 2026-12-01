package io.projectforjob.businessapi.task;

import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.projectforjob.businessapi.api.ApiFailure;
import io.projectforjob.businessapi.api.ApiResponse;
import io.projectforjob.businessapi.api.Paging;

@RestController
@RequestMapping(path = "/api/v1/me/tasks", produces = MediaType.APPLICATION_JSON_VALUE)
class MeTaskController {

    private final MeTaskService tasks;

    MeTaskController(MeTaskService tasks) {
        this.tasks = tasks;
    }

    @GetMapping
    ApiResponse<?> list(Authentication user, @RequestParam(required = false) String responsibility,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int pageSize) {
        var reviewer = responsibility == null || "REVIEWER".equals(responsibility);
        if ((!reviewer && !"ASSIGNEE".equals(responsibility))
                || (status != null && !TaskData.STATUSES.contains(status))) {
            throw ApiFailure.invalid();
        }
        var selectedStatus = reviewer && status == null ? "IN_REVIEW" : status;
        return ApiResponse.success(tasks.list(user.getName(), reviewer, selectedStatus, new Paging(page, pageSize)));
    }
}
