package io.projectforjob.businessapi.notification;

import java.time.Duration;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "workbench.notifications.polling-enabled", matchIfMissing = true)
@EnableScheduling
class NotificationPolling implements SchedulingConfigurer {

    private static final int BATCH_SIZE = 20;
    private static final Duration IDLE_DELAY = Duration.ofSeconds(1);
    private static final Duration BACKLOG_DELAY = Duration.ofMillis(100);

    private final NotificationWorker worker;
    private Duration nextDelay = IDLE_DELAY;

    NotificationPolling(NotificationWorker worker) {
        this.worker = worker;
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar tasks) {
        tasks.addTriggerTask(this::poll, context -> {
            var completed = context.lastCompletion();
            return completed == null ? context.getClock().instant() : completed.plus(nextDelay);
        });
    }

    private void poll() {
        nextDelay = IDLE_DELAY;
        for (int delivered = 0; delivered < BATCH_SIZE; delivered++) {
            if (!worker.deliverNext()) {
                return;
            }
        }
        nextDelay = BACKLOG_DELAY;
    }
}
