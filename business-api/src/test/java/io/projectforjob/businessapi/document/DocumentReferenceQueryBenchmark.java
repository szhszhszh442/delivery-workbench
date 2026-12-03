package io.projectforjob.businessapi.document;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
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

/** Opt-in via Maven -Dtest=DocumentReferenceQueryBenchmark. The fixture is rolled back. */
@SpringBootTest(properties = {"workbench.notifications.polling-enabled=false", "logging.level.root=WARN"})
@Transactional
class DocumentReferenceQueryBenchmark {

    private static final String DIGITS = """
            WITH digit(d) AS (SELECT 0 UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3
                UNION ALL SELECT 4 UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7
                UNION ALL SELECT 8 UNION ALL SELECT 9)
            """;

    @Autowired JdbcTemplate jdbc;
    @Autowired SqlSessionTemplate mybatis;
    @Autowired DocumentMapper documents;

    @Test
    void measuresReferencesAcrossAllRevisionsAndAHeavilyReferencedRevision() {
        long user = insert("INSERT INTO app_user(login_name,display_name,password_hash,status) VALUES (?, '文档测量', 'unusable', 'ACTIVE')",
                "document-benchmark-" + UUID.randomUUID());
        long workspace = insert("INSERT INTO workspace(name,created_by_user_id) VALUES ('文档测量', ?)", user);
        long workspaceMember = insert("INSERT INTO workspace_member(workspace_id,user_id,role,status) VALUES (?, ?, 'MEMBER', 'ACTIVE')",
                workspace, user);
        long project = insert("INSERT INTO project(workspace_id,name,goal,status,created_by_user_id) VALUES (?, '文档测量', '', 'ACTIVE', ?)",
                workspace, user);
        long owner = insert("""
                INSERT INTO project_member(workspace_id,project_id,workspace_member_id,role,status)
                VALUES (?, ?, ?, 'OWNER', 'ACTIVE')
                """, workspace, project, workspaceMember);
        long document = createDocument(project, owner, "长期需求");
        long other = createDocument(project, owner, "其他需求");
        long revision = jdbc.queryForObject("SELECT id FROM document_revision WHERE document_id=? AND revision_no=1", Long.class, document);
        jdbc.update("""
                INSERT INTO task(project_id,title,goal,expected_outcome,acceptance_criteria,open_questions,
                    execution_notes,status,creator_member_id)
                """ + DIGITS + """
                , samples AS (SELECT a.d*10000+b.d*1000+c.d*100+e.d*10+f.d AS seq
                    FROM digit a CROSS JOIN digit b CROSS JOIN digit c CROSS JOIN digit e CROSS JOIN digit f WHERE a.d < 4)
                SELECT ?, CONCAT('交付任务 ',LPAD(seq,5,'0')), '', '', JSON_ARRAY(), JSON_ARRAY(), REPEAT('执行记录',300),
                    IF(MOD(seq,4)=0,'CANCELLED','IN_PROGRESS'), ? FROM samples ORDER BY seq
                """, project, owner);
        jdbc.update("""
                INSERT INTO task_document_reference(project_id, task_id, document_revision_id, purpose, created_by_member_id, reason)
                SELECT t.project_id,t.id,r.id,'BASIS',?,REPEAT('使用说明',45)
                FROM task t JOIN document_revision r ON r.project_id=t.project_id
                    AND r.document_id=IF(RIGHT(t.title,5)<'25000',?,?)
                    AND r.revision_no=MOD(CAST(RIGHT(t.title,5) AS UNSIGNED),200)+1
                WHERE t.project_id=? ORDER BY t.id
                """, owner, document, other, project);
        jdbc.update("""
                INSERT INTO task_document_reference(project_id, task_id, document_revision_id, purpose, created_by_member_id, reason)
                SELECT project_id,id,?,'PLAN',?,REPEAT('使用说明',45)
                FROM task WHERE project_id=? ORDER BY id LIMIT 20000
                """, revision, owner, project);

        assertThat(documents.countReferencingTasks(project, other, null)).isEqualTo(15_000);
        measureScope(project, document, null, "all", 25_000, "19999", "BASIS", 45_000);
        measureScope(project, document, revision, "fixed", 12_000, "07999", "PLAN", 20_125);
    }

