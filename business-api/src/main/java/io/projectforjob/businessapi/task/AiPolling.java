package io.projectforjob.businessapi.task;

import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "workbench.ai.polling-enabled", matchIfMissing = true)
@EnableScheduling
class AiPolling {

    private final AiWorker worker;
    private final AiClient client;
    private final AtomicBoolean running = new AtomicBoolean();

    AiPolling(AiWorker worker, AiClient client) {
        this.worker = worker;
        this.client = client;
    }

    @Scheduled(fixedDelay = 500)
    void poll() {
        if (!client.enabled() || !running.compareAndSet(false, true)) {
            return;
        }
        Thread.startVirtualThread(() -> {
            try {
                worker.runNext();
            } catch (RuntimeException failure) {
                LoggerFactory.getLogger(AiPolling.class).warn("AI generation worker failed ({})", failure.getClass().getSimpleName());
            } finally {
                running.set(false);
            }
        });
    }
}
