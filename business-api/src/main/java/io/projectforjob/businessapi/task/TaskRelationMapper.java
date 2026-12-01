package io.projectforjob.businessapi.task;

import java.util.List;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Select;

import io.projectforjob.businessapi.api.InsertId;
import io.projectforjob.businessapi.task.TaskRelation.Edge;
import io.projectforjob.businessapi.task.TaskRelation.Row;

@Mapper
interface TaskRelationMapper {

    String RELATIONS = """
            SELECT r.id, r.kind, r.from_task_id, r.to_task_id, f.title AS from_title, t.title AS to_title,
                   f.status AS from_status, t.status AS to_status, f.version AS from_version, t.version AS to_version,
                   r.reason
            FROM task_relation r
            JOIN task f ON f.project_id = r.project_id AND f.id = r.from_task_id
            JOIN task t ON t.project_id = r.project_id AND t.id = r.to_task_id
            WHERE r.project_id = #{projectId} AND (r.from_task_id = #{taskId} OR r.to_task_id = #{taskId})
            """;

    @Select(RELATIONS + " ORDER BY r.id")
    List<Row> list(long projectId, long taskId);

    @Select(RELATIONS + " AND r.id = #{relationId}")
    Row find(long projectId, long taskId, long relationId);

    @Select("""
            SELECT EXISTS (
                SELECT 1 FROM task_relation
                WHERE project_id = #{projectId} AND from_task_id = #{fromTaskId} AND to_task_id = #{toTaskId}
                  AND kind = 'PRECEDES'
            )
            """)
    boolean precedes(long projectId, long fromTaskId, long toTaskId);

    @Select("""
            SELECT from_task_id, to_task_id FROM task_relation WHERE project_id = #{projectId} AND kind = 'PRECEDES'
            UNION ALL
            SELECT id AS from_task_id, parent_task_id AS to_task_id FROM task
            WHERE project_id = #{projectId} AND parent_task_id IS NOT NULL AND parent_excluded_at IS NULL
            """)
    List<Edge> graph(long projectId);

    @Insert("""
            INSERT INTO task_relation (project_id, from_task_id, to_task_id, kind, created_by_member_id, reason)
            VALUES (#{projectId}, #{fromTaskId}, #{toTaskId}, 'PRECEDES', #{memberId}, #{reason})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    void add(long projectId, long fromTaskId, long toTaskId, long memberId, String reason, InsertId key);

    @Delete("DELETE FROM task_relation WHERE project_id = #{projectId} AND id = #{relationId}")
    int remove(long projectId, long relationId);
}
