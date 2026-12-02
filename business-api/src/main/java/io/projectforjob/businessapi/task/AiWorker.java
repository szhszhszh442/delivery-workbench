package io.projectforjob.businessapi.task;

import static java.time.ZoneOffset.UTC;

import java.time.Duration;
import java.util.HashMap;
import java.util.UUID;

import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import io.projectforjob.businessapi.api.InsertId;
import io.projectforjob.businessapi.directory.DirectoryService;
import io.projectforjob.businessapi.task.AiData.Candidate;
import io.projectforjob.businessapi.task.AiData.GenerationRow;
import io.projectforjob.businessapi.task.AiData.SourceRow;
import io.projectforjob.businessapi.task.AiData.WireRequest;

@Component
class AiWorker {

    private final AiMapper rows;
    private final DirectoryService directory;
    private final AiGenerationService generations;
    private final AiClient client;
    private final ObjectMapper json;
    private final TransactionTemplate transaction;

    AiWorker(AiMapper rows, DirectoryService directory, AiGenerationService generations, AiClient client, ObjectMapper json,
            PlatformTransactionManager manager) {
        this.rows = rows;
        this.directory = directory;
        this.generations = generations;
        this.client = client;
        this.json = json;
        this.transaction = new TransactionTemplate(manager);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    boolean runNext() {
        if (!client.enabled()) {
            return false;
        }
        for (var candidate : rows.candidates()) {
            var request = transaction.execute(status -> claim(candidate));
            if (request == null) {
                continue;
            }
            var remaining = Duration.between(AiGenerationService.now(), request.generation().deadlineAt());
            AiClient.Result result;
            try {
                // The project lock was committed before contacting the external process.
                result = client.generate(request.wire(), remaining);
            } catch (RuntimeException transport) {
                result = AiClient.Result.failure("OUTCOME_UNKNOWN", "OUTCOME_UNKNOWN", "尚未取得草案服务的结果，可以重新生成");
            }
            var returned = result;
            try {
                transaction.executeWithoutResult(status -> complete(candidate, returned));
            } catch (PessimisticLockingFailureException busy) {
                if (!request.generation().deadlineAt().isAfter(AiGenerationService.now())) {
                    throw busy;
                }
                transaction.executeWithoutResult(status -> complete(candidate, returned));
            }
            return true;
        }
        return false;
    }

    private AttemptRequest claim(Candidate candidate) {
        if (!directory.tryLockProjectForBackground(candidate.projectId())) {
            return null;
        }
        var generation = rows.generation(candidate.projectId(), candidate.generationId());
        if (!matches(generation, candidate) || !generation.active()) {
            return null;
        }
        if (!eligible(generation)) {
            generations.finish(generation, inactive());
            return null;
        }
        if (!generation.deadlineAt().isAfter(AiGenerationService.now())) {
            generations.finish(generation, expired(generation));
            return null;
        }
        if (!"PENDING".equals(generation.status()) || rows.claim(candidate.projectId(), candidate.attemptId()) != 1) {
            return null;
        }
        if (rows.advanceGeneration(candidate.projectId(), candidate.generationId(), candidate.attemptId()) != 1) {
            throw new IllegalStateException("Could not claim the current AI attempt");
        }
        boolean handover = AiData.HANDOVER.equals(generation.kind());
        var contract = switch (generation.promptVersion()) {
            case AiData.HANDOVER_DISCUSSION_PROMPT -> "1.2";
            case AiData.HANDOVER_PROMPT -> "1.1";
            default -> "1.0";
        };
        var wire = new WireRequest(contract, Long.toString(generation.id()), Long.toString(generation.attemptId()),
                generation.kind(), generation.modelProfile(), generation.promptVersion(), generation.deadlineAt().toInstant(UTC).toString(),
                generation.instructions(), handover ? "s1" : null,
                rows.sources(generation.projectId(), generation.attemptId()).stream().map(SourceRow::wire).toList());
        return new AttemptRequest(generation, wire);
    }

    private void complete(Candidate candidate, AiClient.Result returned) {
        directory.lockProjectForBackground(candidate.projectId());
        var generation = rows.generation(candidate.projectId(), candidate.generationId());
        if (!matches(generation, candidate) || !"RUNNING".equals(generation.status())) {
            return;
        }
        if (!eligible(generation)) {
            generations.finish(generation, inactive());
            return;
        }
        var output = returned.output();
        if (output != null) {
            if (!generation.deadlineAt().isAfter(AiGenerationService.now())) {
                generations.finish(generation, expired(generation));
                return;
            }
            var draft = new InsertId();
            rows.createDraft(generation.projectId(), generation.id(), generation.attemptId(),
                    json.writeValueAsString(output.body()), draft);
            if (output.note() != null) {
                rows.addItem(generation.projectId(), draft.getId(), UUID.randomUUID().toString(), null, null, 0,
                        json.writeValueAsString(output.note()), json.writeValueAsString(output.note().sourceRefs()), false, null);
            }
            var keys = new HashMap<String, String>();
            output.proposals().forEach(proposal -> keys.put(proposal.key(), UUID.randomUUID().toString()));
            int position = 0;
            for (var proposal : output.proposals()) {
                rows.addItem(generation.projectId(), draft.getId(), keys.get(proposal.key()), proposal.key(),
                        keys.get(proposal.parentKey()), position++, json.writeValueAsString(proposal.content()),
                        json.writeValueAsString(proposal.sourceRefs()), false, null);
            }
        }
        generations.finish(generation, returned);
    }

    private boolean eligible(GenerationRow generation) {
        return rows.activeProject(generation.projectId())
                && directory.canTakeTaskRole(generation.projectId(), generation.requesterMemberId());
    }

    private static boolean matches(GenerationRow generation, Candidate candidate) {
        return generation != null && generation.attemptId() == candidate.attemptId();
    }

    private static AiClient.Result inactive() {
        return AiClient.Result.failure("CANCELLED", "ACCESS_CHANGED", "项目或成员资格已变化");
    }

    private static AiClient.Result expired(GenerationRow generation) {
        return "PENDING".equals(generation.status())
                ? AiClient.Result.failure("TIMED_OUT", "DEADLINE_EXCEEDED", "草案请求已超时")
                : AiClient.Result.failure("OUTCOME_UNKNOWN", "OUTCOME_UNKNOWN", "尚未取得草案服务的结果，可以重新生成");
    }

    private record AttemptRequest(GenerationRow generation, WireRequest wire) {}
}