    private long createDocument(long project, long owner, String title) {
        long document = insert("INSERT INTO document(project_id,kind,title,created_by_member_id) VALUES (?, 'REQUIREMENT', ?, ?)",
                project, title, owner);
        jdbc.update("""
                INSERT INTO document_revision(project_id,document_id,revision_no,title,content_markdown,content_sha256,
                    editor_member_id,change_note)
                """ + DIGITS + """
                SELECT ?,?,a.d*100+b.d*10+c.d+1,CONCAT('修订 ',a.d,b.d,c.d),REPEAT('材料正文',500),REPEAT('0',64),?, '测试修订'
                FROM digit a CROSS JOIN digit b CROSS JOIN digit c WHERE a.d < 2 ORDER BY a.d,b.d,c.d
                """, project, document, owner);
        return document;
    }

    private void measureScope(long project, long document, Long revision, String label, long deepOffset, String deepSuffix,
            String deepPurpose, long total) {
        Map<String, Object> parameters = new HashMap<>(Map.of("projectId", project, "documentId", document));
        parameters.put("revisionId", revision);
        explain(label + "_count", "countReferencingTasks", parameters);
        measure(label + "_count", () -> documents.countReferencingTasks(project, document, revision), total);
        parameters.put("limit", 20);
        measurePage(parameters, project, document, revision, label + "_first", 0, "19999", "PLAN");
        measurePage(parameters, project, document, revision, label + "_deep", deepOffset, deepSuffix, deepPurpose);
    }

    private void measurePage(Map<String, Object> parameters, long project, long document, Long revision, String label,
            long offset, String firstSuffix, String purpose) {
        parameters.put("offset", offset);
        var leadingTable = plan("EXPLAIN FORMAT=TRADITIONAL", "referencingTasks", parameters, "table");
        assertThat(leadingTable).as("first outer input for %s", label).startsWith("<derived");
        var page = documents.referencingTasks(project, document, revision, 20, offset);
        assertThat(page).hasSize(20);
        assertThat(page.getFirst().taskTitle()).endsWith(firstSuffix);
        assertThat(page.getFirst().purpose()).isEqualTo(purpose);
        assertThat(page.stream().map(DocumentData.ReferencingTaskRow::referenceId).toList())
                .isSortedAccordingTo(Comparator.reverseOrder());
        if (revision != null) {
            assertThat(page).allSatisfy(row -> assertThat(row.documentRevisionId()).isEqualTo(revision));
        }
        explain(label, "referencingTasks", parameters);
        measure(label, () -> documents.referencingTasks(project, document, revision, 20, offset), page);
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
        System.out.printf(Locale.ROOT, "DOCUMENT REFERENCES TIMING %s median_ms=%.3f%n", label, samples[3]);
    }

    private void explain(String label, String method, Map<String, Object> parameters) {
        System.out.println("DOCUMENT REFERENCES PLAN " + label + "\n" + plan("EXPLAIN ANALYZE", method, parameters, null));
    }

    private String plan(String command, String method, Map<String, Object> parameters, String column) {
        var mapped = mybatis.getConfiguration().getMappedStatement(DocumentMapper.class.getName() + "." + method);
        var sql = mapped.getBoundSql(parameters);
        return jdbc.execute((ConnectionCallback<String>) connection -> {
            try (var query = connection.prepareStatement(command + " " + sql.getSql())) {
                mybatis.getConfiguration().newParameterHandler(mapped, parameters, sql).setParameters(query);
                try (var rows = query.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                    return column == null ? rows.getString(1) : rows.getString(column);
                }
            }
        });
    }

    private long insert(String sql, Object... args) {
        jdbc.update(sql, args);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}
