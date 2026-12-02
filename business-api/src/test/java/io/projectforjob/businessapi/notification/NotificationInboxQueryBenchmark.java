package io.projectforjob.businessapi.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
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

/** Opt-in via Maven -Dtest=NotificationInboxQueryBenchmark. The fixture rolls back after each run. */
@SpringBootTest(properties = {"workbench.notifications.polling-enabled=false", "logging.level.root=WARN"})
@Transactional
class NotificationInboxQueryBenchmark {

    @Autowired JdbcTemplate jdbc;
    @Autowired SqlSessionTemplate mybatis;
    @Autowired NotificationMapper notifications;

    @Test
    void measuresLongInboxAcrossCurrentAndFormerProjects() {
        long reader = user();
        long other = user();
        long firstProject = seed(reader, other, "ACTIVE", "First");
        long secondProject = seed(reader, other, "ACTIVE", "Second");
        seed(other, user(), "ACTIVE", "Another recipient");
        seed(reader, other, "INACTIVE", "Former project");

        assertThat(notifications.count(reader, false)).isEqualTo(4_800);
        assertThat(notifications.count(reader, true)).isEqualTo(480);
        var home = notifications.list(reader, false, 20, 0);
        var deep = notifications.list(reader, false, 20, 4_000);
        var unread = notifications.list(reader, true, 20, 400);
        assertThat(home).hasSize(20).allSatisfy(row -> {
            assertThat(row.projectId()).isEqualTo(secondProject);
            assertThat(row.taskId()).isNull();
        });
        assertThat(deep).hasSize(20).doesNotContainAnyElementsOf(home);
        assertThat(deep).allSatisfy(row -> assertThat(row.projectId()).isEqualTo(firstProject));
        assertThat(unread).hasSize(20).allSatisfy(row -> {
            assertThat(row.projectId()).isEqualTo(firstProject);
            assertThat(row.readAt()).isNull();
        });
        assertThat(notifications.list(reader, true, 20, 480)).isEmpty();
        assertThat(home.stream().map(NotificationData.Row::id).toList())
                .isSortedAccordingTo(java.util.Comparator.reverseOrder());

        measure(reader, "all_first", false, 0);
        measure(reader, "all_deep", false, 4_000);
        measure(reader, "unread_first", true, 0);
        measure(reader, "unread_deep", true, 400);
        for (var unreadOnly : List.of(false, true)) {
            var suffix = unreadOnly ? "unread_count" : "all_count";
            explain(suffix, "count", Map.of("userId", reader, "unreadOnly", unreadOnly));
            sample(suffix, () -> notifications.count(reader, unreadOnly));
        }
    }

    private void measure(long reader, String name, boolean unreadOnly, long offset) {
        explain(name, "list", Map.of("userId", reader, "unreadOnly", unreadOnly, "limit", 20, "offset", offset));
        sample(name, () -> notifications.list(reader, unreadOnly, 20, offset));
    }

    private void explain(String name, String statement, Map<String, Object> parameters) {
        var mapped = mybatis.getConfiguration().getMappedStatement(NotificationMapper.class.getName() + "." + statement);
        var bound = mapped.getBoundSql(parameters);
        String tree = jdbc.execute((ConnectionCallback<String>) connection -> {
            try (var query = connection.prepareStatement("EXPLAIN ANALYZE " + bound.getSql())) {
                mybatis.getConfiguration().newParameterHandler(mapped, parameters, bound).setParameters(query);
                try (var rows = query.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                    return rows.getString(1);
                }
            }
        });
        System.out.println("INBOX PLAN " + name + "\n" + tree);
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
        Arrays.sort(elapsed);
        System.out.printf(Locale.ROOT, "INBOX TIMING %s median_ms=%.3f%n", name, elapsed[3]);
    }

    private long user() {
        return insert("INSERT INTO app_user(login_name,display_name,password_hash,status) VALUES (?, '通知测量', 'unusable', 'ACTIVE')",
                "inbox-benchmark-" + UUID.randomUUID());
    }

    private long seed(long reader, long other, String readerStatus, String name) {
        long workspace = insert("INSERT INTO workspace(name,created_by_user_id) VALUES (?, ?)", name, other);
        long project = insert("INSERT INTO project(workspace_id,name,goal,status,created_by_user_id) VALUES (?, ?, '', 'ACTIVE', ?)",
                workspace, name, other);
        long sparse = member(workspace, project, reader, readerStatus);
        long dense = member(workspace, project, other, "ACTIVE");
        jdbc.update("""
                INSERT INTO activity_event(project_id,event_type,entity_type,entity_id,payload)
                WITH digit(d) AS (SELECT 0 UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3
                    UNION ALL SELECT 4 UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7
                    UNION ALL SELECT 8 UNION ALL SELECT 9),
                sample_rows AS (SELECT a.d*10000+b.d*1000+c.d*100+e.d*10+f.d AS seq
                    FROM digit a CROSS JOIN digit b CROSS JOIN digit c CROSS JOIN digit e CROSS JOIN digit f
                    WHERE a.d < 3)
                SELECT ?, 'PROJECT_MEMBER_ADDED', 'PROJECT', ?, JSON_OBJECT('seq', seq)
                FROM sample_rows WHERE seq < 24000 ORDER BY seq
                """, project, project);
        jdbc.update("""
                INSERT INTO notification(project_id,event_id,recipient_member_id,kind,read_at)
                SELECT project_id,id,IF(MOD(payload->>'$.seq',10)=0,?,?),event_type,
                    IF(MOD(payload->>'$.seq',100)=0,NULL,CURRENT_TIMESTAMP(3))
                FROM activity_event WHERE project_id=? ORDER BY id
                """, sparse, dense, project);
        return project;
    }

    private long member(long workspace, long project, long user, String status) {
        long scope = insert("INSERT INTO workspace_member(workspace_id,user_id,role,status) VALUES (?, ?, 'MEMBER', 'ACTIVE')",
                workspace, user);
        return insert("""
                INSERT INTO project_member(workspace_id,project_id,workspace_member_id,role,status)
                VALUES (?, ?, ?, 'CONTRIBUTOR', ?)
                """, workspace, project, scope, status);
    }

    private long insert(String sql, Object... args) {
        jdbc.update(sql, args);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}
