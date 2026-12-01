package io.projectforjob.businessapi.task;

import java.util.List;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Select;

import io.projectforjob.businessapi.api.InsertId;
import io.projectforjob.businessapi.task.TaskDocumentReference.Row;

@Mapper
interface TaskDocumentReferenceMapper {

    String REFERENCES_FOR_TASK = """
            SELECT ref.id, rev.document_id, ref.document_revision_id, rev.revision_no, rev.title, ref.purpose, ref.reason
            FROM task_document_reference ref
            JOIN document_revision rev ON rev.project_id = ref.project_id AND rev.id = ref.document_revision_id
            WHERE ref.project_id = #{projectId} AND ref.task_id = #{taskId}
            """;

    @Select(REFERENCES_FOR_TASK + " ORDER BY ref.id")
    List<Row> list(long projectId, long taskId);

    @Select(REFERENCES_FOR_TASK + " AND ref.purpose IN ('BASIS','PLAN','DELIVERY') ORDER BY ref.id")
    List<Row> listScope(long projectId, long taskId);

    @Select(REFERENCES_FOR_TASK + " AND ref.id = #{referenceId}")
    Row find(long projectId, long taskId, long referenceId);

    @Insert("""
            INSERT INTO task_document_reference (project_id, task_id, document_revision_id, purpose,
                created_by_member_id, reason)
            VALUES (#{projectId}, #{taskId}, #{revisionId}, #{purpose}, #{memberId}, #{reason})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    void add(long projectId, long taskId, long revisionId, String purpose, long memberId, String reason, InsertId key);

    @Delete("""
            DELETE FROM task_document_reference
            WHERE project_id = #{projectId} AND task_id = #{taskId} AND id = #{referenceId}
            """)
    int remove(long projectId, long taskId, long referenceId);
}
