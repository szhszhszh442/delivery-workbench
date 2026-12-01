package io.projectforjob.businessapi.task;

import static io.projectforjob.businessapi.api.RequestData.id;

import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.projectforjob.businessapi.api.ApiResponse;

@RestController
@RequestMapping(path = "/api/v1/projects/{projectId}/documents/{documentId}/revisions/{revisionId}/handover-sources",
        produces = MediaType.APPLICATION_JSON_VALUE)
class HandoverEvidenceController {

    private final AiDraftService drafts;

    HandoverEvidenceController(AiDraftService drafts) {
        this.drafts = drafts;
    }

    @GetMapping
    ApiResponse<?> list(Authentication user, @PathVariable String projectId, @PathVariable String documentId,
            @PathVariable String revisionId) {
        return ApiResponse.success(drafts.publishedSources(user.getName(), id(projectId), id(documentId), id(revisionId)));
    }

    @GetMapping("/{ref}")
    ApiResponse<?> source(Authentication user, @PathVariable String projectId, @PathVariable String documentId,
            @PathVariable String revisionId, @PathVariable String ref) {
        return ApiResponse.success(drafts.publishedSource(user.getName(), id(projectId), id(documentId), id(revisionId), ref));
    }
}
