package io.projectforjob.businessapi.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Statement;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import io.projectforjob.businessapi.api.ApiFailure;
import io.projectforjob.businessapi.api.Paging;
import io.projectforjob.businessapi.directory.DirectoryCommands.Reply;
import io.projectforjob.businessapi.task.AiData.Content;
import io.projectforjob.businessapi.task.AiData.EditItem;
import io.projectforjob.businessapi.task.AiData.Generation;
import io.projectforjob.businessapi.task.AiData.NoteBase;
import io.projectforjob.businessapi.task.AiData.NoteContent;
import io.projectforjob.businessapi.task.AiData.Point;
import io.projectforjob.businessapi.task.AiData.Section;
import io.projectforjob.businessapi.task.AiData.SourceSelection;
import io.projectforjob.businessapi.task.AiData.WireRequest;

@SpringBootTest(properties = {"workbench.ai.polling-enabled=false", "workbench.notifications.polling-enabled=false"})
class AiFlowTests {

    private static final String ORIGINAL = "# 团队邀请\n负责人可以邀请新成员。";

    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @Autowired ObjectMapper json;
    @Autowired AiGenerationService generations;
    @Autowired AiDraftService drafts;
    @Autowired AiWorker worker;
    @Autowired TaskService tasks;
    @Autowired TaskCommentService comments;
    @Autowired TaskDocumentReferenceService references;
    @Autowired SubmissionService submissions;
    @MockitoBean AiClient client;

    private Fixture fixture;

    @BeforeEach
    void createFixture() {
        fixture = new TransactionTemplate(transactions).execute(status -> {
            var ownerLogin = "ai-owner-" + UUID.randomUUID();
            var observerLogin = "ai-observer-" + UUID.randomUUID();
            long ownerUser = user(ownerLogin);
            long observerUser = user(observerLogin);
            long workspace = insert("INSERT INTO workspace (name, created_by_user_id) VALUES ('团队邀请验收', ?)", ownerUser);
            long project = insert("""
                    INSERT INTO project (workspace_id, name, goal, status, created_by_user_id)
                    VALUES (?, '团队邀请验收', '', 'ACTIVE', ?)
                    """, workspace, ownerUser);
            long owner = member(workspace, project, ownerUser, "OWNER");
            member(workspace, project, observerUser, "OBSERVER");
            long document = insert("""
                    INSERT INTO document (project_id, kind, title, created_by_member_id)
                    VALUES (?, 'REQUIREMENT', '团队邀请', ?)
                    """, project, owner);
            long revision = revision(project, document, owner, 1, ORIGINAL);
            return new Fixture(ownerLogin, observerLogin, ownerUser, observerUser, workspace, project, owner, document, revision);
        });
    }

