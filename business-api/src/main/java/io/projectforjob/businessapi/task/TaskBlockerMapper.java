package io.projectforjob.businessapi.task;

import java.util.List;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import io.projectforjob.businessapi.api.InsertId;
import io.projectforjob.businessapi.task.TaskBlocker.OpenHard;
import io.projectforjob.businessapi.task.TaskBlocker.Row;

@Mapper
interface TaskBlockerMapper {

    String BLOCKERS = """
            SELECT id, task_id, reason, severity, status, created_by_member_id, created_at, resolved_by_member_id,
                   resolved_at, resolution, version
            FROM task_blocker WHERE project_id = #{projectId} AND task_id = #{taskId}
            """;

    @Select(BLOCKERS + " ORDER BY id DESC")
    List<Row> list(long projectId, long taskId);

    @Select(BLOCKERS + " AND id = #{blockerId}")
    Row find(long projectId, long taskId, long blockerId);

    @Select("""
            SELECT id, reason FROM task_blocker
            WHERE project_id = #{projectId} AND task_id = #{taskId} AND status = 'OPEN' AND severity = 'HARD'
            ORDER BY id
            """)
    List<OpenHard> openHard(long projectId, long taskId);

    @Insert("""
            INSERT INTO task_blocker (project_id, task_id, severity, status, reason, created_by_member_id)
            VALUES (#{projectId}, #{taskId}, 'HARD', 'OPEN', #{reason}, #{memberId})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    void add(long projectId, long taskId, long memberId, String reason, InsertId key);

    @Update("""
            UPDATE task_blocker
            SET status = 'RESOLVED', resolution = #{resolution}, resolved_by_member_id = #{memberId},
                resolved_at = CURRENT_TIMESTAMP(3), version = version + 1
            WHERE project_id = #{projectId} AND task_id = #{taskId} AND id = #{blockerId}
              AND status = 'OPEN' AND version = #{version}
            """)
    int resolve(long projectId, long taskId, long blockerId, long memberId, int version, String resolution);
}
