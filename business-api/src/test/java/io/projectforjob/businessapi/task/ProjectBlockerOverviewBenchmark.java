package io.projectforjob.businessapi.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/** Opt-in via Maven -Dtest=ProjectBlockerOverviewBenchmark. The fixture is rolled back. */
@SpringBootTest(properties = {"workbench.notifications.polling-enabled=false", "logging.level.root=WARN"})
@Transactional
class ProjectBlockerOverviewBenchmark {

    @Autowired JdbcTemplate jdbc;
    @Autowired SqlSessionTemplate mybatis;
    @Autowired TaskMapper tasks;

    @Test
    void measuresActiveBlockersInProjectsWithLongHistories() {
        long user = insert("INSERT INTO app_user(login_name,display_name,password_hash,status) VALUES (?, '阻碍测量', 'unusable', 'ACTIVE')",
                "overview-benchmark-" + UUID.randomUUID());
        long workspace = insert("INSERT INTO workspace(name,created_by_user_id) VALUES ('阻碍测量', ?)", user);
        long workspaceMember = insert("""
                INSERT INTO workspace_member(workspace_id,user_id,role,status) VALUES (?, ?, 'MEMBER', 'ACTIVE')
                """, workspace, user);
        long project = createHistory(workspace, user, workspaceMember, 4);
        long neighbor = createHistory(workspace, user, workspaceMember, 1);

        assertThat(tasks.countOverviewBlockers(neighbor)).isEqualTo(500);
        measurePage(project, "first", 0, "39999");
        measurePage(project, "deep", 1_500, "09999");
        assertThat(tasks.overviewBlockers(project, 20, 1_999)).hasSize(1);
        assertThat(tasks.overviewBlockers(project, 20, 2_000)).isEmpty();
        explain("count", "countOverviewBlockers", Map.of("projectId", project));
        measure("count", () -> tasks.countOverviewBlockers(project), 2_000L);
    }

    private long createHistory(long workspace, long user, long workspaceMember, int tenThousands) {
        long project = insert("INSERT INTO project(workspace_id,name,goal,status,created_by_user_id) VALUES (?, ?, '', 'ACTIVE', ?)",
                workspace, "阻碍历史 " + tenThousands, user);
        long owner = insert("""
                INSERT INTO project_member(workspace_id,project_id,workspace_member_id,role,status)
                VALUES (?, ?, ?, 'OWNER', 'ACTIVE')
                """, workspace, project, workspaceMember);
        jdbc.update("""
                INSERT INTO task(project_id,title,goal,expected_outcome,acceptance_criteria,open_questions,
                    execution_notes,status,creator_member_id)
                WITH digit(d) AS (SELECT 0 UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3
                    UNION ALL SELECT 4 UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7
                    UNION ALL SELECT 8 UNION ALL SELECT 9),
                sample AS (SELECT a.d*10000+b.d*1000+c.d*100+e.d*10+f.d AS seq
                    FROM digit a CROSS JOIN digit b CROSS JOIN digit c CROSS JOIN digit e CROSS JOIN digit f
                    WHERE a.d < ?)
                SELECT ?, CONCAT('任务 ', LPAD(seq,5,'0')), '', '', JSON_ARRAY(), JSON_ARRAY(), REPEAT('历史记录',100),
                    CASE WHEN MOD(seq,10)<7 THEN 'DONE' WHEN MOD(seq,10)=7 THEN 'CANCELLED' ELSE 'IN_PROGRESS' END, ?
                FROM sample ORDER BY seq
                """, tenThousands, project, owner);
        jdbc.update("""
                INSERT INTO task_blocker(project_id,task_id,reason,status,severity,created_by_member_id,
                    resolved_by_member_id,resolved_at,resolution)
                SELECT project_id,id,REPEAT('历史阻碍',20),'RESOLVED','HARD',?,?,CURRENT_TIMESTAMP(3),'已解决'
                FROM task WHERE project_id=? ORDER BY id
                """, owner, owner, project);
        jdbc.update("""
                INSERT INTO task_blocker(project_id,task_id,reason,status,severity,created_by_member_id,
                    resolved_by_member_id,resolved_at,resolution)
                SELECT project_id,id,REPEAT('最近阻碍',20),IF(is_open,'OPEN','RESOLVED'),'HARD',?,
                    IF(is_open,NULL,?),IF(is_open,NULL,CURRENT_TIMESTAMP(3)),IF(is_open,NULL,'已解决')
                FROM (SELECT project_id,id,MOD(CAST(RIGHT(title,5) AS UNSIGNED)+1,8)<2 AS is_open
                    FROM task WHERE project_id=?) sample ORDER BY id
                """, owner, owner, project);
        return project;
    }

    private void measurePage(long project, String label, long offset, String firstSuffix) {
        Supplier<List<TaskData.OverviewBlockerRow>> query = () -> tasks.overviewBlockers(project, 20, offset);
        var page = query.get();
        assertThat(page).hasSize(20).allSatisfy(row -> {
            assertThat(row.taskStatus()).isEqualTo("IN_PROGRESS");
            assertThat(row.reason()).startsWith("最近阻碍");
        });
        assertThat(page.getFirst().taskTitle()).endsWith(firstSuffix);
        assertThat(page.stream().map(TaskData.OverviewBlockerRow::id).toList()).isSortedAccordingTo(Comparator.reverseOrder());
        explain(label, "overviewBlockers", Map.of("projectId", project, "limit", 20, "offset", offset));
        measure(label, query, page);
    }

    private <T> void measure(String label, Supplier<T> query, T expected) {
        var samples = new double[7];
        for (int sample = 0; sample < samples.length; sample++) {
            mybatis.clearCache();
            long started = System.nanoTime();
            var actual = query.get();
            samples[sample] = (System.nanoTime() - started) / 1_000_000.0;
            assertThat(actual).isEqualTo(expected);
        }
        Arrays.sort(samples);
        System.out.printf(Locale.ROOT, "OVERVIEW TIMING %s median_ms=%.3f%n", label, samples[3]);
    }

    private void explain(String label, String method, Map<String, Object> parameters) {
        var mapped = mybatis.getConfiguration().getMappedStatement(TaskMapper.class.getName() + "." + method);
        var sql = mapped.getBoundSql(parameters);
        var tree = jdbc.execute((ConnectionCallback<String>) connection -> {
            try (var query = connection.prepareStatement("EXPLAIN ANALYZE " + sql.getSql())) {
                mybatis.getConfiguration().newParameterHandler(mapped, parameters, sql).setParameters(query);
                try (var rows = query.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                    return rows.getString(1);
                }
            }
        });
        System.out.println("OVERVIEW PLAN " + label + "\n" + tree);
    }

    private long insert(String sql, Object... args) {
        jdbc.update(sql, args);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}
