package io.projectforjob.businessapi.task;

import java.util.List;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import io.projectforjob.businessapi.api.InsertId;

@Mapper
interface TaskChecklistMapper {

    String ITEMS = """
            SELECT id, item_text AS text, checked, version FROM task_checklist_item
            WHERE project_id = #{projectId} AND task_id = #{taskId}
            """;

    @Select(ITEMS + " ORDER BY id")
    List<Row> list(long projectId, long taskId);

    @Select(ITEMS + " AND id = #{itemId}")
    Row find(long projectId, long taskId, long itemId);

    @Select("SELECT COUNT(*) FROM task_checklist_item WHERE project_id = #{projectId} AND task_id = #{taskId}")
    int count(long projectId, long taskId);

    @Insert("INSERT INTO task_checklist_item (project_id, task_id, item_text) VALUES (#{projectId}, #{taskId}, #{text})")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    void add(long projectId, long taskId, String text, InsertId key);

    @Update("""
            UPDATE task_checklist_item SET item_text = #{text}, checked = #{checked}, version = version + 1
            WHERE project_id = #{projectId} AND task_id = #{taskId} AND id = #{itemId} AND version = #{version}
            """)
    int update(long projectId, long taskId, long itemId, int version, String text, boolean checked);

    @Delete("""
            DELETE FROM task_checklist_item
            WHERE project_id = #{projectId} AND task_id = #{taskId} AND id = #{itemId} AND version = #{version}
            """)
    int delete(long projectId, long taskId, long itemId, int version);

    record Row(long id, String text, boolean checked, int version) {
        Item view() {
            return new Item(Long.toString(id), text, checked, version);
        }
    }

    record Item(String id, String text, boolean checked, int version) {
    }
}
