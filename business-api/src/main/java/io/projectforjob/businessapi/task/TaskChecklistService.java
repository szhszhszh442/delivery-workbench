package io.projectforjob.businessapi.task;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import io.projectforjob.businessapi.api.ApiFailure;
import io.projectforjob.businessapi.api.InsertId;
import io.projectforjob.businessapi.directory.DirectoryCommands.Reply;
import io.projectforjob.businessapi.directory.DirectoryCommands.Saved;
import io.projectforjob.businessapi.directory.DirectoryService;
import io.projectforjob.businessapi.task.TaskChecklistMapper.Item;
import io.projectforjob.businessapi.task.TaskChecklistMapper.Row;
import io.projectforjob.businessapi.task.TaskService.TaskAccess;

@Service
class TaskChecklistService {

    private static final int ITEM_LIMIT = 100;

    private final TaskChecklistMapper items;
    private final TaskService tasks;
    private final DirectoryService directory;

    TaskChecklistService(TaskChecklistMapper items, TaskService tasks, DirectoryService directory) {
        this.items = items;
        this.tasks = tasks;
        this.directory = directory;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Checklist list(String login, long projectId, long taskId) {
        directory.projectAccess(directory.user(login), projectId);
        tasks.find(projectId, taskId);
        return new Checklist(items.list(projectId, taskId).stream().map(Row::view).toList(), ITEM_LIMIT);
    }

    Reply add(String login, long projectId, long taskId, String key, String text) {
        return tasks.update(login, projectId, taskId, key, "POST", "checklist", List.of(text), (actor, context) -> {
            requireEditable(context);
            if (items.count(projectId, taskId) >= ITEM_LIMIT) {
                throw ApiFailure.precondition("每个任务最多保留 " + ITEM_LIMIT + " 项执行清单",
                        Map.of("limit", ITEM_LIMIT));
            }
            var id = new InsertId();
            items.add(projectId, taskId, text, id);
            return saved(context, 201, new Item(Long.toString(id.getId()), text, false, 1));
        });
    }

    Reply update(String login, long projectId, long taskId, long itemId, String key, int version, Change change) {
        return tasks.update(login, projectId, taskId, key, "PATCH", "checklist/" + itemId, List.of(version, change),
                (actor, context) -> {
                    requireEditable(context);
                    var item = requireItem(projectId, taskId, itemId, version);
                    var text = change.text() == null ? item.text() : change.text();
                    var checked = change.checked() == null ? item.checked() : change.checked();
                    if (item.text().equals(text) && item.checked() == checked) {
                        return saved(context, 200, item.view());
                    }
                    requireChanged(items.update(projectId, taskId, itemId, version, text, checked));
                    return saved(context, 200, new Item(Long.toString(itemId), text, checked, version + 1));
                });
    }

    Reply delete(String login, long projectId, long taskId, long itemId, String key, int version) {
        return tasks.update(login, projectId, taskId, key, "DELETE", "checklist/" + itemId, List.of(version),
                (actor, context) -> {
                    requireEditable(context);
                    requireItem(projectId, taskId, itemId, version);
                    requireChanged(items.delete(projectId, taskId, itemId, version));
                    return saved(context, 200, Map.of("id", Long.toString(itemId)));
                });
    }

    private void requireEditable(TaskAccess context) {
        if (!tasks.hasExecutionRole(context.task(), context.access())) {
            throw ApiFailure.forbidden();
        }
        if (!TaskService.isNonterminal(context.task().status())) {
            throw ApiFailure.conflict("当前任务状态不允许修改执行清单");
        }
    }

    private Row requireItem(long projectId, long taskId, long itemId, int version) {
        var item = items.find(projectId, taskId, itemId);
        if (item == null) {
            throw ApiFailure.notFound();
        }
        if (item.version() != version) {
            throw ApiFailure.versionConflict("TASK_CHECKLIST_ITEM", item.id(), item.version(),
                    "清单项已更新，请核对最新内容");
        }
        return item;
    }

    private void requireChanged(int changed) {
        if (changed != 1) {
            throw new IllegalStateException("Could not change the locked checklist item");
        }
    }

    private Saved saved(TaskAccess context, int status, Object data) {
        var access = context.access();
        return new Saved(access.workspaceId(), access.projectId(), status, data, null);
    }

    record Change(String text, Boolean checked) {
    }

    record Checklist(List<Item> items, int limit) {
    }
}
