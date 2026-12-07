CREATE TABLE document_job (
    id uuid PRIMARY KEY,
    idempotency_key varchar(100) NOT NULL UNIQUE,
    content_sha256 varchar(64) NOT NULL,
    byte_count integer NOT NULL CHECK (byte_count BETWEEN 1 AND 65536),
    payload bytea,
    status varchar(12) NOT NULL DEFAULT 'QUEUED',
    submitted_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    completed_at timestamptz,
    line_count integer CHECK (line_count >= 0),
    word_count integer CHECK (word_count >= 0),
    CONSTRAINT document_job_state CHECK (
        (status = 'QUEUED' AND payload IS NOT NULL AND completed_at IS NULL
            AND line_count IS NULL AND word_count IS NULL)
        OR
        (status = 'COMPLETED' AND payload IS NULL AND completed_at IS NOT NULL
            AND line_count IS NOT NULL AND word_count IS NOT NULL)
    )
);

CREATE INDEX document_job_queue_idx ON document_job (submitted_at, id) WHERE status = 'QUEUED';
