package io.projectforjob.businessapi.directory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import javax.sql.DataSource;

import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import com.zaxxer.hikari.HikariDataSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import io.projectforjob.businessapi.notification.NotificationWorker;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(DirectoryFlowTests.SubmissionFailureConfiguration.class)
class DirectoryFlowTests {

    @LocalServerPort
    int port;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    DataSource dataSource;

    @Autowired
    PasswordEncoder passwords;

    @Autowired
    ObjectMapper json;

    @Autowired
    FailDeliveryOnce deliveryFailure;

    @Autowired
    NotificationWorker notificationWorker;

    @Autowired
    PauseProjectLock projectLock;

    @Autowired
    PausePageRead pageRead;

    private final List<String> testUsers = new ArrayList<>();

    @AfterEach
    void removeFixtures() {
        for (var user : testUsers) {
            var userId = jdbc.queryForObject("SELECT id FROM app_user WHERE login_name = ?", Long.class, user);
            jdbc.update("""
                    DELETE n FROM notification n JOIN project p ON p.id = n.project_id
                    JOIN workspace w ON w.id = p.workspace_id WHERE w.created_by_user_id = ?
                    """, userId);
            jdbc.update("""
                    DELETE d FROM notification_delivery d JOIN project p ON p.id = d.project_id
                    JOIN workspace w ON w.id = p.workspace_id WHERE w.created_by_user_id = ?
                    """, userId);
            jdbc.update("""
                    UPDATE task t JOIN project p ON p.id = t.project_id JOIN workspace w ON w.id = p.workspace_id
                    SET t.status = 'IN_PROGRESS', t.current_submission_id = NULL
                    WHERE w.created_by_user_id = ? AND t.current_submission_id IS NOT NULL
                    """, userId);
            jdbc.update("""
                    DELETE d FROM submission_decision d JOIN project p ON p.id = d.project_id
                    JOIN workspace w ON w.id = p.workspace_id WHERE w.created_by_user_id = ?
                    """, userId);
            jdbc.update("""
                    DELETE m FROM submission_material m JOIN project p ON p.id = m.project_id
                    JOIN workspace w ON w.id = p.workspace_id WHERE w.created_by_user_id = ?
                    """, userId);
            jdbc.update("""
                    DELETE s FROM task_submission s JOIN project p ON p.id = s.project_id
                    JOIN workspace w ON w.id = p.workspace_id WHERE w.created_by_user_id = ?
                    """, userId);
            jdbc.update("""
                    DELETE r FROM task_document_reference r JOIN project p ON p.id = r.project_id
                    JOIN workspace w ON w.id = p.workspace_id WHERE w.created_by_user_id = ?
                    """, userId);
            jdbc.update("""
                    UPDATE document d JOIN project p ON p.id = d.project_id JOIN workspace w ON w.id = p.workspace_id
                    SET d.current_revision_id = NULL WHERE w.created_by_user_id = ?
                    """, userId);
            jdbc.update("""
                    DELETE r FROM document_revision r JOIN project p ON p.id = r.project_id
                    JOIN workspace w ON w.id = p.workspace_id WHERE w.created_by_user_id = ?
                    """, userId);
            jdbc.update("""
                    DELETE d FROM document d JOIN project p ON p.id = d.project_id
                    JOIN workspace w ON w.id = p.workspace_id WHERE w.created_by_user_id = ?
                    """, userId);
            jdbc.update("""
                    UPDATE discussion_comment c JOIN project p ON p.id = c.project_id
                    JOIN workspace w ON w.id = p.workspace_id
                    SET c.parent_comment_id = NULL, c.current_revision_id = NULL WHERE w.created_by_user_id = ?
                    """, userId);
            jdbc.update("""
                    DELETE r FROM comment_revision r JOIN project p ON p.id = r.project_id
                    JOIN workspace w ON w.id = p.workspace_id WHERE w.created_by_user_id = ?
                    """, userId);
            jdbc.update("""
                    DELETE c FROM discussion_comment c JOIN project p ON p.id = c.project_id
                    JOIN workspace w ON w.id = p.workspace_id WHERE w.created_by_user_id = ?
                    """, userId);
            jdbc.update("""
                    DELETE a FROM activity_event a JOIN project p ON p.id = a.project_id
                    JOIN workspace w ON w.id = p.workspace_id WHERE w.created_by_user_id = ?
                    """, userId);
            jdbc.update("""
                    DELETE r FROM task_relation r JOIN project p ON p.id = r.project_id
                    JOIN workspace w ON w.id = p.workspace_id WHERE w.created_by_user_id = ?
                    """, userId);
            jdbc.update("""
                    DELETE b FROM task_blocker b JOIN project p ON p.id = b.project_id
                    JOIN workspace w ON w.id = p.workspace_id WHERE w.created_by_user_id = ?
                    """, userId);
            jdbc.update("""
                    DELETE c FROM task_checklist_item c JOIN project p ON p.id = c.project_id
                    JOIN workspace w ON w.id = p.workspace_id WHERE w.created_by_user_id = ?
                    """, userId);
            jdbc.update("""
                    UPDATE task t JOIN project p ON p.id = t.project_id JOIN workspace w ON w.id = p.workspace_id
                    SET t.parent_task_id = NULL, t.parent_exclusion_reason = NULL,
                        t.parent_excluded_by_member_id = NULL, t.parent_excluded_at = NULL
                    WHERE w.created_by_user_id = ? AND t.parent_task_id IS NOT NULL
                    """, userId);
            jdbc.update("""
                    DELETE t FROM task t JOIN project p ON p.id = t.project_id
                    JOIN workspace w ON w.id = p.workspace_id WHERE w.created_by_user_id = ?
                    """, userId);
        }
        for (var user : testUsers) {
            var userId = jdbc.queryForObject("SELECT id FROM app_user WHERE login_name = ?", Long.class, user);
            jdbc.update("DELETE FROM command_receipt WHERE user_id = ?", userId);
            jdbc.update("DELETE FROM SPRING_SESSION WHERE PRINCIPAL_NAME = ?", user);
        }
        for (var user : testUsers) {
            var userId = jdbc.queryForObject("SELECT id FROM app_user WHERE login_name = ?", Long.class, user);
            jdbc.update("""
                    DELETE pm FROM project_member pm JOIN workspace w ON w.id = pm.workspace_id
                    WHERE w.created_by_user_id = ?
                    """, userId);
            jdbc.update("""
                    DELETE p FROM project p JOIN workspace w ON w.id = p.workspace_id
                    WHERE w.created_by_user_id = ?
                    """, userId);
            jdbc.update("""
                    DELETE wm FROM workspace_member wm JOIN workspace w ON w.id = wm.workspace_id
                    WHERE w.created_by_user_id = ?
                    """, userId);
            jdbc.update("DELETE FROM workspace WHERE created_by_user_id = ?", userId);
        }
        for (var user : testUsers) {
            jdbc.update("DELETE FROM app_user WHERE login_name = ?", user);
        }
    }

    @Test
    void createsSpacesAndProjectsWithSeparateMembershipBoundaries() throws Exception {
        try (var owner = createAccount(); var observer = createAccount(); var outside = createAccount()) {
            var workspaceKey = key();
            var name = json.createObjectNode().put("name", "交付空间");
            assertError(owner.post("/workspaces", name, null), 400, "INVALID_REQUEST");
            var space = data(owner.post("/workspaces", name, workspaceKey), 201);
            var workspaceId = space.get("id").asString();
            assertThat(space.get("currentRole").asString()).isEqualTo("ADMIN");
            var workspacePath = "/workspaces/" + workspaceId;

            var replay = owner.post("/workspaces", name, workspaceKey);
            assertThat(data(replay, 201)).isEqualTo(space);
            assertThat(replay.body().get("replayed").booleanValue()).isTrue();
            assertError(owner.post("/workspaces", name.deepCopy().put("name", "修改名称"), workspaceKey),
                    409, "IDEMPOTENCY_KEY_REUSED");
            var receipt = data(owner.get("/commands/" + workspaceKey), 200);
            assertThat(receipt.get("action").asString()).isEqualTo("POST /api/v1/workspaces");
            assertThat(receipt.get("result")).isEqualTo(space);
            assertError(observer.get("/commands/" + workspaceKey), 404, "NOT_FOUND");
            assertError(observer.get(workspacePath + "/members"), 404, "NOT_FOUND");

            var emptyPage = data(owner.get("/workspaces?page=2&pageSize=1"), 200);
            assertThat(emptyPage.get("total").asInt()).isEqualTo(1);
            assertThat(emptyPage.get("items").size()).isZero();

            var foreign = data(outside.post("/workspaces", name, key()), 201);
            var foreignMembers = data(outside.get("/workspaces/" + foreign.get("id").asString() + "/members"), 200);
            var foreignMemberId = foreignMembers.get("items").get(0).get("id").asString();
            var observerMembership = json.createObjectNode().put("loginName", observer.login()).put("role", "MEMBER");
            var member = data(owner.post(workspacePath + "/members", observerMembership, key()), 201);
            var outsideMembership = json.createObjectNode().put("loginName", outside.login()).put("role", "ADMIN");
            assertError(observer.post(workspacePath + "/members", outsideMembership, key()), 403, "FORBIDDEN");
            data(owner.post(workspacePath + "/members", outsideMembership, key()), 201);

            var projectInput = json.createObjectNode().put("name", "团队邀请").put("goal", "交付邀请流程");
            assertError(owner.post(workspacePath + "/projects", projectInput, workspaceKey),
                    409, "IDEMPOTENCY_KEY_REUSED");
            var project = data(owner.post(workspacePath + "/projects", projectInput, key()), 201);
            assertThat(project.get("currentRole").asString()).isEqualTo("OWNER");
            assertThat(project.get("createdAt").asString()).endsWith("Z");
            var projectPath = "/projects/" + project.get("id").asString();
            assertThat(data(owner.get(workspacePath + "/projects"), 200).get("total").asInt()).isEqualTo(1);
            assertThat(data(outside.get(workspacePath + "/projects"), 200).get("total").asInt()).isZero();
            assertError(outside.get(projectPath), 404, "NOT_FOUND");
            assertError(observer.get(projectPath + "/members"), 404, "NOT_FOUND");

            var wrongSpace = json.createObjectNode().put("workspaceMemberId", foreignMemberId).put("role", "OBSERVER");
            assertError(owner.post(projectPath + "/members", wrongSpace, key()), 404, "NOT_FOUND");
            var observerRole = wrongSpace.deepCopy().put("workspaceMemberId", member.get("id").asString());
            var joined = data(owner.post(projectPath + "/members", observerRole, key()), 201);
            assertThat(joined.get("workspaceMemberId").asString()).isEqualTo(member.get("id").asString());
            assertThat(joined.get("user").get("id").asString())
                    .isEqualTo(data(observer.get("/me"), 200).get("id").asString());
            var repeated = data(owner.post(projectPath + "/members", observerRole, key()), 200);
            assertThat(repeated).isEqualTo(joined);
            assertError(owner.post(projectPath + "/members", observerRole.deepCopy().put("role", "OWNER"), key()),
                    409, "STATE_CONFLICT");
            assertThat(data(observer.get(projectPath), 200).get("currentRole").asString()).isEqualTo("OBSERVER");
            assertThat(data(observer.get(projectPath + "/members"), 200).get("total").asInt()).isEqualTo(2);
            assertError(observer.post(projectPath + "/members", observerRole, key()), 403, "FORBIDDEN");
        }
    }

    @Test
    void concurrentWorkspaceCreationWithTheSameKeyCommitsOnce() throws Exception {
        try (var first = createAccount(); var second = signIn(first.login(), first.password());
                var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var requestKey = key();
            var input = json.createObjectNode().put("name", "并发创建");
            var left = workers.submit(() -> first.post("/workspaces", input, requestKey));
            var right = workers.submit(() -> second.post("/workspaces", input, requestKey));
            var one = left.get();
            var two = right.get();
            assertThat(data(one, 201)).isEqualTo(data(two, 201));
            assertThat(one.body().path("replayed").asBoolean()).isNotEqualTo(two.body().path("replayed").asBoolean());
            assertThat(data(first.get("/workspaces"), 200).get("total").asInt()).isEqualTo(1);
        }
    }

    @Test
    void preparesAndAssignsTasksWithRoleChecksVersionsAndReceipts() throws Exception {
        try (var owner = createAccount(); var contributor = createAccount(); var observer = createAccount();
                var otherPage = signIn(owner.login(), owner.password())) {
            var space = data(owner.post("/workspaces", json.createObjectNode().put("name", "交付任务"), key()), 201);
            var workspacePath = "/workspaces/" + space.get("id").asString();
            var project = data(owner.post(workspacePath + "/projects",
                    json.createObjectNode().put("name", "邀请功能").put("goal", "本期交付"), key()), 201);
            var projectId = project.get("id").asString();
            var projectPath = "/projects/" + projectId;
            var taskPath = projectPath + "/tasks";
            var conflictingProject = data(owner.post(workspacePath + "/projects",
                    json.createObjectNode().put("name", "其他项目").put("goal", "独立范围"), key()), 201);
            var conflictingPath = "/projects/" + conflictingProject.get("id").asString();
            var foreignMemberId = data(owner.get(conflictingPath + "/members"), 200)
                    .get("items").get(0).get("id").asString();
            var contributorId = addProjectMember(owner, workspacePath, projectPath, contributor, "CONTRIBUTOR");
            var observerId = addProjectMember(owner, workspacePath, projectPath, observer, "OBSERVER");
            var ownerId = data(owner.get(projectPath + "/members"), 200).get("items").valueStream()
                    .filter(member -> "OWNER".equals(member.get("role").asString())).findFirst().orElseThrow()
                    .get("id").asString();

            var createKey = key();
            var titleOnly = json.createObjectNode().put("title", "邀请 % 验证");
            assertError(observer.post(taskPath, titleOnly, key()), 403, "FORBIDDEN");
            var created = data(contributor.post(taskPath, titleOnly, createKey), 201);
            assertThat(created.get("status").asString()).isEqualTo("DRAFT");
            assertThat(created.get("creatorMemberId").asString()).isEqualTo(contributorId);
            assertThat(created.get("assigneeMemberId").isNull()).isTrue();
            var replay = contributor.post(taskPath, titleOnly, createKey);
            assertThat(data(replay, 201)).isEqualTo(created);
            assertThat(replay.body().get("replayed").asBoolean()).isTrue();
            var taskId = created.get("id").asString();
            var detail = taskPath + "/" + taskId;
            assertError(owner.get(conflictingPath + "/tasks/" + taskId), 404, "NOT_FOUND");
            assertThat(data(observer.get(detail), 200).get("allowedActions").isEmpty()).isTrue();

            var move = json.createObjectNode().put("expectedVersion", 1);
            assertError(observer.post(detail + "/ready", move, key()), 403, "FORBIDDEN");
            var blocked = contributor.post(detail + "/ready", move, key());
            assertError(blocked, 422, "PRECONDITION_FAILED");
            assertThat(blocked.body().get("error").get("details").get("missing").size()).isEqualTo(3);
            var edit = json.createObjectNode().put("expectedVersion", 1)
                    .put("goal", "让用户邀请新成员").put("expectedOutcome", "提供可使用的邀请流程");
            edit.putArray("acceptanceCriteria").addObject().put("key", "ac1").put("text", "链接有效时可接受邀请");
            edit.putArray("openQuestions").addObject().put("key", "q1").put("text", "后续是否提供自定义文案");
            var updated = data(contributor.write("PATCH", detail + "/scope", edit, key()), 200);
            assertThat(updated.get("version").asInt()).isEqualTo(2);

            var ready = data(contributor.post(detail + "/ready", move.deepCopy().put("expectedVersion", 2), key()), 200);
            assertThat(ready.get("status").asString()).isEqualTo("READY");
            assertThat(ready.get("openQuestions").size()).isEqualTo(1);
            assertThat(ready.get("version").asInt()).isEqualTo(3);
            var ownerEdit = json.createObjectNode().put("expectedVersion", 3).put("goal", "补充邀请目标");
            assertError(owner.write("PATCH", detail + "/scope", ownerEdit, key()), 422, "PRECONDITION_FAILED");
            var assign = json.createObjectNode().put("expectedVersion", 3)
                    .put("assigneeMemberId", contributorId).put("reviewerMemberId", ownerId);
            assertError(contributor.write("PUT", detail + "/assignment", assign, key()), 403, "FORBIDDEN");
            assertError(owner.write("PUT", detail + "/assignment",
                    assign.deepCopy().put("assigneeMemberId", observerId), key()), 422, "PRECONDITION_FAILED");
            assertError(owner.write("PUT", detail + "/assignment",
                    assign.deepCopy().put("assigneeMemberId", foreignMemberId), key()), 422, "PRECONDITION_FAILED");
            assertError(owner.write("PUT", detail + "/assignment",
                    assign.deepCopy().put("reviewerMemberId", contributorId), key()), 422, "PRECONDITION_FAILED");
            var assignKey = key();
            var assigned = data(owner.write("PUT", detail + "/assignment", assign, assignKey), 200);
            assertThat(assigned.get("assigneeMemberId").asString()).isEqualTo(contributorId);
            assertThat(assigned.get("version").asInt()).isEqualTo(4);
            var obsolete = otherPage.write("PUT", detail + "/assignment",
                    assign.deepCopy().putNull("assigneeMemberId"), key());
            assertError(obsolete, 409, "VERSION_CONFLICT");
            assertThat(obsolete.body().get("error").get("details").get("currentVersion").asInt()).isEqualTo(4);
            var assignmentReplay = otherPage.write("PUT", detail + "/assignment", assign, assignKey);
            assertThat(data(assignmentReplay, 200)).isEqualTo(assigned);
            assertThat(assignmentReplay.body().get("replayed").asBoolean()).isTrue();

            var found = data(observer.get(taskPath + "?status=READY&reviewerMemberId=" + ownerId + "&q=%25"), 200);
            assertThat(found.get("total").asInt()).isEqualTo(1);
            assertThat(found.get("items").get(0).get("id").asString()).isEqualTo(taskId);
            assertThat(found.get("items").get(0).has("goal")).isFalse();
            assertThat(jdbc.queryForObject("""
                    SELECT COUNT(*) FROM activity_event a
                    JOIN command_receipt r ON r.id = a.command_id AND r.project_id = a.project_id
                    WHERE a.project_id = ? AND a.entity_id = ? AND a.entity_type = 'TASK'
                    """, Integer.class, Long.parseLong(projectId), Long.parseLong(taskId))).isEqualTo(4);

            var clear = assign.deepCopy().put("expectedVersion", 4).putNull("assigneeMemberId");
            var cleared = data(owner.write("PUT", detail + "/assignment", clear, key()), 200);
            assertThat(cleared.get("assigneeMemberId").isNull()).isTrue();
            assertThat(cleared.get("version").asInt()).isEqualTo(5);
            var unchanged = data(owner.write("PUT", detail + "/assignment",
                    clear.deepCopy().put("expectedVersion", 5), key()), 200);
            assertThat(unchanged.get("version").asInt()).isEqualTo(5);
        }
    }

    @Test
    void competingClaimsHaveOneWinnerAndOnlyTheCurrentExecutorCanStart() throws Exception {
        try (var owner = createAccount(); var first = createAccount(); var second = createAccount();
                var observer = createAccount()) {
            var space = data(owner.post("/workspaces", json.createObjectNode().put("name", "领取验证"), key()), 201);
            var workspacePath = "/workspaces/" + space.get("id").asString();
            var project = data(owner.post(workspacePath + "/projects",
                    json.createObjectNode().put("name", "团队邀请").put("goal", "本期交付"), key()), 201);
            var projectPath = "/projects/" + project.get("id").asString();
            var firstId = addProjectMember(owner, workspacePath, projectPath, first, "CONTRIBUTOR");
            var secondId = addProjectMember(owner, workspacePath, projectPath, second, "CONTRIBUTOR");
            addProjectMember(owner, workspacePath, projectPath, observer, "OBSERVER");
            var ownerId = data(owner.get(projectPath + "/members"), 200).get("items").valueStream()
                    .filter(member -> "OWNER".equals(member.get("role").asString())).findFirst().orElseThrow()
                    .get("id").asString();
            var ready = newReadyTask(owner, projectPath);
            var taskId = ready.get("id").asString();
            var detail = projectPath + "/tasks/" + taskId;
            var assignedReviewer = data(owner.write("PUT", detail + "/assignment", json.createObjectNode()
                    .put("expectedVersion", ready.get("version").asInt())
                    .putNull("assigneeMemberId").put("reviewerMemberId", ownerId), key()), 200);
            var version = assignedReviewer.get("version").asInt();
            var body = json.createObjectNode().put("expectedVersion", version);

            assertThat(data(first.get(detail), 200).get("allowedActions").toString()).contains("CLAIM");
            assertThat(data(owner.get(detail), 200).get("allowedActions").toString()).contains("CLAIM").doesNotContain("START");
            assertError(observer.post(detail + "/claim", body, key()), 403, "FORBIDDEN");
            assertError(first.post(detail + "/start", body, key()), 403, "FORBIDDEN");
            assertError(first.post(detail + "/claim", body.deepCopy().put("expectedVersion", version - 1), key()),
                    409, "VERSION_CONFLICT");

            var firstKey = key();
            var secondKey = key();
            var firstPost = first.commandRequest("POST", detail + "/claim", body, firstKey);
            var secondPost = second.commandRequest("POST", detail + "/claim", body, secondKey);
            var results = race(() -> first.send(firstPost), () -> second.send(secondPost));
            assertThat(results.stream().map(Response::status).toList()).containsExactlyInAnyOrder(200, 409);
            boolean firstWon = results.get(0).status() == 200;
            var winner = firstWon ? first : second;
            var loser = firstWon ? second : first;
            var winnerId = firstWon ? firstId : secondId;
            var winnerKey = firstWon ? firstKey : secondKey;
            var loserKey = firstWon ? secondKey : firstKey;
            var claimed = data(results.get(firstWon ? 0 : 1), 200);
            var rejected = results.get(firstWon ? 1 : 0);
            assertError(rejected, 409, "ALREADY_ASSIGNED");
            assertThat(rejected.body().get("error").get("details").get("assigneeMemberId").asString())
                    .isEqualTo(winnerId);
            assertError(loser.get("/commands/" + loserKey), 404, "NOT_FOUND");
            assertThat(claimed.get("assigneeMemberId").asString()).isEqualTo(winnerId);
            assertThat(claimed.get("reviewerMemberId").asString()).isEqualTo(ownerId);
            assertThat(claimed.get("status").asString()).isEqualTo("READY");
            assertThat(claimed.get("version").asInt()).isEqualTo(version + 1);
            assertThat(claimed.get("allowedActions").toString()).contains("START").doesNotContain("CLAIM");
            assertThat(data(loser.get(detail), 200).get("allowedActions").toString()).doesNotContain("CLAIM", "START");

            var start = json.createObjectNode().put("expectedVersion", version + 1);
            assertError(owner.post(detail + "/start", start, key()), 403, "FORBIDDEN");
            assertError(loser.post(detail + "/start", start, key()), 403, "FORBIDDEN");
            assertError(winner.post(detail + "/start", body, key()), 409, "VERSION_CONFLICT");
            var startKey = key();
            var started = data(winner.post(detail + "/start", start, startKey), 200);
            assertThat(started.get("status").asString()).isEqualTo("IN_PROGRESS");
            assertThat(started.get("version").asInt()).isEqualTo(version + 2);
            assertThat(started.get("allowedActions").toString()).doesNotContain("START");
            var newAttempt = json.createObjectNode().put("expectedVersion", version + 2);
            assertError(winner.post(detail + "/start", newAttempt, key()), 409, "STATE_CONFLICT");
            var claimReplay = winner.post(detail + "/claim", body, winnerKey);
            assertThat(data(claimReplay, 200)).isEqualTo(claimed);
            assertThat(claimReplay.body().get("replayed").asBoolean()).isTrue();
            var startReplay = winner.post(detail + "/start", start, startKey);
            assertThat(data(startReplay, 200)).isEqualTo(started);
            assertThat(startReplay.body().get("replayed").asBoolean()).isTrue();
            assertThat(data(observer.get(detail), 200).get("status").asString()).isEqualTo("IN_PROGRESS");
            assertThat(jdbc.queryForList("""
                    SELECT a.event_type FROM activity_event a
                    JOIN command_receipt r ON r.id = a.command_id AND r.project_id = a.project_id
                    WHERE a.entity_type = 'TASK' AND a.entity_id = ?
                      AND a.event_type IN ('TASK_CLAIMED', 'TASK_STARTED') ORDER BY a.id
                    """, String.class, Long.parseLong(taskId)))
                    .containsExactly("TASK_CLAIMED", "TASK_STARTED");
        }
    }

    @Test
    void claimAndManualAssignmentDoNotOverwriteEachOther() throws Exception {
        try (var owner = createAccount(); var claimant = createAccount()) {
            var space = data(owner.post("/workspaces", json.createObjectNode().put("name", "分派竞争"), key()), 201);
            var workspacePath = "/workspaces/" + space.get("id").asString();
            var project = data(owner.post(workspacePath + "/projects",
                    json.createObjectNode().put("name", "团队邀请").put("goal", "准备交付"), key()), 201);
            var projectPath = "/projects/" + project.get("id").asString();
            var claimantId = addProjectMember(owner, workspacePath, projectPath, claimant, "CONTRIBUTOR");
            var ownerId = data(owner.get(projectPath + "/members"), 200).get("items").valueStream()
                    .filter(member -> "OWNER".equals(member.get("role").asString())).findFirst().orElseThrow()
                    .get("id").asString();
            var ready = newReadyTask(owner, projectPath);
            var detail = projectPath + "/tasks/" + ready.get("id").asString();
            var version = ready.get("version").asInt();
            var body = json.createObjectNode().put("expectedVersion", version);
            var claim = claimant.commandRequest("POST", detail + "/claim", body, key());
            var assignment = owner.commandRequest("PUT", detail + "/assignment",
                    body.deepCopy().put("assigneeMemberId", ownerId).putNull("reviewerMemberId"), key());
            var results = race(() -> claimant.send(claim), () -> owner.send(assignment));
            assertThat(results.stream().map(Response::status).toList()).containsExactlyInAnyOrder(200, 409);
            boolean claimWon = results.get(0).status() == 200;
            if (claimWon) {
                assertError(results.get(1), 409, "VERSION_CONFLICT");
            } else {
                assertError(results.get(0), 409, "ALREADY_ASSIGNED");
            }
            var finalTask = data(owner.get(detail), 200);
            assertThat(finalTask.get("assigneeMemberId").asString()).isEqualTo(claimWon ? claimantId : ownerId);
            assertThat(finalTask.get("version").asInt()).isEqualTo(version + 1);
            assertThat(finalTask.get("status").asString()).isEqualTo("READY");
        }
    }

