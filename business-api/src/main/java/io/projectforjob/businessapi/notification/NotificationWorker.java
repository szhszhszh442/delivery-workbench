package io.projectforjob.businessapi.notification;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import io.projectforjob.businessapi.directory.DirectoryService;
import io.projectforjob.businessapi.notification.NotificationData.Delivery;

@Service
public class NotificationWorker {

    private static final Logger log = LoggerFactory.getLogger(NotificationWorker.class);
    private static final int[] RETRY_SECONDS = {1, 5, 30, 300};

    private final NotificationMapper notifications;
    private final DirectoryService directory;
    private final TransactionTemplate transaction;

    NotificationWorker(NotificationMapper notifications, DirectoryService directory,
            PlatformTransactionManager transactions) {
        this.notifications = notifications;
        this.directory = directory;
        this.transaction = new TransactionTemplate(transactions);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public boolean deliverNext() {
        var delivery = transaction.execute(status -> claim());
        if (delivery == null) {
            return false;
        }
        try {
            transaction.executeWithoutResult(status -> {
                directory.lockProjectForBackground(delivery.projectId());
                // Claim transactions only take delivery locks. Project locks always come first during processing.
                if (notifications.complete(delivery.id(), delivery.attempts()) == 1) {
                    notifications.deliver(delivery.id());
                }
            });
        } catch (RuntimeException failure) {
            var error = failure.getClass().getSimpleName();
            var delay = RETRY_SECONDS[Math.min(delivery.attempts(), RETRY_SECONDS.length) - 1];
            log.warn("Notification delivery failed for event {} ({})", delivery.eventId(), error);
            transaction.executeWithoutResult(status -> notifications.retry(delivery.id(), delivery.attempts(), delay, error));
        }
        return true;
    }

    private Delivery claim() {
        var delivery = notifications.expired();
        if (delivery == null) {
            delivery = notifications.pending();
        }
        if (delivery == null) {
            return null;
        }
        notifications.claim(delivery.id());
        return new Delivery(delivery.id(), delivery.projectId(), delivery.eventId(), delivery.attempts() + 1);
    }
}
