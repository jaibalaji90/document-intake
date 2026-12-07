package io.github.jaibalaji90.intake;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JobStore {
    private static final String JOB_COLUMNS = """
            id, status, content_sha256, byte_count, submitted_at, completed_at, line_count, word_count
            """;

    private static final RowMapper<DocumentJob> JOB_MAPPER = (row, index) -> new DocumentJob(
            row.getObject("id", UUID.class),
            DocumentJob.Status.valueOf(row.getString("status")),
            row.getString("content_sha256"),
            row.getInt("byte_count"),
            row.getObject("submitted_at", OffsetDateTime.class),
            row.getObject("completed_at", OffsetDateTime.class),
            row.getObject("line_count", Integer.class),
            row.getObject("word_count", Integer.class)
    );

    private final JdbcClient jdbc;

    JobStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<DocumentJob> insert(String key, String sha256, byte[] payload) {
        return jdbc.sql("""
                INSERT INTO document_job (id, idempotency_key, content_sha256, byte_count, payload)
                VALUES (:id, :key, :sha256, :byteCount, :payload)
                ON CONFLICT (idempotency_key) DO NOTHING
                RETURNING
                """ + JOB_COLUMNS)
                .param("id", UUID.randomUUID())
                .param("key", key)
                .param("sha256", sha256)
                .param("byteCount", payload.length)
                .param("payload", payload)
                .query(JOB_MAPPER)
                .optional();
    }

    Optional<DocumentJob> find(UUID id) {
        return jdbc.sql("SELECT " + JOB_COLUMNS + " FROM document_job WHERE id = :id")
                .param("id", id)
                .query(JOB_MAPPER)
                .optional();
    }

    DocumentJob findByKey(String key) {
        return jdbc.sql("SELECT " + JOB_COLUMNS + " FROM document_job WHERE idempotency_key = :key")
                .param("key", key)
                .query(JOB_MAPPER)
                .single();
    }

    Optional<ClaimedJob> claimNext() {
        return jdbc.sql("""
                SELECT id, payload FROM document_job
                WHERE status = 'QUEUED'
                ORDER BY submitted_at, id
                LIMIT 1
                FOR UPDATE SKIP LOCKED
                """)
                .query((row, index) -> new ClaimedJob(row.getObject("id", UUID.class), row.getBytes("payload")))
                .optional();
    }

    void complete(UUID id, TextAnalysis.Result result) {
        jdbc.sql("""
                UPDATE document_job
                SET status = 'COMPLETED', payload = NULL, completed_at = clock_timestamp(),
                    line_count = :lines, word_count = :words
                WHERE id = :id
                """)
                .param("id", id)
                .param("lines", result.lines())
                .param("words", result.words())
                .update();
    }

    record ClaimedJob(UUID id, byte[] payload) {}
}
