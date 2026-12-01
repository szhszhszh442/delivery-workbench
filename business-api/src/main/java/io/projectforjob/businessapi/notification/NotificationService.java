package io.projectforjob.businessapi.notification;

import static java.time.ZoneOffset.UTC;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import io.projectforjob.businessapi.api.ApiFailure;
import io.projectforjob.businessapi.api.Paging;
import io.projectforjob.businessapi.api.Paging.Page;
import io.projectforjob.businessapi.directory.DirectoryService;
import io.projectforjob.businessapi.notification.NotificationData.Notice;
import io.projectforjob.businessapi.notification.NotificationData.ReadState;
import io.projectforjob.businessapi.notification.NotificationData.Row;

@Service
class NotificationService {

    private final NotificationMapper notifications;
    private final DirectoryService directory;

    NotificationService(NotificationMapper notifications, DirectoryService directory) {
        this.notifications = notifications;
        this.directory = directory;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page<Notice> list(String login, boolean unreadOnly, Paging paging) {
        var actor = directory.user(login);
        var items = notifications.list(actor, unreadOnly, paging.pageSize(), paging.offset()).stream()
                .map(Row::view).toList();
        return paging.result(items, notifications.count(actor, unreadOnly));
    }

    @Transactional
    public ReadState markRead(String login, long id) {
        var actor = directory.user(login);
        var notice = find(actor, id);
        directory.lockProjectAccess(actor, notice.projectId());
        notifications.markRead(actor, id);
        return new ReadState(Long.toString(id), find(actor, id).readAt().toInstant(UTC));
    }

    private Row find(long actor, long id) {
        var notice = notifications.find(actor, id);
        if (notice == null) {
            throw ApiFailure.notFound();
        }
        return notice;
    }
}
