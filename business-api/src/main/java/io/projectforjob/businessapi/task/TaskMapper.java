package io.projectforjob.businessapi.task;

import java.time.LocalDateTime;
import java.util.List;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import io.projectforjob.businessapi.api.InsertId;
import io.projectforjob.businessapi.task.TaskData.Filters;
import io.projectforjob.businessapi.task.TaskData.OverviewBlockerRow;
import io.projectforjob.businessapi.task.TaskData.Row;
import io.projectforjob.businessapi.task.TaskData.Scope;
import io.projectforjob.businessapi.task.TaskData.StatusCount;
import io.projectforjob.businessapi.task.TaskData.SummaryRow;

@Mapper
interface TaskMapper {

    String FILTERS = """
            WHERE project_id = #{projectId}
            <if test="filters.status != null">AND status = #{filters.status}</if>
            <if test="filters.assigneeMemberId != null">AND assignee_member_id = #{filters.assigneeMemberId}</if>
            <if test="filters.reviewerMemberId != null">AND reviewer_member_id = #{filters.reviewerMemberId}</if>
            <if test="filters.parentTaskId != null">AND parent_task_id = #{filters.parentTaskId}</if>
            <if test="filters.q != null">AND LOCATE(#{filters.q}, title) > 0</if>
            """;

    @Select("""
            <script>
            SELECT t.id, t.project_id, t.parent_task_id, t.title, t.status, t.creator_member_id,
                   t.assignee_member_id, t.reviewer_member_id, t.version, t.parent_exclusion_reason
            FROM (
                SELECT id FROM task
                <if test="filters.status != null and filters.reviewerMemberId == null and filters.parentTaskId == null">
                    <choose>
                        <when test="filters.assigneeMemberId == null">USE INDEX (idx_task_status)</when>
                        <when test="filters.q == null">USE INDEX (idx_task_assignee_status)</when>
                    </choose>
                </if>
            """ + FILTERS + """
                ORDER BY id DESC LIMIT #{limit} OFFSET #{offset}
            ) matched
            JOIN task t ON t.id = matched.id
            ORDER BY matched.id DESC
            </script>
            """)
    List<SummaryRow> list(long projectId, Filters filters, int limit, long offset);

    @Select("<script>SELECT COUNT(*) FROM task " + FILTERS + "</script>")
    long count(long projectId, Filters filters);

    @Select("SELECT status, COUNT(*) AS count FROM task WHERE project_id = #{projectId} GROUP BY status ORDER BY status")
    List<StatusCount> countByStatus(long projectId);

    String ACTIVE_BLOCKERS = """
            FROM task_blocker b JOIN task t ON t.project_id = b.project_id AND t.id = b.task_id
            WHERE b.project_id = #{projectId} AND b.status = 'OPEN' AND b.severity = 'HARD'
                AND t.status NOT IN ('DONE', 'CANCELLED')
            """;

    @Select("SELECT b.id, b.task_id, t.title AS task_title, t.status AS task_status, b.reason "
            + ACTIVE_BLOCKERS + " ORDER BY b.id DESC LIMIT #{limit} OFFSET #{offset}")
    List<OverviewBlockerRow> overviewBlockers(long projectId, int limit, long offset);

    @Select("SELECT COUNT(*) " + ACTIVE_BLOCKERS)
    long countOverviewBlockers(long projectId);

    String TASK_COLUMNS = """
            SELECT id, project_id, parent_task_id, title, goal, expected_outcome, acceptance_criteria,
                   open_questions, execution_notes, status, creator_member_id, assignee_member_id,
                   reviewer_member_id, current_submission_id, submission_seq, version, created_at, updated_at,
                   cancelled_from_status, terminal_reason, parent_exclusion_reason, parent_excluded_by_member_id,
                   parent_excluded_at
            FROM task WHERE project_id = #{projectId}
            """;

    @Select(TASK_COLUMNS + " AND id = #{taskId}")
    Row find(long projectId, long taskId);

    @Select(TASK_COLUMNS + " AND parent_task_id = #{taskId} AND status NOT IN ('DONE','CANCELLED') ORDER BY id")
    List<Row> openChildren(long projectId, long taskId);

    @Update("""
            UPDATE task SET status = 'CANCELLED', cancelled_from_status = #{status}, terminal_reason = #{reason},
                current_submission_id = NULL, updated_at = #{now}, version = version + 1
            WHERE project_id = #{projectId} AND id = #{taskId} AND status = #{status} AND version = #{version}
            """)
    int cancel(long projectId, long taskId, String status, int version, String reason, LocalDateTime now);

