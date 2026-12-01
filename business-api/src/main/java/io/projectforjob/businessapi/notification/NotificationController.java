package io.projectforjob.businessapi.notification;

import static io.projectforjob.businessapi.api.RequestData.fields;
import static io.projectforjob.businessapi.api.RequestData.id;

import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.node.ObjectNode;

import io.projectforjob.businessapi.api.ApiResponse;
import io.projectforjob.businessapi.api.Paging;

@RestController
@RequestMapping(path = "/api/v1/me/notifications", produces = MediaType.APPLICATION_JSON_VALUE)
class NotificationController {

    private final NotificationService notifications;

    NotificationController(NotificationService notifications) {
        this.notifications = notifications;
    }

    @GetMapping
    ApiResponse<?> list(Authentication user, @RequestParam(defaultValue = "false") boolean unreadOnly,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.success(notifications.list(user.getName(), unreadOnly, new Paging(page, pageSize)));
    }

    @PutMapping(path = "/{notificationId}/read", consumes = MediaType.APPLICATION_JSON_VALUE)
    ApiResponse<?> read(Authentication user, @PathVariable String notificationId, @RequestBody ObjectNode body) {
        fields(body);
        return ApiResponse.success(notifications.markRead(user.getName(), id(notificationId)));
    }
}
