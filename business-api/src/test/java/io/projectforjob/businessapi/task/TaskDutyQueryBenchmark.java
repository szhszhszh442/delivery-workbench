package io.projectforjob.businessapi.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import org.apache.ibatis.mapping.MappedStatement;
import org.mybatis.spring.SqlSessionTemplate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/** Opt-in via Maven -Dtest=TaskDutyQueryBenchmark. The fixture rolls back after each run. */
@SpringBootTest(properties = {"debug=false", "workbench.notifications.polling-enabled=false", "logging.level.root=WARN"})
@Transactional
class TaskDutyQueryBenchmark {

    private static final String MAPPER = "io.projectforjob.businessapi.task.MeTaskMapper.";
    private static final int PAGE_SIZE = 20;
    private static final long DEEP_OFFSET = 4_000;

    @Autowired JdbcTemplate jdbc;
    @Autowired SqlSessionTemplate mybatis;

    @Test
    void measuresFirstPageDeepPageAndCount() {
        long reviewer = user();
        long executor = user();
        long unrelatedReviewer = user();
        long firstSpace = workspace(reviewer);
        long secondSpace = workspace(reviewer);
        for (int index = 0; index < 4; index++) {
            long workspace = index < 2 ? firstSpace : secondSpace;
            seedProject(workspace, index == 3 ? unrelatedReviewer : reviewer, executor, index);
        }

        var first = parameters(reviewer, true, 0);
        var deep = parameters(reviewer, true, DEEP_OFFSET);
        var assigned = parameters(executor, false, 0);
        var assignedAll = new HashMap<>(assigned);
        assignedAll.remove("status");
        long count = mybatis.<Number>selectOne(MAPPER + "count", first).longValue();
        List<Object> firstItems = mybatis.selectList(MAPPER + "list", first);
        List<Object> deepItems = mybatis.selectList(MAPPER + "list", deep);
        assertThat(count).isEqualTo(6_000);
        assertThat(firstItems).hasSize(PAGE_SIZE).doesNotContainAnyElementsOf(deepItems);
        assertThat(deepItems).hasSize(PAGE_SIZE);
        assertThat(mybatis.<Number>selectOne(MAPPER + "count", assigned).longValue()).isEqualTo(8_000);
        assertThat(mybatis.<Number>selectOne(MAPPER + "count", assignedAll).longValue()).isEqualTo(40_000);
        assertThat(mybatis.<Object>selectList(MAPPER + "list", assignedAll)).hasSize(PAGE_SIZE);

        System.out.println("DUTY BENCHMARK 4 projects, 2 workspaces, 40000 tasks, 8000 pending, 6000 visible");
        explain("first", MAPPER + "list", first);
        explain("deep", MAPPER + "list", deep);
        explain("count", MAPPER + "count", first);
        explain("assigned", MAPPER + "list", assigned);
        explain("assigned_all_count", MAPPER + "count", assignedAll);
        sample("first", () -> mybatis.selectList(MAPPER + "list", first));
        sample("deep", () -> mybatis.selectList(MAPPER + "list", deep));
        sample("count", () -> mybatis.selectOne(MAPPER + "count", first));
    }

    private Map<String, Object> parameters(long userId, boolean reviewer, long offset) {
        return Map.of("userId", userId, "reviewer", reviewer, "status", "IN_REVIEW",
                "limit", PAGE_SIZE, "offset", offset);
    }

    private void explain(String name, String statementId, Map<String, Object> parameters) {
        MappedStatement mapped = mybatis.getConfiguration().getMappedStatement(statementId);
        var bound = mapped.getBoundSql(parameters);
        String tree = jdbc.execute((ConnectionCallback<String>) connection -> {
            try (var statement = connection.prepareStatement("EXPLAIN ANALYZE " + bound.getSql())) {
                mybatis.getConfiguration().newParameterHandler(mapped, parameters, bound).setParameters(statement);
                try (var rows = statement.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                    return rows.getString(1);
                }
            }
        });
        System.out.println("DUTY PLAN " + name + "\n" + tree);
    }

