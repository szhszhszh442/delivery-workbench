package io.projectforjob.businessapi.task;

import static java.time.ZoneOffset.UTC;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import io.projectforjob.businessapi.api.ApiFailure;
import io.projectforjob.businessapi.api.InsertId;
import io.projectforjob.businessapi.api.Paging;
import io.projectforjob.businessapi.api.Paging.Page;
import io.projectforjob.businessapi.directory.DirectoryCommands;
import io.projectforjob.businessapi.directory.DirectoryCommands.Reply;
import io.projectforjob.businessapi.directory.DirectoryCommands.Saved;
import io.projectforjob.businessapi.directory.DirectoryService;
import io.projectforjob.businessapi.directory.DirectoryService.ProjectAccess;
import io.projectforjob.businessapi.task.AiData.CapturedSource;
import io.projectforjob.businessapi.task.AiData.Generation;
import io.projectforjob.businessapi.task.AiData.GenerationRow;
import io.projectforjob.businessapi.task.AiData.HandoverActivity;
import io.projectforjob.businessapi.task.AiData.HandoverActivityRow;
import io.projectforjob.businessapi.task.AiData.SourceSelection;

@Service
class AiGenerationService {

    private final AiMapper rows;
    private final DirectoryService directory;
    private final DirectoryCommands commands;
    private final AiClient client;
    private final TaskService tasks;
    private final ObjectMapper json;

    AiGenerationService(AiMapper rows, DirectoryService directory, DirectoryCommands commands, AiClient client,
            TaskService tasks, ObjectMapper json) {
        this.rows = rows;
        this.directory = directory;
        this.commands = commands;
        this.client = client;
        this.tasks = tasks;
        this.json = json;
    }

    Reply create(String login, long projectId, String key, String instructions, List<SourceSelection> selections) {
        return create(login, projectId, key, AiData.KIND, instructions, null, null, selections);
    }

    Reply createHandover(String login, long projectId, String key, String instructions, long taskId, int taskVersion,
            List<SourceSelection> selections) {
        return create(login, projectId, key, AiData.HANDOVER, instructions, taskId, taskVersion, selections);
    }

    private Reply create(String login, long projectId, String key, String kind, String instructions, Long taskId,
            Integer taskVersion, List<SourceSelection> selections) {
        var actor = directory.user(login);
        var fields = taskId == null ? List.of(kind, instructions, selections) : List.of(kind, instructions, selections, taskId, taskVersion);
        return commands.execute(actor, key, path(projectId), fields,
                () -> directory.lockProjectAccess(actor, projectId), access -> {
                    requireWrite(access);
                    requireConfigured();
                    var target = captureTarget(projectId, taskId, taskVersion);
                    var sources = captureSources(projectId, instructions, selections, target);
                    var generation = new InsertId();
                    rows.createGeneration(projectId, access.memberId(), kind, instructions, taskId, generation);
                    return newAttempt(access, generation.getId(), 1, 1, sources, target);
                });
    }

