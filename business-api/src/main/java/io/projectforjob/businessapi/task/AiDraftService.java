package io.projectforjob.businessapi.task;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import io.projectforjob.businessapi.api.ApiFailure;
import io.projectforjob.businessapi.api.InsertId;
import io.projectforjob.businessapi.directory.DirectoryCommands;
import io.projectforjob.businessapi.directory.DirectoryCommands.Reply;
import io.projectforjob.businessapi.directory.DirectoryCommands.Saved;
import io.projectforjob.businessapi.directory.DirectoryService;
import io.projectforjob.businessapi.directory.DirectoryService.ProjectAccess;
import io.projectforjob.businessapi.document.DocumentService;
import io.projectforjob.businessapi.task.AiData.Adoption;
import io.projectforjob.businessapi.task.AiData.Content;
import io.projectforjob.businessapi.task.AiData.Draft;
import io.projectforjob.businessapi.task.AiData.DraftRow;
import io.projectforjob.businessapi.task.AiData.EditItem;
import io.projectforjob.businessapi.task.AiData.Item;
import io.projectforjob.businessapi.task.AiData.ItemRow;
import io.projectforjob.businessapi.task.AiData.Mapping;
import io.projectforjob.businessapi.task.AiData.NoteBase;
import io.projectforjob.businessapi.task.AiData.NoteContent;
import io.projectforjob.businessapi.task.AiData.NoteItem;
import io.projectforjob.businessapi.task.AiData.NotePublication;
import io.projectforjob.businessapi.task.AiData.PublishedSource;
import io.projectforjob.businessapi.task.AiData.SourceDetail;
import io.projectforjob.businessapi.task.AiData.SourceRow;

@Service
class AiDraftService {

    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {};
    private final AiMapper rows;
    private final DirectoryService directory;
    private final DirectoryCommands commands;
    private final TaskService tasks;
    private final DocumentService documents;
    private final TaskDocumentReferenceService references;
    private final ObjectMapper json;

