package io.github.jaibalaji90.intake;

import java.time.OffsetDateTime;
import java.util.UUID;

record DocumentJob(
        UUID id,
        Status status,
        String sha256,
        int byteCount,
        OffsetDateTime submittedAt,
        OffsetDateTime completedAt,
        Integer lineCount,
        Integer wordCount
) {
    enum Status {
        QUEUED, COMPLETED
    }
}
