package io.projectforjob.businessapi.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/** Opt-in via Maven -Dtest=TaskBoardQueryBenchmark. The fixture is rolled back. */
@SpringBootTest(properties = {"workbench.notifications.polling-enabled=false", "logging.level.root=WARN"})
@Transactional
class TaskBoardQueryBenchmark {

    @Autowired JdbcTemplate jdbc;
    @Autowired SqlSessionTemplate mybatis;
    @Autowired TaskMapper tasks;

    @Test
    void measuresArchivedTaskColumnsAndCombinedFilters() {
        long user = insert("INSERT INTO app_user(login_name,display_name,password_hash,status) VALUES (?, '看板测量', 'unusable', 'ACTIVE')",
                "board-benchmark-" + UUID.randomUUID());
        long workspace = insert("INSERT INTO workspace(name,created_by_user_id) VALUES ('看板测量', ?)", user);
        long project = insert("""
                INSERT INTO project(workspace_id,name,goal,status,created_by_user_id)
                VALUES (?, '长期项目', '', 'ACTIVE', ?)
                """, workspace, user);
        long workspaceMember = insert("""
                INSERT INTO workspace_member(workspace_id,user_id,role,status) VALUES (?, ?, 'MEMBER', 'ACTIVE')
                """, workspace, user);
        long owner = insert("""
                INSERT INTO project_member(workspace_id,project_id,workspace_member_id,role,status)
                VALUES (?, ?, ?, 'OWNER', 'ACTIVE')
                """, workspace, project, workspaceMember);
        jdbc.update("""
                INSERT INTO task(project_id,title,goal,expected_outcome,acceptance_criteria,open_questions,
                    execution_notes,status,creator_member_id,assignee_member_id)
                WITH digit(d) AS (SELECT 0 UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3
                    UNION ALL SELECT 4 UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7
                    UNION ALL SELECT 8 UNION ALL SELECT 9),
                sample_rows AS (SELECT a.d*10000+b.d*1000+c.d*100+e.d*10+f.d AS seq
                    FROM digit a CROSS JOIN digit b CROSS JOIN digit c CROSS JOIN digit e CROSS JOIN digit f
                    WHERE a.d < 4)
                SELECT ?, CONCAT(IF(MOD(seq,10)=0,'检索要点 ','交付事项 '), LPAD(seq,5,'0')),
                    '', '', JSON_ARRAY(), JSON_ARRAY(), REPEAT('执行记录 ',100),
                    IF(seq < 30000,'DONE','READY'), ?, IF(MOD(seq,2)=0,?,NULL)
                FROM sample_rows ORDER BY seq
                """, project, owner, owner);

        var done = new TaskData.Filters("DONE", null, null, null, null);
        var assigned = new TaskData.Filters("DONE", owner, null, null, null);
        var searched = new TaskData.Filters("DONE", null, null, null, "检索要点");
        assertThat(tasks.count(project, done)).isEqualTo(30_000);
        assertThat(tasks.count(project, assigned)).isEqualTo(15_000);
        assertThat(tasks.count(project, searched)).isEqualTo(3_000);
        measure("done_first", project, done, 0, "29999");
        measure("done_deep", project, done, 12_000, "17999");
        measure("assigned_deep", project, assigned, 8_000, "13998");
        measure("search_deep", project, searched, 2_000, "09990");
        assertThat(tasks.list(project, done, 20, 30_000)).isEmpty();
    }

    private void measure(String name, long project, TaskData.Filters filters, long offset, String expectedFirstSuffix) {
        var page = tasks.list(project, filters, 20, offset);
        assertThat(page).hasSize(20).allSatisfy(row -> {
            assertThat(row.projectId()).isEqualTo(project);
            assertThat(row.status()).isEqualTo("DONE");
        });
        assertThat(page.getFirst().title()).endsWith(expectedFirstSuffix);
        assertThat(page.stream().map(TaskData.SummaryRow::id).toList()).isSortedAccordingTo(Comparator.reverseOrder());
        explain(name, Map.of("projectId", project, "filters", filters, "limit", 20, "offset", offset));
        var samples = new double[7];
        for (int sample = 0; sample < samples.length; sample++) {
            mybatis.clearCache();
            long started = System.nanoTime();
            var result = tasks.list(project, filters, 20, offset);
            samples[sample] = (System.nanoTime() - started) / 1_000_000.0;
            assertThat(result).isEqualTo(page);
        }
        Arrays.sort(samples);
        System.out.printf(Locale.ROOT, "BOARD TIMING %s median_ms=%.3f%n", name, samples[3]);
    }

    private void explain(String name, Map<String, Object> parameters) {
        var mapped = mybatis.getConfiguration().getMappedStatement(TaskMapper.class.getName() + ".list");
        var sql = mapped.getBoundSql(parameters);
        String tree = jdbc.execute((ConnectionCallback<String>) connection -> {
            try (var query = connection.prepareStatement("EXPLAIN ANALYZE " + sql.getSql())) {
                mybatis.getConfiguration().newParameterHandler(mapped, parameters, sql).setParameters(query);
                try (var rows = query.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                    return rows.getString(1);
                }
            }
        });
        System.out.println("BOARD PLAN " + name + "\n" + tree);
    }

    private long insert(String sql, Object... args) {
        jdbc.update(sql, args);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}
