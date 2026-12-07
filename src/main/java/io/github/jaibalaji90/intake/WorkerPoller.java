package io.github.jaibalaji90.intake;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "intake.worker.enabled", havingValue = "true")
class WorkerPoller {
    private static final Logger LOG = LoggerFactory.getLogger(WorkerPoller.class);
    private final JobProcessor processor;

    WorkerPoller(JobProcessor processor) {
        this.processor = processor;
    }

    @Scheduled(fixedDelayString = "${intake.worker.poll-delay}")
    void poll() {
        processor.processNext().ifPresent(id -> LOG.info("Completed document job id={}", id));
    }
}
