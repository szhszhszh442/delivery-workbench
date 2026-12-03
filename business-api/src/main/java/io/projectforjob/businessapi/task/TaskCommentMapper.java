package io.projectforjob.businessapi.task;

import java.util.List;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import io.projectforjob.businessapi.api.InsertId;
import io.projectforjob.businessapi.task.TaskCommentData.CommentRow;
import io.projectforjob.businessapi.task.TaskCommentData.RevisionInfoRow;
import io.projectforjob.businessapi.task.TaskCommentData.RevisionRow;

@Mapper
interface TaskCommentMapper {

    String CURRENT_FIELDS = """
            SELECT c.id, c.task_id, c.parent_comment_id, c.author_member_id, c.current_revision_id,
                r.content_markdown, c.version, c.created_at, c.updated_at
            """;
    String CURRENT_REVISION = """
            JOIN comment_revision r
                ON r.project_id = c.project_id AND r.comment_id = c.id AND r.id = c.current_revision_id
            """;

    @Select(CURRENT_FIELDS + """
            FROM (
                SELECT id, project_id, task_id, parent_comment_id, author_member_id, current_revision_id,
                    version, created_at, updated_at
                FROM discussion_comment
                WHERE project_id = #{projectId} AND task_id = #{taskId} AND current_revision_id IS NOT NULL
                ORDER BY id DESC LIMIT #{limit} OFFSET #{offset}
            ) c
            """ + CURRENT_REVISION + "ORDER BY c.id DESC")
    List<CommentRow> list(long projectId, long taskId, int limit, long offset);

    @Select("SELECT COUNT(*) FROM discussion_comment WHERE project_id = #{projectId} AND task_id = #{taskId}")
    long count(long projectId, long taskId);

    @Select(CURRENT_FIELDS + "FROM discussion_comment c " + CURRENT_REVISION
            + "WHERE c.project_id = #{projectId} AND c.id = #{commentId}")
    CommentRow find(long projectId, long commentId);

    @Select("""
            SELECT EXISTS(SELECT 1 FROM discussion_comment
                WHERE project_id = #{projectId} AND task_id = #{taskId} AND id = #{commentId})
            """)
    boolean existsInTask(long projectId, long taskId, long commentId);

    @Select("""
            SELECT id, comment_id, revision_no, editor_member_id, created_at
            FROM comment_revision WHERE project_id = #{projectId} AND comment_id = #{commentId}
            ORDER BY revision_no DESC LIMIT #{limit} OFFSET #{offset}
            """)
    List<RevisionInfoRow> history(long projectId, long commentId, int limit, long offset);

    @Select("SELECT COUNT(*) FROM comment_revision WHERE project_id = #{projectId} AND comment_id = #{commentId}")
    long countRevisions(long projectId, long commentId);

    @Select("""
            SELECT id, comment_id, revision_no, editor_member_id, created_at, content_markdown
            FROM comment_revision WHERE project_id = #{projectId} AND comment_id = #{commentId} AND id = #{revisionId}
            """)
    RevisionRow revision(long projectId, long commentId, long revisionId);

    @Insert("""
            INSERT INTO discussion_comment (project_id, task_id, parent_comment_id, author_member_id)
            VALUES (#{projectId}, #{taskId}, #{parentCommentId,jdbcType=BIGINT}, #{memberId})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    void create(long projectId, long taskId, Long parentCommentId, long memberId, InsertId key);

    @Insert("""
            INSERT INTO comment_revision (project_id, comment_id, revision_no, content_markdown,
                content_sha256, editor_member_id)
            VALUES (#{projectId}, #{commentId}, #{revisionNo}, #{contentMarkdown},
                SHA2(CONVERT(#{contentMarkdown} USING utf8mb4), 256), #{memberId})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    void append(long projectId, long commentId, int revisionNo, String contentMarkdown, long memberId, InsertId key);

    @Update("""
            UPDATE discussion_comment SET current_revision_id = #{revisionId}, version = #{nextVersion},
                updated_at = CURRENT_TIMESTAMP(3)
            WHERE project_id = #{projectId} AND id = #{commentId} AND version = #{baseVersion}
                AND current_revision_id <=> #{baseRevisionId,jdbcType=BIGINT}
            """)
    int advance(long projectId, long commentId, int baseVersion, Long baseRevisionId, int nextVersion, long revisionId);

    @Insert("""
            INSERT INTO activity_event (project_id, actor_user_id, actor_member_id, event_type, entity_type,
                entity_id, command_id, payload)
            VALUES (#{projectId}, #{actor}, #{memberId}, #{event}, 'COMMENT', #{commentId}, #{commandId}, #{payload})
            """)
    void recordActivity(long projectId, long actor, long memberId, String event, long commentId, long commandId,
            String payload);
}
