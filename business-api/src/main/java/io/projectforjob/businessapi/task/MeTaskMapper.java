package io.projectforjob.businessapi.task;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import io.projectforjob.businessapi.task.TaskData.DutyRow;

@Mapper
interface MeTaskMapper {

    // Cover the duty match without scanning every task under each accessible project.
    String DUTY_FILTER = """
            FROM app_user u
            JOIN workspace_member wm ON wm.user_id = u.id AND wm.status = 'ACTIVE'
            JOIN project_member pm ON pm.workspace_member_id = wm.id AND pm.workspace_id = wm.workspace_id
                AND pm.status = 'ACTIVE' AND pm.role IN ('OWNER','CONTRIBUTOR')
            JOIN project p ON p.id = pm.project_id AND p.workspace_id = wm.workspace_id AND p.status = 'ACTIVE'
            <choose>
                <when test="reviewer">
                    JOIN task t USE INDEX (idx_task_reviewer_status)
                      ON t.project_id = pm.project_id AND t.reviewer_member_id = pm.id
                </when>
                <otherwise>
                    JOIN task t USE INDEX (idx_task_assignee_status)
                      ON t.project_id = pm.project_id AND t.assignee_member_id = pm.id
                </otherwise>
            </choose>
            WHERE u.id = #{userId} AND u.status = 'ACTIVE'
            <if test="status != null">AND t.status = #{status}</if>
            """;

    @Select("""
            <script>
            SELECT p.workspace_id, p.id AS project_id, p.name AS project_name, t.id AS task_id,
                   t.title AS task_title, t.status AS task_status, t.current_submission_id
            FROM (
                SELECT t.project_id, t.id AS task_id
            """ + DUTY_FILTER + """
                ORDER BY t.id DESC LIMIT #{limit} OFFSET #{offset}
            ) matched
            JOIN task t ON t.project_id = matched.project_id AND t.id = matched.task_id
            JOIN project p ON p.id = matched.project_id
            ORDER BY matched.task_id DESC
            </script>
            """)
    List<DutyRow> list(long userId, boolean reviewer, String status, int limit, long offset);

    @Select("<script>SELECT COUNT(*) " + DUTY_FILTER + "</script>")
    long count(long userId, boolean reviewer, String status);
}
