package io.projectforjob.businessapi.task;

import java.time.LocalDateTime;
import java.util.List;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import io.projectforjob.businessapi.api.InsertId;
import io.projectforjob.businessapi.task.AiData.Candidate;
import io.projectforjob.businessapi.task.AiData.CapturedSource;
import io.projectforjob.businessapi.task.AiData.DraftRow;
import io.projectforjob.businessapi.task.AiData.GenerationRow;
import io.projectforjob.businessapi.task.AiData.HandoverActivityRow;
import io.projectforjob.businessapi.task.AiData.ItemRow;
import io.projectforjob.businessapi.task.AiData.Mapping;
import io.projectforjob.businessapi.task.AiData.PublishedEvidenceRow;
import io.projectforjob.businessapi.task.AiData.PublishedNote;
import io.projectforjob.businessapi.task.AiData.SourceRow;

@Mapper
interface AiMapper {

    String HANDOVER_ACTIVITIES = """
            FROM activity_event WHERE project_id = #{projectId} AND entity_type = 'TASK' AND entity_id = #{taskId}
                AND event_type IN ('TASK_CREATED','TASK_READY','TASK_STARTED','TASK_CANCELLED','TASK_RESTORED','TASK_REOPENED')
            """;

    @Select("""
            SELECT g.id, g.project_id, g.requester_member_id, g.kind, g.instructions, g.version,
                   g.target_task_id, a.prompt_version, a.model_profile, a.id AS attempt_id,
                   a.attempt_no, a.status, a.deadline_at, a.error_code, a.error_message, d.id AS draft_id
            FROM ai_generation g
            JOIN ai_attempt a ON a.project_id = g.project_id AND a.generation_id = g.id AND a.id = g.current_attempt_id
            LEFT JOIN ai_draft d ON d.attempt_id = a.id
            WHERE g.project_id = #{projectId} AND g.id = #{generationId}
            """)
    GenerationRow generation(long projectId, long generationId);

