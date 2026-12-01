package io.projectforjob.businessapi.notification;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "workbench.notifications.polling-enabled", matchIfMissing = true)
@EnableScheduling
class NotificationPolling {

    private final NotificationWorker worker;

    NotificationPolling(NotificationWorker worker) {
        this.worker = worker;
    }

    @Scheduled(fixedDelay = 1_000)
    void poll() {
        for (int delivered = 0; delivered < 20 && worker.deliverNext(); delivered++) {
            // Bound each poll so an existing backlog yields between batches.
        }
    }
}
