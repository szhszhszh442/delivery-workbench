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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.node.ObjectNode;

import io.projectforjob.businessapi.api.ApiFailure;
import io.projectforjob.businessapi.api.ApiResponse;
import io.projectforjob.businessapi.api.Paging;

@RestController
@RequestMapping(path = "/api/v1/projects/{projectId}/comments", produces = MediaType.APPLICATION_JSON_VALUE)
class TaskCommentController {

    private final TaskCommentService comments;

    TaskCommentController(TaskCommentService comments) {
        this.comments = comments;
    }

    @GetMapping
    ApiResponse<?> list(Authentication user, @PathVariable String projectId, @RequestParam String taskId,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.success(comments.list(user.getName(), id(projectId), id(taskId), new Paging(page, pageSize)));
    }

    @GetMapping("/{commentId}")
    ApiResponse<?> get(Authentication user, @PathVariable String projectId, @PathVariable String commentId) {
        return ApiResponse.success(comments.get(user.getName(), id(projectId), id(commentId)));
    }

    @GetMapping("/{commentId}/revisions")
    ApiResponse<?> history(Authentication user, @PathVariable String projectId, @PathVariable String commentId,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.success(comments.history(user.getName(), id(projectId), id(commentId), new Paging(page, pageSize)));
    }

    @GetMapping("/{commentId}/revisions/{revisionId}")
    ApiResponse<?> revision(Authentication user, @PathVariable String projectId, @PathVariable String commentId,
            @PathVariable String revisionId) {
        return ApiResponse.success(comments.revision(user.getName(), id(projectId), id(commentId), id(revisionId)));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> create(Authentication user, @PathVariable String projectId, @RequestBody ObjectNode body,
            @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        fields(body, "taskId", "parentCommentId", "contentMarkdown");
        var parent = body.get("parentCommentId");
        Long parentId = parent == null || parent.isNull() ? null : id(requiredText(parent, 19));
        return comments.create(user.getName(), id(projectId), id(requiredText(body.get("taskId"), 19)),
                parentId, content(body), key).response();
    }

    @PostMapping(path = "/{commentId}/revisions", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> append(Authentication user, @PathVariable String projectId, @PathVariable String commentId,
            @RequestBody ObjectNode body, @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        fields(body, "expectedVersion", "baseRevisionId", "contentMarkdown");
        return comments.append(user.getName(), id(projectId), id(commentId), version(body),
                id(requiredText(body.get("baseRevisionId"), 19)), content(body), key).response();
    }

    private String content(ObjectNode body) {
        var markdown = body.get("contentMarkdown");
        if (markdown == null || !markdown.isString() || markdown.asString().isBlank()
                || markdown.asString().length() > 6_000) {
            throw ApiFailure.invalid();
        }
        return markdown.asString();
    }
}