    @AfterEach
    void removeFixture() {
        if (fixture == null) {
            return;
        }
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            jdbc.queryForList("SELECT id FROM project WHERE workspace_id = ?", Long.class, fixture.workspace())
                    .forEach(this::removeProject);
            jdbc.update("DELETE FROM workspace_member WHERE workspace_id = ?", fixture.workspace());
            jdbc.update("DELETE FROM workspace WHERE id = ?", fixture.workspace());
            jdbc.update("DELETE FROM app_user WHERE id IN (?, ?)", fixture.ownerUser(), fixture.observerUser());
        });
    }

    private void removeProject(long p) {
        jdbc.update("DELETE FROM ai_note_publication WHERE project_id = ?", p);
        jdbc.update("DELETE FROM ai_adoption_item WHERE project_id = ?", p);
        jdbc.update("DELETE FROM ai_adoption WHERE project_id = ?", p);
        jdbc.update("DELETE FROM ai_draft_item WHERE project_id = ?", p);
        jdbc.update("DELETE FROM ai_draft WHERE project_id = ?", p);
        jdbc.update("DELETE FROM ai_source WHERE project_id = ?", p);
        jdbc.update("UPDATE ai_generation SET current_attempt_id = NULL WHERE project_id = ?", p);
        jdbc.update("DELETE FROM ai_attempt WHERE project_id = ?", p);
        jdbc.update("DELETE FROM ai_generation WHERE project_id = ?", p);
        jdbc.update("DELETE FROM notification WHERE project_id = ?", p);
        jdbc.update("DELETE FROM notification_delivery WHERE project_id = ?", p);
        jdbc.update("DELETE FROM activity_event WHERE project_id = ?", p);
        jdbc.update("UPDATE discussion_comment SET parent_comment_id = NULL, current_revision_id = NULL WHERE project_id = ?", p);
        jdbc.update("DELETE FROM comment_revision WHERE project_id = ?", p);
        jdbc.update("DELETE FROM discussion_comment WHERE project_id = ?", p);
        jdbc.update("UPDATE task SET status = 'IN_PROGRESS', current_submission_id = NULL WHERE project_id = ? AND status = 'IN_REVIEW'", p);
        jdbc.update("DELETE FROM submission_material WHERE project_id = ?", p);
        jdbc.update("DELETE FROM task_submission WHERE project_id = ?", p);
        jdbc.update("DELETE FROM task_document_reference WHERE project_id = ?", p);
        jdbc.update("UPDATE task SET parent_task_id = NULL WHERE project_id = ?", p);
        jdbc.update("DELETE FROM task WHERE project_id = ?", p);
        jdbc.update("UPDATE document SET current_revision_id = NULL WHERE project_id = ?", p);
        jdbc.update("DELETE FROM document_revision WHERE project_id = ?", p);
        jdbc.update("DELETE FROM document WHERE project_id = ?", p);
        jdbc.update("DELETE FROM command_receipt WHERE project_id = ?", p);
        jdbc.update("DELETE FROM project_member WHERE project_id = ?", p);
        jdbc.update("DELETE FROM project WHERE id = ?", p);
    }

    @Test
    void fixedSourceStaysPrivateAndPartialAdoptionChecksParentVersionOnce() {
        configureClient(Duration.ofSeconds(30));
        when(client.generate(any(), any())).thenAnswer(call -> success(call.getArgument(0)));
        long p = fixture.project();
        String owner = fixture.ownerLogin();
        var queued = enqueue();
        assertThat(queued.status()).isEqualTo("PENDING");
        assertThatThrownBy(() -> generations.get(fixture.observerLogin(), p, id(queued.generationId())))
                .isInstanceOf(ApiFailure.class).hasMessage("未找到可访问的对象");
        assertThatThrownBy(() -> generations.create(fixture.observerLogin(), p, "denied", "", fixture.sources()))
                .isInstanceOf(ApiFailure.class).hasMessage("没有操作权限");
        assertThat(worker.runNext()).isTrue();
        var generated = generations.get(owner, p, id(queued.generationId()));
        assertThat(generated.status()).isEqualTo("SUCCEEDED");
        long draftId = id(generated.draftId());
        assertThatThrownBy(() -> drafts.get(fixture.observerLogin(), p, draftId))
                .isInstanceOf(ApiFailure.class).hasMessage("未找到可访问的对象");
        assertThat(count("task")).isZero();

        var draft = drafts.get(owner, p, draftId);
        assertThat(draft.sources()).singleElement().satisfies(source -> {
            assertThat(source.version()).isEqualTo(Long.toString(fixture.revision()));
            assertThat(source.excerpt()).isEqualTo(ORIGINAL);
        });
        var root = (AiData.Item) draft.items().getFirst();
        var child = (AiData.Item) draft.items().get(1);
        var edited = drafts.edit(owner, p, draftId, "edit", draft.version(), List.of(
                new EditItem(root.itemKey(), null, null, content("落实团队邀请"), root.sourceRefs()),
                new EditItem(child.itemKey(), null, root.itemKey(), child.content(), child.sourceRefs()),
                new EditItem(null, "human-child", root.itemKey(), content("核对邀请记录"), List.of())));
        String extraChild = edited.data().path("clientKeyMap").path("human-child").asString();
        assertThat(extraChild).isNotBlank().isNotEqualTo("human-child");
        assertThat(drafts.get(owner, p, draftId).items().getFirst().humanModified()).isTrue();
        int editedVersion = edited.data().path("version").asInt();
        assertThatThrownBy(() -> drafts.adopt(owner, p, draftId, "missing-parent", editedVersion, List.of(child.itemKey()), Map.of()))
                .isInstanceOf(ApiFailure.class).hasMessage("请一同采纳子项的父项");
        assertThat(count("task")).isZero();
        assertThat(count("ai_adoption")).isZero();

        var adoptedRoot = drafts.adopt(owner, p, draftId, "root", editedVersion, List.of(root.itemKey()), Map.of());
        long formalParent = id(adoptedRoot.data().path("mappings").get(0).path("taskId").asString());
        int partialVersion = adoptedRoot.data().path("draftVersion").asInt();
        assertThat(drafts.get(owner, p, draftId).status()).isEqualTo("PARTIALLY_ADOPTED");
        var title = jdbc.queryForObject("SELECT title FROM task WHERE id = ?", String.class, formalParent);
        assertThat(title).isEqualTo("落实团队邀请");
        assertThatThrownBy(() -> drafts.adopt(owner, p, draftId, "stale-parent", partialVersion,
                List.of(extraChild, child.itemKey()), Map.of(formalParent, 2)))
                .isInstanceOf(ApiFailure.class).hasMessage("任务已被修改，请核对最新内容后再提交");

        var selections = List.of(extraChild, child.itemKey());
        var children = drafts.adopt(owner, p, draftId, "children", partialVersion, selections, Map.of(formalParent, 1));
        var replay = drafts.adopt(owner, p, draftId, "children", partialVersion, selections, Map.of(formalParent, 1));
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.data()).isEqualTo(children.data());
        assertThat(drafts.get(owner, p, draftId).status()).isEqualTo("ADOPTED");
        assertThat(count("ai_adoption")).isEqualTo(2);
        assertThat(count("ai_adoption_item")).isEqualTo(3);
        assertThat(count("task")).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT version FROM task WHERE id = ?", Integer.class, formalParent)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task WHERE project_id = ? AND status = 'DRAFT' AND parent_task_id = ?",
                Integer.class, p, formalParent)).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM activity_event e JOIN ai_adoption a ON a.command_id = e.command_id
                WHERE e.project_id = ? AND e.event_type = 'TASK_CREATED'
                """, Integer.class, p)).isEqualTo(3);
        assertThatThrownBy(() -> drafts.adopt(owner, p, draftId, "new-key", children.data().path("draftVersion").asInt(),
                selections, Map.of(formalParent, 3))).isInstanceOf(ApiFailure.class).hasMessage("所选草案项已经采纳");
    }

    @Test
    void cancelledAttemptCannotInstallLateOutputAndLatestHeadFencesAdoption() {
        configureClient(Duration.ofSeconds(30));
        long p = fixture.project();
        String owner = fixture.ownerLogin();
        var queued = enqueue();
        long generationId = id(queued.generationId());
        when(client.generate(any(), any())).thenAnswer(call -> {
            WireRequest wire = call.getArgument(0);
            assertThat(generations.get(owner, p, generationId).status()).isEqualTo("RUNNING");
            var cancelled = generations.cancel(owner, p, generationId, "cancel", id(queued.attemptId()));
            assertThat(cancelled.data().path("status").asString()).isEqualTo("CANCELLED");
            var retried = generations.retry(owner, p, generationId, "retry", cancelled.data().path("version").asInt(), null, fixture.sources());
            assertThat(retried.data().path("status").asString()).isEqualTo("PENDING");
            return success(wire);
        }).thenAnswer(call -> success(call.getArgument(0)));

        assertThat(worker.runNext()).isTrue();
        var pending = generations.get(owner, p, generationId);
        assertThat(pending.status()).isEqualTo("PENDING");
        assertThat(pending.attemptId()).isNotEqualTo(queued.attemptId());
        assertThat(pending.draftId()).isNull();
        assertThat(count("ai_draft")).isZero();
        assertThatThrownBy(() -> generations.cancel(owner, p, generationId, "stale-tab", id(queued.attemptId())))
                .isInstanceOf(ApiFailure.class).hasMessage("当前尝试已结束或已被替换，请刷新查看状态");
        assertThat(worker.runNext()).isTrue();

        var ready = generations.get(owner, p, generationId);
        assertThat(ready.status()).isEqualTo("SUCCEEDED");
        assertThat(ready.attemptId()).isEqualTo(pending.attemptId());
        long draftId = id(ready.draftId());
        var draft = drafts.get(owner, p, draftId);
        new TransactionTemplate(transactions).executeWithoutResult(status ->
                revision(p, fixture.document(), fixture.owner(), 2, "新增邀请到期行为"));
        assertThatThrownBy(() -> drafts.adopt(owner, p, draftId, "changed", draft.version(),
                draft.items().stream().map(AiData.DraftItem::itemKey).toList(), Map.of()))
                .isInstanceOf(ApiFailure.class).hasMessage("来源文档已更新，请核对新版本后重新生成");
        assertThat(count("task")).isZero();
        assertThat(count("ai_adoption")).isZero();
        assertThat(count("command_receipt")).isEqualTo(3);
        assertThat(drafts.get(owner, p, draftId).sources()).isEqualTo(draft.sources());
        assertThat(drafts.get(owner, p, draftId).version()).isEqualTo(draft.version());
    }

    @Test
    void expiresPendingAttemptBeforeDispatch() {
        configureClient(Duration.ofSeconds(30));
        var queued = enqueue();
        jdbc.update("UPDATE ai_attempt SET deadline_at = ? WHERE project_id = ? AND id = ?",
                AiGenerationService.now().minusSeconds(5), fixture.project(), id(queued.attemptId()));
        clearInvocations(client);

        assertThat(worker.runNext()).isFalse();
        var expired = generations.get(fixture.ownerLogin(), fixture.project(), id(queued.generationId()));
        assertThat(expired.status()).isEqualTo("TIMED_OUT");
        assertThat(expired.error().code()).isEqualTo("DEADLINE_EXCEEDED");
        assertThat(expired.draftId()).isNull();
        verify(client).enabled();
        verifyNoMoreInteractions(client);
    }

    @Test
    void savesTheSameModelResponseAfterTemporaryProjectLockContention() {
        configureClient(Duration.ofSeconds(30));
        var queued = enqueue();
        long project = fixture.project();
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var holder = Executors.newSingleThreadExecutor()) {
            when(client.generate(any(), any())).thenAnswer(call -> {
                holder.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(status -> {
                    jdbc.queryForObject("SELECT id FROM project WHERE id = ? FOR UPDATE", Long.class, project);
                    locked.countDown();
                    try {
                        // Hold beyond one three-second InnoDB wait and release during a retry.
                        release.await(4_500, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(interrupted);
                    }
                }));
                assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();
                return success(call.getArgument(0));
            });
            try {
                assertThat(worker.runNext()).isTrue();
            } finally {
                release.countDown();
            }
        }
        verify(client).generate(any(), any());
        var saved = generations.get(fixture.ownerLogin(), project, id(queued.generationId()));
        assertThat(saved.status()).isEqualTo("SUCCEEDED");
        assertThat(saved.attemptId()).isEqualTo(queued.attemptId());
        assertThat(saved.draftId()).isNotBlank();
        assertThat(count("ai_draft")).isEqualTo(1);
    }

    @Test
    void dispatchesAnotherProjectWhenTheOldestProjectIsLockedAndFillsTheBatch() {
        configureClient(Duration.ofSeconds(30));
        when(client.generate(any(), any())).thenAnswer(call -> success(call.getArgument(0)));
        var oldest = enqueue();
        for (int index = 0; index < 20; index++) {
            generations.create(fixture.ownerLogin(), fixture.project(), "queued-" + index, "", fixture.sources());
        }

        long otherProject = insert("""
                INSERT INTO project(workspace_id,name,goal,status,created_by_user_id)
                VALUES (?, '并行项目', '', 'ACTIVE', ?)
                """, fixture.workspace(), fixture.ownerUser());
        long workspaceMember = jdbc.queryForObject("SELECT workspace_member_id FROM project_member WHERE id = ?",
                Long.class, fixture.owner());
        long otherOwner = insert("""
                INSERT INTO project_member(workspace_id,project_id,workspace_member_id,role,status)
                VALUES (?, ?, ?, 'OWNER', 'ACTIVE')
                """, fixture.workspace(), otherProject, workspaceMember);
        long document = insert("""
                INSERT INTO document(project_id,kind,title,created_by_member_id)
                VALUES (?, 'REQUIREMENT', '团队邀请', ?)
                """, otherProject, otherOwner);
        long revision = revision(otherProject, document, otherOwner, 1, ORIGINAL);
        var other = generations.create(fixture.ownerLogin(), otherProject, "other-project", "",
                List.of(new SourceSelection("DOCUMENT", document, revision)));
        long otherGeneration = id(other.data().path("generationId").asString());

        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            jdbc.queryForObject("SELECT id FROM project WHERE id = ? FOR UPDATE", Long.class, fixture.project());
            assertThat(worker.runNext()).isTrue();
            assertThat(generations.get(fixture.ownerLogin(), otherProject, otherGeneration).status()).isEqualTo("SUCCEEDED");
            assertThat(generations.get(fixture.ownerLogin(), fixture.project(), id(oldest.generationId())).status())
                    .isEqualTo("PENDING");
        });
        verify(client).generate(any(), any());

        assertThat(worker.runNext()).isTrue();
        assertThat(generations.get(fixture.ownerLogin(), fixture.project(), id(oldest.generationId())).status())
                .isEqualTo("SUCCEEDED");
        assertThat(count("ai_draft")).isEqualTo(1);
        verify(client, times(2)).generate(any(), any());
    }

    @Test
    void reviewedNotePublishesOnceAndDoesNotChangeTaskOrSubmissionScope() {
        configureClient(Duration.ofSeconds(30));
        when(client.generate(any(), any())).thenAnswer(call -> handover(call.getArgument(0)));
        long p = fixture.project();
        String owner = fixture.ownerLogin();
        long target = createTarget(p, "target");
        var draft = generateHandover(p, "handover", target, 1, List.of());
        long draftId = id(draft.id());
        assertThat(draft.targetTaskId()).isEqualTo(Long.toString(target));
        assertThat(draft.publishedNote()).isNull();
        assertThat(draft.sources()).singleElement().satisfies(source -> {
            assertThat(source.ref()).isEqualTo("s1");
            assertThat(source.type()).isEqualTo("TASK");
            assertThat(source.version()).isEqualTo("1");
            assertThat(source.headVersion()).isEqualTo("1");
        });
        assertThatThrownBy(() -> drafts.source(fixture.observerLogin(), p, draftId, "s1"))
                .isInstanceOf(ApiFailure.class).hasMessage("未找到可访问的对象");
        var note = (AiData.NoteItem) draft.items().getFirst();
        var edited = new AiData.NoteContent("编辑后的接手说明", note.content().sections());
        var edit = drafts.editNote(owner, p, draftId, "edit-note", draft.version(), edited);
        assertThat(edit.data().path("items").get(0).path("humanModified").asBoolean()).isTrue();
        int version = edit.data().path("version").asInt();
        var before = tasks.get(owner, p, target);
        var publish = drafts.publishNote(owner, p, draftId, "publish", version, note.itemKey(), "团队邀请接手说明", null);
        var replay = drafts.publishNote(owner, p, draftId, "publish", version, note.itemKey(), "团队邀请接手说明", null);
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.data()).isEqualTo(publish.data());
        assertThat(tasks.get(owner, p, target)).isEqualTo(before);
        assertThat(count("ai_adoption")).isEqualTo(1);
        assertThat(count("ai_note_publication")).isEqualTo(1);
        assertThat(count("ai_adoption_item")).isZero();
        assertThat(count("document")).isEqualTo(2);
        var ref = references.list(fixture.observerLogin(), p, target).getFirst();
        var refreshed = drafts.get(owner, p, draftId);
        assertThat(refreshed.publishedNote().documentId()).isEqualTo(ref.documentId());
        assertThat(refreshed.publishedNote().documentRevisionId()).isEqualTo(ref.documentRevisionId());
        assertThat(ref.purpose()).isEqualTo("HANDOVER");
        assertThat(ref.title()).isEqualTo("团队邀请接手说明");
        assertThat(refreshed.status()).isEqualTo("ADOPTED");
        assertThatThrownBy(() -> references.remove(owner, p, target, "remove-published-link", 1, id(ref.id()), "检验保护"))
                .isInstanceOf(ApiFailure.class).hasMessage("接手说明关联由发布流程维护");
        assertThatThrownBy(() -> drafts.publishNote(owner, p, draftId, "publish-again", refreshed.version(), note.itemKey(), "团队邀请接手说明", null))
                .isInstanceOf(ApiFailure.class).hasMessage("所选草案项已经采纳");
        assertThat(jdbc.queryForObject("SELECT content_markdown FROM document_revision WHERE id = ?", String.class, id(ref.documentRevisionId())))
                .contains("# 团队邀请接手说明", "## 待确认事项", "【正式记录】", "〔s1〕", "邀请能力");

        // Give the fixture a valid executor and reviewer after proving publication preserved the target.
        var reviewer = jdbc.queryForObject("SELECT id FROM project_member WHERE project_id = ? AND role = 'OBSERVER'", Long.class, p);
        jdbc.update("UPDATE project_member SET role = 'CONTRIBUTOR' WHERE id = ?", reviewer);
        jdbc.update("UPDATE task SET status = 'IN_PROGRESS', assignee_member_id = ?, reviewer_member_id = ?, version = 2 WHERE id = ?",
                fixture.owner(), reviewer, target);
        var input = new SubmissionData.Input("完成邀请能力", List.of(new SubmissionData.MaterialInput("TEXT", "证明", "请求验证通过", null, null)));
        assertThat(submissions.submit(owner, p, target, "submit", 2, input, false).httpStatus()).isEqualTo(201);
        var snapshot = jdbc.queryForObject("SELECT scope_snapshot FROM task_submission WHERE project_id = ? AND task_id = ?", String.class, p, target);
        assertThat(json.readTree(snapshot).path("documentReferences")).isEmpty();
    }

    @Test
    void staleFixedTaskAndDocumentRemainReadableButBlockPublishedNote() {
        configureClient(Duration.ofSeconds(30));
        when(client.generate(any(), any())).thenAnswer(call -> handover(call.getArgument(0)));
        long p = fixture.project();
        String owner = fixture.ownerLogin();
        long target = createTarget(p, "target");
        var draft = generateHandover(p, "handover", target, 1, fixture.sources());
        long draftId = id(draft.id());
        var previousTask = drafts.source(owner, p, draftId, "s1");
        var previousDoc = drafts.source(owner, p, draftId, "s2");
        assertThat(json.readTree(previousTask.content()).path("title").asString()).isEqualTo("团队邀请目标");
        assertThat(previousDoc.content()).isEqualTo(ORIGINAL);

        tasks.updateScope(owner, p, target, "scope-change", 1, new TaskData.Scope("新团队邀请目标", null, null, null, null), "");
        new TransactionTemplate(transactions).executeWithoutResult(status ->
                revision(p, fixture.document(), fixture.owner(), 2, "新邀请要求"));
        assertThat(drafts.source(owner, p, draftId, "s1")).isEqualTo(previousTask);
        assertThat(drafts.source(owner, p, draftId, "s2")).isEqualTo(previousDoc);
        assertThatThrownBy(() -> drafts.publishNote(owner, p, draftId, "blocked", draft.version(), draft.items().getFirst().itemKey(), "接手说明", null))
                .isInstanceOf(ApiFailure.class).hasMessage("来源任务或文档已更新，请核对新版本后重新生成");
        assertThat(count("ai_note_publication")).isZero();
        assertThat(count("ai_adoption")).isZero();
        assertThat(count("task_document_reference")).isZero();
        assertThat(count("document")).isEqualTo(1);
        assertThat(count("command_receipt")).isEqualTo(3);
    }

    @Test
    void concurrentNoteRevisionsCommitOnceAndPreserveBothPublishedVersions() throws Exception {
        configureClient(Duration.ofSeconds(30));
        when(client.generate(any(), any())).thenAnswer(call -> handover(call.getArgument(0)));
        long p = fixture.project();
        String owner = fixture.ownerLogin();
        long target = createTarget(p, "target");
        var before = tasks.get(owner, p, target);
        var first = generateHandover(p, "first", target, 1, List.of());
        var initial = publish(p, first, "initial", "团队邀请接手说明首版", null);
        long document = id(initial.data().path("documentId").asString());
        long firstRevision = id(initial.data().path("documentRevisionId").asString());
        var base = new NoteBase(document, 1, firstRevision);
        var source = List.of(new SourceSelection("DOCUMENT", document, firstRevision));
        var left = generateHandover(p, "left", target, 1, source);
        var right = generateHandover(p, "right", target, 1, source);
        var start = new CyclicBarrier(2);
        List<RevisionAttempt> outcomes;
        try (var sessions = Executors.newFixedThreadPool(2)) {
            var a = sessions.submit(() -> appendConcurrently(p, left, base, start));
            var b = sessions.submit(() -> appendConcurrently(p, right, base, start));
            outcomes = List.of(a.get(20, TimeUnit.SECONDS), b.get(20, TimeUnit.SECONDS));
        }
        assertThat(outcomes.stream().filter(outcome -> outcome.reply() != null)).hasSize(1);
        var winner = outcomes.stream().filter(outcome -> outcome.reply() != null).findFirst().orElseThrow();
        var loser = outcomes.stream().filter(outcome -> outcome.error() != null).findFirst().orElseThrow();
        assertThat(winner.reply().httpStatus()).isEqualTo(200);
        assertThat(loser.error()).hasMessage("文档已有新版本，请核对后再保存");

        long secondRevision = id(winner.reply().data().path("documentRevisionId").asString());
        assertThat(secondRevision).isNotEqualTo(firstRevision);
        var replay = publish(p, winner.draft(), "append-" + winner.draft().id(), "团队邀请接手说明次版", base);
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.data()).isEqualTo(winner.reply().data());
        assertThat(publish(p, first, "initial", "团队邀请接手说明首版", null).data()).isEqualTo(initial.data());
        var latest = new NoteBase(document, 2, secondRevision);
        assertThatThrownBy(() -> publish(p, winner.draft(), "append-" + winner.draft().id(), "团队邀请接手说明次版", latest))
                .isInstanceOf(ApiFailure.class).hasMessage("此请求标识已用于其他操作或内容");
        assertThatThrownBy(() -> publish(p, loser.draft(), "fresh-base", "团队邀请接手说明次版", latest))
                .isInstanceOf(ApiFailure.class).hasMessage("来源任务或文档已更新，请核对新版本后重新生成");
        var unchanged = drafts.get(owner, p, id(loser.draft().id()));
        assertThat(unchanged.status()).isEqualTo("OPEN");
        assertThat(unchanged.version()).isEqualTo(loser.draft().version());
        assertThat(unchanged.publishedNote()).isNull();
        assertThat(tasks.get(owner, p, target)).isEqualTo(before);
        var links = references.list(fixture.observerLogin(), p, target);
        assertThat(links).extracting(TaskDocumentReference::documentRevisionId)
                .containsExactly(Long.toString(firstRevision), Long.toString(secondRevision));
        assertThat(links).extracting(TaskDocumentReference::title).containsExactly("团队邀请接手说明首版", "团队邀请接手说明次版");
        assertThat(jdbc.queryForObject("SELECT version FROM document WHERE id = ?", Integer.class, document)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT current_revision_id FROM document WHERE id = ?", Long.class, document)).isEqualTo(secondRevision);
        assertThat(count("document")).isEqualTo(2);
        assertThat(count("document_revision")).isEqualTo(3);
        assertThat(count("ai_adoption")).isEqualTo(2);
        assertThat(count("ai_note_publication")).isEqualTo(2);
        assertThat(count("command_receipt")).isEqualTo(6);
    }

    @Test
    void revisionPublicationRequiresAnExistingHandoverMappedToThisProjectAndTask() {
        configureClient(Duration.ofSeconds(30));
        when(client.generate(any(), any())).thenAnswer(call -> handover(call.getArgument(0)));
        long p = fixture.project();
        long target = createTarget(p, "target");
        var draft = generateHandover(p, "main", target, 1, List.of());
        long sibling = createTarget(p, "sibling");
        var siblingDraft = generateHandover(p, "sibling-draft", sibling, 1, List.of());
        var siblingBase = publishedBase(publish(p, siblingDraft, "publish-sibling", "另一任务的接手说明", null));
        long other = createSecondProject();
        long otherTask = createTarget(other, "other-task");
        var otherDraft = generateHandover(other, "other-draft", otherTask, 1, List.of());
        var otherBase = publishedBase(publish(other, otherDraft, "publish-other", "另一项目的接手说明", null));
        var manual = new TransactionTemplate(transactions).execute(status -> {
            long document = insert("""
                    INSERT INTO document (project_id, kind, title, created_by_member_id)
                    VALUES (?, 'HANDOVER', '手工接手说明', ?)
                    """, p, fixture.owner());
            return new NoteBase(document, 1, revision(p, document, fixture.owner(), 1, "人工创建但无发布映射"));
        });
        var normal = new NoteBase(fixture.document(), 1, fixture.revision());
        for (var base : List.of(siblingBase, otherBase, manual, normal)) {
            assertThatThrownBy(() -> publish(p, draft, "rejected", "拒绝不属于目标任务的接手说明", base))
                    .isInstanceOf(ApiFailure.class).hasMessage("未找到可访问的对象");
        }
        assertThat(count("ai_note_publication")).isEqualTo(1);
        assertThat(count("document")).isEqualTo(3);
        assertThat(count("document_revision")).isEqualTo(3);
        assertThat(count("command_receipt")).isEqualTo(5);
        assertThat(references.list(fixture.ownerLogin(), p, target)).isEmpty();
        assertThat(drafts.get(fixture.ownerLogin(), p, id(draft.id())).status()).isEqualTo("OPEN");
    }

    @Test
    void selectedDiscussionAndActivityRemainFixedAndNewCommentHeadBlocksPublication() {
        configureClient(Duration.ofSeconds(30));
        when(client.generate(any(), any())).thenAnswer(call -> {
            WireRequest wire = call.getArgument(0);
            var success = handover(wire);
            var invalid = success.output().body().deepCopy();
            var point = (ObjectNode) invalid.path("result").path("sections").get(0).path("points").get(0);
            point.putArray("sourceRefs").add("s2");
            assertThatThrownBy(() -> AiInput.generated(invalid, wire)).isInstanceOf(ApiFailure.class)
                    .hasMessage("正式记录至少需要一个任务、文档或活动来源");
            return success;
        });
        long p = fixture.project();
        String owner = fixture.ownerLogin();
        long target = createTarget(p, "target");
        var firstComment = comments.create(owner, p, target, null, "**邀请链接需限时**", "comment-first").data();
        long comment = id(firstComment.path("id").asString());
        long firstRevision = id(firstComment.path("revisionId").asString());
        var activity = generations.handoverActivities(fixture.observerLogin(), p, target, new Paging(1, 20)).items().getFirst();
        long event = id(activity.id());
        jdbc.update("UPDATE activity_event SET payload=JSON_OBJECT('internalMarker', 'opaque-to-model') WHERE id = ?", event);
        var draft = generateHandover(p, "with-sources", target, 1, List.of(
                new SourceSelection("COMMENT", comment, firstRevision), new SourceSelection("ACTIVITY", event, event)));
        long draftId = id(draft.id());
        assertThat(draft.sources()).extracting(AiData.SourceView::type).containsExactly("TASK", "COMMENT", "ACTIVITY");
        var fixedComment = drafts.source(owner, p, draftId, "s2");
        assertThat(fixedComment.content()).isEqualTo("**邀请链接需限时**");
        var fixedActivity = drafts.source(owner, p, draftId, "s3");
        assertThat(fixedActivity.version()).isEqualTo(activity.id());
        var projection = (ObjectNode) json.readTree(fixedActivity.content());
        assertThat(projection.propertyNames()).containsExactlyInAnyOrder("eventType", "occurredAt");
        assertThat(projection.path("eventType").asString()).isEqualTo("TASK_CREATED");
        assertThat(projection.path("occurredAt").asString()).isEqualTo(activity.createdAt().toString());
        var invalid = reviewedNote(draft, "RECORD");
        assertThatThrownBy(() -> drafts.editNote(owner, p, draftId, "invalid-record", draft.version(), invalid))
                .isInstanceOf(ApiFailure.class).hasMessage("正式记录至少需要一个任务、文档或活动来源");
        var before = tasks.get(owner, p, target);
        var changed = comments.append(owner, p, comment, 1, firstRevision, "邀请链接限时一天", "revise-comment").data();
        long secondRevision = id(changed.path("revisionId").asString());
        assertThat(comments.revision(owner, p, comment, firstRevision).contentMarkdown()).isEqualTo(fixedComment.content());
        assertThat(drafts.source(owner, p, draftId, "s2")).isEqualTo(fixedComment);
        assertThat(drafts.source(owner, p, draftId, "s3")).isEqualTo(fixedActivity);
        assertThat(tasks.get(owner, p, target)).isEqualTo(before);
        assertThatThrownBy(() -> publish(p, draft, "stale-comment", "有历史讨论的接手说明", null))
                .isInstanceOf(ApiFailure.class).hasMessage("来源任务、文档或评论已更新，请核对新版本后重新生成");
        assertThat(count("ai_note_publication")).isZero();
        assertThat(count("document")).isEqualTo(1);

        var refreshed = generateHandover(p, "refresh", target, 1, List.of(
                new SourceSelection("COMMENT", comment, secondRevision), new SourceSelection("ACTIVITY", event, event)));
        long refreshedId = id(refreshed.id());
        var edit = drafts.editNote(owner, p, refreshedId, "review-note", refreshed.version(), reviewedNote(refreshed, "STATEMENT"));
        assertThat(edit.httpStatus()).isEqualTo(200);
        var publication = publish(p, drafts.get(owner, p, refreshedId), "publish-reviewed", "有历史讨论的接手说明", null);
        assertThat(publication.httpStatus()).isEqualTo(200);
        long publicationRevision = id(publication.data().path("documentRevisionId").asString());
        var markdown = jdbc.queryForObject("SELECT content_markdown FROM document_revision WHERE id = ?", String.class, publicationRevision);
        assertThat(markdown).contains("【成员陈述】", "评论修订", "【正式记录】", "任务活动");
        assertThat(tasks.get(owner, p, target)).isEqualTo(before);
    }

    @Test
    void onlySelectedTaskDiscussionAndAllowlistedTaskActivityAreAccessible() {
        configureClient(Duration.ofSeconds(30));
        when(client.generate(any(), any())).thenAnswer(call -> handover(call.getArgument(0)));
        long p = fixture.project();
        String owner = fixture.ownerLogin();
        long target = createTarget(p, "target");
        long other = createTarget(p, "other");
        var left = comments.create(owner, p, target, null, "当前任务讨论", "comment-main").data();
        var right = comments.create(owner, p, other, null, "另一任务讨论", "comment-other").data();
        long comment = id(left.path("id").asString());
        long revision = id(left.path("revisionId").asString());
        long otherComment = id(right.path("id").asString());
        long otherRevision = id(right.path("revisionId").asString());
        long otherEvent = id(generations.handoverActivities(owner, p, other, new Paging(1, 20)).items().getFirst().id());
        tasks.updateScope(owner, p, target, "scope-not-an-example", 1, new TaskData.Scope("更新后的团队邀请", null, null, null, null), "");
        long notAllowed = jdbc.queryForObject("SELECT id FROM activity_event WHERE project_id = ? AND entity_id = ? AND event_type = 'TASK_SCOPE_UPDATED'",
                Long.class, p, target);
        var listed = generations.handoverActivities(fixture.observerLogin(), p, target, new Paging(1, 1));
        assertThat(listed.total()).isEqualTo(1);
        assertThat(listed.items()).extracting(AiData.HandoverActivity::eventType).containsExactly("TASK_CREATED");
        for (var rejected : List.of(new SourceSelection("COMMENT", otherComment, otherRevision),
                new SourceSelection("COMMENT", comment, otherRevision), new SourceSelection("ACTIVITY", otherEvent, otherEvent),
                new SourceSelection("ACTIVITY", notAllowed, notAllowed))) {
            assertThatThrownBy(() -> generations.createHandover(owner, p, "denied-source", "", target, 2, List.of(rejected)))
                    .isInstanceOf(ApiFailure.class).hasMessage("未找到可访问的对象");
        }
        assertThat(count("ai_generation")).isZero();

        long validEvent = id(listed.items().getFirst().id());
        var draft = generateHandover(p, "valid-sources", target, 2,
                List.of(new SourceSelection("COMMENT", comment, revision), new SourceSelection("ACTIVITY", validEvent, validEvent)));
        long attempt = id(draft.attemptId());
        assertThatThrownBy(() -> jdbc.update("UPDATE ai_source SET comment_head_revision_id = ? WHERE attempt_id = ? AND ordinal_no = 2",
                otherRevision, attempt)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE ai_source SET activity_event_id = ? WHERE attempt_id = ? AND ordinal_no = 3",
                otherEvent, attempt)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void publishedEvidenceUsesEachRevisionReferencesAndFrozenContent() {
        configureClient(Duration.ofSeconds(30));
        when(client.generate(any(), any())).thenAnswer(call -> handover(call.getArgument(0)));
        long p = fixture.project();
        String owner = fixture.ownerLogin();
        String observer = fixture.observerLogin();
        long target = createTarget(p, "evidence-target");
        var firstComment = comments.create(owner, p, target, null, "旧版评论", "evidence-comment").data();
        long comment = id(firstComment.path("id").asString());
        long commentV1 = id(firstComment.path("revisionId").asString());
        long event = id(generations.handoverActivities(owner, p, target, new Paging(1, 20)).items().getFirst().id());
        var draftV1 = generateHandover(p, "evidence-v1", target, 1, List.of(
                new SourceSelection("DOCUMENT", fixture.document(), fixture.revision()),
                new SourceSelection("COMMENT", comment, commentV1),
                new SourceSelection("ACTIVITY", event, event)));
        var note = (AiData.NoteItem) draftV1.items().getFirst();
        var edited = new NoteContent(note.content().title(), note.content().sections().stream().map(section -> switch (section.type()) {
            case "DECISIONS" -> new Section(section.type(), List.of(new Point("邀请规则", "RECORD", List.of("s2"))));
            case "PROGRESS" -> new Section(section.type(), List.of(new Point("邀请讨论", "STATEMENT", List.of("s3"))));
            default -> section;
        }).toList());
        drafts.editNote(owner, p, id(draftV1.id()), "evidence-edit", draftV1.version(), edited);
        var v1 = publishedBase(publish(p, drafts.get(owner, p, id(draftV1.id())), "evidence-publish", "团队邀请接手说明", null));
        assertThat(drafts.publishedSources(observer, p, v1.documentId(), v1.baseRevisionId()))
                .extracting(AiData.PublishedSource::type).containsExactly("TASK", "DOCUMENT", "COMMENT");
        assertThatThrownBy(() -> drafts.publishedSource(observer, p, v1.documentId(), v1.baseRevisionId(), "s4"))
                .isInstanceOf(ApiFailure.class).hasMessage("未找到可访问的对象");

        long documentV2 = revision(p, fixture.document(), fixture.owner(), 2, "新版需求");
        long commentV2 = id(comments.append(owner, p, comment, 1, commentV1, "新版评论", "new-evidence-comment")
                .data().path("revisionId").asString());
        var draftV2 = generateHandover(p, "evidence-v2", target, 1, List.of(
                new SourceSelection("COMMENT", comment, commentV2), new SourceSelection("ACTIVITY", event, event),
                new SourceSelection("DOCUMENT", fixture.document(), documentV2)));
        drafts.editNote(owner, p, id(draftV2.id()), "evidence-edit-v2", draftV2.version(), reviewedNote(draftV2, "STATEMENT"));
        var v2 = publishedBase(publish(p, drafts.get(owner, p, id(draftV2.id())), "evidence-append", "团队邀请接手说明次版", v1));
        assertThat(v2.documentId()).isEqualTo(v1.documentId());
        assertThat(drafts.publishedSources(observer, p, v2.documentId(), v2.baseRevisionId()))
                .extracting(AiData.PublishedSource::type).containsExactly("TASK", "COMMENT", "ACTIVITY");
        assertThat(drafts.publishedSource(observer, p, v2.documentId(), v2.baseRevisionId(), "s2").content()).isEqualTo("新版评论");
        assertThat(drafts.publishedSource(observer, p, v2.documentId(), v2.baseRevisionId(), "s3").content()).contains("TASK_CREATED");
        assertThat(drafts.publishedSource(observer, p, v1.documentId(), v1.baseRevisionId(), "s2").content()).isEqualTo(ORIGINAL);
        assertThat(drafts.publishedSource(observer, p, v1.documentId(), v1.baseRevisionId(), "s3").content()).isEqualTo("旧版评论");
        assertThat(drafts.publishedSource(observer, p, v1.documentId(), v1.baseRevisionId(), "s1").content()).contains("邀请能力");
        assertThatThrownBy(() -> drafts.source(observer, p, id(draftV2.id()), "s2"))
                .isInstanceOf(ApiFailure.class).hasMessage("未找到可访问的对象");

        long manualRevision = revision(p, v2.documentId(), fixture.owner(), 3, "手工正文");
        long other = createSecondProject();
        assertThatThrownBy(() -> drafts.publishedSources(observer, p, v2.documentId(), manualRevision))
                .isInstanceOf(ApiFailure.class).hasMessage("未找到可访问的对象");
        assertThatThrownBy(() -> drafts.publishedSources(observer, p, fixture.document(), v2.baseRevisionId()))
                .isInstanceOf(ApiFailure.class).hasMessage("未找到可访问的对象");
        assertThatThrownBy(() -> drafts.publishedSources(observer, other, v2.documentId(), v2.baseRevisionId()))
                .isInstanceOf(ApiFailure.class).hasMessage("未找到可访问的对象");
        assertThatThrownBy(() -> drafts.publishedSource(owner, other, v2.documentId(), v2.baseRevisionId(), "s1"))
                .isInstanceOf(ApiFailure.class).hasMessage("未找到可访问的对象");

        jdbc.update("UPDATE project SET status = 'ARCHIVED', archived_at = CURRENT_TIMESTAMP(3) WHERE id = ?", p);
        assertThat(drafts.publishedSources(observer, p, v1.documentId(), v1.baseRevisionId())).hasSize(3);
    }

    private NoteContent reviewedNote(AiData.Draft draft, String commentBasis) {
        var base = ((AiData.NoteItem) draft.items().getFirst()).content();
        return new NoteContent(base.title(), base.sections().stream().map(section -> switch (section.type()) {
            case "DECISIONS" -> new Section(section.type(), List.of(new Point("任务已建立", "RECORD", List.of("s3"))));
            case "PROGRESS" -> new Section(section.type(), List.of(new Point("邀请链接需限时", commentBasis, List.of("s2"))));
            default -> section;
        }).toList());
    }

    private Reply publish(long project, AiData.Draft draft, String key, String title, NoteBase base) {
        return drafts.publishNote(fixture.ownerLogin(), project, id(draft.id()), key, draft.version(),
                draft.items().getFirst().itemKey(), title, base);
    }

    private RevisionAttempt appendConcurrently(long project, AiData.Draft draft, NoteBase base, CyclicBarrier start) throws Exception {
        start.await(10, TimeUnit.SECONDS);
        try {
            return new RevisionAttempt(draft, publish(project, draft, "append-" + draft.id(), "团队邀请接手说明次版", base), null);
        } catch (ApiFailure failure) {
            return new RevisionAttempt(draft, null, failure);
        }
    }

    private NoteBase publishedBase(Reply reply) {
        return new NoteBase(id(reply.data().path("documentId").asString()), 1, id(reply.data().path("documentRevisionId").asString()));
    }

    private long createSecondProject() {
        return new TransactionTemplate(transactions).execute(status -> {
            long project = insert("""
                    INSERT INTO project (workspace_id, name, goal, status, created_by_user_id)
                    VALUES (?, '另一团队邀请项目', '', 'ACTIVE', ?)
                    """, fixture.workspace(), fixture.ownerUser());
            long member = jdbc.queryForObject("SELECT id FROM workspace_member WHERE workspace_id = ? AND user_id = ?",
                    Long.class, fixture.workspace(), fixture.ownerUser());
            insert("""
                    INSERT INTO project_member (workspace_id, project_id, workspace_member_id, role, status)
                    VALUES (?, ?, ?, 'OWNER', 'ACTIVE')
                    """, fixture.workspace(), project, member);
            return project;
        });
    }

    private AiData.Draft generateHandover(long project, String key, long task, int version, List<SourceSelection> sources) {
        var queued = generations.createHandover(fixture.ownerLogin(), project, key, "交接团队邀请", task, version, sources);
        assertThat(queued.httpStatus()).isEqualTo(202);
        assertThat(worker.runNext()).isTrue();
        var ready = generations.get(fixture.ownerLogin(), project, id(queued.data().path("generationId").asString()));
        assertThat(ready.status()).isEqualTo("SUCCEEDED");
        return drafts.get(fixture.ownerLogin(), project, id(ready.draftId()));
    }

    private long createTarget(long project, String key) {
        return id(tasks.create(fixture.ownerLogin(), project, key,
                new TaskData.Scope("团队邀请目标", "邀请能力", "", List.of(), List.of()), null, null).data().path("id").asString());
    }

    private AiClient.Result handover(WireRequest request) {
        boolean discussion = request.sources().stream().anyMatch(source -> List.of("COMMENT", "ACTIVITY").contains(source.type()));
        assertThat(request.contractVersion()).isEqualTo(discussion ? "1.2" : "1.1");
        assertThat(request.targetTaskRef()).isEqualTo("s1");
        assertThat(request.promptVersion()).isEqualTo(discussion ? "handover-v2" : "handover-v1");
        var task = request.sources().getFirst();
        assertThat(task.type()).isEqualTo("TASK");
        assertThat(task.sha256()).isEqualTo(hash(task.content()));
        var output = json.readTree("""
                {"contractVersion":"%s","generationId":"%s","attemptId":"%s","modelProfile":"default",
                 "modelId":"fixed-handover","promptVersion":"%s","usage":{"inputTokens":null,"outputTokens":null},
                 "result":{"kind":"HANDOVER","title":"接手说明","warnings":[],"sections":[
                  {"type":"GOAL","points":[{"text":"邀请能力","basis":"RECORD","sourceRefs":["s1"]}]},
                  {"type":"DECISIONS","points":[]},{"type":"PROGRESS","points":[]},
                  {"type":"BLOCKERS","points":[]},{"type":"QUESTIONS","points":[]}]}}
                """.formatted(request.contractVersion(), request.generationId(), request.attemptId(), request.promptVersion()));
        return AiClient.Result.success(AiInput.generated(output, request));
    }

    private Generation enqueue() {
        var response = generations.create(fixture.ownerLogin(), fixture.project(), "create", "围绕团队邀请拆解", fixture.sources());
        assertThat(response.httpStatus()).isEqualTo(202);
        return json.treeToValue(response.data(), Generation.class);
    }

    private void configureClient(Duration deadline) {
        when(client.enabled()).thenReturn(true);
        when(client.timeLimit()).thenReturn(deadline);
    }

    private AiClient.Result success(WireRequest request) {
        assertThat(request.sources()).singleElement().satisfies(source -> {
            assertThat(source.content()).isEqualTo(ORIGINAL);
            assertThat(source.sha256()).isEqualTo(hash(ORIGINAL));
        });
        var output = json.readTree("""
                {"contractVersion":"1.0","generationId":"%s","attemptId":"%s","modelProfile":"default",
                 "modelId":"fixed-task-breakdown","promptVersion":"task-breakdown-v1",
                 "usage":{"inputTokens":null,"outputTokens":null},
                 "result":{"kind":"TASK_BREAKDOWN","questions":[],"warnings":[],"tasks":[
                   {"proposalKey":"root","parentProposalKey":null,"title":"团队邀请","goal":"","expectedOutcome":"",
                    "acceptanceCriteria":[],"openQuestions":[],"assumptions":[],"sourceRefs":["s1"]},
                   {"proposalKey":"child","parentProposalKey":"root","title":"核对邀请","goal":"","expectedOutcome":"",
                    "acceptanceCriteria":[],"openQuestions":[],"assumptions":[],"sourceRefs":["s1"]}]}}
                """.formatted(request.generationId(), request.attemptId()));
        return AiClient.Result.success(AiInput.generated(output, request));
    }

    private Content content(String title) {
        return new Content(title, "", "", List.of(), List.of(), List.of());
    }

    private long user(String login) {
        return insert("INSERT INTO app_user (login_name, display_name, password_hash, status) VALUES (?, ?, 'unusable', 'ACTIVE')",
                login, login);
    }

    private long member(long workspace, long project, long user, String role) {
        long workspaceMember = insert("""
                INSERT INTO workspace_member (workspace_id, user_id, role, status) VALUES (?, ?, 'MEMBER', 'ACTIVE')
                """, workspace, user);
        return insert("""
                INSERT INTO project_member (workspace_id, project_id, workspace_member_id, role, status)
                VALUES (?, ?, ?, ?, 'ACTIVE')
                """, workspace, project, workspaceMember, role);
    }

    private long revision(long project, long document, long member, int number, String body) {
        long id = insert("""
                INSERT INTO document_revision (project_id, document_id, revision_no, title, content_markdown,
                    content_sha256, editor_member_id, change_note) VALUES (?, ?, ?, '团队邀请', ?, ?, ?, '')
                """, project, document, number, body, hash(body), member);
        jdbc.update("UPDATE document SET current_revision_id = ?, revision_seq = ?, version = ? WHERE id = ?", id, number, number, document);
        return id;
    }

    private long insert(String sql, Object... arguments) {
        var holder = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            for (int i = 0; i < arguments.length; i++) {
                statement.setObject(i + 1, arguments[i]);
            }
            return statement;
        }, holder);
        return holder.getKey().longValue();
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE project_id = ?", Integer.class, fixture.project());
    }

    private static String hash(String body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static long id(String value) {
        return Long.parseLong(value);
    }

    private record RevisionAttempt(AiData.Draft draft, Reply reply, ApiFailure error) {}

    private record Fixture(String ownerLogin, String observerLogin, long ownerUser, long observerUser, long workspace,
            long project, long owner, long document, long revision) {
        List<SourceSelection> sources() {
            return List.of(new SourceSelection("DOCUMENT", document, revision));
        }
    }
}