    AiDraftService(AiMapper rows, DirectoryService directory, DirectoryCommands commands, TaskService tasks,
            DocumentService documents, TaskDocumentReferenceService references, ObjectMapper json) {
        this.rows = rows;
        this.directory = directory;
        this.commands = commands;
        this.tasks = tasks;
        this.documents = documents;
        this.references = references;
        this.json = json;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Draft get(String login, long projectId, long draftId) {
        var access = directory.projectAccess(directory.user(login), projectId);
        return view(owned(access, draftId), Map.of());
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SourceDetail source(String login, long projectId, long draftId, String ref) {
        var access = directory.projectAccess(directory.user(login), projectId);
        var draft = owned(access, draftId);
        return rows.sources(projectId, draft.attemptId()).stream()
                .filter(source -> source.ref().equals(ref)).findFirst().orElseThrow(ApiFailure::notFound).detail();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<PublishedSource> publishedSources(String login, long projectId, long documentId, long revisionId) {
        return evidence(login, projectId, documentId, revisionId).stream().map(SourceRow::published).toList();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SourceDetail publishedSource(String login, long projectId, long documentId, long revisionId, String ref) {
        return evidence(login, projectId, documentId, revisionId).stream()
                .filter(source -> source.ref().equals(ref)).findFirst().orElseThrow(ApiFailure::notFound).detail();
    }

    private List<SourceRow> evidence(String login, long projectId, long documentId, long revisionId) {
        directory.projectAccess(directory.user(login), projectId);
        var publication = rows.publishedEvidence(projectId, documentId, revisionId);
        if (publication == null) {
            throw ApiFailure.notFound();
        }
        var refs = Set.copyOf(json.readValue(publication.sourceRefs(), STRING_LIST));
        return rows.sources(projectId, publication.attemptId()).stream().filter(source -> refs.contains(source.ref())).toList();
    }

    Reply edit(String login, long projectId, long draftId, String key, int version, List<EditItem> edits) {
        var payload = json.writeValueAsString(edits);
        if (payload.codePointCount(0, payload.length()) > AiInput.MAX_CONTENT) {
            throw ApiFailure.precondition("草案内容过长", Map.of("field", "items"));
        }
        return mutate(login, projectId, draftId, key, "PATCH", "", version, List.of(version, edits), (actor, locked) -> {
            var draft = locked.draft();
            requireKind(draft, AiData.KIND);
            requireEditable(draft);
            var existing = itemsByKey(projectId, draftId);
            var adopted = existing.values().stream().filter(row -> "ADOPTED".equals(row.status())).toList();
            if (edits.size() + adopted.size() > AiInput.MAX_ITEMS) {
                throw ApiFailure.invalid();
            }
            var validRefs = rows.sources(projectId, draft.attemptId()).stream().map(SourceRow::ref).collect(Collectors.toSet());
            var clientKeys = new LinkedHashMap<String, String>();
            var graph = new HashMap<String, String>();
            adopted.forEach(row -> graph.put(row.itemKey(), row.parentItemKey()));
            for (var edit : edits) {
                AiInput.validateRefs(edit.content(), edit.sourceRefs(), validRefs);
                if (edit.itemKey() == null) {
                    if (existing.containsKey(edit.clientKey())) {
                        throw ApiFailure.invalid();
                    }
                    clientKeys.put(edit.clientKey(), UUID.randomUUID().toString());
                } else {
                    var stored = existing.get(edit.itemKey());
                    if (stored == null || !"AVAILABLE".equals(stored.status())) {
                        throw ApiFailure.invalid();
                    }
                }
            }
            for (var edit : edits) {
                graph.put(normalizedKey(edit, clientKeys), parentKey(edit, clientKeys));
            }
            graph.forEach((itemKey, parentKey) -> {
                if (parentKey != null && (!graph.containsKey(parentKey) || graph.get(parentKey) != null)) {
                    throw ApiFailure.invalidRelation("草案子项必须关联存在的顶层草案项");
                }
            });

            var memberId = locked.access().memberId();
            int position = 0;
            for (var edit : edits) {
                var itemKey = normalizedKey(edit, clientKeys);
                var parent = graph.get(itemKey);
                var content = json.writeValueAsString(edit.content());
                var refs = json.writeValueAsString(edit.sourceRefs());
                var old = existing.get(itemKey);
                if (old == null) {
                    rows.addItem(projectId, draftId, itemKey, null, parent, position++, content, refs, true, memberId);
                } else {
                    var previous = item(old);
                    boolean changed = !Objects.equals(previous.parentItemKey(), parent)
                            || !previous.content().equals(edit.content()) || !previous.sourceRefs().equals(edit.sourceRefs());
                    rows.editItem(projectId, draftId, old.id(), parent, position++, content, refs, changed, memberId);
                }
            }
            for (var old : existing.values()) {
                if (!graph.containsKey(old.itemKey())) {
                    rows.removeItem(projectId, draftId, old.id());
                }
            }
            advance(draft, adopted.isEmpty() ? "OPEN" : edits.isEmpty() ? "ADOPTED" : "PARTIALLY_ADOPTED");
            return new Saved(locked.access().workspaceId(), projectId, 200, view(rows.draft(projectId, draftId), clientKeys), null);
        });
    }

    Reply discard(String login, long projectId, long draftId, String key, int version) {
        return mutate(login, projectId, draftId, key, "POST", "/discard", version, List.of(version), (actor, locked) -> {
            requireEditable(locked.draft());
            advance(locked.draft(), "DISCARDED");
            return new Saved(locked.access().workspaceId(), projectId, 200, view(rows.draft(projectId, draftId), Map.of()), null);
        });
    }

    Reply adopt(String login, long projectId, long draftId, String key, int version, List<String> selections,
            Map<Long, Integer> parentVersions) {
        return mutate(login, projectId, draftId, key, "POST", "/adopt-tasks", version,
                List.of(version, selections, parentVersions), (actor, locked) -> {
                    requireKind(locked.draft(), AiData.KIND);
                    if ("DISCARDED".equals(locked.draft().status())) {
                        throw ApiFailure.conflict("草案已放弃");
                    }
                    var existing = itemsByKey(projectId, draftId);
                    var selected = new ArrayList<ItemRow>();
                    for (var selectedKey : selections) {
                        var row = existing.get(selectedKey);
                        if (row == null) {
                            throw ApiFailure.invalid();
                        }
                        if ("ADOPTED".equals(row.status())) {
                            throw ApiFailure.alreadyAdopted();
                        }
                        selected.add(row);
                    }
                    long available = existing.values().stream().filter(row -> "AVAILABLE".equals(row.status())).count();
                    selected.sort(Comparator.comparing(row -> row.parentItemKey() != null));
                    var mappings = new HashMap<String, Long>();
                    rows.mappings(projectId, draftId).forEach(mapping -> mappings.put(mapping.itemKey(), Long.parseLong(mapping.taskId())));
                    checkParents(locked.access(), selected, Set.copyOf(selections), mappings, parentVersions);
                    var sourceChecks = checkSources(locked.draft());

                    var adoption = new InsertId();
                    rows.createAdoption(projectId, draftId, version, locked.access().memberId(),
                            json.writeValueAsString(selected.stream().map(this::item).toList()),
                            json.writeValueAsString(sourceChecks), adoption);
                    var results = new ArrayList<Mapping>();
                    var activities = new ArrayList<Saved>();
                    var access = locked.access();
                    for (var row : selected) {
                        Long parentId = mappings.get(row.parentItemKey());
                        Integer parentVersion = parentId == null ? null : tasks.find(projectId, parentId).version();
                        var created = tasks.createDraft(access, item(row).content().scope(), parentId, parentVersion);
                        var task = created.task();
                        mappings.put(row.itemKey(), task.id());
                        results.add(new Mapping(row.itemKey(), Long.toString(task.id())));
                        rows.mapAdoption(projectId, draftId, adoption.getId(), row.id(), task.id());
                        if (rows.adoptItem(projectId, draftId, row.id()) != 1) {
                            throw new IllegalStateException("Could not adopt the locked draft item");
                        }
                        var payload = tasks.creationPayload(created).put("aiDraftId", Long.toString(draftId))
                                .put("aiAdoptionId", Long.toString(adoption.getId())).put("itemKey", row.itemKey());
                        activities.add(tasks.recorded(actor, access, task, 201, "TASK_CREATED", payload,
                                tasks.detail(task, access), eventId -> {}));
                    }
                    advance(locked.draft(), selected.size() == available ? "ADOPTED" : "PARTIALLY_ADOPTED");
                    var output = new Adoption(version + 1, Long.toString(adoption.getId()), results);
                    return new Saved(access.workspaceId(), projectId, 200, output, commandId -> {
                        rows.linkAdoptionCommand(adoption.getId(), commandId);
                        activities.forEach(activity -> activity.recordActivity().accept(commandId));
                    });
                });
    }

    Reply editNote(String login, long projectId, long draftId, String key, int version, NoteContent content) {
        var payload = json.writeValueAsString(content);
        if (payload.codePointCount(0, payload.length()) > AiInput.MAX_CONTENT) {
            throw ApiFailure.precondition("草案内容过长", Map.of("field", "sections"));
        }
        return mutate(login, projectId, draftId, key, "PATCH", "/note", version, List.of(version, content), (actor, locked) -> {
            var draft = locked.draft();
            requireKind(draft, AiData.HANDOVER);
            requireEditable(draft);
            var old = onlyNote(draft);
            var refs = rows.sources(projectId, draft.attemptId()).stream().collect(Collectors.toMap(SourceRow::ref, SourceRow::type));
            AiInput.validateNoteRefs(content, refs);
            saveNoteItem(draft, old, content, locked.access().memberId());
            advance(draft, "OPEN");
            return new Saved(locked.access().workspaceId(), projectId, 200, view(rows.draft(projectId, draftId), Map.of()), null);
        });
    }

    Reply publishNote(String login, long projectId, long draftId, String key, int version, String itemKey, String title, NoteBase base) {
        var fields = base == null ? List.of(version, itemKey, title)
                : List.of(version, itemKey, title, base.documentId(), base.expectedDocumentVersion(), base.baseRevisionId());
        return mutate(login, projectId, draftId, key, "POST", "/publish-note", version, fields, (actor, locked) -> {
                    var draft = locked.draft();
                    requireKind(draft, AiData.HANDOVER);
                    var row = onlyNote(draft);
                    if (!row.itemKey().equals(itemKey)) {
                        throw ApiFailure.invalid();
                    }
                    if ("ADOPTED".equals(row.status())) {
                        throw ApiFailure.alreadyAdopted();
                    }
                    requireEditable(draft);
                    var access = locked.access();
                    var target = tasks.find(projectId, draft.targetTaskId());
                    if (base != null) {
                        if (!rows.hasPublishedDocument(projectId, target.id(), base.documentId())) {
                            throw ApiFailure.notFound();
                        }
                        documents.requireHandoverBaseLocked(access, base.documentId(), base.expectedDocumentVersion(), base.baseRevisionId());
                    }
                    var sources = rows.sources(projectId, draft.attemptId());
                    var sourceChecks = checkSources(projectId, sources, target);
                    var previous = noteItem(row);
                    var content = new NoteContent(title, previous.content().sections());
                    var markdown = AiHandoverMarkdown.render(content, sources);
                    var savedDocument = base == null ? documents.createHandoverLocked(actor, access, title, markdown)
                            : documents.appendHandoverLocked(actor, access, base.documentId(), base.expectedDocumentVersion(),
                                    base.baseRevisionId(), title, markdown);
                    long referenceId = references.linkHandover(projectId, target.id(), savedDocument.revisionId(), access.memberId());
                    var adoption = new InsertId();
                    var selected = new NoteItem(row.itemKey(), null, "NOTE", row.status(), content, content.sourceRefs(),
                            row.humanModified() || !title.equals(previous.content().title()));
                    rows.createAdoption(projectId, draftId, version, access.memberId(), json.writeValueAsString(List.of(selected)),
                            json.writeValueAsString(sourceChecks), adoption);
                    rows.publishNote(projectId, draftId, adoption.getId(), row.id(), target.id(), savedDocument.documentId(),
                            savedDocument.revisionId());
                    saveNoteItem(draft, row, content, access.memberId());
                    if (rows.adoptItem(projectId, draftId, row.id()) != 1) {
                        throw new IllegalStateException("Could not publish the locked note item");
                    }
                    advance(draft, "ADOPTED");
                    var result = new NotePublication(version + 1, Long.toString(adoption.getId()), Long.toString(savedDocument.documentId()),
                            Long.toString(savedDocument.revisionId()));
                    var payload = json.createObjectNode().put("draftId", Long.toString(draftId)).put("adoptionId", result.adoptionId())
                            .put("documentId", result.documentId()).put("documentRevisionId", result.documentRevisionId())
                            .put("referenceId", Long.toString(referenceId));
                    var activity = tasks.recorded(actor, access, target, 200, "TASK_HANDOVER_NOTE_PUBLISHED", payload, result, eventId -> {});
                    return new Saved(access.workspaceId(), projectId, 200, result, commandId -> {
                        rows.linkAdoptionCommand(adoption.getId(), commandId);
                        savedDocument.recordActivity().accept(commandId);
                        activity.recordActivity().accept(commandId);
                    });
                });
    }

    private ItemRow onlyNote(DraftRow draft) {
        return rows.items(draft.projectId(), draft.id()).getFirst();
    }

    private void saveNoteItem(DraftRow draft, ItemRow old, NoteContent content, long memberId) {
        boolean changed = !noteItem(old).content().equals(content);
        rows.editItem(draft.projectId(), draft.id(), old.id(), null, 0, json.writeValueAsString(content),
                json.writeValueAsString(content.sourceRefs()), changed, memberId);
    }

    private void checkParents(ProjectAccess access, List<ItemRow> selected, Set<String> selections,
            Map<String, Long> mappings, Map<Long, Integer> expectedVersions) {
        var checked = new HashSet<Long>();
        for (var item : selected) {
            var parent = item.parentItemKey();
            if (parent == null || selections.contains(parent)) {
                continue;
            }
            var taskId = mappings.get(parent);
            if (taskId == null) {
                throw ApiFailure.invalidRelation("请一同采纳子项的父项");
            }
            if (checked.add(taskId)) {
                var parentTask = tasks.find(access.projectId(), taskId);
                var expected = expectedVersions.get(taskId);
                if (expected == null) {
                    throw ApiFailure.precondition("请提供已采纳父任务的当前版本", Map.of("taskId", Long.toString(taskId)));
                }
                tasks.requireScopeChange(parentTask, access);
                tasks.requireVersion(parentTask, expected);
            }
        }
    }

    private List<Map<String, String>> checkSources(DraftRow draft) {
        return checkSources(draft.projectId(), rows.sources(draft.projectId(), draft.attemptId()), null);
    }

    private List<Map<String, String>> checkSources(long projectId, List<SourceRow> sources, TaskData.Row target) {
        var checked = new ArrayList<Map<String, String>>();
        var changed = new ArrayList<Map<String, String>>();
        for (var source : sources) {
            var currentHead = currentHead(projectId, source, target);
            var result = Map.of("ref", source.ref(), "type", source.type(), "objectId", Long.toString(source.objectId()),
                    "version", Long.toString(source.version()), "headVersion", Long.toString(source.headVersion()),
                    "currentHeadVersion", currentHead == null ? "" : currentHead.toString());
            checked.add(result);
            if (currentHead == null || currentHead != source.headVersion()) {
                changed.add(result);
            }
        }
        if (!changed.isEmpty()) {
            if (changed.stream().anyMatch(source -> "COMMENT".equals(source.get("type")))) {
                throw ApiFailure.sourceChanged(changed, "来源任务、文档或评论已更新，请核对新版本后重新生成");
            }
            throw target == null ? ApiFailure.sourceChanged(changed)
                    : ApiFailure.sourceChanged(changed, "来源任务或文档已更新，请核对新版本后重新生成");
        }
        return checked;
    }

    private Long currentHead(long projectId, SourceRow source, TaskData.Row target) {
        return switch (source.type()) {
            case "TASK" -> target == null || target.id() != source.objectId() ? null : (long) target.version();
            case "DOCUMENT" -> headVersion(rows.documentSource(projectId, source.objectId(), source.version()));
            case "COMMENT" -> target == null ? null
                    : headVersion(rows.commentSource(projectId, target.id(), source.objectId(), source.version()));
            case "ACTIVITY" -> source.version();
            default -> throw new IllegalStateException("Unknown captured source type");
        };
    }

    private Long headVersion(AiData.CapturedSource source) {
        return source == null ? null : source.headVersion();
    }

    private String normalizedKey(EditItem item, Map<String, String> clientKeys) {
        return item.itemKey() == null ? clientKeys.get(item.clientKey()) : item.itemKey();
    }

    private String parentKey(EditItem item, Map<String, String> clientKeys) {
        var parent = item.parentKey();
        return parent == null ? null : clientKeys.getOrDefault(parent, parent);
    }

    private Map<String, ItemRow> itemsByKey(long projectId, long draftId) {
        var existing = new LinkedHashMap<String, ItemRow>();
        rows.items(projectId, draftId).forEach(row -> existing.put(row.itemKey(), row));
        return existing;
    }

    private Reply mutate(String login, long projectId, long draftId, String key, String method, String suffix, int version,
            List<?> fields, BiFunction<Long, LockedDraft, Saved> write) {
        var actor = directory.user(login);
        var path = method + " /api/v1/projects/" + projectId + "/ai/drafts/" + draftId + suffix;
        return commands.execute(actor, key, path, fields, () -> {
            var access = directory.lockProjectAccess(actor, projectId);
            return new LockedDraft(access, owned(access, draftId));
        }, locked -> {
            AiGenerationService.requireWrite(locked.access());
            var draft = locked.draft();
            if (draft.version() != version) {
                throw ApiFailure.versionConflict("AI_DRAFT", draftId, draft.version(), "草案已变化，请刷新");
            }
            return write.apply(actor, locked);
        });
    }

    private void requireEditable(DraftRow draft) {
        if (!"OPEN".equals(draft.status()) && !"PARTIALLY_ADOPTED".equals(draft.status())) {
            throw ApiFailure.conflict("当前草案不能修改");
        }
    }

    private void requireKind(DraftRow draft, String kind) {
        if (!kind.equals(draft.kind())) {
            throw ApiFailure.invalid();
        }
    }

    private void advance(DraftRow draft, String status) {
        if (rows.advanceDraft(draft.projectId(), draft.id(), draft.version(), status) != 1) {
            throw new IllegalStateException("Could not advance the locked AI draft");
        }
    }

    private DraftRow owned(ProjectAccess access, long draftId) {
        var draft = rows.draft(access.projectId(), draftId);
        if (draft == null || draft.requesterMemberId() != access.memberId()) {
            throw ApiFailure.notFound();
        }
        return draft;
    }

    private Draft view(DraftRow draft, Map<String, String> clientKeys) {
        var result = json.readTree(draft.originalOutput()).path("result");
        boolean handover = AiData.HANDOVER.equals(draft.kind());
        var stored = rows.items(draft.projectId(), draft.id());
        List<? extends AiData.DraftItem> items = handover ? stored.stream().map(this::noteItem).toList() : stored.stream().map(this::item).toList();
        var sources = rows.sources(draft.projectId(), draft.attemptId()).stream().map(SourceRow::view).toList();
        return new Draft(Long.toString(draft.id()), Long.toString(draft.generationId()), Long.toString(draft.attemptId()),
                draft.kind(), draft.status(), draft.version(), items, sources, handover ? json.createArrayNode() : result.path("questions"),
                result.path("warnings"), handover ? List.of() : rows.mappings(draft.projectId(), draft.id()), clientKeys,
                TaskData.stringId(draft.targetTaskId()), handover ? rows.publishedNote(draft.projectId(), draft.id()) : null);
    }

    private Item item(ItemRow row) {
        return new Item(row.itemKey(), row.parentItemKey(), "TASK", row.status(), json.readValue(row.content(), Content.class),
                json.readValue(row.sourceRefs(), STRING_LIST), row.humanModified());
    }

    private NoteItem noteItem(ItemRow row) {
        return new NoteItem(row.itemKey(), null, "NOTE", row.status(), json.readValue(row.content(), NoteContent.class),
                json.readValue(row.sourceRefs(), STRING_LIST), row.humanModified());
    }

    private record LockedDraft(ProjectAccess access, DraftRow draft) {}
}