    private void sample(String name, Supplier<?> query) {
        mybatis.clearCache();
        query.get();
        var elapsed = new double[7];
        for (int index = 0; index < elapsed.length; index++) {
            mybatis.clearCache();
            long start = System.nanoTime();
            query.get();
            elapsed[index] = (System.nanoTime() - start) / 1_000_000.0;
        }
        var sorted = elapsed.clone();
        Arrays.sort(sorted);
        System.out.printf(Locale.ROOT, "DUTY TIMING %s median_ms=%.3f samples_ms=%s%n",
                name, sorted[3], Arrays.toString(elapsed));
    }

    private long user() {
        return insert("INSERT INTO app_user(login_name,display_name,password_hash,status) VALUES (?, '职责测量', 'unusable', 'ACTIVE')",
                "duty-benchmark-" + UUID.randomUUID());
    }

    private long workspace(long owner) {
        return insert("INSERT INTO workspace(name,created_by_user_id) VALUES ('团队邀请测量', ?)", owner);
    }

    private long member(long workspace, long project, long user, String role) {
        jdbc.update("""
                INSERT INTO workspace_member(workspace_id,user_id,role,status) VALUES (?, ?, 'MEMBER', 'ACTIVE')
                ON DUPLICATE KEY UPDATE status = 'ACTIVE'
                """, workspace, user);
        long workspaceMember = jdbc.queryForObject("SELECT id FROM workspace_member WHERE workspace_id=? AND user_id=?",
                Long.class, workspace, user);
        return insert("""
                INSERT INTO project_member(workspace_id,project_id,workspace_member_id,role,status)
                VALUES (?, ?, ?, ?, 'ACTIVE')
                """, workspace, project, workspaceMember, role);
    }

    private void seedProject(long workspace, long reviewer, long executor, int index) {
        long project = insert("""
                INSERT INTO project(workspace_id,name,goal,status,created_by_user_id) VALUES (?, ?, '', 'ACTIVE', ?)
                """, workspace, "团队邀请 " + index, reviewer);
        long reviewerMember = member(workspace, project, reviewer, "OWNER");
        long executorMember = member(workspace, project, executor, "CONTRIBUTOR");
        jdbc.update("""
                INSERT INTO task(project_id,title,goal,expected_outcome,acceptance_criteria,open_questions,
                    execution_notes,status,creator_member_id,assignee_member_id,reviewer_member_id)
                WITH digit(d) AS (SELECT 0 UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4
                    UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9)
                SELECT ?, CONCAT('邀请验收 ', a.d,b.d,c.d,d.d), '', '', JSON_ARRAY(), JSON_ARRAY(), '',
                    IF(a.d < 2,'IN_PROGRESS','DONE'), ?, ?, ?
                FROM digit a CROSS JOIN digit b CROSS JOIN digit c CROSS JOIN digit d
                ORDER BY a.d,b.d,c.d,d.d
                """, project, reviewerMember, executorMember, reviewerMember);
        jdbc.update("""
                INSERT INTO task_submission(project_id,task_id,submission_no,submitted_by_member_id,
                    assignee_snapshot_member_id,reviewer_snapshot_member_id,task_version_at_submit,scope_snapshot,summary,status)
                SELECT project_id,id,1,assignee_member_id,assignee_member_id,reviewer_member_id,1,JSON_OBJECT(),'验收材料','PENDING'
                FROM task WHERE project_id=? AND status='IN_PROGRESS'
                """, project);
        jdbc.update("""
                UPDATE task t JOIN task_submission s ON s.project_id=t.project_id AND s.task_id=t.id
                SET t.status='IN_REVIEW',t.submission_seq=1,t.current_submission_id=s.id
                WHERE t.project_id=? AND t.status='IN_PROGRESS'
                """, project);
    }

    private long insert(String sql, Object... args) {
        jdbc.update(sql, args);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}
