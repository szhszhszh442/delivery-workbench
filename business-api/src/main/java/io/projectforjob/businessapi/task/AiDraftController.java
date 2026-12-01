package io.projectforjob.businessapi.task;

import static io.projectforjob.businessapi.api.RequestData.fields;
import static io.projectforjob.businessapi.api.RequestData.id;
import static io.projectforjob.businessapi.api.RequestData.requiredText;
import static io.projectforjob.businessapi.api.RequestData.version;

import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import io.projectforjob.businessapi.api.ApiFailure;
import io.projectforjob.businessapi.api.ApiResponse;
import io.projectforjob.businessapi.task.AiData.NoteBase;

@RestController
@RequestMapping(path = "/api/v1/projects/{projectId}/ai/drafts/{draftId}", produces = MediaType.APPLICATION_JSON_VALUE)
class AiDraftController {

    private final AiDraftService drafts;

    AiDraftController(AiDraftService drafts) {
        this.drafts = drafts;
    }

    @GetMapping
    ApiResponse<?> get(Authentication user, @PathVariable String projectId, @PathVariable String draftId) {
        return ApiResponse.success(drafts.get(user.getName(), id(projectId), id(draftId)));
    }

    @GetMapping("/sources/{ref}")
    ApiResponse<?> source(Authentication user, @PathVariable String projectId, @PathVariable String draftId,
            @PathVariable String ref) {
        return ApiResponse.success(drafts.source(user.getName(), id(projectId), id(draftId), ref));
    }

    @PatchMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> edit(Authentication user, @PathVariable String projectId, @PathVariable String draftId,
            @RequestBody ObjectNode body, @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        fields(body, "expectedVersion", "items");
        return drafts.edit(user.getName(), id(projectId), id(draftId), key, version(body), AiInput.editItems(body.get("items"))).response();
    }

    @PatchMapping(path = "/note", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> editNote(Authentication user, @PathVariable String projectId, @PathVariable String draftId,
            @RequestBody ObjectNode body, @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        fields(body, "expectedVersion", "title", "sections");
        return drafts.editNote(user.getName(), id(projectId), id(draftId), key, version(body), AiInput.noteContent(body)).response();
    }

    @PostMapping(path = "/publish-note", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> publishNote(Authentication user, @PathVariable String projectId, @PathVariable String draftId,
            @RequestBody ObjectNode body, @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        fields(body, "expectedVersion", "itemKey", "title", "documentId", "expectedDocumentVersion", "baseRevisionId");
        boolean hasBase = body.has("documentId") || body.has("expectedDocumentVersion") || body.has("baseRevisionId");
        NoteBase base = hasBase ? new NoteBase(id(requiredText(body.get("documentId"), 19)),
                version(body, "expectedDocumentVersion"), id(requiredText(body.get("baseRevisionId"), 19))) : null;
        return drafts.publishNote(user.getName(), id(projectId), id(draftId), key, version(body),
                requiredText(body.get("itemKey"), 64), requiredText(body.get("title"), 200), base).response();
    }

    @PostMapping(path = "/adopt-tasks", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> adopt(Authentication user, @PathVariable String projectId, @PathVariable String draftId,
            @RequestBody ObjectNode body, @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        fields(body, "expectedVersion", "itemKeys", "expectedParentVersions");
        return drafts.adopt(user.getName(), id(projectId), id(draftId), key, version(body), AiInput.itemKeys(body.get("itemKeys")),
                parentVersions(body.get("expectedParentVersions"))).response();
    }

    @PostMapping(path = "/discard", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> discard(Authentication user, @PathVariable String projectId, @PathVariable String draftId,
            @RequestBody ObjectNode body, @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        fields(body, "expectedVersion");
        return drafts.discard(user.getName(), id(projectId), id(draftId), key, version(body)).response();
    }

    private Map<Long, Integer> parentVersions(JsonNode value) {
        if (value == null || value.isNull()) {
            return Map.of();
        }
        var versions = AiInput.object(value);
        if (versions.size() > AiInput.MAX_ITEMS) {
            throw ApiFailure.invalid();
        }
        var ordered = new TreeMap<Long, Integer>();
        versions.propertyNames().forEach(taskId -> ordered.put(id(taskId), version(versions, taskId)));
        return Collections.unmodifiableMap(ordered);
    }
}
