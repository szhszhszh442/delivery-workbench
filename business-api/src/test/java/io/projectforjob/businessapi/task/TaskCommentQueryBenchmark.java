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

/** Opt-in via Maven -Dtest=TaskCommentQueryBenchmark. The fixture is rolled back. */
@SpringBootTest(properties = {"workbench.notifications.polling-enabled=false", "logging.level.root=WARN"})
@Transactional
class TaskCommentQueryBenchmark {

    @Autowired JdbcTemplate jdbc;
    @Autowired SqlSessionTemplate mybatis;
    @Autowired TaskCommentMapper comments;

    @Test
    void measuresDeepPagesOfEditedTaskComments() {
        long user = insert("INSERT INTO app_user(login_name,display_name,password_hash,status) VALUES (?, '讨论测量', 'unusable', 'ACTIVE')",
                "comment-benchmark-" + UUID.randomUUID());
        long workspace = insert("INSERT INTO workspace(name,created_by_user_id) VALUES ('讨论测量', ?)", user);
        long workspaceMember = insert("INSERT INTO workspace_member(workspace_id,user_id,role,status) VALUES (?, ?, 'MEMBER', 'ACTIVE')",
                workspace, user);
        long project = insert("INSERT INTO project(workspace_id,name,goal,status,created_by_user_id) VALUES (?, '讨论测量', '', 'ACTIVE', ?)",
                workspace, user);
        long owner = insert("""
                INSERT INTO project_member(workspace_id,project_id,workspace_member_id,role,status)
                VALUES (?, ?, ?, 'OWNER', 'ACTIVE')
                """, workspace, project, workspaceMember);
        long task = createTask(project, owner, "长期讨论");
        long neighboringTask = createTask(project, owner, "独立讨论");
        jdbc.update("""
                INSERT INTO discussion_comment(project_id,task_id,author_member_id)
                WITH digit(d) AS (SELECT 0 UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3
                    UNION ALL SELECT 4 UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7
                    UNION ALL SELECT 8 UNION ALL SELECT 9)
                SELECT ?,?,? FROM digit a CROSS JOIN digit b CROSS JOIN digit c CROSS JOIN digit e CROSS JOIN digit f
                WHERE a.d < 2 ORDER BY a.d,b.d,c.d,e.d,f.d
                """, project, task, owner);
        jdbc.update("""
                INSERT INTO comment_revision(project_id,comment_id,revision_no,content_markdown,content_sha256,editor_member_id)
                SELECT ?,sample.id,revisions.n,CONCAT('第',revisions.n,'版 ',LPAD(sample.seq,5,'0'),' ',REPEAT('讨论正文',350)),
                    REPEAT('0',64),?
                FROM (SELECT id,ROW_NUMBER() OVER (ORDER BY id)-1 AS seq FROM discussion_comment
                    WHERE project_id=? AND task_id=?) sample
                CROSS JOIN (SELECT 1 AS n UNION ALL SELECT 2) revisions ORDER BY sample.id,revisions.n
                """, project, owner, project, task);
        jdbc.update("""
                UPDATE discussion_comment c JOIN comment_revision r
                    ON r.project_id=c.project_id AND r.comment_id=c.id AND r.revision_no=2
                SET c.current_revision_id=r.id,c.version=2 WHERE c.project_id=? AND c.task_id=?
                """, project, task);
        long parent = jdbc.queryForObject("SELECT MIN(id) FROM discussion_comment WHERE project_id=? AND task_id=?",
                Long.class, project, task);
        long reply = jdbc.queryForObject("SELECT MAX(id) FROM discussion_comment WHERE project_id=? AND task_id=?",
                Long.class, project, task);
        jdbc.update("UPDATE discussion_comment SET parent_comment_id=? WHERE id=?", parent, reply);
        jdbc.update("INSERT INTO discussion_comment(project_id,task_id,author_member_id) VALUES (?,?,?), (?,?,?)",
                project, task, owner, project, neighboringTask, owner);
        assertThat(comments.count(project, task)).isEqualTo(20_001);
        assertThat(comments.count(project, neighboringTask)).isEqualTo(1);
        assertThat(comments.list(project, task, 20, 0).getFirst().parentCommentId()).isEqualTo(parent);
        measure(project, task, "first", 0, "19999");
        measure(project, task, "deep", 12_000, "07999");
        assertThat(comments.list(project, task, 20, 19_999)).hasSize(1);
        assertThat(comments.list(project, task, 20, 20_000)).isEmpty();
    }

    private long createTask(long project, long owner, String title) {
        return insert("""
                INSERT INTO task(project_id,title,goal,expected_outcome,acceptance_criteria,open_questions,
                    execution_notes,status,creator_member_id)
                VALUES (?,?,'','',JSON_ARRAY(),JSON_ARRAY(),'','DRAFT',?)
                """, project, title, owner);
    }

    private void measure(long project, long task, String name, long offset, String firstSequence) {
        var page = comments.list(project, task, 20, offset);
        assertThat(page).hasSize(20).allSatisfy(comment -> {
            assertThat(comment.taskId()).isEqualTo(task);
            assertThat(comment.version()).isEqualTo(2);
            assertThat(comment.contentMarkdown()).startsWith("第2版 ");
        });
        assertThat(page.getFirst().contentMarkdown()).startsWith("第2版 " + firstSequence);
        assertThat(page.stream().map(TaskCommentData.CommentRow::id).toList()).isSortedAccordingTo(Comparator.reverseOrder());
        var parameters = Map.<String, Object>of("projectId", project, "taskId", task, "limit", 20, "offset", offset);
        var mapped = mybatis.getConfiguration().getMappedStatement(TaskCommentMapper.class.getName() + ".list");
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
        System.out.println("COMMENT PLAN " + name + "\n" + tree);
        var samples = new double[7];
        for (int sample = 0; sample < samples.length; sample++) {
            mybatis.clearCache();
            long started = System.nanoTime();
            var actual = comments.list(project, task, 20, offset);
            samples[sample] = (System.nanoTime() - started) / 1_000_000.0;
            assertThat(actual).isEqualTo(page);
        }
        Arrays.sort(samples);
        System.out.printf(Locale.ROOT, "COMMENT TIMING %s median_ms=%.3f%n", name, samples[3]);
    }

    private long insert(String sql, Object... args) {
        jdbc.update(sql, args);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}
