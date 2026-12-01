package io.projectforjob.businessapi.task;

import static io.projectforjob.businessapi.api.RequestData.fields;
import static io.projectforjob.businessapi.api.RequestData.id;
import static io.projectforjob.businessapi.api.RequestData.requiredText;
import static io.projectforjob.businessapi.api.RequestData.text;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import io.projectforjob.businessapi.api.ApiFailure;
import io.projectforjob.businessapi.task.AiData.Content;
import io.projectforjob.businessapi.task.AiData.EditItem;
import io.projectforjob.businessapi.task.AiData.GeneratorOutput;
import io.projectforjob.businessapi.task.AiData.Note;
import io.projectforjob.businessapi.task.AiData.NoteContent;
import io.projectforjob.businessapi.task.AiData.Point;
import io.projectforjob.businessapi.task.AiData.Proposal;
import io.projectforjob.businessapi.task.AiData.Section;
import io.projectforjob.businessapi.task.AiData.SourceSelection;
import io.projectforjob.businessapi.task.AiData.WireRequest;
import io.projectforjob.businessapi.task.TaskData.Entry;

final class AiInput {

    static final int MAX_ITEMS = 20;
    static final int MAX_CONTENT = 60_000;
    static final int MAX_WIRE_BYTES = 1_048_576;
    static final List<String> NOTE_SECTIONS = List.of("GOAL", "DECISIONS", "PROGRESS", "BLOCKERS", "QUESTIONS");
    private static final Set<String> NOTE_BASES = Set.of("RECORD", "STATEMENT", "INFERENCE");

    private AiInput() {}

    static List<SourceSelection> sources(JsonNode node, boolean handover) {
        var sources = new ArrayList<SourceSelection>();
        var unique = new HashSet<SourceSelection>();
        var permitted = handover ? Set.of("DOCUMENT", "COMMENT", "ACTIVITY") : Set.of("DOCUMENT");
        for (var item : array(node, handover ? 0 : 1, handover ? MAX_ITEMS - 1 : MAX_ITEMS)) {
            var source = object(item);
            fields(source, "type", "objectId", "version");
            var type = requiredText(source.get("type"), 20);
            if (!permitted.contains(type)) {
                throw ApiFailure.invalid();
            }
            long objectId = id(requiredText(source.get("objectId"), 19));
            long version = id(requiredText(source.get("version"), 19));
            var selection = new SourceSelection(type, objectId, version);
            if (("ACTIVITY".equals(type) && objectId != version) || !unique.add(selection)) {
                throw ApiFailure.invalid();
            }
            sources.add(selection);
        }
        return List.copyOf(sources);
    }

    static List<EditItem> editItems(JsonNode node) {
        var items = new ArrayList<EditItem>();
        var keys = new HashSet<String>();
        for (var value : array(node, 0, MAX_ITEMS)) {
            var item = object(value);
            fields(item, "itemKey", "clientKey", "parentKey", "content", "sourceRefs");
            var key = optionalKey(item.get("itemKey"));
            var clientKey = optionalKey(item.get("clientKey"));
            if ((key == null) == (clientKey == null) || !keys.add(key == null ? clientKey : key)) {
                throw ApiFailure.invalid();
            }
            var content = object(item.get("content"));
            fields(content, "title", "goal", "expectedOutcome", "acceptanceCriteria", "openQuestions", "assumptions");
            items.add(new EditItem(key, clientKey, optionalKey(item.get("parentKey")), content(content), refs(item.get("sourceRefs"))));
        }
        return List.copyOf(items);
    }

    static List<String> itemKeys(JsonNode node) {
        var keys = new ArrayList<String>();
        var unique = new HashSet<String>();
        for (var value : array(node, 1, MAX_ITEMS)) {
            var key = requiredText(value, 64);
            if (!unique.add(key)) {
                throw ApiFailure.invalid();
            }
            keys.add(key);
        }
        return List.copyOf(keys);
    }

