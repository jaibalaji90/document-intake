package io.github.jaibalaji90.intake;

import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class JobProcessor {
    private final JobStore store;

    JobProcessor(JobStore store) {
        this.store = store;
    }

    @Transactional
    public Optional<UUID> processNext() {
        return store.claimNext().map(claim -> {
            store.complete(claim.id(), TextAnalysis.analyze(claim.payload()));
            return claim.id();
        });
    }
}