    @Transactional(readOnly = true)
    public Generation get(String login, long projectId, long generationId) {
        var access = directory.projectAccess(directory.user(login), projectId);
        return owned(access, generationId).view();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page<HandoverActivity> handoverActivities(String login, long projectId, long taskId, Paging paging) {
        directory.projectAccess(directory.user(login), projectId);
        tasks.find(projectId, taskId);
        var events = rows.handoverActivities(projectId, taskId, paging.pageSize(), paging.offset()).stream()
                .map(HandoverActivityRow::view).toList();
        return paging.result(events, rows.countHandoverActivities(projectId, taskId));
    }

    Reply cancel(String login, long projectId, long generationId, String key, long attemptId) {
        var actor = directory.user(login);
        return commands.execute(actor, key, path(projectId) + "/" + generationId + "/cancel", List.of(attemptId),
                () -> lock(actor, projectId, generationId), context -> {
                    requireWrite(context.access());
                    var generation = context.generation();
                    if (generation.attemptId() != attemptId || !generation.active()) {
                        throw ApiFailure.conflict("当前尝试已结束或已被替换，请刷新查看状态");
                    }
                    finish(generation, AiClient.Result.failure("CANCELLED", null, null));
                    return new Saved(context.access().workspaceId(), projectId, 200, rows.generation(projectId, generationId).view(), null);
                });
    }

    Reply retry(String login, long projectId, long generationId, String key, int version, Integer taskVersion,
            List<SourceSelection> selections) {
        var actor = directory.user(login);
        var fields = taskVersion == null ? List.of(version, selections) : List.of(version, selections, taskVersion);
        return commands.execute(actor, key, path(projectId) + "/" + generationId + "/retry", fields,
                () -> lock(actor, projectId, generationId), context -> {
                    requireWrite(context.access());
                    requireConfigured();
                    var generation = context.generation();
                    if (generation.version() != version) {
                        throw ApiFailure.versionConflict("AI_GENERATION", generationId, generation.version(), "生成状态已变化，请刷新");
                    }
                    if (generation.active() || "SUCCEEDED".equals(generation.status())) {
                        throw ApiFailure.conflict("当前生成尝试不能重试");
                    }
                    var target = captureTarget(projectId, generation.targetTaskId(), taskVersion);
                    var sources = captureSources(projectId, generation.instructions(), selections, target);
                    return newAttempt(context.access(), generationId, generation.attemptNo() + 1, version + 1, sources, target);
                });
    }

    private Saved newAttempt(ProjectAccess access, long generationId, int attemptNo, int version, List<CapturedSource> sources,
            TargetSource target) {
        var attempt = new InsertId();
        long projectId = access.projectId();
        var prompt = AiData.PROMPT;
        if (target != null) {
            prompt = sources.stream().allMatch(source -> "DOCUMENT".equals(source.type()))
                    ? AiData.HANDOVER_PROMPT : AiData.HANDOVER_DISCUSSION_PROMPT;
        }
        rows.createAttempt(projectId, generationId, attemptNo, now().plus(client.timeLimit()), prompt, AiData.PROFILE, attempt);
        int ordinal = 1;
        if (target != null) {
            rows.saveTargetSource(projectId, attempt.getId(), target.taskId(), target.version(), target.title(), target.body(), hash(target.body()));
            ordinal++;
        }
        for (var source : sources) {
            switch (source.type()) {
                case "DOCUMENT" -> rows.saveDocumentSource(projectId, attempt.getId(), ordinal, source);
                case "COMMENT" -> rows.saveCommentSource(projectId, attempt.getId(), ordinal, target.taskId(), source);
                case "ACTIVITY" -> rows.saveActivitySource(projectId, attempt.getId(), ordinal, target.taskId(), source);
                default -> throw new IllegalStateException("Unknown captured source type");
            }
            ordinal++;
        }
        rows.selectAttempt(projectId, generationId, attempt.getId(), version);
        return new Saved(access.workspaceId(), projectId, 202, rows.generation(projectId, generationId).view(), null);
    }

    private TargetSource captureTarget(long projectId, Long taskId, Integer taskVersion) {
        if ((taskId == null) != (taskVersion == null)) {
            throw ApiFailure.invalid();
        }
        if (taskId == null) {
            return null;
        }
        var task = tasks.find(projectId, taskId);
        tasks.requireVersion(task, taskVersion);
        var scope = tasks.scope(task);
        var content = json.createObjectNode().put("title", scope.title()).put("goal", scope.goal())
                .put("expectedOutcome", scope.expectedOutcome()).put("status", task.status());
        content.set("acceptanceCriteria", json.valueToTree(scope.acceptanceCriteria()));
        content.set("openQuestions", json.valueToTree(scope.openQuestions()));
        return new TargetSource(taskId, taskVersion, task.title(), json.writeValueAsString(content));
    }

    private List<CapturedSource> captureSources(long projectId, String instructions, List<SourceSelection> selections, TargetSource target) {
        var sources = new ArrayList<CapturedSource>();
        int characters = instructions.codePointCount(0, instructions.length());
        if (target != null) {
            characters += target.body().codePointCount(0, target.body().length());
            requireSourceLimit(characters);
        }
        for (var selected : selections) {
            var source = captureSource(projectId, selected, target);
            if (source == null) {
                throw ApiFailure.notFound();
            }
            characters += source.content().codePointCount(0, source.content().length());
            requireSourceLimit(characters);
            sources.add(source);
        }
        return sources;
    }

    private CapturedSource captureSource(long projectId, SourceSelection selected, TargetSource target) {
        if ("DOCUMENT".equals(selected.type())) {
            return rows.documentSource(projectId, selected.objectId(), selected.version());
        }
        if (target == null) {
            throw ApiFailure.invalid();
        }
        return switch (selected.type()) {
            case "COMMENT" -> rows.commentSource(projectId, target.taskId(), selected.objectId(), selected.version());
            case "ACTIVITY" -> captureActivity(projectId, target.taskId(), selected);
            default -> throw ApiFailure.invalid();
        };
    }

    private CapturedSource captureActivity(long projectId, long taskId, SourceSelection selected) {
        if (selected.objectId() != selected.version()) {
            throw ApiFailure.invalid();
        }
        var activity = rows.handoverActivity(projectId, taskId, selected.objectId());
        if (activity == null) {
            return null;
        }
        var content = json.createObjectNode().put("eventType", activity.eventType())
                .put("occurredAt", activity.createdAt().toInstant(UTC).toString());
        var body = json.writeValueAsString(content);
        return new CapturedSource("ACTIVITY", activity.id(), activity.id(), activity.id(), activity.eventType(), body, hash(body));
    }

    private void requireSourceLimit(int characters) {
        if (characters > AiInput.MAX_CONTENT) {
            throw ApiFailure.precondition("来源内容过长，请减少所选版本", Map.of("field", "sources"));
        }
    }

    private String hash(String content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    static void requireWrite(ProjectAccess access) {
        if (!access.canWork()) {
            throw ApiFailure.forbidden();
        }
        if (!access.active()) {
            throw ApiFailure.conflict("项目已归档");
        }
    }

    private void requireConfigured() {
        if (!client.enabled()) {
            throw ApiFailure.aiUnavailable();
        }
    }

    private LockedGeneration lock(long actor, long projectId, long generationId) {
        var access = directory.lockProjectAccess(actor, projectId);
        return new LockedGeneration(access, owned(access, generationId));
    }

    private GenerationRow owned(ProjectAccess access, long generationId) {
        var generation = rows.generation(access.projectId(), generationId);
        if (generation == null || generation.requesterMemberId() != access.memberId()) {
            throw ApiFailure.notFound();
        }
        return generation;
    }

    void finish(GenerationRow generation, AiClient.Result result) {
        var output = result.output();
        if (rows.finish(generation.projectId(), generation.attemptId(), generation.status(), result.status(),
                result.code(), result.message(), output == null ? null : output.modelId(),
                output == null ? null : output.inputTokens(), output == null ? null : output.outputTokens()) != 1
                || rows.advanceGeneration(generation.projectId(), generation.id(), generation.attemptId()) != 1) {
            throw new IllegalStateException("Could not transition the locked AI attempt");
        }
    }

    static LocalDateTime now() {
        return LocalDateTime.now(UTC).truncatedTo(ChronoUnit.MILLIS);
    }

    private String path(long projectId) {
        return "POST /api/v1/projects/" + projectId + "/ai/generations";
    }

    private record LockedGeneration(ProjectAccess access, GenerationRow generation) {}

    private record TargetSource(long taskId, int version, String title, String body) {}
}