    static GeneratorOutput generated(JsonNode node, WireRequest request) {
        var output = object(node);
        fields(output, "contractVersion", "generationId", "attemptId", "modelProfile", "modelId", "promptVersion", "result", "usage");
        requireEquals(output.get("contractVersion"), request.contractVersion());
        requireEquals(output.get("generationId"), request.generationId());
        requireEquals(output.get("attemptId"), request.attemptId());
        requireEquals(output.get("modelProfile"), request.modelProfile());
        requireEquals(output.get("promptVersion"), request.promptVersion());
        var model = requiredText(output.get("modelId"), 120);
        var result = object(output.get("result"));
        requireEquals(result.get("kind"), request.kind());
        var validRefs = new HashSet<String>();
        request.sources().forEach(source -> validRefs.add(source.ref()));
        var usage = object(output.get("usage"));
        fields(usage, "inputTokens", "outputTokens");
        var inputTokens = tokens(usage.get("inputTokens"));
        var outputTokens = tokens(usage.get("outputTokens"));
        warnings(result, validRefs);
        if (AiData.HANDOVER.equals(request.kind())) {
            fields(result, "kind", "title", "sections", "warnings");
            var content = noteContent(result);
            validateNoteRefs(content, request.sources().stream().collect(Collectors.toMap(AiData.WireSource::ref, AiData.WireSource::type)));
            return new GeneratorOutput(model, inputTokens, outputTokens, output, List.of(), content);
        }
        fields(result, "kind", "tasks", "questions", "warnings");
        return new GeneratorOutput(model, inputTokens, outputTokens, output, proposals(result, validRefs), null);
    }

    private static List<Proposal> proposals(ObjectNode result, Set<String> validRefs) {
        var proposals = new ArrayList<Proposal>();
        var roots = new HashSet<String>();
        var uniqueKeys = new HashSet<String>();
        for (var value : array(result.get("tasks"), 1, MAX_ITEMS)) {
            var item = object(value);
            fields(item, "proposalKey", "parentProposalKey", "title", "goal", "expectedOutcome",
                    "acceptanceCriteria", "openQuestions", "assumptions", "sourceRefs");
            var key = requiredText(item.get("proposalKey"), 64);
            if (!uniqueKeys.add(key) || !item.has("parentProposalKey")) {
                throw ApiFailure.invalid();
            }
            var parent = optionalKey(item.get("parentProposalKey"));
            if (parent == null) {
                roots.add(key);
            }
            var content = content(item);
            var refs = refs(item.get("sourceRefs"));
            validateRefs(content, refs, validRefs);
            proposals.add(new Proposal(key, parent, content, refs));
        }
        for (var proposal : proposals) {
            if (proposal.parentKey() != null && !roots.contains(proposal.parentKey())) {
                throw ApiFailure.invalid();
            }
        }
        notes(result.get("questions")).forEach(note -> requireRefs(note.sourceRefs(), validRefs));
        return List.copyOf(proposals);
    }

    static NoteContent noteContent(ObjectNode node) {
        var seen = new HashSet<String>();
        var sections = new ArrayList<Section>();
        for (var value : array(node.get("sections"), NOTE_SECTIONS.size(), NOTE_SECTIONS.size())) {
            var section = object(value);
            fields(section, "type", "points");
            var type = requiredText(section.get("type"), 16);
            if (!NOTE_SECTIONS.contains(type) || !seen.add(type)) {
                throw ApiFailure.invalid();
            }
            var points = new ArrayList<Point>();
            for (var pointValue : array(section.get("points"), 0, MAX_ITEMS)) {
                var point = object(pointValue);
                fields(point, "text", "basis", "sourceRefs");
                var basis = requiredText(point.get("basis"), 16);
                var refs = refs(point.get("sourceRefs"));
                if (!NOTE_BASES.contains(basis) || (!"INFERENCE".equals(basis) && refs.isEmpty())) {
                    throw ApiFailure.invalid();
                }
                points.add(new Point(requiredText(point.get("text"), 2_000), basis, refs));
            }
            sections.add(new Section(type, List.copyOf(points)));
        }
        return new NoteContent(requiredText(node.get("title"), 200), NOTE_SECTIONS.stream()
                .map(type -> sections.stream().filter(section -> type.equals(section.type())).findFirst().orElseThrow())
                .toList());
    }

