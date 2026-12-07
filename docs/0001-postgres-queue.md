# Decision 1 — Use PostgreSQL for job storage and claiming

## Context

The API must acknowledge a document only after its job survives a process restart. Clients may see a timeout after the server commits. Workers need to process jobs independently, and an interrupted worker must leave its job available.

## Decision

Store the submitted bytes and idempotency key with the job in a single committed row. Workers use a partial index over queued rows and select one row with `FOR UPDATE SKIP LOCKED`. A worker holds its row lock while it performs bounded CPU work and completes the job. A successful transaction stores the result and releases the payload. A failed transaction releases the lock and restores the previous state.

The database guarantees one committed result per job across active workers under this flow. The computation can run again after an abort. This design assumes a single PostgreSQL primary and performs no external side effects inside the worker transaction.

## Consequences

- API and worker can run and restart separately. They share PostgreSQL availability, storage, and migration coordination.
- Polls add database traffic even when idle. One job per loop and one fixed delay per worker bound the throughput. Older locked jobs may be skipped.
- A deterministic failure can keep a job queued. The demo exposes job completion logs and database health. A service rollout would add queue depth and oldest-job age metrics plus attempt limits and an inspectable failed state.
- Completed metadata and keys are retained indefinitely in this slice. A retention window would also define how long clients can safely replay a key.
- Larger documents or network-bound analysis would make long lock durations a poor fit. Store large payloads in object storage and introduce short worker claims with a lease or fencing token. If work needs independent routing or higher delivery throughput, publish from a transactional outbox to a broker. Use an idempotent consumer and keep a separate record of completed external operations.

## Evidence

The HTTP integration suite races duplicate submissions against PostgreSQL. It also holds one worker transaction open while a second worker commits a different job, then rolls back the first transaction and processes the recovered job.

To establish a capacity baseline, measure job age and submission and completion latency at increasing concurrency. Repeat with one and two worker replicas and inspect database connections, lock waits, and CPU utilization before changing the queue design.
