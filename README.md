# Document Intake

Submit a small text document, retry safely if the response goes missing, and poll for the result. A separate worker computes line and word counts. PostgreSQL durably holds queued jobs, coordinates workers, and stores the result.

The demo exercises three failure cases common in document and file pipelines: concurrent retries, workers coming online after submission, and a rollback after a worker writes its result.

## Run locally

Requires Docker with Compose. The API binds to localhost and uses disposable demo credentials. Use sample documents.

```bash
docker compose up --build -d
curl -fsS http://localhost:8080/actuator/health
```

Submit a document. The response includes a job ID and a `Location` header.

```bash
printf 'hello world\nagain' > /tmp/intake-sample.txt
curl -i http://localhost:8080/api/jobs \
  -H 'Content-Type: text/plain; charset=UTF-8' \
  -H 'Idempotency-Key: demo-001' \
  --data-binary @/tmp/intake-sample.txt
```

Repeat the request to replay the same job. Reuse the key with a different document to see a `409 Conflict`. Poll the returned URL to see `COMPLETED` with 17 bytes, two lines, and three words.

```bash
read -r -p "Job UUID: " job_id
curl -fsS "http://localhost:8080/api/jobs/$job_id"
docker compose down
```

Compose preserves the PostgreSQL volume across restarts. Set `INTAKE_PORT` when port 8080 is already in use.

## HTTP contract

| Request | Expected response |
| --- | --- |
| `POST /api/jobs` with a new key and valid text | `202 Accepted` with the job and its `Location` |
| Same key and document | `200 OK` with the existing job and the same `Location` |
| Same key with different bytes | `409 Conflict` |
| Missing or invalid key, empty body, or malformed UTF-8 | `400 Bad Request` |
| Body exceeds 65,536 bytes | `413 Content Too Large` |
| Media type other than `text/plain` or charset other than UTF-8 | `415 Unsupported Media Type` |
| `GET /api/jobs/{id}` | `200 OK` with current state, or `404 Not Found` for an unknown UUID |
| `GET /actuator/health` | Spring Boot health with a database check |

Keys are case-sensitive and use 1–100 ASCII letters, digits, periods, underscores, or hyphens. The service hashes the original bytes, so changing a newline changes the request identity. Results include the SHA-256 digest, timestamps, and document metadata. A word starts with a Unicode letter or digit and may contain combining marks. Line counting recognizes LF, CR, and CRLF, and a trailing line separator creates no extra line.

## Architecture

```mermaid
flowchart LR
    Client["HTTP client"] -->|"Submit or poll"| API["Spring Boot API"]
    API -->|"Insert or read job"| DB[("PostgreSQL")]
    Worker["Spring Boot worker"] -->|"Claim row and commit result"| DB
```

- **Submission.** A database uniqueness constraint arbitrates concurrent requests using the same key. If an insert loses, a second statement reads the winner under `READ COMMITTED` and compares its digest and byte count.
- **Processing.** Each worker claims one queued row with `FOR UPDATE SKIP LOCKED`. It computes metadata, stores the result, and clears the payload in the same transaction. An aborted transaction restores the queued row. Worker replicas may finish out of order.
- **Deployment.** The API and worker use the same Java 21 artifact and run as separate processes. The worker starts without an HTTP listener. Flyway manages the schema.

## Tests and CI

```bash
mvn -B -ntp verify             # JDK 21, Maven 3.9+, non-root shell
./scripts/compose-smoke.sh     # Docker Compose, curl, Python 3
```

The Maven suite starts real PostgreSQL in a temporary directory. It verifies HTTP validation, replay after the source payload has been cleared, eight simultaneous submissions, and competing workers where one transaction rolls back. The Compose smoke test submits with the worker offline, starts two replicas, and checks the final counts. GitHub Actions runs both checks on pushes and pull requests.

## Interview walkthrough

| Question | Evidence to show |
| --- | --- |
| What if clients retry at the same time? | Run `concurrentRequestsWithSameKeyCreateExactlyOneJob`. It verifies one accepted write, seven replays, and one database row. |
| What happens if a worker fails after writing its result? | Run `competingWorkerSkipsLockedJobAndRollbackMakesItAvailableAgain`. A second worker completes a different job while the first holds a lock. Rolling back the first write makes that job available again. |
| Can the two processes recover independently? | Run the Compose smoke test. The API accepts a document while workers are offline and the queued job completes when they come online. |
| Where does this design stop scaling? | Walk through the Postgres transaction boundary and the migration path in [the architecture decision](docs/0001-postgres-queue.md). |

This is a local, single-tenant demo. A public deployment would need authentication, tenant-scoped keys, rate limits, retention rules, and monitored worker health. The database and its backups need a retention policy for original bytes. Performance and capacity would need measurement before setting an SLO.

## References

[Spring Boot system requirements](https://docs.spring.io/spring-boot/4.0/system-requirements.html) · [PostgreSQL row locking](https://www.postgresql.org/docs/17/sql-select.html#SQL-FOR-UPDATE-SHARE) · [Compose startup ordering](https://docs.docker.com/compose/how-tos/startup-order/)