    static void requireRefs(List<String> refs, Set<String> allowed) {
        if (!allowed.containsAll(refs)) {
            throw ApiFailure.invalid();
        }
    }

    static void validateNoteRefs(NoteContent note, Map<String, String> sources) {
        requireRefs(note.sourceRefs(), sources.keySet());
        for (var section : note.sections()) {
            for (var point : section.points()) {
                if ("RECORD".equals(point.basis()) && point.sourceRefs().stream().allMatch(ref -> "COMMENT".equals(sources.get(ref)))) {
                    throw ApiFailure.precondition("正式记录至少需要一个任务、文档或活动来源", Map.of("field", "sections"));
                }
            }
        }
    }

    private static void warnings(ObjectNode result, Set<String> validRefs) {
        for (var value : array(result.get("warnings"), 0, MAX_ITEMS)) {
            var warning = object(value);
            fields(warning, "code", "message", "sourceRefs");
            requiredText(warning.get("code"), 64);
            requiredText(warning.get("message"), 500);
            requireRefs(refs(warning.get("sourceRefs")), validRefs);
        }
    }

    static void validateRefs(Content content, List<String> refs, Set<String> allowed) {
        requireRefs(refs, allowed);
        content.assumptions().forEach(note -> requireRefs(note.sourceRefs(), allowed));
    }

    static ObjectNode object(JsonNode value) {
        if (!(value instanceof ObjectNode object)) {
            throw ApiFailure.invalid();
        }
        return object;
    }

    private static JsonNode array(JsonNode node, int min, int max) {
        if (node == null || !node.isArray() || node.size() < min || node.size() > max) {
            throw ApiFailure.invalid();
        }
        return node;
    }

    private static String optionalKey(JsonNode node) {
        return node == null || node.isNull() ? null : requiredText(node, 64);
    }

    private static Content content(ObjectNode item) {
        return new Content(requiredText(item.get("title"), 200), text(item.get("goal"), MAX_CONTENT),
                text(item.get("expectedOutcome"), MAX_CONTENT), entries(item.get("acceptanceCriteria")),
                entries(item.get("openQuestions")), notes(item.get("assumptions")));
    }

    private static List<Entry> entries(JsonNode node) {
        var entries = new ArrayList<Entry>();
        var keys = new HashSet<String>();
        for (var value : array(node, 0, MAX_ITEMS)) {
            var item = object(value);
            fields(item, "key", "text");
            var key = requiredText(item.get("key"), 64);
            if (!keys.add(key)) {
                throw ApiFailure.invalid();
            }
            entries.add(new Entry(key, requiredText(item.get("text"), 500)));
        }
        return List.copyOf(entries);
    }

    private static List<Note> notes(JsonNode node) {
        var notes = new ArrayList<Note>();
        for (var value : array(node, 0, MAX_ITEMS)) {
            var note = object(value);
            fields(note, "text", "sourceRefs");
            notes.add(new Note(requiredText(note.get("text"), 500), refs(note.get("sourceRefs"))));
        }
        return List.copyOf(notes);
    }

    private static List<String> refs(JsonNode node) {
        var result = new ArrayList<String>();
        var unique = new HashSet<String>();
        for (var item : array(node, 0, MAX_ITEMS)) {
            var ref = requiredText(item, 32);
            if (!unique.add(ref)) {
                throw ApiFailure.invalid();
            }
            result.add(ref);
        }
        return List.copyOf(result);
    }

    private static void requireEquals(JsonNode value, String expected) {
        if (value == null || !value.isString() || !expected.equals(value.asString())) {
            throw ApiFailure.invalid();
        }
    }

    private static Integer tokens(JsonNode node) {
        if (node == null || (!node.isNull() && (!node.isIntegralNumber() || !node.canConvertToInt() || node.intValue() < 0))) {
            throw ApiFailure.invalid();
        }
        return node.isNull() ? null : node.intValue();
    }
}
