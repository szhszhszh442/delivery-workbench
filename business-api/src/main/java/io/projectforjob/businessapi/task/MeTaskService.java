package io.projectforjob.businessapi.task;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import io.projectforjob.businessapi.api.Paging;
import io.projectforjob.businessapi.api.Paging.Page;
import io.projectforjob.businessapi.directory.DirectoryService;
import io.projectforjob.businessapi.task.TaskData.Duty;
import io.projectforjob.businessapi.task.TaskData.DutyRow;

@Service
class MeTaskService {

    private final MeTaskMapper tasks;
    private final DirectoryService directory;

    MeTaskService(MeTaskMapper tasks, DirectoryService directory) {
        this.tasks = tasks;
        this.directory = directory;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page<Duty> list(String login, boolean reviewer, String status, Paging paging) {
        var actor = directory.user(login);
        var items = tasks.list(actor, reviewer, status, paging.pageSize(), paging.offset()).stream()
                .map(DutyRow::view).toList();
        return paging.result(items, tasks.count(actor, reviewer, status));
    }
}
