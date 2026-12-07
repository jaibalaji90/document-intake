package io.github.jaibalaji90.intake;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class IntakeService {
    private final JobStore store;

    IntakeService(JobStore store) {
        this.store = store;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Submission submit(String key, byte[] payload) {
        String digest = sha256(payload);
        var inserted = store.insert(key, digest, payload);
        if (inserted.isPresent()) {
            return new Submission(inserted.get(), true);
        }

        // A separate statement sees the committed winner after INSERT waits on a competing key.
        DocumentJob existing = store.findByKey(key);
        if (!existing.sha256().equals(digest) || existing.byteCount() != payload.length) {
            throw new IdempotencyConflict();
        }
        return new Submission(existing, false);
    }

    private static String sha256(byte[] payload) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("JVM does not support SHA-256", exception);
        }
    }

    record Submission(DocumentJob job, boolean created) {}

    static class IdempotencyConflict extends RuntimeException {}
}