    @Test
    void completesWithoutAReviewerAndKeepsTheActualEvidence() throws Exception {
        try (var owner = createAccount()) {
            var space = data(owner.post("/workspaces", json.createObjectNode().put("name", "单人项目"), key()), 201);
            var project = data(owner.post("/workspaces/" + space.get("id").asString() + "/projects",
                    json.createObjectNode().put("name", "独立交付").put("goal", "完成任务"), key()), 201);
            var projectId = Long.parseLong(project.get("id").asString());
            var projectPath = "/projects/" + projectId;
            var ready = newReadyTask(owner, projectPath);
            var path = projectPath + "/tasks/" + taskId(ready);
            var claimed = data(owner.post(path + "/claim", versionBody(taskVersion(ready)), key()), 200);
            var active = data(owner.post(path + "/start", versionBody(taskVersion(claimed)), key()), 200);
            var blocked = data(owner.post(path + "/blockers", versionBody(taskVersion(active))
                    .put("severity", "HARD").put("reason", "等待资料"), key()), 201);
            var blocker = blocked.get("blocker");
            var blockedTask = blocked.get("task");
            var completionKey = key();
            assertBlockerViolation(owner.post(path + "/submissions",
                    submissionInput(taskVersion(blockedTask), "交付材料"), completionKey), blocker);
            assertThat(countForProject("task_submission", projectId)).isZero();
            assertError(owner.get("/commands/" + completionKey), 404, "NOT_FOUND");

            var resolved = data(owner.post(path + "/blockers/" + blocker.get("id").asString() + "/resolve",
                    blockerResolution(taskVersion(blockedTask), 1, "资料已提供"), key()), 200).get("task");
            var request = submissionInput(taskVersion(resolved), "交付材料");
            assertError(owner.post(path + "/submissions", submissionInput(taskVersion(blockedTask), "旧版本"), key()),
                    409, "VERSION_CONFLICT");
            var response = owner.post(path + "/submissions", request, completionKey);
            var completed = data(response, 201);
            assertThat(completed.at("/task/status").asString()).isEqualTo("DONE");
            assertThat(completed.at("/task/currentSubmissionId").isNull()).isTrue();
            assertThat(completed.at("/submission/status").asString()).isEqualTo("COMPLETED");
            assertThat(completed.at("/submission/reviewerSnapshotMemberId").isNull()).isTrue();
            assertThat(completed.at("/submission/decision").isNull()).isTrue();
            assertThat(completed.at("/submission/materials").size()).isEqualTo(2);
            assertThat(completed.at("/submission/scopeSnapshot/acceptanceCriteria").size()).isEqualTo(1);
            var submissionId = completed.at("/submission/id").asString();
            assertThat(data(owner.get(path + "/submissions/" + submissionId), 200)).isEqualTo(completed.get("submission"));
            var replay = owner.post(path + "/submissions", request, completionKey);
            assertThat(data(replay, 201)).isEqualTo(completed);
            assertThat(replay.body().get("replayed").asBoolean()).isTrue();
            assertThat(countForProject("task_submission", projectId)).isEqualTo(1);
            assertThat(countForProject("submission_material", projectId)).isEqualTo(2);
            assertThat(countForProject("submission_decision", projectId)).isZero();
            assertThat(activityForKey(completionKey, "SUBMISSION_COMPLETED").get("submissionStatus").asString())
                    .isEqualTo("COMPLETED");
        }
    }

    @Test
    void directCompletionRequiresTheCurrentExecutorAndNotifiesTheCreator() throws Exception {
        try (var owner = createAccount(); var executor = createAccount(); var observer = createAccount()) {
            var project = reviewProject(owner, executor);
            addProjectMember(owner, project.workspacePath(), project.projectPath(), observer, "OBSERVER");
            var ready = newReadyTask(owner, project.projectPath());
            var path = taskPath(project, ready);
            var assigned = data(owner.write("PUT", path + "/assignment", versionBody(taskVersion(ready))
                    .put("assigneeMemberId", project.executorId()).putNull("reviewerMemberId"), key()), 200);
            var active = data(executor.post(path + "/start", versionBody(taskVersion(assigned)), key()), 200);
            var input = submissionInput(taskVersion(active), "成果正文");
            assertError(owner.post(path + "/submissions", input, key()), 403, "FORBIDDEN");
            assertError(observer.post(path + "/submissions", input, key()), 403, "FORBIDDEN");
            var completed = data(executor.post(path + "/submissions", input, key()), 201);
            assertThat(completed.at("/task/status").asString()).isEqualTo("DONE");
            assertThat(data(observer.get(path + "/submissions/" + completed.at("/submission/id").asString()), 200))
                    .isEqualTo(completed.get("submission"));
            assertThat(countForProject("notification_delivery", project.projectId())).isEqualTo(1);
        }
    }

    @Test
    void completesAnAlreadyAssignedTaskEvenWhenTheOldReviewerLosesAccess() throws Exception {
        try (var owner = createAccount(); var executor = createAccount(); var reviewer = createAccount();
                var observer = createAccount()) {
            var project = reviewProject(owner, executor);
            var reviewerId = addProjectMember(owner, project.workspacePath(), project.projectPath(), reviewer, "CONTRIBUTOR");
            addProjectMember(owner, project.workspacePath(), project.projectPath(), observer, "OBSERVER");
            for (var revoke : List.of(false, true)) {
                var active = startReviewTask(project, owner, executor);
                var path = taskPath(project, active);
                var assigned = data(owner.write("PUT", path + "/assignment", versionBody(taskVersion(active))
                        .put("assigneeMemberId", project.executorId()).put("reviewerMemberId", reviewerId), key()), 200);
                if (revoke) {
                    data(owner.write("PATCH", project.projectPath() + "/members/" + reviewerId,
                            versionBody(1).put("role", "OBSERVER").put("reason", "只保留查看"), key()), 200);
                } else {
                    var registered = data(owner.post(path + "/blockers", versionBody(taskVersion(assigned))
                            .put("severity", "HARD").put("reason", "等待资料"), key()), 201);
                    var blocker = registered.get("blocker");
                    assigned = registered.get("task");
                    assertBlockerViolation(executor.post(path + "/submissions",
                            submissionInput(taskVersion(assigned), "受阻成果").put("completeDirectly", true), key()), blocker);
                    assigned = data(owner.post(path + "/blockers/" + blocker.get("id").asString() + "/resolve",
                            blockerResolution(taskVersion(assigned), 1, "资料已提供"), key()), 200).get("task");
                }
                var input = submissionInput(taskVersion(assigned), "无需确认的成果").put("completeDirectly", true);
                assertError(owner.post(path + "/submissions", input, key()), 403, "FORBIDDEN");
                assertError(observer.post(path + "/submissions", input, key()), 403, "FORBIDDEN");
                assertError(executor.post(path + "/submissions", input.deepCopy()
                        .put("expectedVersion", taskVersion(assigned) - 1), key()), 409, "VERSION_CONFLICT");
                var completionKey = key();
                var completed = data(executor.post(path + "/submissions", input, completionKey), 201);
                assertThat(completed.at("/task/status").asString()).isEqualTo("DONE");
                assertThat(completed.at("/task/reviewerMemberId").isNull()).isTrue();
                assertThat(completed.at("/submission/reviewerSnapshotMemberId").isNull()).isTrue();
                assertThat(completed.at("/submission/decision").isNull()).isTrue();
                var replay = executor.post(path + "/submissions", input, completionKey);
                assertThat(data(replay, 201)).isEqualTo(completed);
                assertThat(replay.body().get("replayed").asBoolean()).isTrue();
                assertError(executor.post(path + "/submissions", input.deepCopy().put("completeDirectly", false), completionKey),
                        409, "IDEMPOTENCY_KEY_REUSED");
            }
            assertThat(countForProject("task_submission", project.projectId())).isEqualTo(2);
            assertThat(countForProject("submission_decision", project.projectId())).isZero();
        }
    }

    @Test
    void oldReviewerCanClaimAnUnassignedTask() throws Exception {
        try (var owner = createAccount(); var executor = createAccount()) {
            var project = reviewProject(owner, executor);
            var ready = newReadyTask(owner, project.projectPath());
            var path = taskPath(project, ready);
            var assigned = data(owner.write("PUT", path + "/assignment", versionBody(taskVersion(ready))
                    .putNull("assigneeMemberId").put("reviewerMemberId", project.executorId()), key()), 200);
            assertThat(data(executor.get(path), 200).get("allowedActions").toString()).contains("CLAIM");
            var claimKey = key();
            var claimed = data(executor.post(path + "/claim", versionBody(taskVersion(assigned)), claimKey), 200);
            assertThat(claimed.get("assigneeMemberId").asString()).isEqualTo(project.executorId());
            assertThat(claimed.get("reviewerMemberId").isNull()).isTrue();
            assertThat(activityForKey(claimKey, "TASK_CLAIMED").get("previousReviewerMemberId").asString())
                    .isEqualTo(project.executorId());
        }
    }

    @Test
    void competingDirectCompletionsWithAnOldReviewerRemainUnique() throws Exception {
        try (var owner = createAccount(); var executor = createAccount(); var second = signIn(executor.login(), executor.password())) {
            var project = reviewProject(owner, executor);
            var active = startReviewTask(project, owner, executor);
            var path = taskPath(project, active);
            var input = submissionInput(taskVersion(active), "并发完成").put("completeDirectly", true);
            var firstCommand = executor.commandRequest("POST", path + "/submissions", input, key());
            var secondCommand = second.commandRequest("POST", path + "/submissions", input, key());
            var results = race(() -> executor.send(firstCommand), () -> second.send(secondCommand));
            assertThat(results.stream().map(Response::status).toList()).containsExactlyInAnyOrder(201, 409);
            assertError(results.get(results.get(0).status() == 409 ? 0 : 1), 409, "VERSION_CONFLICT");
            assertThat(countForProject("task_submission", project.projectId())).isEqualTo(1);
            assertThat(countForProject("submission_decision", project.projectId())).isZero();
            assertThat(data(executor.get(path), 200).get("reviewerMemberId").isNull()).isTrue();
        }
    }

    @Test
    void directCompletionChecksChildrenAndPrerequisites() throws Exception {
        try (var owner = createAccount()) {
            var space = data(owner.post("/workspaces", json.createObjectNode().put("name", "任务门槛"), key()), 201);
            var project = data(owner.post("/workspaces/" + space.get("id").asString() + "/projects",
                    json.createObjectNode().put("name", "独立交付").put("goal", "完成依赖"), key()), 201);
            var projectPath = "/projects/" + project.get("id").asString();
            var parent = newReadyTask(owner, projectPath);
            var path = projectPath + "/tasks/" + taskId(parent);
            var child = data(owner.post(projectPath + "/tasks", childInput(parent, "子任务"), key()), 201);
            parent = data(owner.get(path), 200);
            var predecessor = data(owner.post(projectPath + "/tasks", draftInput("前置任务"), key()), 201);
            var relation = data(owner.post(path + "/relations", relationInput(parent, predecessor, "INCOMING"), key()), 201);
            parent = relation.get("task");
            predecessor = relation.get("otherTask");
            var claimed = data(owner.post(path + "/claim", versionBody(taskVersion(parent)), key()), 200);
            var active = data(owner.post(path + "/start", versionBody(taskVersion(claimed)), key()), 200);
            var completionKey = key();
            var input = submissionInput(taskVersion(active), "父任务成果");
            var rejected = violations(owner.post(path + "/submissions", input, completionKey));
            assertThat(rejected.size()).isEqualTo(2);
            assertViolation(rejected.get(0), "CHILD_INCOMPLETE", child);
            assertViolation(rejected.get(1), "PREDECESSOR_OPEN", predecessor);

            completeDraftWithoutReviewer(owner, projectPath, child);
            completeDraftWithoutReviewer(owner, projectPath, predecessor);
            var completed = data(owner.post(path + "/submissions", input, completionKey), 201);
            assertThat(completed.at("/task/status").asString()).isEqualTo("DONE");
            assertThat(completed.at("/submission/scopeSnapshot/childTasks/0/status").asString()).isEqualTo("DONE");
            assertThat(completed.at("/submission/scopeSnapshot/predecessors/0/status").asString()).isEqualTo("DONE");
        }
    }

    @Test
    void concurrentDirectCompletionsCreateOnlyOneResult() throws Exception {
        try (var owner = createAccount(); var second = signIn(owner.login(), owner.password())) {
            var space = data(owner.post("/workspaces", json.createObjectNode().put("name", "并发完成"), key()), 201);
            var project = data(owner.post("/workspaces/" + space.get("id").asString() + "/projects",
                    json.createObjectNode().put("name", "独立交付").put("goal", "完成任务"), key()), 201);
            var projectId = Long.parseLong(project.get("id").asString());
            var projectPath = "/projects/" + projectId;
            var ready = newReadyTask(owner, projectPath);
            var path = projectPath + "/tasks/" + taskId(ready);
            var claimed = data(owner.post(path + "/claim", versionBody(taskVersion(ready)), key()), 200);
            var active = data(owner.post(path + "/start", versionBody(taskVersion(claimed)), key()), 200);
            var input = submissionInput(taskVersion(active), "并发结果");
            var firstCommand = owner.commandRequest("POST", path + "/submissions", input, key());
            var secondCommand = second.commandRequest("POST", path + "/submissions", input, key());
            var results = race(() -> owner.send(firstCommand), () -> second.send(secondCommand));
            assertThat(results.stream().map(Response::status).toList()).containsExactlyInAnyOrder(201, 409);
            assertError(results.get(results.get(0).status() == 409 ? 0 : 1), 409, "VERSION_CONFLICT");
            assertThat(countForProject("task_submission", projectId)).isEqualTo(1);
            assertThat(countForProject("submission_material", projectId)).isEqualTo(2);
            assertThat(countForProject("submission_decision", projectId)).isZero();
            assertThat(data(owner.get(path), 200).get("status").asString()).isEqualTo("DONE");
        }
    }

    @Test
    void completesLegacyPendingEvidenceWithoutCreatingAReviewDecision() throws Exception {
        try (var owner = createAccount(); var executor = createAccount(); var reviewer = createAccount();
                var observer = createAccount()) {
            var project = reviewProject(owner, executor);
            var reviewerId = addProjectMember(owner, project.workspacePath(), project.projectPath(), reviewer, "CONTRIBUTOR");
            addProjectMember(owner, project.workspacePath(), project.projectPath(), observer, "OBSERVER");
            var active = startReviewTask(project, owner, executor);
            var path = taskPath(project, active);
            var assigned = data(owner.write("PUT", path + "/assignment", versionBody(taskVersion(active))
                    .put("assigneeMemberId", project.executorId()).put("reviewerMemberId", reviewerId), key()), 200);
            var submitKey = key();
            var submitInput = submissionInput(taskVersion(assigned), "原始交付材料");
            var pending = data(executor.post(path + "/submissions", submitInput, submitKey), 201);
            var submissionId = pending.at("/submission/id").asString();
            var completionPath = path + "/submissions/" + submissionId + "/complete";
            data(owner.write("PATCH", project.projectPath() + "/members/" + reviewerId,
                    versionBody(1).put("role", "OBSERVER").put("reason", "只保留查看"), key()), 200);
            var pendingTask = pending.get("task");
            assertThat(data(executor.get(path), 200).get("allowedActions").toString()).contains("COMPLETE");
            assertError(owner.post(completionPath, versionBody(taskVersion(pendingTask)), key()), 403, "FORBIDDEN");
            assertError(reviewer.post(completionPath, versionBody(taskVersion(pendingTask)), key()), 403, "FORBIDDEN");
            assertError(observer.post(completionPath, versionBody(taskVersion(pendingTask)), key()), 403, "FORBIDDEN");

            var blocked = data(executor.post(path + "/blockers", versionBody(taskVersion(pendingTask))
                    .put("severity", "HARD").put("reason", "仍需资料"), key()), 201);
            var blocker = blocked.get("blocker");
            var completionKey = key();
            assertBlockerViolation(executor.post(completionPath, versionBody(taskVersion(blocked.get("task"))),
                    completionKey), blocker);
            var resolved = data(executor.post(path + "/blockers/" + blocker.get("id").asString() + "/resolve",
                    blockerResolution(taskVersion(blocked.get("task")), 1, "资料已提供"), key()), 200).get("task");
            assertError(executor.post(completionPath, versionBody(taskVersion(pendingTask)), key()), 409, "VERSION_CONFLICT");
            var completionInput = versionBody(taskVersion(resolved));
            var completed = data(executor.post(completionPath, completionInput, completionKey), 200);
            assertThat(completed.at("/task/status").asString()).isEqualTo("DONE");
            assertThat(completed.at("/task/currentSubmissionId").isNull()).isTrue();
            assertThat(completed.at("/task/reviewerMemberId").isNull()).isTrue();
            assertThat(completed.at("/submission/id").asString()).isEqualTo(submissionId);
            assertThat(completed.at("/submission/status").asString()).isEqualTo("COMPLETED");
            assertThat(completed.at("/submission/submittedByMemberId").asString()).isEqualTo(project.executorId());
            assertThat(completed.at("/submission/endedByMemberId").asString()).isEqualTo(project.executorId());
            assertThat(completed.at("/submission/reviewerSnapshotMemberId").asString()).isEqualTo(reviewerId);
            assertThat(completed.at("/submission/materials")).isEqualTo(pending.at("/submission/materials"));
            assertThat(completed.at("/submission/scopeSnapshot")).isEqualTo(pending.at("/submission/scopeSnapshot"));
            assertThat(completed.at("/submission/decision").isNull()).isTrue();
            assertThat(countForProject("task_submission", project.projectId())).isEqualTo(1);
            assertThat(countForProject("submission_decision", project.projectId())).isZero();
            assertThat(activityForKey(completionKey, "SUBMISSION_COMPLETED").get("submissionId").asString())
                    .isEqualTo(submissionId);
            var replay = executor.post(completionPath, completionInput, completionKey);
            assertThat(data(replay, 200)).isEqualTo(completed);
            assertThat(replay.body().get("replayed").asBoolean()).isTrue();
            var oldReplay = executor.post(path + "/submissions", submitInput, submitKey);
            assertThat(data(oldReplay, 201)).isEqualTo(pending);
            assertThat(oldReplay.body().get("replayed").asBoolean()).isTrue();
            assertError(executor.post(completionPath, completionInput, key()), 409, "SUBMISSION_STALE");
        }
    }

    @Test
    void legacyCompletionAndWithdrawalCanOnlyEndTheRoundOnce() throws Exception {
        try (var owner = createAccount(); var executor = createAccount()) {
            var project = reviewProject(owner, executor);
            var active = startReviewTask(project, owner, executor);
            var path = taskPath(project, active);
            var pending = data(executor.post(path + "/submissions", submissionInput(taskVersion(active), "旧成果"), key()), 201);
            var round = path + "/submissions/" + pending.at("/submission/id").asString();
            var version = taskVersion(pending.get("task"));
            var complete = executor.commandRequest("POST", round + "/complete", versionBody(version), key());
            var withdraw = owner.commandRequest("POST", round + "/withdraw", versionBody(version).put("reason", "调整材料"), key());
            var results = race(() -> executor.send(complete), () -> owner.send(withdraw));
            assertThat(results.stream().map(Response::status).toList()).containsExactlyInAnyOrder(200, 409);
            assertError(results.get(results.get(0).status() == 409 ? 0 : 1), 409, "SUBMISSION_STALE");
            var finalRound = data(executor.get(round), 200);
            assertThat(finalRound.get("status").asString()).isIn("COMPLETED", "WITHDRAWN");
            assertThat(finalRound.get("decision").isNull()).isTrue();
            assertThat(countForProject("task_submission", project.projectId())).isEqualTo(1);
            assertThat(countForProject("submission_decision", project.projectId())).isZero();
        }
    }

    @Test
    void legacyCompletionRechecksReopenedChildrenAndPrerequisites() throws Exception {
        try (var owner = createAccount(); var executor = createAccount()) {
            var project = reviewProject(owner, executor);
            var parent = startReviewTask(project, owner, executor);
            var parentPath = taskPath(project, parent);
            var child = data(owner.post(project.projectPath() + "/tasks", childInput(parent, "子任务"), key()), 201);
            parent = data(owner.get(parentPath), 200);
            var predecessor = data(owner.post(project.projectPath() + "/tasks", draftInput("前置任务"), key()), 201);
            var relation = data(owner.post(parentPath + "/relations", relationInput(parent, predecessor, "INCOMING"), key()), 201);
            parent = relation.get("task");
            predecessor = relation.get("otherTask");
            completeDraftWithoutReviewer(owner, project.projectPath(), child);
            completeDraftWithoutReviewer(owner, project.projectPath(), predecessor);
            var doneChild = data(owner.get(taskPath(project, child)), 200);
            var donePredecessor = data(owner.get(taskPath(project, predecessor)), 200);
            var pending = data(executor.post(parentPath + "/submissions", submissionInput(taskVersion(parent), "原成果"), key()), 201);
            var round = parentPath + "/submissions/" + pending.at("/submission/id").asString();
            var reopenedChild = data(owner.post(taskPath(project, doneChild) + "/reopen",
                    versionBody(taskVersion(doneChild)).put("reason", "补充子任务"), key()), 200);
            var reopenedPredecessor = data(owner.post(taskPath(project, donePredecessor) + "/reopen",
                    versionBody(taskVersion(donePredecessor)).put("reason", "补充前置任务"), key()), 200);
            var completionKey = key();
            var input = versionBody(taskVersion(pending.get("task")));
            var rejected = violations(executor.post(round + "/complete", input, completionKey));
            assertThat(rejected.size()).isEqualTo(2);
            assertViolation(rejected.get(0), "CHILD_INCOMPLETE", reopenedChild);
            assertViolation(rejected.get(1), "PREDECESSOR_OPEN", reopenedPredecessor);
            for (var reopened : List.of(reopenedChild, reopenedPredecessor)) {
                var path = taskPath(project, reopened);
                var active = data(owner.post(path + "/start", versionBody(taskVersion(reopened)), key()), 200);
                data(owner.post(path + "/submissions", submissionInput(taskVersion(active), "补充材料"), key()), 201);
            }
            var completed = data(executor.post(round + "/complete", input, completionKey), 200);
            assertThat(completed.at("/task/status").asString()).isEqualTo("DONE");
            assertThat(completed.at("/submission/scopeSnapshot")).isEqualTo(pending.at("/submission/scopeSnapshot"));
        }
    }

    @Test
    void reviewsTheCurrentRoundAndKeepsEarlierMaterialsAndReviewerSnapshots() throws Exception {
        try (var owner = createAccount(); var executor = createAccount(); var replacement = createAccount();
                var reader = createAccount()) {
            var project = reviewProject(owner, executor);
            var replacementId = addProjectMember(owner, project.workspacePath(), project.projectPath(),
                    replacement, "CONTRIBUTOR");
            addProjectMember(owner, project.workspacePath(), project.projectPath(), reader, "OBSERVER");
            var active = startReviewTask(project, owner, executor);
            var taskPath = project.projectPath() + "/tasks/" + active.get("id").asString();
            var submissions = taskPath + "/submissions";
            var requestKey = key();
            var firstRequest = submissionInput(taskVersion(active), "第一轮材料");
            var unsupported = submissionInput(taskVersion(active), "不安全的材料");
            unsupported.putArray("materials").addObject().put("kind", "LINK").put("label", "链接")
                    .put("url", "javascript:alert(1)");
            assertError(executor.post(submissions, unsupported, key()), 422, "PRECONDITION_FAILED");
            assertError(owner.post(submissions, firstRequest, key()), 403, "FORBIDDEN");
            var first = data(executor.post(submissions, firstRequest, requestKey), 201);
            var replay = executor.post(submissions, firstRequest, requestKey);
            assertThat(data(replay, 201)).isEqualTo(first);
            assertThat(replay.body().get("replayed").asBoolean()).isTrue();
            var firstSubmission = first.get("submission");
            var firstId = firstSubmission.get("id").asString();
            assertThat(first.get("task").get("currentSubmissionId").asString()).isEqualTo(firstId);
            assertThat(firstSubmission.get("scopeSnapshot").get("acceptanceCriteria").size()).isEqualTo(1);
            assertThat(firstSubmission.get("materials").get(1).get("url").asString()).isEqualTo("https://example.com/invite");
            int firstVersion = taskVersion(first.get("task"));

            assertError(reader.post(submissions + "/" + firstId + "/approve", versionBody(firstVersion), key()),
                    403, "FORBIDDEN");
            assertError(owner.post(submissions + "/" + firstId + "/return", versionBody(firstVersion), key()),
                    400, "INVALID_REQUEST");
            var blank = owner.post(submissions + "/" + firstId + "/return", versionBody(firstVersion).put("comment", " "), key());
            assertError(blank, 422, "PRECONDITION_FAILED");
            assertThat(blank.body().get("error").get("details").get("violations").get(0).get("reason").asString())
                    .isEqualTo("COMMENT_REQUIRED");
            var returned = data(owner.post(submissions + "/" + firstId + "/return",
                    versionBody(firstVersion).put("comment", "请补充过期链接的验证"), key()), 200);
            assertThat(returned.get("task").get("status").asString()).isEqualTo("IN_PROGRESS");

            var second = data(executor.post(submissions,
                    submissionInput(taskVersion(returned.get("task")), "第二轮材料"), key()), 201);
            var secondId = second.get("submission").get("id").asString();
            int secondVersion = taskVersion(second.get("task"));
            var old = owner.post(submissions + "/" + firstId + "/approve", versionBody(firstVersion), key());
            assertError(old, 409, "SUBMISSION_STALE");
            assertThat(old.body().get("error").get("details").get("currentSubmissionId").asString()).isEqualTo(secondId);

            var reassigned = data(owner.write("PUT", taskPath + "/assignment", versionBody(secondVersion)
                    .put("assigneeMemberId", project.executorId()).put("reviewerMemberId", replacementId)
                    .put("reason", "更换验收人"), key()), 200);
            assertThat(reassigned.get("currentSubmissionId").asString()).isEqualTo(secondId);
            assertError(owner.post(submissions + "/" + secondId + "/approve", versionBody(taskVersion(reassigned)), key()),
                    403, "FORBIDDEN");
            assertError(replacement.post(submissions + "/" + secondId + "/approve", versionBody(secondVersion), key()),
                    409, "VERSION_CONFLICT");
            var approveKey = key();
            var approve = versionBody(taskVersion(reassigned));
            var done = data(replacement.post(submissions + "/" + secondId + "/approve", approve, approveKey), 200);
            assertThat(done.get("task").get("status").asString()).isEqualTo("DONE");
            assertThat(done.get("task").get("currentSubmissionId").isNull()).isTrue();
            assertThat(done.get("submission").get("reviewerSnapshotMemberId").asString()).isEqualTo(project.ownerId());
            assertThat(done.get("decision").get("reviewerMemberId").asString()).isEqualTo(replacementId);
            var approvalReplay = replacement.post(submissions + "/" + secondId + "/approve", approve, approveKey);
            assertThat(data(approvalReplay, 200)).isEqualTo(done);
            assertThat(approvalReplay.body().get("replayed").asBoolean()).isTrue();

            var previous = data(reader.get(submissions + "/" + firstId), 200);
            assertThat(previous.get("status").asString()).isEqualTo("RETURNED");
            assertThat(previous.get("decision").get("comment").asString()).isEqualTo("请补充过期链接的验证");
            assertThat(previous.get("materials").get(0).get("body").asString()).isEqualTo("第一轮材料");
            assertThat(data(reader.get(submissions), 200).get("total").asInt()).isEqualTo(2);
        }
    }