    @Update("""
            UPDATE task SET status = #{target}, cancelled_from_status = NULL, terminal_reason = NULL,
                parent_exclusion_reason = NULL, parent_excluded_by_member_id = NULL, parent_excluded_at = NULL,
                updated_at = CURRENT_TIMESTAMP(3), version = version + 1
            WHERE project_id = #{projectId} AND id = #{taskId} AND status = #{status} AND version = #{version}
            """)
    int reactivate(long projectId, long taskId, String status, int version, String target);

    @Update("""
            UPDATE task SET parent_exclusion_reason = #{reason}, parent_excluded_by_member_id = #{memberId},
                parent_excluded_at = CURRENT_TIMESTAMP(3), updated_at = CURRENT_TIMESTAMP(3), version = version + 1
            WHERE project_id = #{projectId} AND id = #{taskId} AND status = 'CANCELLED' AND version = #{version}
                AND parent_task_id IS NOT NULL AND parent_excluded_at IS NULL
            """)
    int exclude(long projectId, long taskId, int version, long memberId, String reason);

    @Insert("""
            INSERT INTO task
                (project_id, parent_task_id, title, goal, expected_outcome, acceptance_criteria, open_questions,
                 execution_notes, status, creator_member_id)
            VALUES
                (#{projectId}, #{parentTaskId,jdbcType=BIGINT}, #{scope.title}, #{scope.goal}, #{scope.expectedOutcome},
                 #{criteria}, #{questions},
                 '', 'DRAFT', #{memberId})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    void create(long projectId, long memberId, Long parentTaskId, Scope scope, String criteria, String questions,
            InsertId key);

    @Update("""
            UPDATE task
            SET title = #{scope.title}, goal = #{scope.goal}, expected_outcome = #{scope.expectedOutcome},
                acceptance_criteria = #{criteria}, open_questions = #{questions}, version = version + 1,
                updated_at = CURRENT_TIMESTAMP(3)
            WHERE project_id = #{projectId} AND id = #{taskId} AND status = #{status} AND version = #{version}
            """)
    int updateScope(long projectId, long taskId, String status, int version, Scope scope, String criteria,
            String questions);

    @Update("""
            UPDATE task SET execution_notes = #{notes}, updated_at = CURRENT_TIMESTAMP(3), version = version + 1
            WHERE project_id = #{projectId} AND id = #{taskId} AND version = #{version}
            """)
    int updateExecutionNotes(long projectId, long taskId, int version, String notes);

    @Update("""
            UPDATE task SET version = version + 1, updated_at = CURRENT_TIMESTAMP(3)
            WHERE project_id = #{projectId} AND id = #{taskId} AND status = #{status} AND version = #{version}
            """)
    int advanceScopeVersion(long projectId, long taskId, String status, int version);

    @Update("""
            UPDATE task SET status = 'READY', version = version + 1, updated_at = CURRENT_TIMESTAMP(3)
            WHERE project_id = #{projectId} AND id = #{taskId} AND status = 'DRAFT' AND version = #{version}
            """)
    int markReady(long projectId, long taskId, int version);

    @Update("""
            UPDATE task SET assignee_member_id = #{memberId},
                reviewer_member_id = CASE WHEN reviewer_member_id = #{memberId} THEN NULL ELSE reviewer_member_id END,
                version = version + 1, updated_at = CURRENT_TIMESTAMP(3)
            WHERE project_id = #{projectId} AND id = #{taskId} AND status = 'READY'
              AND version = #{version} AND assignee_member_id IS NULL
            """)
    int claim(long projectId, long taskId, int version, long memberId);

    @Update("""
            UPDATE task SET status = 'IN_PROGRESS', version = version + 1, updated_at = CURRENT_TIMESTAMP(3)
            WHERE project_id = #{projectId} AND id = #{taskId} AND status = 'READY'
              AND version = #{version} AND assignee_member_id = #{memberId}
            """)
    int start(long projectId, long taskId, int version, long memberId);

    @Update("""
            UPDATE task SET assignee_member_id = #{assignee,jdbcType=BIGINT},
                reviewer_member_id = #{reviewer,jdbcType=BIGINT},
                version = version + 1, updated_at = CURRENT_TIMESTAMP(3)
            WHERE project_id = #{projectId} AND id = #{taskId}
              AND status IN ('DRAFT','READY','IN_PROGRESS','IN_REVIEW') AND version = #{version}
            """)
    int assign(long projectId, long taskId, int version, Long assignee, Long reviewer);

    @Insert("""
            INSERT INTO activity_event
                (project_id, actor_user_id, actor_member_id, event_type, entity_type, entity_id, command_id, payload)
            VALUES (#{projectId}, #{userId}, #{memberId}, #{type}, 'TASK', #{taskId}, #{commandId}, #{payload})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "eventId.id")
    void recordActivity(long projectId, long userId, long memberId, String type, long taskId, long commandId,
            String payload, InsertId eventId);
}
