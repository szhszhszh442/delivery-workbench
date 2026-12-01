package io.projectforjob.businessapi.task;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import tools.jackson.databind.JsonNode;

final class AiData {

    static final String KIND = "TASK_BREAKDOWN";
    static final String HANDOVER = "HANDOVER";
    static final String PROFILE = "default";
    static final String PROMPT = "task-breakdown-v1";
    static final String HANDOVER_PROMPT = "handover-v1";
    static final String HANDOVER_DISCUSSION_PROMPT = "handover-v2";

    private AiData() {}

    record SourceSelection(String type, long objectId, long version) {}

    record CapturedSource(String type, long objectId, long version, long headVersion, String title, String content, String sha256) {}

    record HandoverActivityRow(long id, String eventType, LocalDateTime createdAt) {
        HandoverActivity view() {
            return new HandoverActivity(Long.toString(id), eventType, createdAt.toInstant(ZoneOffset.UTC));
        }
    }

    record HandoverActivity(String id, String eventType, Instant createdAt) {}

    record SourceRow(int ordinalNo, String type, long objectId, long version, long headVersion,
            String title, String contentSnapshot, String contentSha256) {
        String ref() { return "s" + ordinalNo; }

        WireSource wire() {
            return new WireSource(ref(), type, Long.toString(version), Long.toString(headVersion),
                    contentSnapshot, contentSha256);
        }

        SourceView view() {
            int length = contentSnapshot.codePointCount(0, contentSnapshot.length());
            int end = contentSnapshot.offsetByCodePoints(0, Math.min(length, 300));
            return new SourceView(ref(), type, Long.toString(objectId), Long.toString(version),
                    Long.toString(headVersion), title, contentSnapshot.substring(0, end));
        }

        SourceDetail detail() {
            return new SourceDetail(ref(), type, Long.toString(objectId), Long.toString(version), title, contentSnapshot);
        }

        PublishedSource published() {
            return new PublishedSource(ref(), type, Long.toString(version), title);
        }
    }

    record SourceView(String ref, String type, String objectId, String version, String headVersion, String title, String excerpt) {}
    record SourceDetail(String ref, String type, String objectId, String version, String title, String content) {}
    record PublishedSource(String ref, String type, String version, String title) {}
    record PublishedEvidenceRow(long attemptId, String sourceRefs) {}

    record WireSource(String ref, String type, String version, String headVersion, String content, String sha256) {}

    record WireRequest(String contractVersion, String generationId, String attemptId, String kind, String modelProfile,
            String promptVersion, String deadlineAt, String instructions, String targetTaskRef, List<WireSource> sources) {}

    record Candidate(long projectId, long generationId, long attemptId) {}

    record GenerationRow(long id, long projectId, long requesterMemberId, String kind, String instructions, int version,
            Long targetTaskId, String promptVersion, String modelProfile,
            long attemptId, int attemptNo, String status, LocalDateTime deadlineAt, String errorCode, String errorMessage,
            Long draftId) {
        Generation view() {
            var error = errorCode == null ? null : new GenerationError(errorCode, errorMessage);
            return new Generation(Long.toString(id), Long.toString(attemptId), status, error, TaskData.stringId(draftId), version);
        }

        boolean active() {
            return "PENDING".equals(status) || "RUNNING".equals(status);
        }
    }

    record Generation(String generationId, String attemptId, String status, GenerationError error, String draftId, int version) {}

    record GenerationError(String code, String message) {}

    record Note(String text, List<String> sourceRefs) {}

    record Content(String title, String goal, String expectedOutcome, List<TaskData.Entry> acceptanceCriteria,
            List<TaskData.Entry> openQuestions, List<Note> assumptions) {
        TaskData.Scope scope() {
            return new TaskData.Scope(title, goal, expectedOutcome, acceptanceCriteria, openQuestions);
        }
    }

    record Proposal(String key, String parentKey, Content content, List<String> sourceRefs) {}

    record NoteContent(String title, List<Section> sections) {
        List<String> sourceRefs() {
            return sections.stream().flatMap(section -> section.points().stream())
                    .flatMap(point -> point.sourceRefs().stream()).distinct().toList();
        }
    }

    record Section(String type, List<Point> points) {}

    record Point(String text, String basis, List<String> sourceRefs) {}

    record GeneratorOutput(String modelId, Integer inputTokens, Integer outputTokens, JsonNode body, List<Proposal> proposals,
            NoteContent note) {}

    record DraftRow(long id, long projectId, long generationId, long attemptId, long requesterMemberId, String kind, Long targetTaskId,
            String status, int version, String originalOutput) {}

    record ItemRow(long id, String itemKey, String originKey, String parentItemKey, String content, String sourceRefs,
            String status, boolean humanModified) {}

    record EditItem(String itemKey, String clientKey, String parentKey, Content content, List<String> sourceRefs) {}

    sealed interface DraftItem permits Item, NoteItem {
        String itemKey();
        boolean humanModified();
    }

    record Item(String itemKey, String parentItemKey, String kind, String status, Content content,
            List<String> sourceRefs, boolean humanModified) implements DraftItem {}

    record NoteItem(String itemKey, String parentItemKey, String kind, String status, NoteContent content,
            List<String> sourceRefs, boolean humanModified) implements DraftItem {}

    record Mapping(String itemKey, String taskId) {}

    record Draft(String id, String generationId, String attemptId, String kind, String status, int version,
            List<? extends DraftItem> items, List<SourceView> sources, JsonNode questions, JsonNode warnings, List<Mapping> mappings,
            Map<String, String> clientKeyMap, String targetTaskId, PublishedNote publishedNote) {}

    record Adoption(int draftVersion, String adoptionId, List<Mapping> mappings) {}

    record PublishedNote(String documentId, String documentRevisionId) {}

    record NoteBase(long documentId, int expectedDocumentVersion, long baseRevisionId) {}

    record NotePublication(int draftVersion, String adoptionId, String documentId, String documentRevisionId) {}
}