    @Test
    void approvalAndWithdrawalCanOnlyFinishTheSameSubmissionOnce() throws Exception {
        try (var owner = createAccount(); var executor = createAccount(); var successor = createAccount()) {
            var project = reviewProject(owner, executor);
            var task = startReviewTask(project, owner, executor);
            var base = project.projectPath() + "/tasks/" + task.get("id").asString();
            var first = data(executor.post(base + "/submissions", submissionInput(taskVersion(task), "待确认成果"), key()), 201);
            var id = first.get("submission").get("id").asString();
            var detail = base + "/submissions/" + id;
            var body = versionBody(taskVersion(first.get("task")));
            var accept = owner.commandRequest("POST", detail + "/approve", body, key());
            var withdraw = executor.commandRequest("POST", detail + "/withdraw", body.deepCopy()
                    .put("reason", "需要补充材料"), key());
            var results = race(() -> owner.send(accept), () -> executor.send(withdraw));
            assertThat(results.stream().map(Response::status).toList()).containsExactlyInAnyOrder(200, 409);
            boolean approved = results.get(0).status() == 200;
            assertError(results.get(approved ? 1 : 0), 409, "SUBMISSION_STALE");
            var finalSubmission = data(executor.get(detail), 200);
            var finalTask = data(executor.get(base), 200);
            assertThat(finalTask.get("currentSubmissionId").isNull()).isTrue();
            assertThat(taskVersion(finalTask)).isEqualTo(taskVersion(first.get("task")) + 1);
            assertThat(finalTask.get("status").asString()).isEqualTo(approved ? "DONE" : "IN_PROGRESS");
            assertThat(finalSubmission.get("status").asString()).isEqualTo(approved ? "APPROVED" : "WITHDRAWN");
            assertThat(finalSubmission.get("decision").isNull()).isEqualTo(!approved);
            if (!approved) {
                assertThat(finalSubmission.get("endReason").asString()).isEqualTo("需要补充材料");
            }

            var another = startReviewTask(project, owner, executor);
            var newTaskPath = project.projectPath() + "/tasks/" + another.get("id").asString();
            var anotherPath = newTaskPath + "/submissions";
            var submitKey = key();
            var submission = submissionInput(taskVersion(another), "管理撤回");
            var pending = data(executor.post(anotherPath, submission, submitKey), 201);
            var pendingPath = anotherPath + "/" + pending.get("submission").get("id").asString();
            var pendingVersion = taskVersion(pending.get("task"));
            var memberPath = project.projectPath() + "/members/" + project.executorId();
            var responsibilities = data(executor.get(memberPath + "/responsibilities"), 200).get("items");
            assertThat(responsibilities.valueStream().anyMatch(duty ->
                    duty.get("taskId").asString().equals(another.get("id").asString()) && duty.get("assignee").asBoolean()))
                    .isTrue();
            var removal = versionBody(1).put("reason", "成员离开团队").put("mode", "REQUIRE_CLEAR");
            assertError(owner.post(memberPath + "/remove", removal, key()), 422, "PRECONDITION_FAILED");
            var revoked = data(owner.post(memberPath + "/remove", removal.put("mode", "REVOKE_NOW"), key()), 200);
            assertThat(revoked.get("status").asString()).isEqualTo("INACTIVE");
            assertThat(revoked.get("version").asInt()).isEqualTo(2);
            data(executor.get("/me"), 200);
            assertError(executor.get(pendingPath), 404, "NOT_FOUND");
            assertError(executor.get("/commands/" + submitKey), 404, "NOT_FOUND");
            assertError(executor.post(anotherPath, submission, submitKey), 404, "NOT_FOUND");

            var blocked = owner.post(pendingPath + "/approve", versionBody(pendingVersion), key());
            assertError(blocked, 422, "PRECONDITION_FAILED");
            assertThat(blocked.body().get("error").get("details").get("violations").get(0).get("reason").asString())
                    .isEqualTo("ASSIGNEE_INACTIVE");
            var managed = data(owner.post(pendingPath + "/withdraw", versionBody(pendingVersion)
                    .put("reason", "执行者已失效，重新安排交付"), key()), 200);
            assertThat(managed.get("submission").get("status").asString()).isEqualTo("WITHDRAWN");
            assertThat(managed.get("submission").get("endedByMemberId").asString()).isEqualTo(project.ownerId());
            assertThat(managed.get("submission").get("decision").isNull()).isTrue();
            assertThat(managed.get("submission").get("assigneeSnapshotMemberId").asString()).isEqualTo(project.executorId());

            var successorId = addProjectMember(owner, project.workspacePath(), project.projectPath(), successor, "CONTRIBUTOR");
            var reassigned = data(owner.write("PUT", newTaskPath + "/assignment", versionBody(taskVersion(managed.get("task")))
                    .put("assigneeMemberId", successorId).put("reviewerMemberId", project.ownerId())
                    .put("reason", "将进行中的工作移交给接任者"), key()), 200);
            var resubmitted = data(successor.post(anotherPath, submissionInput(taskVersion(reassigned), "接任者重新提交"), key()), 201);
            assertThat(resubmitted.get("submission").get("submittedByMemberId").asString()).isEqualTo(successorId);
            assertThat(resubmitted.get("submission").get("submissionNo").asInt()).isEqualTo(2);
        }
    }

    @Test
    void legacyReviewerDoesNotBlockProjectOrWorkspaceRemoval() throws Exception {
        try (var owner = createAccount(); var executor = createAccount(); var reviewer = createAccount()) {
            var project = reviewProject(owner, executor);
            var reviewerId = addProjectMember(owner, project.workspacePath(), project.projectPath(), reviewer, "CONTRIBUTOR");
            var spaceMembers = data(owner.get(project.workspacePath() + "/members"), 200).get("items");
            var reviewerSpaceId = spaceMembers.valueStream()
                    .filter(member -> reviewer.login().equals(member.at("/user/loginName").asString())).findFirst().orElseThrow()
                    .get("id").asString();
            var active = startReviewTask(project, owner, executor);
            var path = taskPath(project, active);
            var assigned = data(owner.write("PUT", path + "/assignment", versionBody(taskVersion(active))
                    .put("assigneeMemberId", project.executorId()).put("reviewerMemberId", reviewerId), key()), 200);
            var pending = data(executor.post(path + "/submissions", submissionInput(taskVersion(assigned), "旧材料"), key()), 201);
            var secondProject = data(owner.post(project.workspacePath() + "/projects",
                    json.createObjectNode().put("name", "另一项目").put("goal", "旧职责移除"), key()), 201);
            var secondPath = "/projects/" + secondProject.get("id").asString();
            var secondReviewer = data(owner.post(secondPath + "/members", json.createObjectNode()
                    .put("workspaceMemberId", reviewerSpaceId).put("role", "CONTRIBUTOR"), key()), 201).get("id").asString();
            var secondTask = newReadyTask(owner, secondPath);
            var secondTaskPath = secondPath + "/tasks/" + taskId(secondTask);
            data(owner.write("PUT", secondTaskPath + "/assignment", versionBody(taskVersion(secondTask))
                    .putNull("assigneeMemberId").put("reviewerMemberId", secondReviewer), key()), 200);

            assertThat(data(owner.get(project.projectPath() + "/members/" + reviewerId + "/responsibilities"), 200)
                    .get("items")).isEmpty();
            assertThat(data(owner.get(secondPath + "/members/" + secondReviewer + "/responsibilities"), 200)
                    .get("items")).isEmpty();
            var removal = versionBody(1).put("reason", "离开项目").put("mode", "REQUIRE_CLEAR");
            data(owner.post(project.projectPath() + "/members/" + reviewerId + "/remove", removal, key()), 200);
            assertError(reviewer.get(project.projectPath()), 404, "NOT_FOUND");
            var round = path + "/submissions/" + pending.at("/submission/id").asString();
            var completed = data(executor.post(round + "/complete", versionBody(taskVersion(pending.get("task"))), key()), 200);
            assertThat(completed.at("/submission/reviewerSnapshotMemberId").asString()).isEqualTo(reviewerId);
            assertThat(completed.at("/submission/decision").isNull()).isTrue();
            data(owner.post(project.workspacePath() + "/members/" + reviewerSpaceId + "/remove",
                    versionBody(1).put("reason", "离开空间").put("mode", "REQUIRE_CLEAR"), key()), 200);
            assertError(reviewer.get(secondPath), 404, "NOT_FOUND");
            assertThat(data(owner.get(secondTaskPath), 200).get("reviewerMemberId").asString()).isEqualTo(secondReviewer);
        }
    }

    @Test
    void executionResponsibilitiesStillBlockRemovalUntilTransferred() throws Exception {
        try (var owner = createAccount(); var executor = createAccount()) {
            var project = reviewProject(owner, executor);
            var task = startReviewTask(project, owner, executor);
            var path = taskPath(project, task);
            var memberPath = project.projectPath() + "/members/" + project.executorId();
            var duties = data(owner.get(memberPath + "/responsibilities"), 200).get("items");
            assertThat(duties).hasSize(1);
            assertThat(duties.get(0).get("assignee").asBoolean()).isTrue();
            assertThat(duties.get(0).get("reviewer").asBoolean()).isFalse();
            var request = versionBody(1).put("reason", "离开项目").put("mode", "REQUIRE_CLEAR");
            assertError(owner.post(memberPath + "/remove", request, key()), 422, "PRECONDITION_FAILED");
            var executorSpaceId = data(owner.get(project.workspacePath() + "/members"), 200).get("items").valueStream()
                    .filter(member -> executor.login().equals(member.at("/user/loginName").asString())).findFirst().orElseThrow()
                    .get("id").asString();
            var spaceMemberPath = project.workspacePath() + "/members/" + executorSpaceId + "/remove";
            assertError(owner.post(spaceMemberPath, request, key()), 422, "PRECONDITION_FAILED");
            var moved = data(owner.write("PUT", path + "/assignment", versionBody(taskVersion(task))
                    .put("assigneeMemberId", project.ownerId()).putNull("reviewerMemberId").put("reason", "移交执行"), key()), 200);
            assertThat(moved.get("assigneeMemberId").asString()).isEqualTo(project.ownerId());
            assertThat(data(owner.get(memberPath + "/responsibilities"), 200).get("items")).isEmpty();
            data(owner.post(memberPath + "/remove", request, key()), 200);
            assertError(executor.get(path), 404, "NOT_FOUND");
            data(owner.post(spaceMemberPath, request, key()), 200);
        }
    }

    @Test
    void reviewerRemovalAndLegacyCompletionCanRunConcurrently() throws Exception {
        try (var owner = createAccount(); var executor = createAccount(); var reviewer = createAccount()) {
            var project = reviewProject(owner, executor);
            var reviewerId = addProjectMember(owner, project.workspacePath(), project.projectPath(), reviewer, "CONTRIBUTOR");
            var active = startReviewTask(project, owner, executor);
            var path = taskPath(project, active);
            var assigned = data(owner.write("PUT", path + "/assignment", versionBody(taskVersion(active))
                    .put("assigneeMemberId", project.executorId()).put("reviewerMemberId", reviewerId), key()), 200);
            var pending = data(executor.post(path + "/submissions", submissionInput(taskVersion(assigned), "旧材料"), key()), 201);
            var round = path + "/submissions/" + pending.at("/submission/id").asString();
            var removal = owner.commandRequest("POST", project.projectPath() + "/members/" + reviewerId + "/remove",
                    versionBody(1).put("reason", "离开项目").put("mode", "REQUIRE_CLEAR"), key());
            var completion = executor.commandRequest("POST", round + "/complete",
                    versionBody(taskVersion(pending.get("task"))), key());
            var results = race(() -> owner.send(removal), () -> executor.send(completion));
            assertThat(results.stream().map(Response::status).toList()).containsExactly(200, 200);
            assertThat(data(executor.get(round), 200).get("reviewerSnapshotMemberId").asString()).isEqualTo(reviewerId);
            assertThat(data(executor.get(path), 200).get("status").asString()).isEqualTo("DONE");
            assertThat(countForProject("task_submission", project.projectId())).isEqualTo(1);
            assertThat(countForProject("submission_decision", project.projectId())).isZero();
            assertError(reviewer.get(path), 404, "NOT_FOUND");
        }
    }

    @Test
    void downgradingAReviewerKeepsReadAccessAndAllowsAReplacementToFinish() throws Exception {
        try (var owner = createAccount(); var executor = createAccount(); var reviewer = createAccount()) {
            var project = reviewProject(owner, executor);
            var reviewerId = addProjectMember(owner, project.workspacePath(), project.projectPath(), reviewer, "CONTRIBUTOR");
            var active = startReviewTask(project, owner, executor);
            var taskPath = project.projectPath() + "/tasks/" + active.get("id").asString();
            var assigned = data(owner.write("PUT", taskPath + "/assignment", versionBody(taskVersion(active))
                    .put("assigneeMemberId", project.executorId()).put("reviewerMemberId", reviewerId), key()), 200);
            var pending = data(executor.post(taskPath + "/submissions",
                    submissionInput(taskVersion(assigned), "等待确认"), key()), 201);
            var submissionPath = taskPath + "/submissions/" + pending.get("submission").get("id").asString();
            var memberPath = project.projectPath() + "/members/" + reviewerId;
            var downgrade = versionBody(1).put("role", "OBSERVER").put("reason", "调整确认职责");
            assertError(reviewer.write("PATCH", memberPath, downgrade, key()), 403, "FORBIDDEN");
            var observer = data(owner.write("PATCH", memberPath, downgrade, key()), 200);
            assertThat(observer.get("effective").asBoolean()).isTrue();
            assertThat(observer.get("role").asString()).isEqualTo("OBSERVER");
            assertError(owner.write("PATCH", memberPath, downgrade, key()), 409, "VERSION_CONFLICT");

            data(reviewer.get(submissionPath), 200);
            assertError(reviewer.post(submissionPath + "/approve", versionBody(taskVersion(pending.get("task"))), key()),
                    403, "FORBIDDEN");
            var reassigned = data(owner.write("PUT", taskPath + "/assignment", versionBody(taskVersion(pending.get("task")))
                    .put("assigneeMemberId", project.executorId()).put("reviewerMemberId", project.ownerId()), key()), 200);
            var done = data(owner.post(submissionPath + "/approve", versionBody(taskVersion(reassigned)), key()), 200);
            assertThat(done.get("submission").get("reviewerSnapshotMemberId").asString()).isEqualTo(reviewerId);
            assertThat(done.get("decision").get("reviewerMemberId").asString()).isEqualTo(project.ownerId());
        }
    }

    @Test
    void workspaceRevocationInvalidatesAllProjectsWithoutExposingTheirTasksOrRestoringAccessOnRejoin() throws Exception {
        try (var owner = createAccount(); var executor = createAccount(); var spaceAdmin = createAccount()) {
            var project = reviewProject(owner, executor);
            var admin = data(owner.post(project.workspacePath() + "/members", json.createObjectNode()
                    .put("loginName", spaceAdmin.login()).put("role", "ADMIN"), key()), 201);
            var workspaceMembers = data(spaceAdmin.get(project.workspacePath() + "/members"), 200).get("items");
            var ownerSpaceId = workspaceMembers.valueStream()
                    .filter(member -> owner.login().equals(member.get("user").get("loginName").asString()))
                    .findFirst().orElseThrow().get("id").asString();
            var executorSpaceId = workspaceMembers.valueStream()
                    .filter(member -> executor.login().equals(member.get("user").get("loginName").asString()))
                    .findFirst().orElseThrow().get("id").asString();
            var second = data(owner.post(project.workspacePath() + "/projects",
                    json.createObjectNode().put("name", "另一个项目").put("goal", "验证空间撤权"), key()), 201);
            var secondPath = "/projects/" + second.get("id").asString();
            data(owner.post(secondPath + "/members", json.createObjectNode()
                    .put("workspaceMemberId", executorSpaceId).put("role", "CONTRIBUTOR"), key()), 201);
            var active = startReviewTask(project, owner, executor);
            var taskPath = project.projectPath() + "/tasks/" + active.get("id").asString();
            assertError(spaceAdmin.get(taskPath), 404, "NOT_FOUND");

            var ownerRemoval = project.workspacePath() + "/members/" + ownerSpaceId + "/remove";
            var protectedOwner = spaceAdmin.post(ownerRemoval,
                    versionBody(1).put("reason", "移交前离开").put("mode", "REVOKE_NOW"), key());
            assertError(protectedOwner, 422, "LAST_OWNER_REQUIRED");
            assertThat(protectedOwner.body().get("error").get("details").get("projectIds").size()).isEqualTo(2);
            var executorRemoval = project.workspacePath() + "/members/" + executorSpaceId + "/remove";
            var blocked = spaceAdmin.post(executorRemoval, versionBody(1).put("reason", "离开团队"), key());
            assertError(blocked, 422, "PRECONDITION_FAILED");
            assertThat(blocked.body().get("error").get("details").get("projectIds").get(0).asString())
                    .isEqualTo(Long.toString(project.projectId()));
            assertThat(blocked.body().toString()).doesNotContain("实现邀请", "另一个项目");
            var removed = data(spaceAdmin.post(executorRemoval,
                    versionBody(1).put("reason", "立即收回访问").put("mode", "REVOKE_NOW"), key()), 200);
            assertThat(removed.get("status").asString()).isEqualTo("INACTIVE");
            assertError(executor.get(taskPath), 404, "NOT_FOUND");
            assertError(executor.get(secondPath), 404, "NOT_FOUND");

            var joined = data(spaceAdmin.post(project.workspacePath() + "/members", json.createObjectNode()
                    .put("loginName", executor.login()).put("role", "MEMBER"), key()), 200);
            assertThat(joined.get("id").asString()).isEqualTo(executorSpaceId);
            assertThat(data(executor.get(project.workspacePath() + "/projects"), 200).get("total").asInt()).isZero();
            var restored = data(owner.post(project.projectPath() + "/members", json.createObjectNode()
                    .put("workspaceMemberId", executorSpaceId).put("role", "CONTRIBUTOR"), key()), 200);
            assertThat(restored.get("id").asString()).isEqualTo(project.executorId());
            data(executor.get(taskPath), 200);
            assertError(executor.get(secondPath), 404, "NOT_FOUND");

            var demotion = versionBody(1).put("role", "MEMBER");
            data(spaceAdmin.write("PATCH", project.workspacePath() + "/members/" + ownerSpaceId, demotion, key()), 200);
            assertError(spaceAdmin.write("PATCH", project.workspacePath() + "/members/" + admin.get("id").asString(),
                    demotion, key()), 422, "PRECONDITION_FAILED");
            assertThat(data(owner.get(project.projectPath()), 200).get("currentRole").asString()).isEqualTo("OWNER");
        }
    }

    @Test
    void checklistChangesRespectItemVersionsAndTaskAccess() throws Exception {
        try (var owner = createAccount(); var executor = createAccount(); var observer = createAccount()) {
            var project = reviewProject(owner, executor);
            var observerId = addProjectMember(owner, project.workspacePath(), project.projectPath(), observer, "OBSERVER");
            var active = startReviewTask(project, owner, executor);
            var taskPath = project.projectPath() + "/tasks/" + active.get("id").asString();
            var path = taskPath + "/checklist";
            assertThat(data(observer.get(path), 200).get("items").size()).isZero();
            assertThat(active.get("allowedActions").valueStream().map(JsonNode::asString)).contains("EDIT_CHECKLIST");
            assertThat(data(observer.get(taskPath), 200).get("allowedActions").valueStream().map(JsonNode::asString))
                    .doesNotContain("EDIT_CHECKLIST");
            var add = json.createObjectNode().put("text", "核对邀请链接");
            assertError(observer.post(path, add, key()), 403, "FORBIDDEN");
            assertError(owner.post(path, json.createObjectNode().put("text", "  "), key()), 400, "INVALID_REQUEST");
            var addKey = key();
            var firstItem = data(executor.post(path, add, addKey), 201);
            var replay = executor.post(path, add, addKey);
            assertThat(data(replay, 201)).isEqualTo(firstItem);
            assertThat(replay.body().get("replayed").asBoolean()).isTrue();
            var secondItem = data(owner.post(path, json.createObjectNode().put("text", "收集反馈"), key()), 201);
            assertThat(data(observer.get(path), 200).get("items").valueStream().toList())
                    .containsExactly(firstItem, secondItem);
            var itemPath = path + "/" + firstItem.get("id").asString();
            var sibling = data(owner.post(project.projectPath() + "/tasks", json.createObjectNode().put("title", "另一项任务"), key()), 201);
            var misplaced = project.projectPath() + "/tasks/" + sibling.get("id").asString() + "/checklist/"
                    + firstItem.get("id").asString();
            assertError(owner.write("PATCH", misplaced, versionBody(1).put("checked", true), key()), 404, "NOT_FOUND");
            var foreign = data(owner.post(project.workspacePath() + "/projects", json.createObjectNode()
                    .put("name", "另一项目").put("goal", "验证清单归属"), key()), 201);
            assertError(owner.get("/projects/" + foreign.get("id").asString() + "/tasks/"
                    + active.get("id").asString() + "/checklist"), 404, "NOT_FOUND");
            assertError(executor.write("PATCH", itemPath, versionBody(1).put("checked", "true"), key()), 400, "INVALID_REQUEST");

            var edit = owner.commandRequest("PATCH", itemPath, versionBody(1).put("text", "核对过期链接"), key());
            var complete = executor.commandRequest("PATCH", itemPath, versionBody(1).put("checked", true), key());
            var results = race(() -> owner.send(edit), () -> executor.send(complete));
            assertThat(results.stream().map(Response::status)).containsExactlyInAnyOrder(200, 409);
            var failed = results.stream().filter(result -> result.status() == 409).findFirst().orElseThrow();
            assertError(failed, 409, "VERSION_CONFLICT");
            assertThat(failed.body().at("/error/details/currentVersion").asInt()).isEqualTo(2);
            assertError(owner.write("DELETE", itemPath, versionBody(1), key()), 409, "VERSION_CONFLICT");

            var checked = data(executor.write("PATCH", itemPath, versionBody(2).put("checked", true), key()), 200);
            var unchecked = data(executor.write("PATCH", itemPath,
                    versionBody(taskVersion(checked)).put("checked", false), key()), 200);
            assertThat(checked.get("checked").asBoolean()).isTrue();
            assertThat(unchecked.get("checked").asBoolean()).isFalse();
            assertThat(taskVersion(unchecked)).isEqualTo(taskVersion(checked) + 1);
            var deleteKey = key();
            var secondPath = path + "/" + secondItem.get("id").asString();
            data(owner.write("DELETE", secondPath, versionBody(1), deleteKey), 200);
            assertThat(owner.write("DELETE", secondPath, versionBody(1), deleteKey).body().get("replayed").asBoolean()).isTrue();
            assertError(owner.write("DELETE", secondPath, versionBody(1), key()), 404, "NOT_FOUND");
            assertThat(taskVersion(data(owner.get(taskPath), 200))).isEqualTo(taskVersion(active));

            var pending = data(executor.post(taskPath + "/submissions",
                    submissionInput(taskVersion(active), "带有未勾选清单项的成果"), key()), 201);
            var duringReview = data(executor.write("PATCH", itemPath,
                    versionBody(taskVersion(unchecked)).put("text", "审阅期间补充自查内容"), key()), 200);
            var submissionPath = taskPath + "/submissions/" + pending.at("/submission/id").asString();
            data(owner.post(submissionPath + "/approve", versionBody(taskVersion(pending.get("task"))), key()), 200);
            assertError(owner.post(path, add, key()), 409, "STATE_CONFLICT");
            data(owner.post(project.projectPath() + "/tasks/" + sibling.get("id").asString() + "/cancel",
                    versionBody(taskVersion(sibling)).put("reason", "结束验证"), key()), 200);
            data(owner.post(project.projectPath() + "/archive", versionBody(taskVersion(data(owner.get(project.projectPath()), 200)))
                    .put("reason", "结束交付"), key()), 200);
            assertThat(data(observer.get(path), 200).get("items").get(0)).isEqualTo(duringReview);
            assertError(owner.write("DELETE", itemPath, versionBody(taskVersion(duringReview)), key()), 409, "STATE_CONFLICT");
            data(owner.post(project.projectPath() + "/members/" + observerId + "/remove",
                    versionBody(1).put("reason", "收回读取资格").put("mode", "REVOKE_NOW"), key()), 200);
            assertError(observer.get(path), 404, "NOT_FOUND");
        }
    }

    @Test
    void concurrentAdditionsCannotOverfillChecklist() throws Exception {
        try (var owner = createAccount(); var executor = createAccount()) {
            var project = reviewProject(owner, executor);
            var active = startReviewTask(project, owner, executor);
            var taskId = active.get("id").asString();
            var path = project.projectPath() + "/tasks/" + taskId + "/checklist";
            for (int i = 0; i < 99; i++) {
                jdbc.update("INSERT INTO task_checklist_item (project_id, task_id, item_text) VALUES (?, ?, ?)",
                        project.projectId(), Long.parseLong(taskId), "已有条目 " + i);
            }
            var first = owner.commandRequest("POST", path, json.createObjectNode().put("text", "负责人补充"), key());
            var second = executor.commandRequest("POST", path, json.createObjectNode().put("text", "执行者补充"), key());
            var results = race(() -> owner.send(first), () -> executor.send(second));
            assertThat(results.stream().map(Response::status)).containsExactlyInAnyOrder(201, 422);
            assertError(results.stream().filter(result -> result.status() == 422).findFirst().orElseThrow(), 422, "PRECONDITION_FAILED");
            assertThat(data(owner.get(path), 200).get("items").size()).isEqualTo(100);
        }
    }

