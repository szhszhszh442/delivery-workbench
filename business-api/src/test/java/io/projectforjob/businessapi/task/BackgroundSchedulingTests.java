package io.projectforjob.businessapi.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import io.projectforjob.businessapi.notification.NotificationWorker;

@SpringBootTest(properties = {"workbench.ai.polling-enabled=true", "workbench.notifications.polling-enabled=true"})
class BackgroundSchedulingTests {

    @MockitoBean NotificationWorker notifications;
    @MockitoBean AiClient client;
    @MockitoBean AiWorker ai;

    @Test
    void startsAnAiPollWhileARealNotificationPollIsWaiting() throws InterruptedException {
        var notificationStarted = new CountDownLatch(1);
        var releaseNotification = new CountDownLatch(1);
        var aiStarted = new CountDownLatch(1);
        when(notifications.deliverBatch(20)).thenAnswer(invocation -> {
            notificationStarted.countDown();
            releaseNotification.await(8, TimeUnit.SECONDS);
            return false;
        });
        when(ai.runNext()).thenAnswer(invocation -> {
            aiStarted.countDown();
            return true;
        });
        try {
            assertThat(notificationStarted.await(4, TimeUnit.SECONDS)).isTrue();
            when(client.enabled()).thenReturn(true);
            assertThat(aiStarted.await(2, TimeUnit.SECONDS))
                    .as("AI is scheduled during a blocked notification batch")
                    .isTrue();
        } finally {
            releaseNotification.countDown();
        }
    }
}