    @Insert("""
            INSERT INTO ai_generation (project_id, requester_member_id, kind, instructions, target_task_id)
            VALUES (#{projectId}, #{memberId}, #{kind}, #{instructions}, #{targetTaskId,jdbcType=BIGINT})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    void createGeneration(long projectId, long memberId, String kind, String instructions, Long targetTaskId, InsertId key);

    @Insert("""
            INSERT INTO ai_attempt (project_id, generation_id, attempt_no, status, deadline_at, prompt_version, model_profile)
            VALUES (#{projectId}, #{generationId}, #{attemptNo}, 'PENDING', #{deadlineAt}, #{prompt}, #{profile})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    void createAttempt(long projectId, long generationId, int attemptNo, LocalDateTime deadlineAt, String prompt,
            String profile, InsertId key);

    @Update("""
            UPDATE ai_generation SET current_attempt_id = #{attemptId}, version = #{version}
            WHERE project_id = #{projectId} AND id = #{generationId}
            """)
    void selectAttempt(long projectId, long generationId, long attemptId, int version);

    @Update("""
            UPDATE ai_generation SET version = version + 1
            WHERE project_id = #{projectId} AND id = #{generationId} AND current_attempt_id = #{attemptId}
            """)
    int advanceGeneration(long projectId, long generationId, long attemptId);

    @Select("""
            SELECT 'DOCUMENT' AS type, d.id AS object_id, r.id AS version, d.current_revision_id AS head_version,
                   r.title, r.content_markdown AS content, r.content_sha256 AS sha256
            FROM document d JOIN document_revision r ON r.project_id = d.project_id AND r.document_id = d.id
            WHERE d.project_id = #{projectId} AND d.id = #{documentId} AND r.id = #{revisionId}
            """)
    CapturedSource documentSource(long projectId, long documentId, long revisionId);

    @Select("""
            SELECT 'COMMENT' AS type, c.id AS object_id, r.id AS version, c.current_revision_id AS head_version,
                   '任务讨论' AS title, r.content_markdown AS content, r.content_sha256 AS sha256
            FROM discussion_comment c JOIN comment_revision r ON r.project_id = c.project_id AND r.comment_id = c.id
            WHERE c.project_id = #{projectId} AND c.task_id = #{taskId} AND c.id = #{commentId} AND r.id = #{revisionId}
            """)
    CapturedSource commentSource(long projectId, long taskId, long commentId, long revisionId);

    @Select("SELECT id, event_type, created_at " + HANDOVER_ACTIVITIES + " AND id = #{eventId}")
    HandoverActivityRow handoverActivity(long projectId, long taskId, long eventId);

    @Select("SELECT id, event_type, created_at " + HANDOVER_ACTIVITIES + " ORDER BY id DESC LIMIT #{limit} OFFSET #{offset}")
    List<HandoverActivityRow> handoverActivities(long projectId, long taskId, int limit, long offset);

    @Select("SELECT COUNT(*) " + HANDOVER_ACTIVITIES)
    long countHandoverActivities(long projectId, long taskId);

    @Insert("""
            INSERT INTO ai_source (project_id, attempt_id, ordinal_no, document_id, revision_id, head_revision_id,
                                   title, content_snapshot, content_sha256)
            VALUES (#{projectId}, #{attemptId}, #{ordinal}, #{source.objectId}, #{source.version},
                    #{source.headVersion}, #{source.title}, #{source.content}, #{source.sha256})
            """)
    void saveDocumentSource(long projectId, long attemptId, int ordinal, CapturedSource source);

    @Insert("""
            INSERT INTO ai_source (project_id, attempt_id, ordinal_no, related_task_id, comment_id, comment_revision_id,
                comment_head_revision_id, title, content_snapshot, content_sha256)
            VALUES (#{projectId}, #{attemptId}, #{ordinal}, #{taskId}, #{source.objectId}, #{source.version},
                    #{source.headVersion}, #{source.title}, #{source.content}, #{source.sha256})
            """)
    void saveCommentSource(long projectId, long attemptId, int ordinal, long taskId, CapturedSource source);

    @Insert("""
            INSERT INTO ai_source (project_id, attempt_id, ordinal_no, related_task_id, activity_event_id,
                activity_entity_type, title, content_snapshot, content_sha256)
            VALUES (#{projectId}, #{attemptId}, #{ordinal}, #{taskId}, #{source.objectId},
                    'TASK', #{source.title}, #{source.content}, #{source.sha256})
            """)
    void saveActivitySource(long projectId, long attemptId, int ordinal, long taskId, CapturedSource source);

    @Insert("""
            INSERT INTO ai_source (project_id, attempt_id, ordinal_no, task_id, task_version, title, content_snapshot, content_sha256)
            VALUES (#{projectId}, #{attemptId}, 1, #{taskId}, #{version}, #{title}, #{content}, #{sha256})
            """)
    void saveTargetSource(long projectId, long attemptId, long taskId, int version, String title, String content, String sha256);

    @Select("""
            SELECT ordinal_no, CASE WHEN task_id IS NOT NULL THEN 'TASK' WHEN comment_id IS NOT NULL THEN 'COMMENT'
                       WHEN activity_event_id IS NOT NULL THEN 'ACTIVITY' ELSE 'DOCUMENT' END AS type,
                   COALESCE(document_id, task_id, comment_id, activity_event_id) AS object_id,
                   COALESCE(revision_id, task_version, comment_revision_id, activity_event_id) AS version,
                   COALESCE(head_revision_id, task_version, comment_head_revision_id, activity_event_id) AS head_version,
                   title, content_snapshot, content_sha256
            FROM ai_source WHERE project_id = #{projectId} AND attempt_id = #{attemptId} ORDER BY ordinal_no
            """)
    List<SourceRow> sources(long projectId, long attemptId);

    @Select("""
            SELECT a.project_id, a.generation_id, a.id AS attempt_id
            FROM ai_attempt a JOIN (
                SELECT MIN(queued.id) AS attempt_id
                FROM ai_attempt queued
                JOIN ai_generation g ON g.project_id = queued.project_id AND g.id = queued.generation_id
                    AND g.current_attempt_id = queued.id
                WHERE queued.status = 'PENDING'
                   OR (queued.status = 'RUNNING' AND queued.deadline_at <= CURRENT_TIMESTAMP(3))
                GROUP BY queued.project_id
                ORDER BY attempt_id LIMIT 20
            ) project_heads ON project_heads.attempt_id = a.id
            ORDER BY a.id
            """)
    List<Candidate> candidates();

    @Select("SELECT status = 'ACTIVE' FROM project WHERE id = #{projectId}")
    boolean activeProject(long projectId);

    @Update("""
            UPDATE ai_attempt SET status = 'RUNNING', started_at = CURRENT_TIMESTAMP(3)
            WHERE project_id = #{projectId} AND id = #{attemptId} AND status = 'PENDING'
            """)
    int claim(long projectId, long attemptId);

    @Update("""
            UPDATE ai_attempt SET status = #{status}, finished_at = CURRENT_TIMESTAMP(3),
                error_code = #{code,jdbcType=VARCHAR}, error_message = #{message,jdbcType=VARCHAR},
                model_id = #{modelId,jdbcType=VARCHAR}, input_tokens = #{inputTokens,jdbcType=INTEGER},
                output_tokens = #{outputTokens,jdbcType=INTEGER}
            WHERE project_id = #{projectId} AND id = #{attemptId} AND status = #{previousStatus}
            """)
    int finish(long projectId, long attemptId, String previousStatus, String status, String code, String message,
            String modelId, Integer inputTokens, Integer outputTokens);

    @Insert("""
            INSERT INTO ai_draft (project_id, generation_id, attempt_id, status, original_output)
            VALUES (#{projectId}, #{generationId}, #{attemptId}, 'OPEN', #{output})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    void createDraft(long projectId, long generationId, long attemptId, String output, InsertId key);

    @Select("""
            SELECT d.id, d.project_id, d.generation_id, d.attempt_id, g.requester_member_id, g.kind, g.target_task_id,
                   d.status, d.version, d.original_output
            FROM ai_draft d JOIN ai_generation g ON g.project_id = d.project_id AND g.id = d.generation_id
            WHERE d.project_id = #{projectId} AND d.id = #{draftId}
            """)
    DraftRow draft(long projectId, long draftId);

    @Select("""
            SELECT id, item_key, origin_key, parent_item_key, content, source_refs, status, human_modified
            FROM ai_draft_item WHERE project_id = #{projectId} AND draft_id = #{draftId} ORDER BY position, id
            """)
    List<ItemRow> items(long projectId, long draftId);

    @Insert("""
            INSERT INTO ai_draft_item (project_id, draft_id, item_key, origin_key, parent_item_key, position,
                    content, source_refs, status, human_modified, edited_by_member_id, edited_at)
            VALUES (#{projectId}, #{draftId}, #{itemKey}, #{originKey,jdbcType=VARCHAR}, #{parentKey,jdbcType=VARCHAR},
                    #{position}, #{content}, #{sourceRefs}, 'AVAILABLE', #{humanModified}, #{memberId,jdbcType=BIGINT},
                    IF(#{humanModified}, CURRENT_TIMESTAMP(3), NULL))
            """)
    void addItem(long projectId, long draftId, String itemKey, String originKey, String parentKey, int position,
            String content, String sourceRefs, boolean humanModified, Long memberId);

    @Update("""
            UPDATE ai_draft_item SET parent_item_key = #{parentKey,jdbcType=VARCHAR}, position = #{position},
                content = #{content}, source_refs = #{sourceRefs},
                human_modified = human_modified OR #{changed},
                edited_by_member_id = IF(#{changed}, #{memberId}, edited_by_member_id),
                edited_at = IF(#{changed}, CURRENT_TIMESTAMP(3), edited_at)
            WHERE project_id = #{projectId} AND draft_id = #{draftId} AND id = #{itemId} AND status = 'AVAILABLE'
            """)
    int editItem(long projectId, long draftId, long itemId, String parentKey, int position,
            String content, String sourceRefs, boolean changed, long memberId);

    @Delete("""
            DELETE FROM ai_draft_item WHERE project_id = #{projectId} AND draft_id = #{draftId}
                AND id = #{itemId} AND status = 'AVAILABLE'
            """)
    int removeItem(long projectId, long draftId, long itemId);

    @Update("""
            UPDATE ai_draft SET status = #{status}, version = version + 1
            WHERE project_id = #{projectId} AND id = #{draftId} AND version = #{version}
            """)
    int advanceDraft(long projectId, long draftId, int version, String status);

    @Select("""
            SELECT i.item_key, CAST(a.task_id AS CHAR) AS task_id FROM ai_adoption_item a
            JOIN ai_draft_item i ON i.project_id = a.project_id AND i.draft_id = a.draft_id AND i.id = a.draft_item_id
            WHERE a.project_id = #{projectId} AND a.draft_id = #{draftId} ORDER BY a.adoption_id, i.id
            """)
    List<Mapping> mappings(long projectId, long draftId);

    @Insert("""
            INSERT INTO ai_adoption (project_id, draft_id, draft_version, actor_member_id, selected_content_snapshot,
                                     source_check_snapshot)
            VALUES (#{projectId}, #{draftId}, #{version}, #{memberId}, #{content}, #{sources})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    void createAdoption(long projectId, long draftId, int version, long memberId, String content, String sources, InsertId key);

    @Update("UPDATE ai_adoption SET command_id = #{commandId} WHERE id = #{adoptionId}")
    void linkAdoptionCommand(long adoptionId, long commandId);

    @Insert("""
            INSERT INTO ai_adoption_item (project_id, draft_id, adoption_id, draft_item_id, task_id)
            VALUES (#{projectId}, #{draftId}, #{adoptionId}, #{itemId}, #{taskId})
            """)
    void mapAdoption(long projectId, long draftId, long adoptionId, long itemId, long taskId);

    @Update("""
            UPDATE ai_draft_item SET status = 'ADOPTED' WHERE project_id = #{projectId} AND draft_id = #{draftId}
                AND id = #{itemId} AND status = 'AVAILABLE'
            """)
    int adoptItem(long projectId, long draftId, long itemId);

    @Insert("""
            INSERT INTO ai_note_publication (project_id, draft_id, adoption_id, draft_item_id, task_id, document_id,
                document_revision_id) VALUES (#{projectId}, #{draftId}, #{adoptionId}, #{itemId}, #{taskId}, #{documentId}, #{revisionId})
            """)
    void publishNote(long projectId, long draftId, long adoptionId, long itemId, long taskId, long documentId, long revisionId);

    @Select("""
            SELECT CAST(document_id AS CHAR) AS document_id, CAST(document_revision_id AS CHAR) AS document_revision_id
            FROM ai_note_publication WHERE project_id = #{projectId} AND draft_id = #{draftId}
            """)
    PublishedNote publishedNote(long projectId, long draftId);

    @Select("""
            SELECT d.attempt_id, CAST(JSON_EXTRACT(a.selected_content_snapshot, '$[0].sourceRefs') AS CHAR) AS source_refs
            FROM ai_note_publication p
            JOIN ai_adoption a ON a.project_id = p.project_id AND a.draft_id = p.draft_id AND a.id = p.adoption_id
            JOIN ai_draft d ON d.project_id = p.project_id AND d.id = p.draft_id
            WHERE p.project_id = #{projectId} AND p.document_id = #{documentId} AND p.document_revision_id = #{revisionId}
            """)
    PublishedEvidenceRow publishedEvidence(long projectId, long documentId, long revisionId);

    @Select("""
            SELECT EXISTS (SELECT 1 FROM ai_note_publication
                WHERE project_id = #{projectId} AND task_id = #{taskId} AND document_id = #{documentId})
            """)
    boolean hasPublishedDocument(long projectId, long taskId, long documentId);
}