    @Test
    void concurrentOwnerDeparturesKeepOneEffectiveOwner() throws Exception {
        try (var owner = createAccount(); var coOwner = createAccount()) {
            var space = data(owner.post("/workspaces", json.createObjectNode().put("name", "负责人并发验证"), key()), 201);
            var workspacePath = "/workspaces/" + space.get("id").asString();
            var project = data(owner.post(workspacePath + "/projects",
                    json.createObjectNode().put("name", "团队邀请").put("goal", "本期交付"), key()), 201);
            var projectPath = "/projects/" + project.get("id").asString();
            var originalOwner = data(owner.get(projectPath + "/members"), 200).get("items").get(0).get("id").asString();
            var secondOwner = addProjectMember(owner, workspacePath, projectPath, coOwner, "OWNER");
            var departure = versionBody(1).put("reason", "结束我的参与").put("mode", "REVOKE_NOW");
            var first = owner.commandRequest("POST", projectPath + "/members/" + originalOwner + "/remove", departure, key());
            var second = coOwner.commandRequest("POST", projectPath + "/members/" + secondOwner + "/remove", departure, key());
            var results = race(() -> owner.send(first), () -> coOwner.send(second));
            assertThat(results.stream().map(Response::status).toList()).containsExactlyInAnyOrder(200, 422);
            boolean firstLeft = results.get(0).status() == 200;
            assertError(results.get(firstLeft ? 1 : 0), 422, "LAST_OWNER_REQUIRED");
            var remaining = firstLeft ? coOwner : owner;
            var departed = firstLeft ? owner : coOwner;
            var members = data(remaining.get(projectPath + "/members"), 200).get("items");
            assertThat(members.valueStream().filter(member -> member.get("effective").asBoolean()).count()).isEqualTo(1);
            assertError(departed.get(projectPath), 404, "NOT_FOUND");
        }
    }

