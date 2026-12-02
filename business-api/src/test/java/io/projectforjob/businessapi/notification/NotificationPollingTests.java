package io.projectforjob.businessapi.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.scheduling.support.SimpleTriggerContext;

class NotificationPollingTests {

    @Test
    void promptlyContinuesAFullBatchAndSlowsDownAfterTheTail() {
        var worker = mock(NotificationWorker.class);
        var registrar = new ScheduledTaskRegistrar();
        new NotificationPolling(worker).configureTasks(registrar);
        var task = registrar.getTriggerTaskList().getFirst();
        var started = Instant.parse("2026-12-02T00:00:00Z");
        var context = new SimpleTriggerContext(Clock.fixed(started, ZoneOffset.UTC));
        assertThat(task.getTrigger().nextExecution(context)).isEqualTo(started);

        when(worker.deliverNext()).thenReturn(true);
        task.getRunnable().run();
        verify(worker, times(20)).deliverNext();
        var completed = started.plusSeconds(2);
        context.update(started, started, completed);
        var continuation = completed.plusMillis(100);
        assertThat(task.getTrigger().nextExecution(context)).isEqualTo(continuation);

        when(worker.deliverNext()).thenReturn(true, false);
        task.getRunnable().run();
        verify(worker, times(22)).deliverNext();
        var drained = continuation.plusMillis(20);
        context.update(continuation, continuation, drained);
        assertThat(task.getTrigger().nextExecution(context)).isEqualTo(drained.plusSeconds(1));
    }
}
