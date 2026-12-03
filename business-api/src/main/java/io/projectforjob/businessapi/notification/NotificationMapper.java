package io.projectforjob.businessapi.notification;

import java.util.List;
import java.util.Set;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import io.projectforjob.businessapi.notification.NotificationData.Delivery;
import io.projectforjob.businessapi.notification.NotificationData.Row;

@Mapper
interface NotificationMapper {

    String RECIPIENT = """
            JOIN workspace_member wm ON wm.id = pm.workspace_member_id AND wm.status = 'ACTIVE'
            JOIN app_user u ON u.id = wm.user_id AND u.status = 'ACTIVE'
            """;
    // The composite recipient foreign key guarantees that the member belongs to the notification's project.
    String INBOX = """
            FROM notification n
            JOIN project_member pm ON pm.id = n.recipient_member_id AND pm.status = 'ACTIVE'
            """ + RECIPIENT;
    String INBOX_FILTER = "WHERE u.id = #{userId} AND (NOT #{unreadOnly} OR n.read_at IS NULL)";
    String COLUMNS = """
            SELECT n.id, p.workspace_id, n.project_id, p.name AS project_name, t.id AS task_id,
                t.title AS task_title, n.kind, n.created_at, n.read_at
            """;
    String CONTEXT = """
            JOIN project p ON p.id = n.project_id
            JOIN activity_event e ON e.project_id = n.project_id AND e.id = n.event_id
            LEFT JOIN task t ON e.entity_type = 'TASK' AND t.project_id = n.project_id AND t.id = e.entity_id
            """;

    @Select(COLUMNS + """
            FROM (
                SELECT n.id
            """ + INBOX + INBOX_FILTER + """

                ORDER BY n.id DESC LIMIT #{limit} OFFSET #{offset}
            ) matched
            JOIN notification n ON n.id = matched.id
            """ + CONTEXT + "ORDER BY matched.id DESC")
    List<Row> list(long userId, boolean unreadOnly, int limit, long offset);

    @Select("SELECT COUNT(*) " + INBOX + INBOX_FILTER)
    long count(long userId, boolean unreadOnly);

    @Select(COLUMNS + INBOX + CONTEXT + "WHERE n.id = #{id} AND u.id = #{userId}")
    Row find(long userId, long id);

    @Update("""
            UPDATE notification n
            JOIN project_member pm ON pm.id = n.recipient_member_id AND pm.project_id = n.project_id
                AND pm.status = 'ACTIVE'
            """ + RECIPIENT + """
            SET n.read_at = COALESCE(n.read_at, CURRENT_TIMESTAMP(3)) WHERE n.id = #{id} AND u.id = #{userId}
            """)
    void markRead(long userId, long id);

    String SKIP_DEFERRED_PROJECTS = """
            <if test="!deferredProjects.isEmpty()">
                AND project_id NOT IN
                <foreach collection="deferredProjects" item="project" open="(" separator="," close=")">
                    #{project}
                </foreach>
            </if>
            """;

    @Select("""
            <script>
            SELECT id, project_id, event_id, attempts FROM notification_delivery
            WHERE status = 'RUNNING' AND lease_until &lt;= CURRENT_TIMESTAMP(3)
            """ + SKIP_DEFERRED_PROJECTS + """
            ORDER BY lease_until, id LIMIT 1 FOR UPDATE SKIP LOCKED
            </script>
            """)
    Delivery expired(@Param("deferredProjects") Set<Long> deferredProjects);

    @Select("""
            <script>
            SELECT id, project_id, event_id, attempts FROM notification_delivery
            WHERE status = 'PENDING' AND next_attempt_at &lt;= CURRENT_TIMESTAMP(3)
            """ + SKIP_DEFERRED_PROJECTS + """
            ORDER BY next_attempt_at, id LIMIT 1 FOR UPDATE SKIP LOCKED
            </script>
            """)
    Delivery pending(@Param("deferredProjects") Set<Long> deferredProjects);

    @Update("""
            UPDATE notification_delivery SET status = 'RUNNING', attempts = attempts + 1,
                lease_until = TIMESTAMPADD(SECOND, 30, CURRENT_TIMESTAMP(3)) WHERE id = #{id}
            """)
    void claim(long id);

    @Update("""
            UPDATE notification_delivery SET status = 'DONE', lease_until = NULL, last_error = NULL
            WHERE id = #{id} AND status = 'RUNNING' AND attempts = #{attempt}
                AND lease_until > CURRENT_TIMESTAMP(3)
            """)
    int complete(long id, int attempt);

    @Insert("""
            INSERT INTO notification (project_id, event_id, recipient_member_id, kind)
            SELECT d.project_id, d.event_id, pm.id, e.event_type
            FROM notification_delivery d
            JOIN activity_event e ON e.project_id = d.project_id AND e.id = d.event_id
            CROSS JOIN JSON_TABLE(d.recipient_member_ids, '$[*]' COLUMNS (member_id BIGINT PATH '$' ERROR ON ERROR)) targets
            JOIN project_member pm ON pm.project_id = d.project_id AND pm.id = targets.member_id AND pm.status = 'ACTIVE'
            """ + RECIPIENT + """
            WHERE d.id = #{deliveryId}
            ON DUPLICATE KEY UPDATE id = notification.id
            """)
    void deliver(long deliveryId);

    @Update("""
            UPDATE notification_delivery SET status = 'PENDING', lease_until = NULL, last_error = #{error},
                next_attempt_at = TIMESTAMPADD(SECOND, #{delaySeconds}, CURRENT_TIMESTAMP(3))
            WHERE id = #{id} AND status = 'RUNNING' AND attempts = #{attempt}
            """)
    void retry(long id, int attempt, int delaySeconds, String error);
}