    @Test
    void revocationPreventsAnApprovalThatAlreadyReadProjectAccess() throws Exception {
        try (var owner = createAccount(); var executor = createAccount(); var reviewer = createAccount()) {
            var project = reviewProject(owner, executor);
            var reviewerId = addProjectMember(owner, project.workspacePath(), project.projectPath(), reviewer, "CONTRIBUTOR");
            var active = startReviewTask(project, owner, executor);
            var taskPath = project.projectPath() + "/tasks/" + active.get("id").asString();
            var assigned = data(owner.write("PUT", taskPath + "/assignment", versionBody(taskVersion(active))
                    .put("assigneeMemberId", project.executorId()).put("reviewerMemberId", reviewerId), key()), 200);
            var pending = data(executor.post(taskPath + "/submissions",
                    submissionInput(taskVersion(assigned), "等待确认"), key()), 201);
            var submissionPath = taskPath + "/submissions/" + pending.get("submission").get("id").asString();
            var approveKey = key();
            var approve = reviewer.commandRequest("POST", submissionPath + "/approve",
                    versionBody(taskVersion(pending.get("task"))), approveKey);
            var remove = owner.commandRequest("POST", project.projectPath() + "/members/" + reviewerId + "/remove",
                    versionBody(1).put("reason", "撤回对项目的访问").put("mode", "REVOKE_NOW"), key());
            // The confirmation reaches the project lock only after its first access check succeeded.
            var result = runWithFirstProjectLock(project.projectId(), () -> owner.send(remove), () -> reviewer.send(approve));
            data(result.getFirst(), 200);
            assertError(result.getLast(), 404, "NOT_FOUND");
            var finalSubmission = data(owner.get(submissionPath), 200);
            assertThat(finalSubmission.get("status").asString()).isEqualTo("PENDING");
            assertThat(finalSubmission.get("decision").isNull()).isTrue();
            assertThat(countForProject("submission_decision", project.projectId())).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM command_receipt WHERE idempotency_key = ?",
                    Integer.class, approveKey)).isZero();
            assertError(reviewer.get(submissionPath), 404, "NOT_FOUND");
            assertError(reviewer.get("/commands/" + approveKey), 404, "NOT_FOUND");
        }
    }

    @Test
    void busyProjectReturnsBeforeTheClientDeadlineAndTheSameDecisionCanRetry() throws Exception {
        try (var owner = createAccount(); var executor = createAccount()) {
            var project = reviewProject(owner, executor);
            var task = startReviewTask(project, owner, executor);
            var taskPath = taskPath(project, task);
            var submissions = taskPath + "/submissions";
            var pending = data(executor.post(submissions, submissionInput(taskVersion(task), "完整材料"), key()), 201);
            var submissionPath = submissions + "/" + pending.at("/submission/id").asString();
            var approvePath = submissionPath + "/approve";
            int version = taskVersion(pending.get("task"));
            var body = versionBody(version);
            var approveKey = key();
            long projectId = project.projectId();
            int receipts = countForProject("command_receipt", projectId);
            int events = countForProject("activity_event", projectId);
            int deliveries = countForProject("notification_delivery", projectId);

            try (var blocker = dataSource.getConnection();
                    var lock = blocker.prepareStatement("SELECT id FROM project WHERE id = ? FOR UPDATE")) {
                blocker.setAutoCommit(false);
                lock.setLong(1, projectId);
                try (var rows = lock.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                }
                assertError(owner.post(approvePath, body, approveKey), 503, "WRITE_BUSY");
                blocker.rollback();
            }

            assertThat(data(owner.get(submissionPath), 200).get("status").asString()).isEqualTo("PENDING");
            assertThat(taskVersion(data(owner.get(taskPath), 200))).isEqualTo(version);
            assertError(owner.get("/commands/" + approveKey), 404, "NOT_FOUND");
            assertThat(countForProject("command_receipt", projectId)).isEqualTo(receipts);
            assertThat(countForProject("activity_event", projectId)).isEqualTo(events);
            assertThat(countForProject("notification_delivery", projectId)).isEqualTo(deliveries);

            var approved = data(owner.post(approvePath, body, approveKey), 200);
            assertThat(approved.at("/task/status").asString()).isEqualTo("DONE");
            var replay = owner.post(approvePath, body, approveKey);
            assertThat(data(replay, 200)).isEqualTo(approved);
            assertThat(replay.body().get("replayed").asBoolean()).isTrue();
            assertThat(countForProject("submission_decision", projectId)).isEqualTo(1);
            assertThat(countForProject("command_receipt", projectId)).isEqualTo(receipts + 1);
            assertThat(countForProject("activity_event", projectId)).isEqualTo(events + 1);
            assertThat(countForProject("notification_delivery", projectId)).isEqualTo(deliveries + 1);
        }
    }

    @Test
    void exhaustedConnectionsReturnRetryableErrorsAndKeepTheSession() throws Exception {
        try (var owner = createAccount(); var executor = createAccount()) {
            var project = reviewProject(owner, executor);
            var task = startReviewTask(project, owner, executor);
            var taskPath = taskPath(project, task);
            var submissions = taskPath + "/submissions";
            var pending = data(executor.post(submissions, submissionInput(taskVersion(task), "完整材料"), key()), 201);
            var submissionPath = submissions + "/" + pending.at("/submission/id").asString();
            var approveKey = key();
            var approve = owner.commandRequest("POST", submissionPath + "/approve",
                    versionBody(taskVersion(pending.get("task"))), approveKey);
            var pool = dataSource.unwrap(HikariDataSource.class);
            var borrowed = new ArrayList<Connection>();
            try {
                for (int index = 0; index < pool.getMaximumPoolSize(); index++) {
                    borrowed.add(pool.getConnection());
                }
                var busy = race(() -> owner.send(approve), () -> executor.get(taskPath));
                for (var response : busy) {
                    assertError(response, 503, "SERVICE_BUSY");
                    assertThat(response.body().get("requestId").asString()).isNotBlank();
                }
            } finally {
                for (var connection : borrowed) {
                    connection.close();
                }
            }

            assertThat(data(executor.get(taskPath), 200).get("status").asString()).isEqualTo("IN_REVIEW");
            assertError(owner.get("/commands/" + approveKey), 404, "NOT_FOUND");
            assertThat(data(owner.send(approve), 200).at("/task/status").asString()).isEqualTo("DONE");
            assertThat(countForProject("submission_decision", project.projectId())).isEqualTo(1);
        }
    }

    @Test
    void failureAfterReceiptAndActivityRollsBackTheDecisionAndCanRetry() throws Exception {
        try (var owner = createAccount(); var executor = createAccount()) {
            var project = reviewProject(owner, executor);
            var task = startReviewTask(project, owner, executor);
            var base = project.projectPath() + "/tasks/" + task.get("id").asString();
            var first = data(executor.post(base + "/submissions", submissionInput(taskVersion(task), "完整材料"), key()), 201);
            var submissionId = first.get("submission").get("id").asString();
            var detail = base + "/submissions/" + submissionId;
            var version = taskVersion(first.get("task"));
            var ackKey = key();
            var body = versionBody(version);
            var pid = project.projectId();
            var activityBefore = countForProject("activity_event", pid);
            var deliveryBefore = countForProject("notification_delivery", pid);
            var receiptsBefore = countForProject("command_receipt", pid);
            deliveryFailure.projectId.set(pid);

            assertThat(owner.post(detail + "/approve", body, ackKey).status()).isEqualTo(500);
            var stillPending = data(executor.get(detail), 200);
            var remaining = data(executor.get(base), 200);
            assertThat(remaining.get("currentSubmissionId").asString()).isEqualTo(submissionId);
            assertThat(taskVersion(remaining)).isEqualTo(version);
            assertThat(stillPending.get("status").asString()).isEqualTo("PENDING");
            assertThat(stillPending.get("decision").isNull()).isTrue();
            assertThat(countForProject("activity_event", pid)).isEqualTo(activityBefore);
            assertThat(countForProject("notification_delivery", pid)).isEqualTo(deliveryBefore);
            assertThat(countForProject("command_receipt", pid)).isEqualTo(receiptsBefore);
            assertError(owner.get("/commands/" + ackKey), 404, "NOT_FOUND");

            data(owner.post(detail + "/approve", body, ackKey), 200);
            assertThat(countForProject("submission_decision", pid)).isEqualTo(1);
            assertThat(countForProject("activity_event", pid)).isEqualTo(activityBefore + 1);
            assertThat(countForProject("notification_delivery", pid)).isEqualTo(deliveryBefore + 1);
            assertThat(countForProject("command_receipt", pid)).isEqualTo(receiptsBefore + 1);
        }
    }

    @Test
    void savesOneRevisionFromTheSameBaseAndReplaysTheWinningCommand() throws Exception {
        try (var owner = createAccount(); var editor = createAccount(); var observer = createAccount()) {
            var project = reviewProject(owner, editor);
            addProjectMember(owner, project.workspacePath(), project.projectPath(), observer, "OBSERVER");
            var documents = project.projectPath() + "/documents";
            var initial = "    原始缩进\n\n";
            var create = json.createObjectNode().put("kind", "REQUIREMENT").put("title", "邀请规则")
                    .put("contentMarkdown", initial);
            var first = data(owner.post(documents, create, key()), 201);
            var path = documents + "/" + first.get("id").asString() + "/revisions";
            var firstRevision = first.get("currentRevision").get("id").asString();
            var ownerEdit = documentEdit(first, "负责人修订");
            var editorEdit = documentEdit(first, "协作者修订");
            var ownerKey = key();
            var editorKey = key();
            assertError(observer.post(path, ownerEdit, key()), 403, "FORBIDDEN");
            var ownerRequest = owner.commandRequest("POST", path, ownerEdit, ownerKey);
            var editorRequest = editor.commandRequest("POST", path, editorEdit, editorKey);
            var results = race(() -> owner.send(ownerRequest), () -> editor.send(editorRequest));
            assertThat(results).extracting(Response::status).containsExactlyInAnyOrder(201, 409);
            var ownerWon = results.get(0).status() == 201;
            var winner = data(results.get(ownerWon ? 0 : 1), 201);
            var loser = results.get(ownerWon ? 1 : 0);
            assertError(loser, 409, "VERSION_CONFLICT");
            assertThat(loser.body().at("/error/details/currentVersion").asInt()).isEqualTo(2);

            var replay = ownerWon ? owner.post(path, ownerEdit, ownerKey) : editor.post(path, editorEdit, editorKey);
            assertThat(data(replay, 201)).isEqualTo(winner);
            assertThat(replay.body().get("replayed").asBoolean()).isTrue();
            var staleBase = documentEdit(first, "旧页面").put("expectedVersion", 2);
            assertError(owner.post(path, staleBase, key()), 409, "VERSION_CONFLICT");
            var history = data(observer.get(path + "?pageSize=1"), 200);
            assertThat(history.get("total").asInt()).isEqualTo(2);
            assertThat(history.at("/items/0/id").asString()).isEqualTo(winner.at("/currentRevision/id").asString());
            assertThat(history.at("/items/0/contentMarkdown").isMissingNode()).isTrue();
            var stored = data(observer.get(path + "/" + firstRevision), 200);
            assertThat(stored.get("title").asString()).isEqualTo("邀请规则");
            assertThat(stored.get("contentMarkdown").asString()).isEqualTo(initial);
            assertThat(data(observer.get(documents + "?kind=REQUIREMENT&q=%E4%BF%AE%E8%AE%A2"), 200)
                    .get("total").asInt()).isEqualTo(1);
            assertThat(countForProject("document_revision", project.projectId())).isEqualTo(2);
            assertThat(jdbc.queryForObject("""
                    SELECT COUNT(*) FROM activity_event WHERE project_id = ? AND entity_type = 'DOCUMENT'
                    """, Integer.class, project.projectId())).isEqualTo(2);
        }
    }

    @Test
    void keepsTheSubmittedDocumentRevisionAndRejectsCrossProjectMaterials() throws Exception {
        try (var owner = createAccount(); var executor = createAccount(); var outside = createAccount()) {
            var project = reviewProject(owner, executor);
            var other = data(owner.post(project.workspacePath() + "/projects",
                    json.createObjectNode().put("name", "另一个项目").put("goal", "验证隔离"), key()), 201);
            var docs = project.projectPath() + "/documents";
            var create = json.createObjectNode().put("kind", "DELIVERY").put("title", "验收记录")
                    .put("contentMarkdown", "当时的验收内容");
            var document = data(executor.post(docs, create, key()), 201);
            var otherDocument = data(owner.post("/projects/" + other.get("id").asString() + "/documents",
                    create, key()), 201);
            var documentId = document.get("id").asString();
            var revisionId = document.at("/currentRevision/id").asString();
            var revisionPath = docs + "/" + documentId + "/revisions";
            assertError(outside.get(revisionPath + "/" + revisionId), 404, "NOT_FOUND");
            assertError(owner.get(docs + "/" + otherDocument.get("id").asString() + "/revisions/" + revisionId),
                    404, "NOT_FOUND");

            var task = startReviewTask(project, owner, executor);
            var taskPath = project.projectPath() + "/tasks/" + task.get("id").asString();
            var path = taskPath + "/submissions";
            var request = submissionInput(taskVersion(task), "验收材料");
            var material = request.withArray("materials").addObject().put("kind", "DOCUMENT").put("label", "验收记录");
            material.put("documentRevisionId", otherDocument.at("/currentRevision/id").asString());
            assertError(executor.post(path, request, key()), 422, "PRECONDITION_FAILED");
            assertThat(countForProject("task_submission", project.projectId())).isZero();
            assertThat(countForProject("submission_material", project.projectId())).isZero();

            material.put("documentRevisionId", revisionId);
            var submitted = data(executor.post(path, request, key()), 201);
            var submissionId = submitted.at("/submission/id").asString();
            var latest = data(executor.post(revisionPath, documentEdit(document, "更新后的验收记录"), key()), 201);
            assertThat(latest.at("/currentRevision/id").asString()).isNotEqualTo(revisionId);
            var approved = data(owner.post(path + "/" + submissionId + "/approve",
                    versionBody(taskVersion(submitted.get("task"))), key()), 200);
            assertThat(approved.at("/submission/materials/2/documentRevisionId").asString()).isEqualTo(revisionId);
            var stored = data(owner.get(path + "/" + submissionId), 200).at("/materials/2");
            assertThat(stored.get("documentId").asString()).isEqualTo(documentId);
            assertThat(stored.get("revisionNo").asInt()).isEqualTo(1);
            assertThat(data(owner.get(revisionPath + "/" + revisionId), 200).get("contentMarkdown").asString())
                    .isEqualTo("当时的验收内容");
        }
    }

    @Test
    void freezesDifferentTaskDocumentReferencesInSuccessiveSubmissionRounds() throws Exception {
        try (var owner = createAccount(); var executor = createAccount(); var observer = createAccount()) {
            var project = reviewProject(owner, executor);
            addProjectMember(owner, project.workspacePath(), project.projectPath(), observer, "OBSERVER");
            var docs = project.projectPath() + "/documents";
            var document = createRequirement(owner, docs);
            var revisionOne = document.at("/currentRevision/id").asString();
            var revisionsPath = docs + "/" + document.get("id").asString() + "/revisions";
            var other = data(owner.post(project.workspacePath() + "/projects",
                    json.createObjectNode().put("name", "其他项目").put("goal", "检查文档边界"), key()), 201);
            var foreign = createRequirement(owner, "/projects/" + other.get("id").asString() + "/documents");
            var inProgress = startReviewTask(project, owner, executor);
            var taskPath = project.projectPath() + "/tasks/" + inProgress.get("id").asString();
            var refs = taskPath + "/document-references";
            var submissions = taskPath + "/submissions";
            var version = taskVersion(inProgress);
            var body = referenceInput(version, revisionOne);
            assertError(observer.post(refs, body, key()), 403, "FORBIDDEN");
            assertError(executor.post(refs, body, key()), 403, "FORBIDDEN");
            assertError(owner.post(refs, referenceInput(version, foreign.at("/currentRevision/id").asString()), key()),
                    422, "INVALID_RELATION");

            var projectId = project.projectId();
            var activityBefore = countForProject("activity_event", projectId);
            var receiptBefore = countForProject("command_receipt", projectId);
            var deliveryBefore = countForProject("notification_delivery", projectId);
            var addKey = key();
            deliveryFailure.projectId.set(projectId);
            assertThat(owner.post(refs, body, addKey).status()).isEqualTo(500);
            assertThat(taskVersion(data(owner.get(taskPath), 200))).isEqualTo(version);
            assertThat(countForProject("task_document_reference", projectId)).isZero();
            assertThat(countForProject("activity_event", projectId)).isEqualTo(activityBefore);
            assertThat(countForProject("command_receipt", projectId)).isEqualTo(receiptBefore);
            assertThat(countForProject("notification_delivery", projectId)).isEqualTo(deliveryBefore);

            var added = data(owner.post(refs, body, addKey), 201);
            var reference = added.get("reference");
            assertThat(taskVersion(added.get("task"))).isEqualTo(version + 1);
            assertThat(countForProject("notification_delivery", projectId)).isEqualTo(deliveryBefore + 1);
            var notice = jdbc.queryForObject("""
                    SELECT d.recipient_member_ids FROM notification_delivery d
                    JOIN activity_event e ON e.id = d.event_id
                    WHERE d.project_id = ? AND e.event_type = 'TASK_DOCUMENT_REFERENCE_ADDED'
                    """, String.class, projectId);
            assertThat(json.readTree(notice).get(0).asString()).isEqualTo(project.executorId());
            var replayAdded = owner.post(refs, body, addKey);
            assertThat(data(replayAdded, 201)).isEqualTo(added);
            assertThat(replayAdded.body().get("replayed").asBoolean()).isTrue();
            assertError(owner.post(refs, referenceInput(version + 1, revisionOne), key()), 409, "STATE_CONFLICT");
            assertThat(data(observer.get(refs), 200).get(0)).isEqualTo(reference);

            var latest = data(executor.post(revisionsPath, documentEdit(document, "第二版邀请条件"), key()), 201);
            var revisionTwo = latest.at("/currentRevision/id").asString();
            assertThat(data(observer.get(refs), 200).get(0)).isEqualTo(reference);
            var staleSubmission = executor.post(submissions, submissionInput(version, "旧页面"), key());
            assertError(staleSubmission, 409, "VERSION_CONFLICT");
            var first = data(executor.post(submissions, submissionInput(version + 1, "按第一版提交"), key()), 201);
            assertThat(first.at("/submission/scopeSnapshot/documentReferences/0")).isEqualTo(reference);
            var firstPath = submissions + "/" + first.at("/submission/id").asString();
            var removePath = refs + "/" + reference.get("id").asString();
            var reviewVersion = taskVersion(first.get("task"));
            assertError(owner.write("DELETE", removePath, versionBody(reviewVersion).put("reason", "调整依据"), key()),
                    409, "STATE_CONFLICT");
            var returned = data(owner.post(firstPath + "/return",
                    versionBody(reviewVersion).put("comment", "补充新版要求"), key()), 200);
            var replaceVersion = taskVersion(returned.get("task"));
            var deleteKey = key();
            var removal = versionBody(replaceVersion).put("reason", "确认改用新版");
            var removed = data(owner.write("DELETE", removePath, removal, deleteKey), 200);
            var replayRemoved = owner.write("DELETE", removePath, removal, deleteKey);
            assertThat(data(replayRemoved, 200)).isEqualTo(removed);
            assertThat(replayRemoved.body().get("replayed").asBoolean()).isTrue();
            assertThat(data(observer.get(refs), 200)).isEmpty();
            assertThat(data(observer.get(docs + "/" + document.get("id").asString() + "/tasks?revisionId=" + revisionOne),
                    200).get("total").asInt()).isZero();
            var replaced = data(owner.post(refs, referenceInput(taskVersion(removed.get("task")), revisionTwo), key()), 201);
            var second = data(executor.post(submissions,
                    submissionInput(taskVersion(replaced.get("task")), "按第二版提交"), key()), 201);
            var secondPath = submissions + "/" + second.at("/submission/id").asString();
            var approval = data(owner.post(secondPath + "/approve", versionBody(taskVersion(second.get("task"))), key()), 200);
            assertThat(approval.at("/submission/scopeSnapshot/documentReferences/0/documentRevisionId").asString())
                    .isEqualTo(revisionTwo);
            assertThat(data(observer.get(firstPath), 200).at("/scopeSnapshot/documentReferences/0")).isEqualTo(reference);
            assertThat(data(observer.get(revisionsPath + "/" + revisionOne), 200).get("contentMarkdown").asString())
                    .isEqualTo("第一版邀请条件正文");
        }
    }

    @Test
    void serializesRemovingTaskDocumentReferenceAndSubmittingFromTheSameVersion() throws Exception {
        try (var owner = createAccount(); var executor = createAccount()) {
            var project = reviewProject(owner, executor);
            var revisionId = createRequirement(owner, project.projectPath() + "/documents").at("/currentRevision/id").asString();
            var task = startReviewTask(project, owner, executor);
            var base = project.projectPath() + "/tasks/" + task.get("id").asString();
            var refs = base + "/document-references";
            var added = data(owner.post(refs, referenceInput(taskVersion(task), revisionId), key()), 201);
            var version = taskVersion(added.get("task"));
            var remove = owner.commandRequest("DELETE", refs + "/" + added.at("/reference/id").asString(),
                    versionBody(version).put("reason", "旧依据撤下"), key());
            var submit = executor.commandRequest("POST", base + "/submissions", submissionInput(version, "邀请材料"), key());
            var results = race(() -> owner.send(remove), () -> executor.send(submit));
            if (results.get(0).status() == 200) {
                assertError(results.get(1), 409, "VERSION_CONFLICT");
                assertThat(data(owner.get(refs), 200)).isEmpty();
                var retry = data(executor.post(base + "/submissions", submissionInput(version + 1, "核对后的材料"), key()), 201);
                assertThat(retry.at("/submission/scopeSnapshot/documentReferences")).isEmpty();
            } else {
                assertError(results.get(0), 409, "VERSION_CONFLICT");
                var submitted = data(results.get(1), 201);
                assertThat(submitted.at("/submission/scopeSnapshot/documentReferences/0")).isEqualTo(added.get("reference"));
                assertThat(data(owner.get(refs), 200).get(0)).isEqualTo(added.get("reference"));
            }
            assertThat(countForProject("task_submission", project.projectId())).isEqualTo(1);
        }
    }

    @Test
    void discussesPendingDeliveryAndKeepsItsTaskVersionAndSubmissionSnapshot() throws Exception {
        try (var owner = createAccount(); var executor = createAccount(); var observer = createAccount();
                var outside = createAccount()) {
            var project = reviewProject(owner, executor);
            addProjectMember(owner, project.workspacePath(), project.projectPath(), observer, "OBSERVER");
            data(owner.post(project.workspacePath() + "/members", json.createObjectNode()
                    .put("loginName", outside.login()).put("role", "MEMBER"), key()), 201);
            var comments = project.projectPath() + "/comments";
            var task = startReviewTask(project, owner, executor);
            var taskId = task.get("id").asString();
            var taskPath = project.projectPath() + "/tasks/" + taskId;
            var document = createRequirement(owner, project.projectPath() + "/documents");
            var referenced = data(owner.post(taskPath + "/document-references",
                    referenceInput(taskVersion(task), document.at("/currentRevision/id").asString()), key()), 201);
            var pending = data(executor.post(taskPath + "/submissions",
                    submissionInput(taskVersion(referenced.get("task")), "按固定依据提交"), key()), 201);
            var submissionPath = taskPath + "/submissions/" + pending.at("/submission/id").asString();

            var query = comments + "?taskId=" + taskId;
            assertThat(data(observer.get(query), 200).get("total").asInt()).isZero();
            var initial = "    两组记录都通过了吗？\n\n";
            var question = json.createObjectNode().put("taskId", taskId).put("contentMarkdown", initial);
            assertError(observer.post(comments, question, key()), 403, "FORBIDDEN");
            assertError(outside.get(query), 404, "NOT_FOUND");
            var questionKey = key();
            var first = data(owner.post(comments, question, questionKey), 201);
            var commentId = first.get("id").asString();
            var commentPath = comments + "/" + commentId;
            var revisions = commentPath + "/revisions";
            var firstRevision = first.get("revisionId").asString();
            assertThat(first.get("authorMemberId").asString()).isEqualTo(project.ownerId());
            assertThat(first.get("version").asInt()).isEqualTo(1);
            assertThat(first.get("contentMarkdown").asString()).isEqualTo(initial);
            assertError(outside.get(commentPath), 404, "NOT_FOUND");
            assertError(outside.get(revisions), 404, "NOT_FOUND");
            assertError(outside.get(revisions + "/" + firstRevision), 404, "NOT_FOUND");

            var another = newReadyTask(owner, project.projectPath());
            var replyBody = question.deepCopy().put("parentCommentId", commentId).put("contentMarkdown", "两组均通过");
            assertError(executor.post(comments, replyBody.deepCopy().put("taskId", another.get("id").asString()), key()),
                    422, "INVALID_RELATION");
            assertError(observer.post(comments, replyBody, key()), 403, "FORBIDDEN");
            var reply = data(executor.post(comments, replyBody, key()), 201);
            assertThat(reply.get("parentCommentId").asString()).isEqualTo(commentId);
            assertThat(reply.get("authorMemberId").asString()).isEqualTo(project.executorId());
            var page = data(observer.get(query + "&pageSize=1"), 200);
            assertThat(page.get("total").asInt()).isEqualTo(2);
            assertThat(page.at("/items/0")).isEqualTo(reply);
            assertThat(data(observer.get(query + "&pageSize=1&page=2"), 200).at("/items/0")).isEqualTo(first);

            var edit = versionBody(1).put("baseRevisionId", firstRevision).put("contentMarkdown", "补充确认条件");
            assertError(observer.post(revisions, edit, key()), 403, "FORBIDDEN");
            assertError(executor.post(revisions, edit, key()), 403, "FORBIDDEN");
            var leftKey = key();
            var rightKey = key();
            var competingEdit = edit.deepCopy().put("contentMarkdown", "补充验收记录");
            var left = owner.commandRequest("POST", revisions, edit, leftKey);
            var right = owner.commandRequest("POST", revisions, competingEdit, rightKey);
            var results = race(() -> owner.send(left), () -> owner.send(right));
            assertThat(results).extracting(Response::status).containsExactlyInAnyOrder(201, 409);
            var leftWon = results.get(0).status() == 201;
            var winner = data(results.get(leftWon ? 0 : 1), 201);
            var loser = results.get(leftWon ? 1 : 0);
            assertError(loser, 409, "VERSION_CONFLICT");
            assertThat(loser.body().at("/error/details/resourceType").asString()).isEqualTo("COMMENT");
            assertThat(loser.body().at("/error/details/currentVersion").asInt()).isEqualTo(2);
            assertError(owner.post(revisions, edit.deepCopy().put("expectedVersion", 2), key()), 409, "VERSION_CONFLICT");
            var repeatedEdit = owner.post(revisions, leftWon ? edit : competingEdit, leftWon ? leftKey : rightKey);
            assertThat(data(repeatedEdit, 201)).isEqualTo(winner);
            assertThat(repeatedEdit.body().get("replayed").asBoolean()).isTrue();
            var repeatedQuestion = owner.post(comments, question, questionKey);
            assertThat(data(repeatedQuestion, 201)).isEqualTo(first);
            assertThat(repeatedQuestion.body().get("replayed").asBoolean()).isTrue();
            assertThat(data(owner.get("/commands/" + questionKey), 200).get("result")).isEqualTo(first);

            assertThat(data(observer.get(commentPath), 200)).isEqualTo(winner);
            var history = data(observer.get(revisions + "?pageSize=1"), 200);
            assertThat(history.get("total").asInt()).isEqualTo(2);
            assertThat(history.at("/items/0/id").asString()).isEqualTo(winner.get("revisionId").asString());
            assertThat(data(observer.get(revisions + "?pageSize=1&page=2"), 200).at("/items/0/id").asString())
                    .isEqualTo(firstRevision);
            var original = data(observer.get(revisions + "/" + firstRevision), 200);
            assertThat(original.get("contentMarkdown").asString()).isEqualTo(initial);
            assertError(observer.get(revisions + "/" + reply.get("revisionId").asString()), 404, "NOT_FOUND");
            assertThat(countForProject("discussion_comment", project.projectId())).isEqualTo(2);
            assertThat(countForProject("comment_revision", project.projectId())).isEqualTo(3);
            assertThat(jdbc.queryForObject("""
                    SELECT COUNT(*) FROM activity_event WHERE project_id = ? AND entity_type = 'COMMENT'
                    """, Integer.class, project.projectId())).isEqualTo(3);

            assertThat(data(owner.get(taskPath), 200).get("version")).isEqualTo(pending.at("/task/version"));
            assertThat(data(owner.get(submissionPath), 200)).isEqualTo(pending.get("submission"));
            var approved = data(owner.post(submissionPath + "/approve",
                    versionBody(taskVersion(pending.get("task"))), key()), 200);
            assertThat(approved.at("/task/status").asString()).isEqualTo("DONE");
        }
    }

    @Test
    void commentPageAndTotalShareASnapshotWhenAnotherMemberReplies() throws Exception {
        try (var owner = createAccount(); var executor = createAccount()) {
            var project = reviewProject(owner, executor);
            var task = newReadyTask(owner, project.projectPath());
            var comments = project.projectPath() + "/comments";
            var parent = data(owner.post(comments, json.createObjectNode().put("taskId", taskId(task))
                    .put("contentMarkdown", "请核对验收范围"), key()), 201);
            var reply = executor.commandRequest("POST", comments, json.createObjectNode().put("taskId", taskId(task))
                    .put("parentCommentId", parent.get("id").asString()).put("contentMarkdown", "已核对"), key());
            var thread = comments + "?taskId=" + taskId(task);

            var page = data(readPageAcrossWrite("TaskCommentMapper.list", () -> owner.get(thread),
                    () -> executor.send(reply)), 200);
            assertThat(page.at("/items/0/id")).isEqualTo(parent.get("id"));
            assertThat(page.get("total").asInt()).isEqualTo(1);
            var refreshed = data(owner.get(thread), 200);
            assertThat(refreshed.get("items")).hasSize(2);
            assertThat(refreshed.get("total").asInt()).isEqualTo(2);
            assertThat(refreshed.at("/items/0/parentCommentId")).isEqualTo(parent.get("id"));
        }
    }

    @Test
    void handoverActivityPageAndTotalShareASnapshotDuringCancellation() throws Exception {
        try (var owner = createAccount(); var executor = createAccount(); var outsider = createAccount()) {
            var project = reviewProject(owner, executor);
            var tasks = project.projectPath() + "/tasks";
            var target = data(owner.post(tasks, draftInput("验证活动来源"), key()), 201);
            data(owner.post(tasks, draftInput("同项目另一任务"), key()), 201);
            var task = taskPath(project, target);
            var activities = task + "/handover-activities";
            assertError(outsider.get(activities), 404, "NOT_FOUND");
            var cancel = owner.commandRequest("POST", task + "/cancel", versionBody(taskVersion(target))
                    .put("reason", "本期取消"), key());

            var page = data(readPageAcrossWrite("AiMapper.handoverActivities", () -> executor.get(activities),
                    () -> owner.send(cancel)), 200);
            assertThat(page.get("items")).hasSize(1);
            assertThat(page.get("total").asInt()).isEqualTo(1);
            assertThat(page.at("/items/0/eventType").asString()).isEqualTo("TASK_CREATED");
            var refreshed = data(executor.get(activities + "?pageSize=1"), 200);
            assertThat(refreshed.get("total").asInt()).isEqualTo(2);
            assertThat(refreshed.at("/items/0/eventType").asString()).isEqualTo("TASK_CANCELLED");
            var second = data(executor.get(activities + "?pageSize=1&page=2"), 200);
            assertThat(second.at("/items/0/id")).isEqualTo(page.at("/items/0/id"));
        }
    }

    @Test
    void requiresCurrentWriteAccessForNewCommentsAndRevisions() throws Exception {
        try (var owner = createAccount(); var author = createAccount()) {
            var project = reviewProject(owner, author);
            var task = newReadyTask(owner, project.projectPath());
            var comments = project.projectPath() + "/comments";
            var input = json.createObjectNode().put("taskId", task.get("id").asString()).put("contentMarkdown", "原留言");
            var firstKey = key();
            var first = data(author.post(comments, input, firstKey), 201);
            var commentPath = comments + "/" + first.get("id").asString();
            var revisions = commentPath + "/revisions";
            var edit = versionBody(1).put("baseRevisionId", first.get("revisionId").asString())
                    .put("contentMarkdown", "更新留言");

            var memberPath = project.projectPath() + "/members/" + project.executorId();
            data(owner.write("PATCH", memberPath, versionBody(1).put("role", "OBSERVER").put("reason", "转为只读"), key()), 200);
            assertThat(data(author.get(commentPath), 200)).isEqualTo(first);
            assertError(author.post(revisions, edit, key()), 403, "FORBIDDEN");
            assertThat(data(author.post(comments, input, firstKey), 201)).isEqualTo(first);
            data(owner.write("PATCH", memberPath, versionBody(2).put("role", "CONTRIBUTOR").put("reason", "恢复协作"), key()), 200);

            jdbc.update("UPDATE project SET status = 'ARCHIVED', archived_at = CURRENT_TIMESTAMP(3) WHERE id = ?",
                    project.projectId());
            assertError(author.post(comments, input, key()), 409, "STATE_CONFLICT");
            assertError(author.post(revisions, edit, key()), 409, "STATE_CONFLICT");
            assertThat(data(author.get(commentPath), 200)).isEqualTo(first);
            assertThat(data(author.post(comments, input, firstKey), 201)).isEqualTo(first);
        }
    }

    @Test
    void deliversAfterRollbackAndRecoversAnExpiredLeaseWithoutDuplicatingAReadNotification() throws Exception {
        try (var owner = createAccount(); var executor = createAccount()) {
            var project = reviewProject(owner, executor);
            var active = startReviewTask(project, owner, executor);
            var taskId = active.get("id").asString();
            var taskPath = project.projectPath() + "/tasks/" + taskId;
            var pending = data(executor.post(taskPath + "/submissions",
                    submissionInput(taskVersion(active), "测试投递重试"), key()), 201);
            var submissionPath = taskPath + "/submissions/" + pending.at("/submission/id").asString();
            var inbox = "/me/notifications";
            var deliveryId = latestDelivery(project.projectId());
            makeDeliveryDue(deliveryId);
            var beforeFailure = jdbc.queryForObject("SELECT CURRENT_TIMESTAMP(3)", LocalDateTime.class);
            deliveryFailure.deliveryId.set(deliveryId);

            assertThat(notificationWorker.deliverNext()).isTrue();
            var failure = jdbc.queryForMap("""
                    SELECT status, attempts, next_attempt_at, lease_until, last_error FROM notification_delivery WHERE id = ?
                    """, deliveryId);
            assertThat(failure).containsEntry("status", "PENDING").containsEntry("attempts", 1)
                    .containsEntry("lease_until", null);
            assertThat(failure.get("last_error")).isInstanceOf(String.class);
            assertThat(jdbc.queryForObject("SELECT next_attempt_at FROM notification_delivery WHERE id = ?",
                    LocalDateTime.class, deliveryId)).isAfterOrEqualTo(beforeFailure.plusSeconds(1));
            assertThat(countForProject("notification", project.projectId())).isZero();
            assertThat(data(owner.get(submissionPath), 200)).isEqualTo(pending.get("submission"));

            makeDeliveryDue(deliveryId);
            assertThat(notificationWorker.deliverNext()).isTrue();
            assertThat(jdbc.queryForMap("SELECT status, attempts, last_error FROM notification_delivery WHERE id = ?",
                    deliveryId)).containsEntry("status", "DONE").containsEntry("attempts", 2).containsEntry("last_error", null);
            var first = data(owner.get(inbox + "?unreadOnly=true"), 200).at("/items/0");
            assertThat(first.get("kind").asString()).isEqualTo("SUBMISSION_CREATED");
            assertThat(first.get("taskId").asString()).isEqualTo(taskId);
            assertThat(first.get("taskTitle")).isEqualTo(active.get("title"));
            assertThat(first.get("projectId").asString()).isEqualTo(Long.toString(project.projectId()));
            assertThat(data(executor.get(inbox), 200).get("total").asInt()).isZero();
            var mark = inbox + "/" + first.get("id").asString() + "/read";
            var body = json.createObjectNode();
            assertError(executor.write("PUT", mark, body, null), 404, "NOT_FOUND");
            var read = data(owner.write("PUT", mark, body, null), 200);
            assertThat(read.get("readAt").asString()).isNotBlank();
            assertThat(data(owner.write("PUT", mark, body, null), 200)).isEqualTo(read);
            assertThat(data(owner.get(inbox + "?unreadOnly=true"), 200).get("total").asInt()).isZero();

            jdbc.update("UPDATE notification_delivery SET status = 'RUNNING', lease_until = '2000-01-01' WHERE id = ?",
                    deliveryId);
            assertThat(notificationWorker.deliverNext()).isTrue();
            assertThat(jdbc.queryForMap("SELECT status, attempts, lease_until FROM notification_delivery WHERE id = ?",
                    deliveryId)).containsEntry("status", "DONE").containsEntry("attempts", 3).containsEntry("lease_until", null);
            var replayed = data(owner.get(inbox), 200);
            assertThat(replayed.get("total").asInt()).isEqualTo(1);
            assertThat(replayed.at("/items/0/id")).isEqualTo(read.get("id"));
            assertThat(replayed.at("/items/0/readAt")).isEqualTo(read.get("readAt"));
        }
    }

    @Test
    void concurrentNotificationWorkersClaimDifferentDeliveriesInTheSameProject() throws Exception {
        try (var owner = createAccount(); var executor = createAccount()) {
            var project = reviewProject(owner, executor);
            completeReview(owner, executor, project);
            var first = latestDelivery(project.projectId());
            completeReview(owner, executor, project);
            var second = latestDelivery(project.projectId());
            makeDeliveryDue(first);
            makeDeliveryDue(second);

            var delivered = runWithFirstProjectLock(project.projectId(), notificationWorker::deliverNext,
                    notificationWorker::deliverNext);
            assertThat(delivered).containsExactly(true, true);
            assertThat(jdbc.queryForObject("""
                    SELECT COUNT(*) FROM notification_delivery
                    WHERE id IN (?, ?) AND status = 'DONE' AND attempts = 1 AND lease_until IS NULL
                    """, Integer.class, first, second)).isEqualTo(2);
            var inbox = data(executor.get("/me/notifications?unreadOnly=true"), 200);
            assertThat(inbox.get("total").asInt()).isEqualTo(2);
            assertThat(inbox.get("items").valueStream().map(notice -> notice.get("taskId").asString())).doesNotHaveDuplicates();
        }
    }

    @Test
    void aBlockedProjectWaitsOnlyOncePerPollWhileAnotherProjectDelivers() throws Exception {
        try (var owner = createAccount(); var executor = createAccount()) {
            var blocked = reviewProject(owner, executor);
            var available = reviewProject(owner, executor);
            completeReview(owner, executor, blocked);
            long first = latestDelivery(blocked.projectId());
            completeReview(owner, executor, blocked);
            long second = latestDelivery(blocked.projectId());
            completeReview(owner, executor, available);
            long other = latestDelivery(available.projectId());
            for (long id : List.of(first, second, other)) {
                makeDeliveryDue(id);
            }

            try (var blocker = dataSource.getConnection();
                    var lock = blocker.prepareStatement("SELECT id FROM project WHERE id = ? FOR UPDATE")) {
                blocker.setAutoCommit(false);
                lock.setLong(1, blocked.projectId());
                try (var rows = lock.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                }
                assertThat(notificationWorker.deliverBatch(2)).isTrue();
                assertThat(jdbc.queryForMap("SELECT status, attempts FROM notification_delivery WHERE id = ?", other))
                        .containsEntry("status", "DONE").containsEntry("attempts", 1);
                assertThat(jdbc.queryForMap("SELECT status, attempts FROM notification_delivery WHERE id = ?", second))
                        .containsEntry("status", "PENDING").containsEntry("attempts", 0);
                blocker.rollback();
            }

            makeDeliveryDue(first);
            assertThat(notificationWorker.deliverBatch(2)).isTrue();
            assertThat(jdbc.queryForObject("""
                    SELECT COUNT(*) FROM notification_delivery d JOIN notification n ON n.event_id = d.event_id
                    WHERE d.id IN (?, ?, ?) AND d.status = 'DONE' AND d.lease_until IS NULL
                    """, Integer.class, first, second, other)).isEqualTo(3);
        }
    }

    @Test
    void taskListAndTotalShareASnapshotWhenATaskMovesToAnotherColumn() throws Exception {
        try (var owner = createAccount(); var executor = createAccount()) {
            var project = reviewProject(owner, executor);
            var task = startReviewTask(project, owner, executor);
            var path = project.projectPath() + "/tasks?status=IN_PROGRESS";
            var cancel = owner.commandRequest("POST", taskPath(project, task) + "/cancel",
                    versionBody(taskVersion(task)).put("reason", "停止交付"), key());

            var page = data(readPageAcrossWrite("TaskMapper.list", () -> owner.get(path), () -> owner.send(cancel)), 200);
            assertThat(page.at("/items/0/id")).isEqualTo(task.get("id"));
            assertThat(page.get("total").asInt()).isEqualTo(1);
            var refreshed = data(owner.get(path), 200);
            assertThat(refreshed.get("items")).isEmpty();
            assertThat(refreshed.get("total").asInt()).isZero();
        }
    }

    @Test
    void unreadNotificationsAndTotalShareASnapshotWhenAnotherWindowMarksRead() throws Exception {
        try (var owner = createAccount(); var executor = createAccount()) {
            var project = reviewProject(owner, executor);
            completeReview(owner, executor, project);
            makeDeliveryDue(latestDelivery(project.projectId()));
            assertThat(notificationWorker.deliverNext()).isTrue();
            var path = "/me/notifications?unreadOnly=true";
            var noticeId = data(executor.get(path), 200).at("/items/0/id").asString();
            var markRead = executor.commandRequest("PUT", "/me/notifications/" + noticeId + "/read",
                    json.createObjectNode(), null);

            var page = data(readPageAcrossWrite("NotificationMapper.list", () -> executor.get(path),
                    () -> executor.send(markRead)), 200);
            assertThat(page.at("/items/0/id").asString()).isEqualTo(noticeId);
            assertThat(page.get("total").asInt()).isEqualTo(1);
            var refreshed = data(executor.get(path), 200);
            assertThat(refreshed.get("items")).isEmpty();
            assertThat(refreshed.get("total").asInt()).isZero();
        }
    }

    @Test
    void workspacePageAndTotalShareASnapshotWhenAnotherWindowCreatesASpace() throws Exception {
        try (var owner = createAccount()) {
            var path = "/workspaces";
            var initial = data(owner.post(path, json.createObjectNode().put("name", "原工作空间"), key()), 201);
            var create = owner.commandRequest("POST", path, json.createObjectNode().put("name", "新工作空间"), key());

            var page = data(readPageAcrossWrite("DirectoryMapper.workspaces", () -> owner.get(path),
                    () -> owner.send(create)), 200);
            assertThat(page.at("/items/0/id")).isEqualTo(initial.get("id"));
            assertThat(page.get("total").asInt()).isEqualTo(1);
            var refreshed = data(owner.get(path), 200);
            assertThat(refreshed.get("items").size()).isEqualTo(2);
            assertThat(refreshed.get("total").asInt()).isEqualTo(2);
        }
    }

    @Test
    void documentHistoryAndTotalShareASnapshotWhenAnotherWindowSavesARevision() throws Exception {
        try (var owner = createAccount(); var editor = createAccount()) {
            var project = reviewProject(owner, editor);
            var documents = project.projectPath() + "/documents";
            var document = createRequirement(owner, documents);
            var path = documents + "/" + document.get("id").asString() + "/revisions";
            var append = editor.commandRequest("POST", path, documentEdit(document, "并发发布需求修订"), key());

            var page = data(readPageAcrossWrite("DocumentMapper.history", () -> owner.get(path),
                    () -> editor.send(append)), 200);
            assertThat(page.at("/items/0/id")).isEqualTo(document.at("/currentRevision/id"));
            assertThat(page.get("total").asInt()).isEqualTo(1);
            var refreshed = data(owner.get(path), 200);
            assertThat(refreshed.get("items").size()).isEqualTo(2);
            assertThat(refreshed.get("total").asInt()).isEqualTo(2);
        }
    }

    private Response readPageAcrossWrite(String statement, Callable<Response> read, Callable<Response> write)
            throws Exception {
        var paused = new PageRead(statement, new CountDownLatch(1), new CountDownLatch(1));
        pageRead.paused = paused;
        try (var clients = Executors.newVirtualThreadPerTaskExecutor()) {
            var result = clients.submit(read);
            try {
                assertThat(paused.read().await(5, TimeUnit.SECONDS)).isTrue();
                var written = write.call();
                assertThat(written.status()).as("body: %s", written.body()).isIn(200, 201);
            } finally {
                paused.resume().countDown();
            }
            return result.get(5, TimeUnit.SECONDS);
        } finally {
            pageRead.paused = null;
        }
    }

    @Test
    void hidesDeliveredNotificationsAndSkipsPendingOnesAfterRevocation() throws Exception {
        try (var owner = createAccount(); var executor = createAccount()) {
            var project = reviewProject(owner, executor);
            completeReview(owner, executor, project);
            var delivered = latestDelivery(project.projectId());
            makeDeliveryDue(delivered);
            assertThat(notificationWorker.deliverNext()).isTrue();
            var inbox = "/me/notifications";
            var before = data(executor.get(inbox), 200);
            assertThat(before.get("total").asInt()).isEqualTo(1);
            var mark = inbox + "/" + before.at("/items/0/id").asString() + "/read";

            completeReview(owner, executor, project);
            var pending = latestDelivery(project.projectId());
            var memberPath = project.projectPath() + "/members/" + project.executorId();
            data(owner.post(memberPath + "/remove", versionBody(1).put("reason", "离开项目").put("mode", "REVOKE_NOW"), key()), 200);
            data(executor.get("/me"), 200);
            assertThat(data(executor.get(inbox), 200).get("total").asInt()).isZero();
            assertError(executor.write("PUT", mark, json.createObjectNode(), null), 404, "NOT_FOUND");
            makeDeliveryDue(pending);
            assertThat(notificationWorker.deliverNext()).isTrue();
            assertThat(jdbc.queryForObject("SELECT status FROM notification_delivery WHERE id = ?", String.class, pending))
                    .isEqualTo("DONE");
            assertThat(countForProject("notification", project.projectId())).isEqualTo(1);
        }
    }

    @Test
    void createsOneLevelOfChildrenUnderTheParentVersionAndScopePermission() throws Exception {
        try (var owner = createAccount(); var creator = createAccount(); var observer = createAccount();
                var outside = createAccount()) {
            var project = reviewProject(owner, creator);
            addProjectMember(owner, project.workspacePath(), project.projectPath(), observer, "OBSERVER");
            data(owner.post(project.workspacePath() + "/members",
                    json.createObjectNode().put("loginName", outside.login()).put("role", "MEMBER"), key()), 201);
            var listPath = project.projectPath() + "/tasks";
            var parent = data(creator.post(listPath, draftInput("父任务"), key()), 201);
            var filtered = listPath + "?parentTaskId=" + taskId(parent);
            var request = childInput(parent, "直接子任务");

            assertError(outside.get(filtered), 404, "NOT_FOUND");
            assertError(observer.post(listPath, request, key()), 403, "FORBIDDEN");
            assertError(creator.post(listPath, draftInput("缺少父任务版本").put("parentTaskId", taskId(parent)), key()),
                    400, "INVALID_REQUEST");
            var other = newReadyTask(owner, project.projectPath());
            assertError(creator.post(listPath, childInput(other, "无父任务范围权限"), key()), 403, "FORBIDDEN");
            var foreignProject = data(owner.post(project.workspacePath() + "/projects",
                    json.createObjectNode().put("name", "其他交付").put("goal", "校验父任务范围"), key()), 201);
            var foreign = newReadyTask(owner, "/projects/" + foreignProject.get("id").asString());
            assertError(owner.post(listPath, childInput(foreign, "跨项目父任务"), key()), 422, "INVALID_RELATION");
            assertThat(data(observer.get(filtered), 200).get("total").asInt()).isZero();

            var createKey = key();
            var child = data(creator.post(listPath, request, createKey), 201);
            assertThat(child.get("parentTaskId").asString()).isEqualTo(taskId(parent));
            assertThat(child.get("status").asString()).isEqualTo("DRAFT");
            assertThat(child.get("allowedActions").toString()).doesNotContain("ADD_CHILD");
            var replay = creator.post(listPath, request, createKey);
            assertThat(data(replay, 201)).isEqualTo(child);
            assertThat(replay.body().get("replayed").asBoolean()).isTrue();
            assertError(owner.post(listPath, request, key()), 409, "VERSION_CONFLICT");
            assertError(owner.post(listPath, childInput(child, "非法第三级"), key()), 422, "INVALID_RELATION");
            var latestParent = data(creator.get(taskPath(project, parent)), 200);
            assertThat(taskVersion(latestParent)).isEqualTo(taskVersion(parent) + 1);
            var children = data(observer.get(filtered), 200);
            assertThat(children.get("total").asInt()).isEqualTo(1);
            assertThat(children.at("/items/0/id").asString()).isEqualTo(taskId(child));
            assertThat(children.at("/items/0/parentTaskId").asString()).isEqualTo(taskId(parent));
            var activity = activityForKey(createKey, "TASK_CREATED");
            assertThat(activity.get("parentTaskId").asString()).isEqualTo(taskId(parent));
            assertThat(activity.get("parentVersion").asInt()).isEqualTo(taskVersion(latestParent));
        }
    }

    @Test
    void maintainsDirectedPrerequisitesWithBothVersionsAndRejectsInvalidCombinedGraphs() throws Exception {
        try (var owner = createAccount(); var creator = createAccount(); var observer = createAccount();
                var outside = createAccount()) {
            var project = reviewProject(owner, creator);
            addProjectMember(owner, project.workspacePath(), project.projectPath(), observer, "OBSERVER");
            data(owner.post(project.workspacePath() + "/members",
                    json.createObjectNode().put("loginName", outside.login()).put("role", "MEMBER"), key()), 201);
            var listPath = project.projectPath() + "/tasks";
            var a = data(owner.post(listPath, draftInput("前置 A"), key()), 201);
            var b = data(creator.post(listPath, draftInput("后续 B"), key()), 201);
            var c = data(owner.post(listPath, draftInput("后续 C"), key()), 201);
            var relationsA = taskPath(project, a) + "/relations";
            var relationsB = taskPath(project, b) + "/relations";
            var relationsC = taskPath(project, c) + "/relations";
            var request = relationInput(a, b, "OUTGOING");
            assertError(outside.get(relationsA), 404, "NOT_FOUND");
            assertError(observer.post(relationsA, request, key()), 403, "FORBIDDEN");
            assertError(creator.post(relationsB, relationInput(b, a, "OUTGOING"), key()), 403, "FORBIDDEN");
            assertError(owner.post(relationsA, relationInput(a, a, "INCOMING"), key()), 422, "INVALID_RELATION");
            var foreignProject = data(owner.post(project.workspacePath() + "/projects",
                    json.createObjectNode().put("name", "外部项目").put("goal", "校验依赖范围"), key()), 201);
            var foreign = newReadyTask(owner, "/projects/" + foreignProject.get("id").asString());
            assertError(owner.post(relationsA, relationInput(a, foreign, "OUTGOING"), key()), 422, "INVALID_RELATION");

            var addKey = key();
            var added = data(creator.post(relationsA, request, addKey), 201);
            var actualA = added.get("task");
            var actualB = added.get("otherTask");
            var relation = added.get("relation");
            var relationId = relation.get("id").asString();
            assertThat(relation.get("fromTaskId").asString()).isEqualTo(taskId(a));
            assertThat(relation.get("toTaskId").asString()).isEqualTo(taskId(b));
            assertThat(taskVersion(actualA)).isEqualTo(taskVersion(a) + 1);
            assertThat(taskVersion(actualB)).isEqualTo(taskVersion(b) + 1);
            assertThat(data(observer.get(relationsA), 200).get(0)).isEqualTo(relation);
            assertThat(data(observer.get(relationsB), 200).get(0)).isEqualTo(relation);
            var replay = creator.post(relationsA, request, addKey);
            assertThat(data(replay, 201)).isEqualTo(added);
            assertThat(replay.body().get("replayed").asBoolean()).isTrue();
            var activity = activityForKey(addKey, "TASK_RELATION_ADDED");
            assertThat(activity.get("fromTaskId")).isEqualTo(relation.get("fromTaskId"));
            assertThat(activity.get("toTaskId")).isEqualTo(relation.get("toTaskId"));
            assertThat(activity.get("relationId").asString()).isEqualTo(relationId);
            assertError(owner.post(relationsB, relationInput(actualB, a, "INCOMING"), key()), 409, "VERSION_CONFLICT");
            assertError(owner.post(relationsB, relationInput(actualB, actualA, "INCOMING"), key()), 422, "INVALID_RELATION");
            assertError(owner.post(relationsB, relationInput(actualB, actualA, "OUTGOING"), key()), 422, "INVALID_RELATION");

            var next = data(owner.post(relationsB, relationInput(actualB, c, "OUTGOING"), key()), 201);
            var currentB = next.get("task");
            var currentC = next.get("otherTask");
            assertError(owner.post(relationsC, relationInput(currentC, actualA, "OUTGOING"), key()), 422, "INVALID_RELATION");
            var child = data(owner.post(listPath, childInput(currentC, "C 的子任务"), key()), 201);
            var latestC = data(owner.get(taskPath(project, c)), 200);
            assertError(owner.post(relationsC, relationInput(latestC, child, "OUTGOING"), key()), 422, "INVALID_RELATION");
            var d = data(owner.post(listPath, draftInput("后续 D"), key()), 201);
            var extended = data(owner.post(relationsC, relationInput(latestC, d, "OUTGOING"), key()), 201);
            assertError(owner.post(taskPath(project, child) + "/relations",
                    relationInput(child, extended.get("otherTask"), "INCOMING"), key()), 422, "INVALID_RELATION");
            assertThat(countForProject("task_relation", project.projectId())).isEqualTo(3);
            assertThatThrownBy(() -> insertRelation(project, taskId(a), taskId(b)))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThatThrownBy(() -> insertRelation(project, taskId(a), taskId(foreign)))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThatThrownBy(() -> insertRelation(project, taskId(foreign), taskId(a)))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThatThrownBy(() -> insertRelation(project, taskId(a), taskId(a)))
                    .hasRootCauseInstanceOf(SQLException.class)
                    .hasMessageContaining("chk_task_relation_endpoints");

            var removal = removeRelationInput(actualA, currentB);
            assertError(observer.write("DELETE", relationsA + "/" + relationId, removal, key()), 403, "FORBIDDEN");
            assertError(owner.write("DELETE", relationsC + "/" + relationId,
                    removeRelationInput(latestC, currentB), key()), 404, "NOT_FOUND");
            assertError(owner.write("DELETE", relationsA + "/" + relationId,
                    removeRelationInput(actualA, actualB), key()), 409, "VERSION_CONFLICT");
            var removeKey = key();
            var removed = data(creator.write("DELETE", relationsA + "/" + relationId, removal, removeKey), 200);
            assertThat(taskVersion(removed.get("task"))).isEqualTo(taskVersion(actualA) + 1);
            assertThat(taskVersion(removed.get("otherTask"))).isEqualTo(taskVersion(currentB) + 1);
            var replayRemoval = creator.write("DELETE", relationsA + "/" + relationId, removal, removeKey);
            assertThat(data(replayRemoval, 200)).isEqualTo(removed);
            assertThat(replayRemoval.body().get("replayed").asBoolean()).isTrue();
            assertThat(activityForKey(removeKey, "TASK_RELATION_REMOVED").get("relationId").asString()).isEqualTo(relationId);
            assertThat(data(observer.get(relationsA), 200)).isEmpty();
            assertThat(countForProject("task_relation", project.projectId())).isEqualTo(2);
        }
    }

    @Test
    void checksLiveChildrenAndPrerequisitesAgainBeforeApprovalAndKeepsTheSnapshot() throws Exception {
        try (var owner = createAccount(); var executor = createAccount(); var observer = createAccount()) {
            var project = reviewProject(owner, executor);
            addProjectMember(owner, project.workspacePath(), project.projectPath(), observer, "OBSERVER");
            var parent = startReviewTask(project, owner, executor);
            var path = taskPath(project, parent);
            var child = data(owner.post(project.projectPath() + "/tasks", childInput(parent, "细分验收"), key()), 201);
            var predecessor = startReviewTask(project, owner, executor);
            var afterChild = data(owner.get(path), 200);
            var predecessorPath = taskPath(project, predecessor);
            var relation = data(owner.post(path + "/relations", relationInput(afterChild, predecessor, "INCOMING"), key()), 201);
            var version = taskVersion(relation.get("task"));
            var blocked = executor.post(path + "/submissions", submissionInput(version, "父任务材料"), key());
            var violations = violations(blocked);
            assertThat(violations.size()).isEqualTo(2);
            assertViolation(violations.get(0), "CHILD_INCOMPLETE", child);
            assertViolation(violations.get(1), "PREDECESSOR_OPEN", predecessor);
            assertThat(countForProject("task_submission", project.projectId())).isZero();

            var activeChild = startTask(project, owner, executor, child);
            var doneChild = approveTask(project, owner, executor, activeChild);
            var onlyPredecessor = violations(executor.post(path + "/submissions", submissionInput(version, "父任务材料"), key()));
            assertThat(onlyPredecessor.size()).isEqualTo(1);
            assertViolation(onlyPredecessor.get(0), "PREDECESSOR_OPEN", predecessor);
            var donePredecessor = approveTask(project, owner, executor, relation.get("otherTask"));
            var stillActive = data(owner.get(path), 200);
            assertThat(stillActive.get("status").asString()).isEqualTo("IN_PROGRESS");
            assertThat(taskVersion(stillActive)).isEqualTo(version);

            var next = data(owner.post(project.projectPath() + "/tasks", draftInput("其他后续"), key()), 201);
            var usingDonePrerequisite = data(owner.post(taskPath(project, next) + "/relations",
                    relationInput(next, donePredecessor, "INCOMING"), key()), 201).get("task");
            var pending = data(executor.post(path + "/submissions", submissionInput(version, "父任务独立交付"), key()), 201);
            var scope = pending.at("/submission/scopeSnapshot");
            assertThat(scope.get("childTasks").size()).isEqualTo(1);
            assertThat(scope.at("/childTasks/0/id").asString()).isEqualTo(taskId(doneChild));
            assertThat(scope.at("/childTasks/0/status").asString()).isEqualTo("DONE");
            assertThat(scope.get("predecessors").size()).isEqualTo(1);
            assertThat(scope.at("/predecessors/0/id").asString()).isEqualTo(taskId(donePredecessor));
            assertThat(scope.at("/predecessors/0/status").asString()).isEqualTo("DONE");
            var pendingTask = pending.get("task");
            var reviewedVersion = taskVersion(pendingTask);
            var submissionId = pending.at("/submission/id").asString();
            var submissionPath = path + "/submissions/" + submissionId;
            assertError(owner.post(project.projectPath() + "/tasks", childInput(pendingTask, "待确认新增子项"), key()),
                    409, "STATE_CONFLICT");
            assertError(owner.post(path + "/relations", relationInput(pendingTask, usingDonePrerequisite, "OUTGOING"), key()),
                    409, "STATE_CONFLICT");
            var predecessorNow = data(owner.get(predecessorPath), 200);
            assertError(owner.write("DELETE", predecessorPath + "/relations/" + relation.at("/relation/id").asString(),
                    removeRelationInput(predecessorNow, pendingTask), key()), 409, "STATE_CONFLICT");

            var reopened = reopenFixture(project, owner, donePredecessor);
            var approveKey = key();
            var beforeReceipts = countForProject("command_receipt", project.projectId());
            var beforeActivities = countForProject("activity_event", project.projectId());
            var beforeDeliveries = countForProject("notification_delivery", project.projectId());
            var approval = versionBody(reviewedVersion);
            var changed = violations(owner.post(submissionPath + "/approve", approval, approveKey));
            assertThat(changed.size()).isEqualTo(1);
            assertViolation(changed.get(0), "PREDECESSOR_OPEN", reopened);
            assertThat(data(executor.get(path), 200)).isEqualTo(pendingTask);
            assertThat(data(observer.get(submissionPath), 200)).isEqualTo(pending.get("submission"));
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM submission_decision WHERE submission_id = ?",
                    Integer.class, submissionId)).isZero();
            assertThat(countForProject("command_receipt", project.projectId())).isEqualTo(beforeReceipts);
            assertThat(countForProject("activity_event", project.projectId())).isEqualTo(beforeActivities);
            assertThat(countForProject("notification_delivery", project.projectId())).isEqualTo(beforeDeliveries);
            assertError(owner.get("/commands/" + approveKey), 404, "NOT_FOUND");

            var openChild = reopenFixture(project, owner, doneChild);
            var bothChanged = violations(owner.post(submissionPath + "/approve", approval, key()));
            assertThat(bothChanged.size()).isEqualTo(2);
            assertViolation(bothChanged.get(0), "CHILD_INCOMPLETE", openChild);
            assertViolation(bothChanged.get(1), "PREDECESSOR_OPEN", reopened);
            var childActiveAgain = data(executor.post(taskPath(project, openChild) + "/start",
                    versionBody(taskVersion(openChild)), key()), 200);
            approveTask(project, owner, executor, childActiveAgain);
            var activeAgain = data(executor.post(predecessorPath + "/start", versionBody(taskVersion(reopened)), key()), 200);
            approveTask(project, owner, executor, activeAgain);
            var approved = data(owner.post(submissionPath + "/approve", approval, approveKey), 200);
            assertThat(approved.at("/task/status").asString()).isEqualTo("DONE");
            assertThat(approved.at("/submission/id").asString()).isEqualTo(submissionId);
            assertThat(approved.at("/submission/scopeSnapshot")).isEqualTo(scope);
        }
    }

    @Test
    void preservesLegacySnapshotsAndAllowsReturnOrWithdrawalWhenLiveScopeChanges() throws Exception {
        try (var owner = createAccount(); var executor = createAccount()) {
            var project = reviewProject(owner, executor);
            var predecessor = approveTask(project, owner, executor, startReviewTask(project, owner, executor));
            for (var action : List.of("return", "withdraw")) {
                var current = data(owner.get(taskPath(project, predecessor)), 200);
                var active = startReviewTask(project, owner, executor);
                var path = taskPath(project, active);
                var relation = data(owner.post(path + "/relations", relationInput(active, current, "INCOMING"), key()), 201);
                var result = data(executor.post(path + "/submissions",
                        submissionInput(taskVersion(relation.get("task")), "历史轮次"), key()), 201);
                var submissionId = result.at("/submission/id").asString();
                var submissionPath = path + "/submissions/" + submissionId;
                var olderSnapshot = (ObjectNode) result.at("/submission/scopeSnapshot").deepCopy();
                olderSnapshot.remove(List.of("childTasks", "predecessors"));
                assertThat(jdbc.update("UPDATE task_submission SET scope_snapshot = ? WHERE project_id = ? AND id = ?",
                        olderSnapshot.toString(), project.projectId(), submissionId)).isEqualTo(1);
                assertThat(data(owner.get(submissionPath), 200).get("scopeSnapshot")).isEqualTo(olderSnapshot);

                var reopened = reopenFixture(project, owner, current);
                var version = taskVersion(result.get("task"));
                var violations = violations(owner.post(submissionPath + "/approve", versionBody(version), key()));
                assertViolation(violations.get(0), "PREDECESSOR_OPEN", reopened);
                var request = versionBody(version).put("return".equals(action) ? "comment" : "reason", "依赖状态已变化");
                var reviewed = data(owner.post(submissionPath + "/" + action, request, key()), 200);
                assertThat(reviewed.at("/task/status").asString()).isEqualTo("IN_PROGRESS");
                assertThat(reviewed.at("/task/currentSubmissionId").isNull()).isTrue();
                assertThat(reviewed.at("/submission/status").asString())
                        .isEqualTo("return".equals(action) ? "RETURNED" : "WITHDRAWN");
                assertThat(data(owner.get(submissionPath), 200).get("scopeSnapshot")).isEqualTo(olderSnapshot);

                var resumed = data(executor.post(taskPath(project, reopened) + "/start",
                        versionBody(taskVersion(reopened)), key()), 200);
                predecessor = approveTask(project, owner, executor, resumed);
            }
        }
    }

    @Test
    void serializesPrerequisiteAdditionAndSubmissionInBothProjectLockOrders() throws Exception {
        try (var owner = createAccount(); var executor = createAccount()) {
            var project = reviewProject(owner, executor);
            for (var relationFirst : List.of(true, false)) {
                var active = startReviewTask(project, owner, executor);
                var prerequisite = data(owner.post(project.projectPath() + "/tasks", draftInput("竞争前置"), key()), 201);
                var path = taskPath(project, active);
                var version = taskVersion(active);
                var addKey = key();
                var submitKey = key();
                var add = owner.commandRequest("POST", path + "/relations", relationInput(active, prerequisite, "INCOMING"), addKey);
                var submit = executor.commandRequest("POST", path + "/submissions", submissionInput(version, "同时提交"), submitKey);
                var beforeRelations = countForProject("task_relation", project.projectId());
                var beforeSubmissions = countForProject("task_submission", project.projectId());
                var beforeReceipts = countForProject("command_receipt", project.projectId());
                var beforeActivities = countForProject("activity_event", project.projectId());
                var results = relationFirst
                        ? runWithFirstProjectLock(project.projectId(), () -> owner.send(add), () -> executor.send(submit))
                        : runWithFirstProjectLock(project.projectId(), () -> executor.send(submit), () -> owner.send(add));
                var winner = data(results.get(0), 201);
                assertError(results.get(1), 409, "VERSION_CONFLICT");
                var row = jdbc.queryForMap("SELECT status, version, current_submission_id FROM task WHERE id = ?",
                        taskId(active));
                assertThat(row).containsEntry("version", version + 1);
                if (relationFirst) {
                    assertError(executor.get("/commands/" + submitKey), 404, "NOT_FOUND");
                    assertThat(row).containsEntry("status", "IN_PROGRESS").containsEntry("current_submission_id", null);
                    assertThat(countForProject("task_relation", project.projectId())).isEqualTo(beforeRelations + 1);
                    assertThat(countForProject("task_submission", project.projectId())).isEqualTo(beforeSubmissions);
                    assertThat(winner.at("/otherTask/version").asInt()).isEqualTo(taskVersion(prerequisite) + 1);
                    var blockedRetry = executor.post(path + "/submissions", submissionInput(version + 1, "重新核对"), key());
                    assertViolation(violations(blockedRetry).get(0), "PREDECESSOR_OPEN", prerequisite);
                } else {
                    var checkFrozen = relationInput(winner.get("task"), prerequisite, "INCOMING");
                    assertError(owner.post(path + "/relations", checkFrozen, addKey), 409, "STATE_CONFLICT");
                    assertError(owner.get("/commands/" + addKey), 404, "NOT_FOUND");
                    assertThat(row).containsEntry("status", "IN_REVIEW").containsEntry("current_submission_id",
                            Long.valueOf(winner.at("/submission/id").asString()));
                    assertThat(winner.at("/submission/scopeSnapshot/predecessors")).isEmpty();
                    assertThat(countForProject("task_relation", project.projectId())).isEqualTo(beforeRelations);
                    assertThat(countForProject("task_submission", project.projectId())).isEqualTo(beforeSubmissions + 1);
                    assertThat(taskVersion(data(owner.get(taskPath(project, prerequisite)), 200)))
                            .isEqualTo(taskVersion(prerequisite));
                }
                assertThat(countForProject("command_receipt", project.projectId())).isEqualTo(beforeReceipts + 1);
                assertThat(countForProject("activity_event", project.projectId())).isEqualTo(beforeActivities + 1);
            }
        }
    }

    @Test
    void managesHardBlockersAndChecksThemAtSubmissionAndApproval() throws Exception {
        try (var owner = createAccount(); var executor = createAccount(); var reviewer = createAccount();
                var observer = createAccount(); var outside = createAccount()) {
            var project = reviewProject(owner, executor);
            var reviewerId = addProjectMember(owner, project.workspacePath(), project.projectPath(), reviewer, "CONTRIBUTOR");
            addProjectMember(owner, project.workspacePath(), project.projectPath(), observer, "OBSERVER");
            data(owner.post(project.workspacePath() + "/members",
                    json.createObjectNode().put("loginName", outside.login()).put("role", "MEMBER"), key()), 201);
            var ready = newReadyTask(owner, project.projectPath());
            var path = taskPath(project, ready);
            var blockers = path + "/blockers";
            var submissions = path + "/submissions";
            var assigned = data(owner.write("PUT", path + "/assignment", versionBody(taskVersion(ready))
                    .put("assigneeMemberId", project.executorId()).put("reviewerMemberId", reviewerId), key()), 200);
            var create = versionBody(taskVersion(assigned)).put("severity", "HARD").put("reason", "需要测试数据");
            assertError(outside.get(blockers), 404, "NOT_FOUND");
            assertThat(data(observer.get(blockers), 200)).isEmpty();
            assertError(observer.post(blockers, create, key()), 403, "FORBIDDEN");
            assertError(reviewer.post(blockers, create, key()), 403, "FORBIDDEN");
            assertThat(data(reviewer.get(path), 200).get("allowedActions").toString()).doesNotContain("MANAGE_BLOCKERS");
            assertThat(data(executor.get(path), 200).get("allowedActions").toString()).contains("MANAGE_BLOCKERS");
            var addKey = key();
            var registered = data(owner.post(blockers, create, addKey), 201);
            var blocker = registered.get("blocker");
            var blockedTask = registered.get("task");
            var blockerId = blocker.get("id").asString();
            var resolvePath = blockers + "/" + blockerId + "/resolve";
            assertThat(blocker.get("taskId").asString()).isEqualTo(taskId(ready));
            assertThat(blocker.get("status").asString()).isEqualTo("OPEN");
            assertThat(blocker.get("severity").asString()).isEqualTo("HARD");
            assertThat(blocker.get("version").asInt()).isEqualTo(1);
            assertThat(blocker.get("createdByMemberId").asString()).isEqualTo(project.ownerId());
            assertThat(blocker.get("resolvedAt").isNull()).isTrue();
            assertThat(taskVersion(blockedTask)).isEqualTo(taskVersion(assigned) + 1);
            assertThat(data(observer.get(blockers), 200).get(0)).isEqualTo(blocker);
            assertThat(activityForKey(addKey, "TASK_BLOCKER_ADDED").get("blockerId").asString()).isEqualTo(blockerId);

            var active = data(executor.post(path + "/start", versionBody(taskVersion(blockedTask)), key()), 200);
            var replay = owner.post(blockers, create, addKey);
            assertThat(data(replay, 201)).isEqualTo(registered);
            assertThat(replay.body().get("replayed").asBoolean()).isTrue();
            assertError(owner.post(blockers, create, key()), 409, "VERSION_CONFLICT");
            var submitKey = key();
            var submitFailure = executor.post(submissions, submissionInput(taskVersion(active), "验收成果"), submitKey);
            assertBlockerViolation(submitFailure, blocker);
            assertThat(countForProject("task_submission", project.projectId())).isZero();
            assertError(executor.get("/commands/" + submitKey), 404, "NOT_FOUND");

            var resolution = blockerResolution(taskVersion(active), 1, "测试数据已提供");
            assertError(observer.post(resolvePath, resolution, key()), 403, "FORBIDDEN");
            assertError(reviewer.post(resolvePath, resolution, key()), 403, "FORBIDDEN");
            assertError(executor.post(resolvePath, blockerResolution(taskVersion(blockedTask), 1, "测试数据已提供"), key()),
                    409, "VERSION_CONFLICT");
            var staleBlocker = executor.post(resolvePath, blockerResolution(taskVersion(active), 2, "测试数据已提供"), key());
            assertError(staleBlocker, 409, "VERSION_CONFLICT");
            assertThat(staleBlocker.body().at("/error/details/resourceType").asString()).isEqualTo("TASK_BLOCKER");
            var other = data(owner.post(project.projectPath() + "/tasks", draftInput("其他任务"), key()), 201);
            var wrongPath = taskPath(project, other) + "/blockers/" + blockerId + "/resolve";
            assertError(owner.post(wrongPath, blockerResolution(taskVersion(other), 1, "其他任务处理"), key()),
                    404, "NOT_FOUND");
            var resolveKey = key();
            var resolved = data(executor.post(resolvePath, resolution, resolveKey), 200);
            var resolvedBlocker = resolved.get("blocker");
            assertThat(resolvedBlocker.get("status").asString()).isEqualTo("RESOLVED");
            assertThat(resolvedBlocker.get("version").asInt()).isEqualTo(2);
            assertThat(resolvedBlocker.get("resolvedByMemberId").asString()).isEqualTo(project.executorId());
            assertThat(resolvedBlocker.get("resolvedAt").asString()).isNotBlank();
            assertThat(resolvedBlocker.get("resolution").asString()).isEqualTo("测试数据已提供");
            assertThat(taskVersion(resolved.get("task"))).isEqualTo(taskVersion(active) + 1);
            var resolveReplay = executor.post(resolvePath, resolution, resolveKey);
            assertThat(data(resolveReplay, 200)).isEqualTo(resolved);
            assertThat(resolveReplay.body().get("replayed").asBoolean()).isTrue();
            assertThat(activityForKey(resolveKey, "TASK_BLOCKER_RESOLVED").get("blockerVersion").asInt()).isEqualTo(2);

            var pending = data(executor.post(submissions,
                    submissionInput(taskVersion(resolved.get("task")), "验收成果"), submitKey), 201);
            var submissionId = pending.at("/submission/id").asString();
            var submissionPath = submissions + "/" + submissionId;
            var pendingVersion = taskVersion(pending.get("task"));
            var openDuringReview = data(executor.post(blockers,
                    versionBody(pendingVersion).put("severity", "HARD").put("reason", "验收环境不可访问"), key()), 201);
            var newBlocker = openDuringReview.get("blocker");
            var reviewTask = openDuringReview.get("task");
            var reviewVersion = taskVersion(reviewTask);
            assertThat(reviewVersion).isEqualTo(pendingVersion + 1);
            assertThat(reviewTask.get("currentSubmissionId").asString()).isEqualTo(submissionId);
            assertError(reviewer.post(submissionPath + "/approve", versionBody(pendingVersion), key()), 409, "VERSION_CONFLICT");
            var approvalKey = key();
            var beforeReceipts = countForProject("command_receipt", project.projectId());
            var beforeActivities = countForProject("activity_event", project.projectId());
            var beforeDeliveries = countForProject("notification_delivery", project.projectId());
            assertBlockerViolation(reviewer.post(submissionPath + "/approve", versionBody(reviewVersion), approvalKey), newBlocker);
            assertThat(data(executor.get(path), 200)).isEqualTo(reviewTask);
            assertThat(data(observer.get(submissionPath), 200)).isEqualTo(pending.get("submission"));
            assertThat(countForProject("submission_decision", project.projectId())).isZero();
            assertThat(countForProject("command_receipt", project.projectId())).isEqualTo(beforeReceipts);
            assertThat(countForProject("activity_event", project.projectId())).isEqualTo(beforeActivities);
            assertThat(countForProject("notification_delivery", project.projectId())).isEqualTo(beforeDeliveries);
            assertError(reviewer.get("/commands/" + approvalKey), 404, "NOT_FOUND");

            var cleared = data(owner.post(blockers + "/" + newBlocker.get("id").asString() + "/resolve",
                    blockerResolution(reviewVersion, 1, "恢复验收环境"), key()), 200);
            var approved = data(reviewer.post(submissionPath + "/approve",
                    versionBody(taskVersion(cleared.get("task"))), approvalKey), 200);
            assertThat(approved.at("/task/status").asString()).isEqualTo("DONE");
            assertThat(approved.at("/submission/id").asString()).isEqualTo(submissionId);
            assertThat(approved.at("/submission/scopeSnapshot")).isEqualTo(pending.at("/submission/scopeSnapshot"));
            assertError(owner.post(blockers, versionBody(taskVersion(approved.get("task")))
                    .put("severity", "HARD").put("reason", "已完成的任务"), key()), 409, "STATE_CONFLICT");
            assertThat(data(observer.get(blockers), 200).size()).isEqualTo(2);
            assertThat(countForProject("task_blocker", project.projectId())).isEqualTo(2);

            jdbc.update("UPDATE project SET status = 'ARCHIVED', archived_at = CURRENT_TIMESTAMP(3) WHERE id = ?",
                    project.projectId());
            assertThat(data(observer.get(blockers), 200).size()).isEqualTo(2);
            assertError(owner.post(taskPath(project, other) + "/blockers", versionBody(taskVersion(other))
                    .put("severity", "HARD").put("reason", "归档后的任务"), key()), 409, "STATE_CONFLICT");
        }
    }

    @Test
    void summarizesProjectTaskStatusesAndPagesOnlyActiveHardBlockers() throws Exception {
        try (var owner = createAccount(); var executor = createAccount(); var observer = createAccount()) {
            var project = reviewProject(owner, executor);
            var otherProject = reviewProject(owner, executor);
            addProjectMember(owner, project.workspacePath(), project.projectPath(), observer, "OBSERVER");
            var path = project.projectPath();
            var overview = path + "/tasks/overview";
            assertError(observer.get(otherProject.projectPath() + "/tasks/overview"), 404, "NOT_FOUND");
            assertError(observer.get(overview + "?page=0"), 400, "INVALID_REQUEST");
            var empty = data(observer.get(overview), 200);
            assertThat(empty.get("statusCounts")).isEmpty();
            assertThat(empty.at("/openBlockers/total").asInt()).isZero();

            var draft = data(owner.post(path + "/tasks", draftInput("整理邀请需求"), key()), 201);
            var ready = newReadyTask(owner, path);
            var otherTask = newReadyTask(owner, otherProject.projectPath());
            var draftPath = taskPath(project, draft);
            var readyPath = taskPath(project, ready);
            var first = data(owner.post(draftPath + "/blockers",
                    versionBody(taskVersion(draft)).put("severity", "HARD").put("reason", "确认邀请范围"), key()), 201);
            var second = data(owner.post(readyPath + "/blockers",
                    versionBody(taskVersion(ready)).put("severity", "HARD").put("reason", "准备验收数据"), key()), 201);
            data(owner.post(taskPath(otherProject, otherTask) + "/blockers",
                    versionBody(taskVersion(otherTask)).put("severity", "HARD").put("reason", "隔离的阻碍"), key()), 201);

            var page = data(observer.get(overview + "?pageSize=1"), 200);
            assertThat(page.get("statusCounts")).isEqualTo(json.readTree("""
                    [{"status":"DRAFT","count":1},{"status":"READY","count":1}]
                    """));
            assertThat(page.at("/openBlockers/total").asInt()).isEqualTo(2);
            var newest = page.at("/openBlockers/items/0");
            assertThat(newest.get("id")).isEqualTo(second.at("/blocker/id"));
            assertThat(newest.get("taskId").asString()).isEqualTo(taskId(ready));
            assertThat(newest.get("taskTitle")).isEqualTo(ready.get("title"));
            assertThat(newest.get("taskStatus").asString()).isEqualTo("READY");
            assertThat(newest.get("reason").asString()).isEqualTo("准备验收数据");
            assertThat(data(observer.get(overview + "?pageSize=1&page=2"), 200).at("/openBlockers/items/0/id"))
                    .isEqualTo(first.at("/blocker/id"));

            var cancelled = data(owner.post(readyPath + "/cancel",
                    versionBody(taskVersion(second.get("task"))).put("reason", "暂时取消"), key()), 200);
            assertThat(data(observer.get(overview), 200).at("/openBlockers/total").asInt()).isEqualTo(1);
            assertThat(data(observer.get(readyPath + "/blockers"), 200).get(0).get("status").asString()).isEqualTo("OPEN");
            var restored = data(owner.post(readyPath + "/restore",
                    versionBody(taskVersion(cancelled)).put("reason", "恢复验收"), key()), 200);
            assertThat(data(observer.get(overview), 200).at("/openBlockers/items/0/taskStatus").asString()).isEqualTo("DRAFT");
            var resolved = data(owner.post(draftPath + "/blockers/" + first.at("/blocker/id").asString() + "/resolve",
                    blockerResolution(taskVersion(first.get("task")), 1, "范围已确认"), key()), 200);
            assertThat(data(observer.get(overview), 200).at("/openBlockers/total").asInt()).isEqualTo(1);

            data(owner.post(readyPath + "/cancel", versionBody(taskVersion(restored)).put("reason", "完成验收"), key()), 200);
            data(owner.post(draftPath + "/cancel", versionBody(taskVersion(resolved.get("task"))).put("reason", "完成验收"), key()), 200);
            data(owner.post(path + "/archive", versionBody(taskVersion(data(owner.get(path), 200)))
                    .put("reason", "结束项目"), key()), 200);
            var archived = data(observer.get(overview), 200);
            assertThat(archived.get("statusCounts")).isEqualTo(json.readTree("""
                    [{"status":"CANCELLED","count":2}]
                    """));
            assertThat(archived.at("/openBlockers/total").asInt()).isZero();
        }
    }

    @Test
    void blockerOverviewAndTotalShareASnapshotWhenAnotherMemberResolvesABlocker() throws Exception {
        try (var owner = createAccount(); var executor = createAccount()) {
            var project = reviewProject(owner, executor);
            var task = newReadyTask(owner, project.projectPath());
            var blockers = taskPath(project, task) + "/blockers";
            var added = data(owner.post(blockers, versionBody(taskVersion(task))
                    .put("severity", "HARD").put("reason", "核对验收范围"), key()), 201);
            var id = added.at("/blocker/id").asString();
            var resolve = owner.commandRequest("POST", blockers + "/" + id + "/resolve",
                    blockerResolution(taskVersion(added.get("task")), 1, "已确认范围"), key());
            var overview = project.projectPath() + "/tasks/overview";

            var page = data(readPageAcrossWrite("TaskMapper.overviewBlockers", () -> executor.get(overview),
                    () -> owner.send(resolve)), 200);
            assertThat(page.at("/openBlockers/items/0/id").asString()).isEqualTo(id);
            assertThat(page.at("/openBlockers/total").asInt()).isEqualTo(1);
            var refreshed = data(executor.get(overview), 200);
            assertThat(refreshed.at("/openBlockers/items")).isEmpty();
            assertThat(refreshed.at("/openBlockers/total").asInt()).isZero();
        }
    }

    @Test
    void savesVersionedExecutionNotesWithoutChangingThePendingSubmission() throws Exception {
        try (var owner = createAccount(); var executor = createAccount(); var observer = createAccount();
                var peer = createAccount()) {
            var project = reviewProject(owner, executor);
            addProjectMember(owner, project.workspacePath(), project.projectPath(), observer, "OBSERVER");
            addProjectMember(owner, project.workspacePath(), project.projectPath(), peer, "CONTRIBUTOR");
            var active = startReviewTask(project, owner, executor);
            var path = taskPath(project, active);
            var notes = path + "/execution-notes";
            var input = versionBody(taskVersion(active)).put("executionNotes", "邀请接口已联调\n等待验收数据");
            assertThat(active.get("allowedActions").toString()).contains("EDIT_EXECUTION_NOTES");
            assertError(observer.write("PATCH", notes, input, key()), 403, "FORBIDDEN");
            assertError(peer.write("PATCH", notes, input, key()), 403, "FORBIDDEN");
            assertError(executor.write("PATCH", notes, input.deepCopy().put("status", "DONE"), key()), 400, "INVALID_REQUEST");
            assertError(executor.write("PATCH", notes, versionBody(taskVersion(active)), key()), 400, "INVALID_REQUEST");

            var writeKey = key();
            var updated = data(executor.write("PATCH", notes, input, writeKey), 200);
            assertThat(updated.get("executionNotes")).isEqualTo(input.get("executionNotes"));
            assertThat(taskVersion(updated)).isEqualTo(taskVersion(active) + 1);
            assertThat(updated.get("goal")).isEqualTo(active.get("goal"));
            assertThat(updated.get("assigneeMemberId")).isEqualTo(active.get("assigneeMemberId"));
            assertThat(updated.get("status")).isEqualTo(active.get("status"));
            assertThat(data(observer.get(path), 200).get("executionNotes")).isEqualTo(updated.get("executionNotes"));
            assertThat(activityForKey(writeKey, "TASK_EXECUTION_NOTES_UPDATED").get("previousVersion").asInt())
                    .isEqualTo(taskVersion(active));
            var replay = executor.write("PATCH", notes, input, writeKey);
            assertThat(data(replay, 200)).isEqualTo(updated);
            assertThat(replay.body().get("replayed").asBoolean()).isTrue();
            assertError(owner.write("PATCH", notes, input.deepCopy().put("executionNotes", "过期的稿件"), key()),
                    409, "VERSION_CONFLICT");
            var same = data(executor.write("PATCH", notes,
                    versionBody(taskVersion(updated)).put("executionNotes", updated.get("executionNotes").asString()), key()), 200);
            assertThat(taskVersion(same)).isEqualTo(taskVersion(updated));

            var pending = data(executor.post(path + "/submissions", submissionInput(taskVersion(updated), "验收材料"), key()), 201);
            var pendingPath = path + "/submissions/" + pending.at("/submission/id").asString();
            var cleared = data(owner.write("PATCH", notes,
                    versionBody(taskVersion(pending.get("task"))).put("executionNotes", ""), key()), 200);
            assertThat(cleared.get("status").asString()).isEqualTo("IN_REVIEW");
            assertThat(cleared.get("currentSubmissionId")).isEqualTo(pending.at("/submission/id"));
            assertThat(cleared.get("executionNotes").asString()).isEmpty();
            assertThat(data(observer.get(pendingPath), 200)).isEqualTo(pending.get("submission"));
            var done = data(owner.post(pendingPath + "/approve", versionBody(taskVersion(cleared)), key()), 200).get("task");
            assertThat(done.get("allowedActions").toString()).doesNotContain("EDIT_EXECUTION_NOTES");
            assertError(executor.write("PATCH", notes, versionBody(taskVersion(done)).put("executionNotes", "结束"), key()),
                    409, "STATE_CONFLICT");
        }
    }

    private ObjectNode blockerResolution(int taskVersion, int blockerVersion, String words) {
        return versionBody(blockerVersion).put("expectedTaskVersion", taskVersion).put("resolution", words);
    }

    private void assertBlockerViolation(Response response, JsonNode blocker) {
        var items = violations(response);
        assertThat(items.size()).isEqualTo(1);
        var item = items.get(0);
        assertThat(item.get("reason").asString()).isEqualTo("HARD_BLOCKER");
        assertThat(item.get("objectId")).isEqualTo(blocker.get("id"));
        assertThat(item.get("title")).isEqualTo(blocker.get("reason"));
        assertThat(item.get("status").asString()).isEqualTo("OPEN");
    }

    @Test
    void cancelsParentAndActiveChildrenWithInvalidationAndRollsBackTogether() throws Exception {
        try (var owner = createAccount(); var executor = createAccount()) {
            var project = reviewProject(owner, executor);
            var path = project.projectPath() + "/tasks";
            var parent = data(owner.post(path, draftInput("完成团队邀请"), key()), 201);
            var parentPath = taskPath(project, parent);
            var child = data(owner.post(path, childInput(parent, "验证邀请链接"), key()), 201);
            var childPath = taskPath(project, child);
            var active = startTask(project, owner, executor, child);
            var pending = data(executor.post(childPath + "/submissions", submissionInput(taskVersion(active), "原始材料"), key()), 201);
            var roundPath = childPath + "/submissions/" + pending.at("/submission/id").asString();
            var readyParent = data(owner.get(parentPath), 200);
            var childBeforeCancel = data(owner.get(childPath), 200);
            var cancel = versionBody(taskVersion(readyParent)).put("reason", "本期缩减邀请范围");
            assertError(executor.post(parentPath + "/cancel", cancel, key()), 403, "FORBIDDEN");
            assertViolation(violations(owner.post(parentPath + "/cancel", cancel, key())).get(0), "CHILD_ACTIVE", pending.get("task"));
            cancel.put("childPolicy", "CANCEL_ACTIVE");
            var command = key();
            var activities = countForProject("activity_event", project.projectId());
            deliveryFailure.projectId.set(project.projectId());
            assertThat(owner.post(parentPath + "/cancel", cancel, command).status()).isEqualTo(500);
            assertThat(data(owner.get(parentPath), 200)).isEqualTo(readyParent);
            assertThat(data(owner.get(childPath), 200)).isEqualTo(childBeforeCancel);
            assertThat(data(owner.get(roundPath), 200)).isEqualTo(pending.get("submission"));
            assertThat(countForProject("activity_event", project.projectId())).isEqualTo(activities);
            assertError(owner.get("/commands/" + command), 404, "NOT_FOUND");

            var cancelled = data(owner.post(parentPath + "/cancel", cancel, command), 200);
            assertThat(cancelled.at("/status").asString()).isEqualTo("CANCELLED");
            var cancelledChild = data(owner.get(childPath), 200);
            assertThat(cancelledChild.at("/cancelledFromStatus").asString()).isEqualTo("IN_REVIEW");
            assertThat(cancelledChild.at("/currentSubmissionId").isNull()).isTrue();
            assertThat(cancelledChild.at("/terminalReason")).isEqualTo(cancel.get("reason"));
            var invalidated = data(owner.get(roundPath), 200);
            assertThat(invalidated.at("/status").asString()).isEqualTo("INVALIDATED");
            assertThat(invalidated.at("/decision").isNull()).isTrue();
            assertThat(invalidated.at("/endReason")).isEqualTo(cancel.get("reason"));
            assertThat(invalidated.at("/scopeSnapshot")).isEqualTo(pending.at("/submission/scopeSnapshot"));
            assertThat(invalidated.at("/materials")).isEqualTo(pending.at("/submission/materials"));
            assertThat(countForProject("submission_decision", project.projectId())).isZero();
            assertThat(countForProject("activity_event", project.projectId())).isEqualTo(activities + 2);
            assertError(owner.post(roundPath + "/approve", versionBody(taskVersion(pending.get("task"))), key()),
                    409, "SUBMISSION_STALE");
            var replay = owner.post(parentPath + "/cancel", cancel, command);
            assertThat(data(replay, 200)).isEqualTo(cancelled);
            assertThat(replay.body().get("replayed").asBoolean()).isTrue();
        }
    }

    @Test
    void excludesOnlyCancelledChildrenAndRevalidatesTheGraphOnRestoration() throws Exception {
        try (var owner = createAccount(); var executor = createAccount()) {
            var project = reviewProject(owner, executor);
            var parent = startReviewTask(project, owner, executor);
            var path = project.projectPath() + "/tasks";
            var parentPath = taskPath(project, parent);
            var child = data(owner.post(path, childInput(parent, "验证邀请链接"), key()), 201);
            var childPath = taskPath(project, child);
            var intermediate = data(owner.post(path, draftInput("准备邀请模板"), key()), 201);
            var relation = data(owner.post(childPath + "/relations", relationInput(child, intermediate, "INCOMING"), key()), 201);
            var cancelled = data(owner.post(childPath + "/cancel", versionBody(taskVersion(relation.get("task")))
                    .put("reason", "暂停此项"), key()), 200);
            var current = data(owner.get(parentPath), 200);
            assertViolation(violations(executor.post(parentPath + "/submissions", submissionInput(taskVersion(current), "验收"), key()))
                    .get(0), "CHILD_INCOMPLETE", cancelled);
            var exclude = versionBody(taskVersion(cancelled)).put("expectedParentVersion", taskVersion(parent))
                    .put("reason", "本期范围不含该项");
            assertError(owner.post(childPath + "/exclude-from-parent", exclude, key()), 409, "VERSION_CONFLICT");
            exclude.put("expectedParentVersion", taskVersion(current));
            var excluded = data(owner.post(childPath + "/exclude-from-parent", exclude, key()), 200);
            assertThat(excluded.at("/parentTaskId")).isEqualTo(parent.get("id"));
            assertThat(excluded.at("/parentExclusionReason")).isEqualTo(exclude.get("reason"));
            current = data(owner.get(parentPath), 200);
            assertThat(taskVersion(current)).isEqualTo(taskVersion(parent) + 2);

            var edge = data(owner.post(parentPath + "/relations", relationInput(current, relation.get("otherTask"), "OUTGOING"), key()), 201);
            var restore = versionBody(taskVersion(excluded)).put("reason", "恢复本期验证");
            assertError(owner.post(childPath + "/restore", restore, key()), 422, "INVALID_RELATION");
            var removed = data(owner.write("DELETE", parentPath + "/relations/" + edge.at("/relation/id").asString(),
                    removeRelationInput(edge.get("task"), edge.get("otherTask")), key()), 200);
            var reopened = data(owner.post(childPath + "/restore", restore, key()), 200);
            assertThat(reopened.at("/status").asString()).isEqualTo("DRAFT");
            assertThat(reopened.at("/parentExclusionReason").isNull()).isTrue();
            assertThat(reopened.at("/terminalReason").isNull()).isTrue();
            current = data(owner.get(parentPath), 200);
            assertThat(taskVersion(current)).isEqualTo(taskVersion(removed.get("task")) + 1);
            assertViolation(violations(executor.post(parentPath + "/submissions", submissionInput(taskVersion(current), "验收"), key()))
                    .get(0), "CHILD_INCOMPLETE", reopened);
            var again = data(owner.post(childPath + "/cancel", versionBody(taskVersion(reopened)).put("reason", "本期取消"), key()), 200);
            data(owner.post(childPath + "/exclude-from-parent", versionBody(taskVersion(again))
                    .put("expectedParentVersion", taskVersion(current)).put("reason", "明确排除本期范围"), key()), 200);
            var pending = data(executor.post(parentPath + "/submissions", submissionInput(taskVersion(current) + 1, "验收"), key()), 201);
            assertThat(pending.at("/submission/scopeSnapshot/childTasks")).isEmpty();
        }
    }

    @Test
    void serializesChildReopeningAndParentApprovalInBothOrders() throws Exception {
        try (var owner = createAccount(); var executor = createAccount(); var reviewer = createAccount()) {
            var project = reviewProject(owner, executor);
            var reviewerId = addProjectMember(owner, project.workspacePath(), project.projectPath(), reviewer, "CONTRIBUTOR");
            for (boolean reopenFirst : List.of(true, false)) {
                var parent = startReviewTask(project, owner, executor);
                var parentPath = taskPath(project, parent);
                var child = data(owner.post(project.projectPath() + "/tasks", childInput(parent, "验证邀请链接"), key()), 201);
                var doneChild = approveTask(project, owner, executor, startTask(project, owner, executor, child));
                var childPath = taskPath(project, doneChild);
                var current = data(owner.get(parentPath), 200);
                var assigned = data(owner.write("PUT", parentPath + "/assignment", versionBody(taskVersion(current))
                        .put("assigneeMemberId", project.executorId()).put("reviewerMemberId", reviewerId), key()), 200);
                var pending = data(executor.post(parentPath + "/submissions",
                        submissionInput(taskVersion(assigned), "团队邀请交付"), key()), 201);
                var roundPath = parentPath + "/submissions/" + pending.at("/submission/id").asString();
                var reopenKey = key();
                var approveKey = key();
                var reopen = owner.commandRequest("POST", childPath + "/reopen",
                        versionBody(taskVersion(doneChild)).put("reason", "补过期链接边界"), reopenKey);
                var approve = reviewer.commandRequest("POST", roundPath + "/approve",
                        versionBody(taskVersion(pending.get("task"))), approveKey);
                var outcomes = reopenFirst
                        ? runWithFirstProjectLock(project.projectId(), () -> owner.send(reopen), () -> reviewer.send(approve))
                        : runWithFirstProjectLock(project.projectId(), () -> reviewer.send(approve), () -> owner.send(reopen));
                var winner = data(outcomes.get(0), 200);
                var round = data(owner.get(roundPath), 200);
                assertThat(round.at("/scopeSnapshot")).isEqualTo(pending.at("/submission/scopeSnapshot"));
                if (reopenFirst) {
                    assertViolation(violations(outcomes.get(1)).get(0), "CHILD_INCOMPLETE", winner);
                    assertThat(winner.at("/submissionCount").asInt()).isEqualTo(1);
                    assertThat(round.at("/status").asString()).isEqualTo("PENDING");
                    assertThat(round.at("/decision").isNull()).isTrue();
                    assertThat(taskVersion(data(owner.get(parentPath), 200))).isEqualTo(taskVersion(pending.get("task")));
                    assertError(reviewer.get("/commands/" + approveKey), 404, "NOT_FOUND");
                } else {
                    assertError(outcomes.get(1), 409, "STATE_CONFLICT");
                    assertThat(round.at("/status").asString()).isEqualTo("APPROVED");
                    assertThat(data(owner.get(childPath), 200).at("/status").asString()).isEqualTo("DONE");
                    assertError(owner.get("/commands/" + reopenKey), 404, "NOT_FOUND");
                }
            }
        }
    }

    @Test
    void archivesOnlyTerminalProjectsAndFreezesWritesUntilRestored() throws Exception {
        try (var owner = createAccount(); var executor = createAccount(); var observer = createAccount()) {
            var project = reviewProject(owner, executor);
            var observerId = addProjectMember(owner, project.workspacePath(), project.projectPath(), observer, "OBSERVER");
            var path = project.projectPath();
            var statusHistory = path + "/status-history";
            assertThat(data(observer.get(statusHistory), 200).at("/total").asInt()).isZero();
            var task = data(owner.post(path + "/tasks", draftInput("完成团队邀请"), key()), 201);
            var taskPath = taskPath(project, task);
            var archive = versionBody(taskVersion(data(owner.get(path), 200))).put("reason", "结束团队邀请交付");
            assertError(executor.post(path + "/archive", archive, key()), 403, "FORBIDDEN");
            assertViolation(violations(owner.post(path + "/archive", archive, key())).get(0), "TASK_ACTIVE", task);
            data(owner.post(taskPath + "/cancel", versionBody(taskVersion(task)).put("reason", "本期取消"), key()), 200);

            // If task creation acquires the lock first, archive must include that task in its check.
            var racedTask = executor.commandRequest("POST", path + "/tasks", draftInput("准备邀请模板"), key());
            var archiveKey = key();
            var racedArchive = owner.commandRequest("POST", path + "/archive", archive, archiveKey);
            var createFirst = runWithFirstProjectLock(project.projectId(), () -> executor.send(racedTask), () -> owner.send(racedArchive));
            var newTask = data(createFirst.get(0), 201);
            assertViolation(violations(createFirst.get(1)).get(0), "TASK_ACTIVE", newTask);
            data(owner.post(taskPath(project, newTask) + "/cancel", versionBody(taskVersion(newTask)).put("reason", "结束准备"), key()), 200);

            var secondCreate = executor.commandRequest("POST", path + "/tasks", draftInput("迟到的新任务"), key());
            var archiveFirst = runWithFirstProjectLock(project.projectId(), () -> owner.send(racedArchive), () -> executor.send(secondCreate));
            var archived = data(archiveFirst.get(0), 200);
            assertThat(archived.at("/status").asString()).isEqualTo("ARCHIVED");
            assertError(archiveFirst.get(1), 409, "STATE_CONFLICT");
            assertThat(countForProject("task", project.projectId())).isEqualTo(2);
            assertThat(data(observer.get(taskPath), 200).get("allowedActions")).isEmpty();
            assertThat(data(owner.get(taskPath), 200).at("/terminalReason").asString()).isEqualTo("本期取消");
            assertThat(activityForKey(archiveKey, "PROJECT_ARCHIVED").at("/reason")).isEqualTo(archive.get("reason"));
            assertThat(owner.post(path + "/archive", archive, archiveKey).body().get("replayed").asBoolean()).isTrue();
            var archivedHistory = data(observer.get(statusHistory), 200);
            assertThat(archivedHistory.at("/total").asInt()).isEqualTo(1);
            assertThat(archivedHistory.at("/items/0/eventType").asString()).isEqualTo("PROJECT_ARCHIVED");
            assertThat(archivedHistory.at("/items/0/reason")).isEqualTo(archive.get("reason"));
            assertThat(archivedHistory.at("/items/0/actorName").asString()).isNotBlank();
            assertThat(archivedHistory.at("/items/0/createdAt").asString()).isNotBlank();
            assertError(owner.post(path + "/restore", archive, key()), 409, "VERSION_CONFLICT");
            var restored = data(owner.post(path + "/restore", versionBody(taskVersion(archived)).put("reason", "重新开启"), key()), 200);
            assertThat(restored.at("/status").asString()).isEqualTo("ACTIVE");
            data(executor.post(path + "/tasks", draftInput("恢复后的任务"), key()), 201);

            var newestStatus = data(executor.get(statusHistory + "?pageSize=1"), 200);
            assertThat(newestStatus.at("/total").asInt()).isEqualTo(2);
            assertThat(newestStatus.at("/items/0/eventType").asString()).isEqualTo("PROJECT_RESTORED");
            assertThat(newestStatus.at("/items/0/reason").asString()).isEqualTo("重新开启");
            var priorStatus = data(executor.get(statusHistory + "?pageSize=1&page=2"), 200);
            assertThat(priorStatus.at("/items/0")).isEqualTo(archivedHistory.at("/items/0"));
            var otherProject = reviewProject(owner, executor);
            assertError(observer.get(otherProject.projectPath() + "/status-history"), 404, "NOT_FOUND");
            data(owner.post(path + "/members/" + observerId + "/remove",
                    versionBody(1).put("reason", "收回项目访问").put("mode", "REVOKE_NOW"), key()), 200);
            assertError(observer.get(statusHistory), 404, "NOT_FOUND");
        }
    }

    @Test
    void indicatesWhenArchiveBlockingTasksExceedThePreview() throws Exception {
        try (var owner = createAccount(); var executor = createAccount()) {
            var project = reviewProject(owner, executor);
            var path = project.projectPath();
            var archive = versionBody(taskVersion(data(owner.get(path), 200))).put("reason", "结束交付");
            for (int i = 1; i <= 20; i++) {
                data(owner.post(path + "/tasks", draftInput("未完成任务 " + i), key()), 201);
            }
            var last = data(owner.post(path + "/tasks", draftInput("第 21 项未完成任务"), key()), 201);
            var truncated = owner.post(path + "/archive", archive, key());
            assertThat(violations(truncated).size()).isEqualTo(20);
            assertThat(truncated.body().at("/error/details/hasMoreActiveTasks").asBoolean()).isTrue();

            data(owner.post(taskPath(project, last) + "/cancel",
                    versionBody(taskVersion(last)).put("reason", "移出本轮"), key()), 200);
            var complete = owner.post(path + "/archive", archive, key());
            assertThat(violations(complete).size()).isEqualTo(20);
            var hasMore = complete.body().at("/error/details/hasMoreActiveTasks");
            assertThat(hasMore.isBoolean()).isTrue();
            assertThat(hasMore.asBoolean()).isFalse();
            assertThat(data(owner.get(path), 200).at("/status").asString()).isEqualTo("ACTIVE");
        }
    }

    @Test
    void listsMyCurrentResponsibilitiesAcrossProjectsAndReflectsAccessChanges() throws Exception {
        try (var owner = createAccount(); var executor = createAccount(); var replacement = createAccount()) {
            var first = reviewProject(owner, executor);
            var second = reviewProject(owner, executor);
            var firstTask = startReviewTask(first, owner, executor);
            var firstPath = taskPath(first, firstTask);
            var firstPending = data(executor.post(firstPath + "/submissions",
                    submissionInput(taskVersion(firstTask), "团队邀请验收"), key()), 201);
            var secondTask = startReviewTask(second, owner, executor);
            var secondPath = taskPath(second, secondTask);
            var secondPending = data(executor.post(secondPath + "/submissions",
                    submissionInput(taskVersion(secondTask), "另一个项目的验收"), key()), 201);

            var inbox = "/me/tasks";
            try (var anonymous = new Client("", "")) {
                assertError(anonymous.get(inbox), 401, "UNAUTHENTICATED");
            }
            assertError(owner.get(inbox + "?responsibility=ANY"), 400, "INVALID_REQUEST");
            assertError(owner.get(inbox + "?status=PENDING"), 400, "INVALID_REQUEST");
            var page = data(owner.get(inbox + "?pageSize=1"), 200);
            assertThat(page.get("total").asInt()).isEqualTo(2);
            var newest = page.at("/items/0");
            assertThat(newest.get("workspaceId").asString()).isEqualTo(second.workspacePath().substring("/workspaces/".length()));
            assertThat(newest.get("projectId").asString()).isEqualTo(Long.toString(second.projectId()));
            assertThat(newest.get("projectName").asString()).isEqualTo("团队邀请");
            assertThat(newest.get("taskId")).isEqualTo(secondTask.get("id"));
            assertThat(newest.get("taskTitle")).isEqualTo(secondTask.get("title"));
            assertThat(newest.get("taskStatus").asString()).isEqualTo("IN_REVIEW");
            assertThat(newest.get("currentSubmissionId")).isEqualTo(secondPending.at("/submission/id"));
            var next = data(owner.get(inbox + "?pageSize=1&page=2&responsibility=REVIEWER&status=IN_REVIEW"), 200);
            assertThat(next.get("total").asInt()).isEqualTo(2);
            assertThat(next.at("/items/0/taskId")).isEqualTo(firstTask.get("id"));
            assertThat(data(owner.get(inbox + "?pageSize=1&page=3"), 200).get("items")).isEmpty();
            assertThat(data(executor.get(inbox), 200).get("items")).isEmpty();
            assertThat(data(replacement.get(inbox), 200).get("items")).isEmpty();
            assertThat(data(executor.get(inbox + "?responsibility=ASSIGNEE"), 200).get("total").asInt()).isEqualTo(2);

            var replacementId = addProjectMember(owner, first.workspacePath(), first.projectPath(), replacement, "CONTRIBUTOR");
            var reassigned = data(owner.write("PUT", firstPath + "/assignment",
                    versionBody(taskVersion(firstPending.get("task"))).put("assigneeMemberId", first.executorId())
                            .put("reviewerMemberId", replacementId).put("reason", "改由另一成员确认"), key()), 200);
            assertThat(data(owner.get(inbox), 200).get("total").asInt()).isEqualTo(1);
            assertThat(data(replacement.get(inbox), 200).at("/items/0/currentSubmissionId")).isEqualTo(firstPending.at("/submission/id"));

            var memberPath = first.projectPath() + "/members/" + replacementId;
            data(owner.write("PATCH", memberPath, versionBody(1).put("role", "OBSERVER").put("reason", "保留查看"), key()), 200);
            assertThat(data(replacement.get(inbox), 200).get("items")).isEmpty();
            data(replacement.get(firstPath), 200);
            data(owner.write("PATCH", memberPath, versionBody(2).put("role", "CONTRIBUTOR").put("reason", "恢复确认"), key()), 200);
            assertThat(data(replacement.get(inbox), 200).get("total").asInt()).isEqualTo(1);
            data(owner.post(memberPath + "/remove", versionBody(3).put("reason", "收回访问").put("mode", "REVOKE_NOW"), key()), 200);
            assertThat(data(replacement.get(inbox), 200).get("items")).isEmpty();
            assertError(replacement.get(firstPath), 404, "NOT_FOUND");

            var restored = data(owner.write("PUT", firstPath + "/assignment", versionBody(taskVersion(reassigned))
                    .put("assigneeMemberId", first.executorId()).put("reviewerMemberId", first.ownerId()), key()), 200);
            var firstSubmission = firstPath + "/submissions/" + firstPending.at("/submission/id").asString();
            data(owner.post(firstSubmission + "/approve", versionBody(taskVersion(restored)), key()), 200);
            assertThat(data(owner.get(inbox + "?status=DONE"), 200).at("/items/0/taskId")).isEqualTo(firstTask.get("id"));
            data(owner.post(first.projectPath() + "/archive",
                    versionBody(data(owner.get(first.projectPath()), 200).get("version").asInt()).put("reason", "交付结束"), key()), 200);
            assertThat(data(owner.get(inbox + "?status=DONE"), 200).get("items")).isEmpty();
            data(owner.get(firstSubmission), 200);

            var members = data(owner.get(second.workspacePath() + "/members"), 200).get("items");
            var workspaceMemberId = members.valueStream()
                    .filter(member -> executor.login().equals(member.at("/user/loginName").asString()))
                    .findFirst().orElseThrow().get("id").asString();
            data(owner.post(second.workspacePath() + "/members/" + workspaceMemberId + "/remove",
                    versionBody(1).put("reason", "收回空间访问").put("mode", "REVOKE_NOW"), key()), 200);
            assertThat(data(executor.get(inbox + "?responsibility=ASSIGNEE"), 200).get("items")).isEmpty();
        }
    }

    @Test
    void findsCurrentTaskReferencesToOldAndNewDocumentRevisionsWithScopedPagination() throws Exception {
        try (var owner = createAccount(); var executor = createAccount(); var observer = createAccount();
                var outsider = createAccount()) {
            var project = reviewProject(owner, executor);
            var observerId = addProjectMember(owner, project.workspacePath(), project.projectPath(), observer, "OBSERVER");
            data(owner.post(project.workspacePath() + "/members",
                    json.createObjectNode().put("loginName", outsider.login()).put("role", "MEMBER"), key()), 201);
            var docsPath = project.projectPath() + "/documents";
            var document = createRequirement(owner, docsPath);
            var revisionOne = document.at("/currentRevision/id").asString();
            var documentPath = docsPath + "/" + document.get("id").asString();
            var references = documentPath + "/tasks";
            assertThat(data(observer.get(references), 200).get("items")).isEmpty();
            assertError(outsider.get(references), 404, "NOT_FOUND");
            assertError(observer.get(references + "?pageSize=0"), 400, "INVALID_REQUEST");
            var otherDocument = createRequirement(owner, docsPath);
            assertError(observer.get(references + "?revisionId=" + otherDocument.at("/currentRevision/id").asString()),
                    404, "NOT_FOUND");
            var foreign = reviewProject(owner, executor);
            assertError(owner.get(foreign.projectPath() + "/documents/" + document.get("id").asString() + "/tasks"),
                    404, "NOT_FOUND");

            var tasks = project.projectPath() + "/tasks";
            var firstTask = data(owner.post(tasks, draftInput("验证邀请链接"), key()), 201);
            var firstPath = taskPath(project, firstTask);
            var adds = firstPath + "/document-references";
            var v1Basis = data(owner.post(adds, referenceInput(taskVersion(firstTask), revisionOne), key()), 201);
            var v1Plan = data(owner.post(adds, referenceInput(taskVersion(v1Basis.get("task")), revisionOne)
                    .put("purpose", "PLAN").put("reason", "第一版仍作为计划"), key()), 201);
            var latest = data(owner.post(documentPath + "/revisions", documentEdit(document, "第二版邀请条件"), key()), 201);
            var revisionTwo = latest.at("/currentRevision/id").asString();
            var secondTask = data(owner.post(tasks, draftInput("准备邀请模板"), key()), 201);
            var secondPath = taskPath(project, secondTask);
            var v2Delivery = data(owner.post(secondPath + "/document-references", referenceInput(taskVersion(secondTask), revisionTwo)
                    .put("purpose", "DELIVERY"), key()), 201);

            var page = data(observer.get(references + "?pageSize=1"), 200);
            assertThat(page.get("total").asInt()).isEqualTo(3);
            assertThat(page.at("/items/0/referenceId")).isEqualTo(v2Delivery.at("/reference/id"));
            assertThat(page.at("/items/0/taskId")).isEqualTo(secondTask.get("id"));
            assertThat(page.at("/items/0/taskTitle")).isEqualTo(secondTask.get("title"));
            assertThat(page.at("/items/0/taskStatus").asString()).isEqualTo("DRAFT");
            assertThat(page.at("/items/0/purpose").asString()).isEqualTo("DELIVERY");
            var nextPage = data(observer.get(references + "?pageSize=1&page=2"), 200);
            assertThat(nextPage.at("/items/0/referenceId")).isEqualTo(v1Plan.at("/reference/id"));
            assertThat(nextPage.at("/items/0/documentRevisionId").asString()).isEqualTo(revisionOne);
            assertThat(nextPage.at("/items/0/revisionTitle").asString()).isEqualTo("邀请条件");
            assertThat(nextPage.at("/items/0/revisionNo").asInt()).isEqualTo(1);
            assertThat(nextPage.at("/items/0/reason").asString()).isEqualTo("第一版仍作为计划");
            var firstRevision = data(observer.get(references + "?revisionId=" + revisionOne), 200);
            assertThat(firstRevision.get("total").asInt()).isEqualTo(2);
            assertThat(firstRevision.at("/items/0/taskId")).isEqualTo(firstRevision.at("/items/1/taskId"));
            assertThat(firstRevision.at("/items/0/purpose").asString()).isEqualTo("PLAN");
            assertThat(firstRevision.at("/items/1/purpose").asString()).isEqualTo("BASIS");

            var removed = data(owner.write("DELETE", adds + "/" + v1Basis.at("/reference/id").asString(),
                    versionBody(taskVersion(v1Plan.get("task"))).put("reason", "仅保留计划用途"), key()), 200);
            assertThat(data(observer.get(references + "?revisionId=" + revisionOne), 200).get("total").asInt()).isEqualTo(1);
            data(owner.post(firstPath + "/cancel", versionBody(taskVersion(removed.get("task"))).put("reason", "本期取消"), key()), 200);
            data(owner.post(secondPath + "/cancel", versionBody(taskVersion(v2Delivery.get("task"))).put("reason", "本期取消"), key()), 200);
            data(owner.post(project.projectPath() + "/archive", versionBody(data(owner.get(project.projectPath()), 200)
                    .get("version").asInt()).put("reason", "交付结束"), key()), 200);
            var archived = data(observer.get(references), 200);
            assertThat(archived.get("total").asInt()).isEqualTo(2);
            assertThat(archived.at("/items/0/taskStatus").asString()).isEqualTo("CANCELLED");
            data(owner.post(project.projectPath() + "/members/" + observerId + "/remove",
                    versionBody(1).put("reason", "收回查看权限").put("mode", "REQUIRE_CLEAR"), key()), 200);
            assertError(observer.get(references), 404, "NOT_FOUND");
        }
    }

    @Test
    void documentReferencesAndTotalShareASnapshotWhenAnotherMemberAddsAReference() throws Exception {
        try (var owner = createAccount(); var executor = createAccount()) {
            var project = reviewProject(owner, executor);
            var docsPath = project.projectPath() + "/documents";
            var document = createRequirement(owner, docsPath);
            var revision = document.at("/currentRevision/id").asString();
            var task = newReadyTask(owner, project.projectPath());
            var references = taskPath(project, task) + "/document-references";
            var original = data(owner.post(references, referenceInput(taskVersion(task), revision), key()), 201);
            var append = owner.commandRequest("POST", references, referenceInput(taskVersion(original.get("task")), revision)
                    .put("purpose", "PLAN"), key());
            var reverse = docsPath + "/" + document.get("id").asString() + "/tasks?revisionId=" + revision;

            var page = data(readPageAcrossWrite("DocumentMapper.referencingTasks", () -> executor.get(reverse),
                    () -> owner.send(append)), 200);
            assertThat(page.at("/items/0/referenceId")).isEqualTo(original.at("/reference/id"));
            assertThat(page.get("total").asInt()).isEqualTo(1);
            var refreshed = data(executor.get(reverse), 200);
            assertThat(refreshed.get("items")).hasSize(2);
            assertThat(refreshed.get("total").asInt()).isEqualTo(2);
            assertThat(refreshed.at("/items/0/purpose").asString()).isEqualTo("PLAN");
        }
    }

    private <T> List<T> runWithFirstProjectLock(long projectId, Callable<T> first, Callable<T> second)
            throws Exception {
        var order = new LockOrder(projectId);
        projectLock.order = order;
        try (var clients = Executors.newVirtualThreadPerTaskExecutor()) {
            var firstResult = clients.submit(first);
            try {
                assertThat(order.firstLocked().await(4, TimeUnit.SECONDS)).isTrue();
                var secondResult = clients.submit(second);
                assertThat(order.secondReachedLock().await(4, TimeUnit.SECONDS)).isTrue();
                order.releaseFirst().countDown();
                return List.of(firstResult.get(6, TimeUnit.SECONDS), secondResult.get(6, TimeUnit.SECONDS));
            } finally {
                order.releaseFirst().countDown();
            }
        } finally {
            projectLock.order = null;
        }
    }

    private ObjectNode childInput(JsonNode parent, String title) {
        return draftInput(title).put("parentTaskId", taskId(parent)).put("expectedParentVersion", taskVersion(parent));
    }

    private ObjectNode draftInput(String title) {
        var input = json.createObjectNode().put("title", title).put("goal", "完成目标").put("expectedOutcome", "可验收成果");
        input.putArray("acceptanceCriteria").addObject().put("key", "ac").put("text", "完成验收");
        return input;
    }

    private ObjectNode relationInput(JsonNode task, JsonNode other, String direction) {
        return versionBody(taskVersion(task)).put("otherTaskId", taskId(other))
                .put("expectedOtherVersion", taskVersion(other)).put("kind", "PRECEDES").put("direction", direction)
                .put("reason", "流程顺序");
    }

    private ObjectNode removeRelationInput(JsonNode task, JsonNode other) {
        return versionBody(taskVersion(task)).put("expectedOtherVersion", taskVersion(other)).put("reason", "调整顺序");
    }

    private JsonNode activityForKey(String key, String type) {
        return json.readTree(jdbc.queryForObject("""
                SELECT a.payload FROM activity_event a JOIN command_receipt c ON c.id = a.command_id
                WHERE c.idempotency_key = ? AND a.event_type = ?
                """, String.class, key, type));
    }

    private void insertRelation(ReviewProject project, String from, String to) {
        jdbc.update("""
                INSERT INTO task_relation(project_id, from_task_id, to_task_id, kind, created_by_member_id, reason)
                VALUES (?, ?, ?, 'PRECEDES', ?, '数据库约束验证')
                """, project.projectId(), from, to, project.ownerId());
    }

    private JsonNode violations(Response response) {
        assertError(response, 422, "PRECONDITION_FAILED");
        return response.body().at("/error/details/violations");
    }

    private void assertViolation(JsonNode violation, String reason, JsonNode task) {
        assertThat(violation.get("reason").asString()).isEqualTo(reason);
        assertThat(violation.get("objectId").asString()).isEqualTo(taskId(task));
        assertThat(violation.get("status")).isEqualTo(task.get("status"));
        assertThat(violation.get("title")).isEqualTo(task.get("title"));
    }

    private JsonNode startTask(ReviewProject project, Client owner, Client executor, JsonNode task) throws Exception {
        var path = taskPath(project, task);
        var ready = data(owner.post(path + "/ready", versionBody(taskVersion(task)), key()), 200);
        var assigned = data(owner.write("PUT", path + "/assignment", versionBody(taskVersion(ready))
                .put("assigneeMemberId", project.executorId()).put("reviewerMemberId", project.ownerId()), key()), 200);
        return data(executor.post(path + "/start", versionBody(taskVersion(assigned)), key()), 200);
    }

    private JsonNode approveTask(ReviewProject project, Client owner, Client executor, JsonNode task) throws Exception {
        var path = taskPath(project, task) + "/submissions";
        var pending = data(executor.post(path, submissionInput(taskVersion(task), "独立验收材料"), key()), 201);
        return data(owner.post(path + "/" + pending.at("/submission/id").asString() + "/approve",
                versionBody(taskVersion(pending.get("task"))), key()), 200).get("task");
    }

    private JsonNode reopenFixture(ReviewProject project, Client owner, JsonNode task) throws Exception {
        assertThat(jdbc.update("""
                UPDATE task SET status = 'READY', version = version + 1
                WHERE project_id = ? AND id = ? AND status = 'DONE'
                """, project.projectId(), taskId(task))).isEqualTo(1);
        return data(owner.get(taskPath(project, task)), 200);
    }

    private String taskPath(ReviewProject project, JsonNode task) {
        return project.projectPath() + "/tasks/" + taskId(task);
    }

    private String taskId(JsonNode task) {
        return task.get("id").asString();
    }

    private void completeReview(Client owner, Client executor, ReviewProject project) throws Exception {
        var active = startReviewTask(project, owner, executor);
        var submissions = project.projectPath() + "/tasks/" + active.get("id").asString() + "/submissions";
        var pending = data(executor.post(submissions, submissionInput(taskVersion(active), "复核记录"), key()), 201);
        data(owner.post(submissions + "/" + pending.at("/submission/id").asString() + "/approve",
                versionBody(taskVersion(pending.get("task"))), key()), 200);
    }

    private long latestDelivery(long projectId) {
        return jdbc.queryForObject("SELECT MAX(id) FROM notification_delivery WHERE project_id = ?", Long.class, projectId);
    }

    private void makeDeliveryDue(long id) {
        jdbc.update("UPDATE notification_delivery SET next_attempt_at = '2000-01-01' WHERE id = ?", id);
    }

    private JsonNode createRequirement(Client owner, String documents) throws Exception {
        return data(owner.post(documents, json.createObjectNode().put("kind", "REQUIREMENT")
                .put("title", "邀请条件").put("contentMarkdown", "第一版邀请条件正文"), key()), 201);
    }

    private ObjectNode referenceInput(int version, String revisionId) {
        return versionBody(version).put("documentRevisionId", revisionId).put("purpose", "BASIS").put("reason", "明确邀请门槛");
    }

    private ObjectNode documentEdit(JsonNode base, String title) {
        return versionBody(base.get("version").asInt()).put("baseRevisionId", base.at("/currentRevision/id").asString())
                .put("title", title).put("contentMarkdown", title + "的正文").put("changeNote", "更新内容");
    }

    private ReviewProject reviewProject(Client owner, Client executor) throws Exception {
        var space = data(owner.post("/workspaces", json.createObjectNode().put("name", "成果流程"), key()), 201);
        var workspacePath = "/workspaces/" + space.get("id").asString();
        var project = data(owner.post(workspacePath + "/projects",
                json.createObjectNode().put("name", "团队邀请").put("goal", "本期交付"), key()), 201);
        var projectPath = "/projects/" + project.get("id").asString();
        var executorId = addProjectMember(owner, workspacePath, projectPath, executor, "CONTRIBUTOR");
        var ownerId = data(owner.get(projectPath + "/members"), 200).get("items").valueStream()
                .filter(member -> "OWNER".equals(member.get("role").asString())).findFirst().orElseThrow()
                .get("id").asString();
        return new ReviewProject(Long.parseLong(project.get("id").asString()), workspacePath, projectPath, ownerId, executorId);
    }

    private JsonNode startReviewTask(ReviewProject project, Client owner, Client executor) throws Exception {
        var task = newReadyTask(owner, project.projectPath());
        var base = project.projectPath() + "/tasks/" + task.get("id").asString();
        var assigned = data(owner.write("PUT", base + "/assignment", versionBody(taskVersion(task))
                .put("assigneeMemberId", project.executorId()).putNull("reviewerMemberId"), key()), 200);
        var active = data(executor.post(base + "/start", versionBody(taskVersion(assigned)), key()), 200);
        return data(owner.write("PUT", base + "/assignment", versionBody(taskVersion(active))
                .put("assigneeMemberId", project.executorId()).put("reviewerMemberId", project.ownerId()), key()), 200);
    }

    private void completeDraftWithoutReviewer(Client owner, String projectPath, JsonNode draft) throws Exception {
        var path = projectPath + "/tasks/" + taskId(draft);
        var ready = data(owner.post(path + "/ready", versionBody(taskVersion(draft)), key()), 200);
        var claimed = data(owner.post(path + "/claim", versionBody(taskVersion(ready)), key()), 200);
        var active = data(owner.post(path + "/start", versionBody(taskVersion(claimed)), key()), 200);
        assertThat(data(owner.post(path + "/submissions", submissionInput(taskVersion(active), "完成材料"), key()), 201)
                .at("/task/status").asString()).isEqualTo("DONE");
    }

    private ObjectNode submissionInput(int version, String material) {
        var input = versionBody(version).put("summary", "团队邀请成果");
        var items = input.putArray("materials");
        items.addObject().put("kind", "TEXT").put("label", "验证记录").put("body", material);
        items.addObject().put("kind", "LINK").put("label", "演示地址").put("url", "https://example.com/invite");
        return input;
    }

    private ObjectNode versionBody(int version) {
        return json.createObjectNode().put("expectedVersion", version);
    }

    private int taskVersion(JsonNode task) {
        return task.get("version").asInt();
    }

    private int countForProject(String table, long projectId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE project_id = ?", Integer.class, projectId);
    }

    private record ReviewProject(long projectId, String workspacePath, String projectPath, String ownerId, String executorId) {
    }

    @TestConfiguration
    static class SubmissionFailureConfiguration {
        @Bean
        FailDeliveryOnce failDeliveryOnce() {
            return new FailDeliveryOnce();
        }

        @Bean
        PauseProjectLock pauseProjectLock() {
            return new PauseProjectLock();
        }

        @Bean
        PausePageRead pausePageRead() {
            return new PausePageRead();
        }
    }

    @Intercepts(@Signature(type = Executor.class, method = "query",
            args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class}))
    static class PausePageRead implements Interceptor {
        volatile PageRead paused;

        @Override
        public Object intercept(Invocation invocation) throws Throwable {
            var current = paused;
            var result = invocation.proceed();
            var statement = (MappedStatement) invocation.getArgs()[0];
            if (current != null && statement.getId().endsWith("." + current.statement())) {
                current.read().countDown();
                if (!current.resume().await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Test did not resume the page read");
                }
            }
            return result;
        }
    }

    private record PageRead(String statement, CountDownLatch read, CountDownLatch resume) {
    }

    @Intercepts(@Signature(type = Executor.class, method = "query",
            args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class}))
    static class PauseProjectLock implements Interceptor {
        volatile LockOrder order;

        @Override
        public Object intercept(Invocation invocation) throws Throwable {
            var current = order;
            var statement = (MappedStatement) invocation.getArgs()[0];
            if (current == null || !statement.getId().endsWith("DirectoryMapper.lockProject")
                    || !Long.valueOf(current.projectId()).equals(invocation.getArgs()[1])) {
                return invocation.proceed();
            }
            int arrival = current.arrivals().incrementAndGet();
            if (arrival == 1) {
                var result = invocation.proceed();
                current.firstLocked().countDown();
                if (!current.releaseFirst().await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Test did not release the project lock");
                }
                return result;
            }
            current.secondReachedLock().countDown();
            return invocation.proceed();
        }
    }

    private record LockOrder(long projectId, AtomicInteger arrivals, CountDownLatch firstLocked,
            CountDownLatch secondReachedLock, CountDownLatch releaseFirst) {

        LockOrder(long projectId) {
            this(projectId, new AtomicInteger(), new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1));
        }
    }

    @Intercepts(@Signature(type = Executor.class, method = "update", args = {MappedStatement.class, Object.class}))
    static class FailDeliveryOnce implements Interceptor {
        final AtomicLong projectId = new AtomicLong();
        final AtomicLong deliveryId = new AtomicLong();

        @Override
        public Object intercept(Invocation invocation) throws Throwable {
            var statement = (MappedStatement) invocation.getArgs()[0];
            if (statement.getId().endsWith("SubmissionMapper.enqueue")
                    && invocation.getArgs()[1] instanceof Map<?, ?> parameters
                    && parameters.get("projectId") instanceof Long project && projectId.compareAndSet(project, 0L)) {
                throw new IllegalStateException("Injected notification_delivery write failure");
            }
            var result = invocation.proceed();
            if (statement.getId().endsWith("NotificationMapper.deliver")
                    && invocation.getArgs()[1] instanceof Long delivery && deliveryId.compareAndSet(delivery, 0L)) {
                throw new IllegalStateException("Injected failure after notification insert");
            }
            return result;
        }
    }

    private JsonNode newReadyTask(Client owner, String projectPath) throws Exception {
        var input = json.createObjectNode().put("title", "实现邀请")
                .put("goal", "允许发出邀请").put("expectedOutcome", "成员可接受有效邀请");
        input.putArray("acceptanceCriteria").addObject().put("key", "ac1").put("text", "成员成功加入");
        var created = data(owner.post(projectPath + "/tasks", input, key()), 201);
        return data(owner.post(projectPath + "/tasks/" + created.get("id").asString() + "/ready",
                json.createObjectNode().put("expectedVersion", created.get("version").asInt()), key()), 200);
    }

    private List<Response> race(Callable<Response> first, Callable<Response> second) throws Exception {
        var barrier = new CyclicBarrier(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var left = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return first.call();
            });
            var right = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return second.call();
            });
            return List.of(left.get(), right.get());
        }
    }

    private String addProjectMember(Client owner, String workspacePath, String projectPath, Client target, String role)
            throws Exception {
        var member = data(owner.post(workspacePath + "/members",
                json.createObjectNode().put("loginName", target.login()).put("role", "MEMBER"), key()), 201);
        return data(owner.post(projectPath + "/members", json.createObjectNode()
                .put("workspaceMemberId", member.get("id").asString()).put("role", role), key()), 201).get("id").asString();
    }

    private Client createAccount() throws Exception {
        var login = "scope-test-" + UUID.randomUUID();
        var password = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO app_user(login_name, display_name, password_hash, status)
                VALUES (?, ?, ?, 'ACTIVE')
                """, login, "目录测试用户", passwords.encode(password));
        testUsers.add(login);
        return signIn(login, password);
    }

    private Client signIn(String loginName, String password) throws Exception {
        var browser = new Client(loginName, password);
        data(browser.post("/auth/login", json.createObjectNode().put("loginName", loginName)
                .put("password", password), null), 200);
        return browser;
    }

    private String key() {
        return UUID.randomUUID().toString();
    }

    private JsonNode data(Response response, int status) {
        assertThat(response.status()).as("body: %s", response.body()).isEqualTo(status);
        return response.body().get("data");
    }

    private void assertError(Response response, int status, String code) {
        assertThat(response.status()).as("body: %s", response.body()).isEqualTo(status);
        assertThat(response.body().get("error").get("code").asString()).isEqualTo(code);
    }

    private record Response(int status, JsonNode body) {
    }

    private final class Client implements AutoCloseable {
        private final String login;
        private final String password;
        private final HttpClient http = HttpClient.newBuilder()
                .proxy(ProxySelector.of(null))
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .connectTimeout(Duration.ofSeconds(4))
                .build();

        Client(String login, String password) {
            this.login = login;
            this.password = password;
        }

        String login() {
            return login;
        }

        String password() {
            return password;
        }

        Response get(String path) throws Exception {
            return send(request(path).GET());
        }

        Response post(String path, JsonNode body, String key) throws Exception {
            return write("POST", path, body, key);
        }

        Response write(String method, String path, JsonNode body, String key) throws Exception {
            return send(commandRequest(method, path, body, key));
        }

        private HttpRequest.Builder commandRequest(String method, String path, JsonNode body, String key) throws Exception {
            var csrf = data(get("/auth/csrf"), 200);
            var builder = request(path).header("Content-Type", "application/json")
                    .header(csrf.get("headerName").asString(), csrf.get("token").asString());
            if (key != null) {
                builder.header("Idempotency-Key", key);
            }
            return builder.method(method, HttpRequest.BodyPublishers.ofString(body.toString()));
        }

        private HttpRequest.Builder request(String path) {
            return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1" + path))
                    .timeout(Duration.ofSeconds(6));
        }

        private Response send(HttpRequest.Builder request) throws Exception {
            var result = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Response(result.statusCode(), json.readTree(result.body()));
        }

        @Override
        public void close() {
            http.close();
        }
    }
}
