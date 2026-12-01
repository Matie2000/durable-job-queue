# durable-job-queue

A background job queue that keeps its jobs in a relational database. Producers enqueue jobs
over a small REST API; a pool of worker threads claims due jobs with
`SELECT ... FOR UPDATE SKIP LOCKED`, runs them outside any database transaction, retries
failures with exponential backoff and jitter, and recovers jobs from crashed workers through
leases. It is not a CRUD application: the interesting part is the set of guarantees listed below
and the tests that prove them. It is built with Java 21, Spring Boot 4, plain SQL through
`JdbcClient`, Flyway, and runs on in-memory H2 (PostgreSQL mode) or on PostgreSQL.

## Job life cycle

```mermaid
stateDiagram-v2
    [*] --> QUEUED: POST /api/jobs
    QUEUED --> RUNNING: worker claims the job (lease starts, attempts + 1)
    RUNNING --> SUCCEEDED: handler returned normally
    RUNNING --> QUEUED: handler failed, attempts left (run_at = now + backoff)
    RUNNING --> QUEUED: lease expired, attempts left (reaper)
    RUNNING --> DEAD: handler failed, no attempts left
    RUNNING --> DEAD: lease expired, no attempts left (reaper)
    RUNNING --> DEAD: unknown job type
    DEAD --> QUEUED: POST /api/jobs/{id}/retry (attempts reset)
    SUCCEEDED --> [*]
```

## Guarantees

| Guarantee | How it is enforced | Proven by |
|---|---|---|
| **No double claiming**: two workers never get the same job. | The claim query locks the rows it selects (`FOR UPDATE`) and other workers skip locked rows (`SKIP LOCKED`), all inside one short transaction. | `ClaimConcurrencyTest` (8 claimers on a latch, 200 jobs, each claimed exactly once), `WorkerPoolTest.hundredJobsAreEachExecutedExactlyOnceAndSucceed`, `PostgresQueueTest` (same scenario on real PostgreSQL) |
| **At-least-once execution**: a job is never silently lost. | A claim is only a lease; the job stays `RUNNING` in the table until a result is written, and the reaper re-queues jobs whose lease expired. Handlers must therefore be idempotent. | `QueueStepTest.reaperRequeuesAJobWhoseLeaseExpired`, `WorkerPoolTest.theReaperTimerRecoversAnAbandonedJob`, `CounterIncrementHandlerTest.sameKeyDeliveredTwiceCountsOnce` |
| **Bounded retries with backoff**: a failing job is retried a limited number of times, with growing delays. | `attempts` is counted at claim time and compared with `max_attempts`; the delay is `min(maxDelay, base * 2^(attempts-1))` plus jitter from an injectable random source. | `BackoffPolicyTest`, `QueueStepTest.firstFailureSchedulesARetryAfterTheBaseDelay`, `secondFailureWaitsTwiceAsLong`, `jobBecomesDeadAfterMaxAttempts` |
| **Crash recovery through leases**: a job held by a dead worker comes back. | Every claim sets `locked_until = now + lease`. The reaper moves `RUNNING` jobs with an expired lease back to `QUEUED` (or to `DEAD` when no attempts are left). Because attempts count at claim time, a job that kills its worker every time still ends up `DEAD`. | `QueueStepTest.reaperRequeuesAJobWhoseLeaseExpired`, `reaperDeclaresAnExpiredJobDeadWhenNoAttemptsAreLeft`, `reaperLeavesAJobWithAValidLeaseAlone` |
| **Stale workers cannot overwrite results**: a worker whose lease was taken over cannot finish the job. | Every outcome `UPDATE` has `WHERE status = 'RUNNING' AND locked_by = ? AND attempts = ?`. After a takeover the owner and the attempt number differ, so the update matches zero rows and the stale result is dropped. | `QueueStepTest.aStaleWorkerCannotCompleteAJobItNoLongerOwns`, `aStaleWorkerCannotReportFailureEither`, `anOldAttemptByTheSameWorkerIdCannotOverwriteTheNewAttempt` |

Also tested: graceful shutdown lets a running job finish and hands back claimed-but-unstarted
jobs (`WorkerPoolTest`), database constraints reject inconsistent rows (`QueueStepTest`), and the
HTTP contract (`JobApiTest`).

## The claim query

```sql
SELECT id, type, payload, status, attempts, max_attempts, run_at,
       locked_by, locked_until, last_error, created_at, finished_at
FROM jobs
WHERE status = 'QUEUED' AND run_at <= ?
ORDER BY run_at, id
LIMIT ?
FOR UPDATE SKIP LOCKED
```

It is followed, in the same transaction, by:

```sql
UPDATE jobs
SET status = 'RUNNING', locked_by = :worker, locked_until = :until, attempts = attempts + 1
WHERE id IN (:ids)
```

Line by line:

- `WHERE status = 'QUEUED'`: only jobs waiting to run are candidates.
- `AND run_at <= ?`: the parameter is "now" from the injected `Clock`. A job scheduled for the future, or waiting out a retry backoff, is not due yet.
- `ORDER BY run_at, id`: the job that has been due the longest goes first; `id` breaks ties so the order is deterministic.
- `LIMIT ?`: a worker takes a small batch (`jobqueue.batch-size`), so one worker cannot drain the queue while others starve.
- `FOR UPDATE`: the selected rows are locked until the transaction ends. Nobody else can update or lock them.
- `SKIP LOCKED`: without it, a second worker running the same query would try to lock the same first rows and **wait** until the first worker commits; then it would find those rows no longer `QUEUED`, get nothing, and have lost time. With it, the second worker silently passes over rows that are locked and takes the next ones. Workers never block each other and never receive the same row.
- The `UPDATE` marks the rows `RUNNING`, records the owner and the end of the lease, and increments `attempts`. The transaction then commits and the locks are released; from now on the `RUNNING` status and the lease, not a database lock, protect the job.

The same SQL text runs on PostgreSQL and on H2 in PostgreSQL mode (H2 2.2 and newer support
`SKIP LOCKED`); it was verified by running the concurrency test on H2. The PostgreSQL run is in the
Testcontainers test, which only runs where Docker is available (CI).

**Index.** The migration creates `idx_jobs_claim ON jobs (status, run_at, id)`. `status` comes first
because it is compared with `=`; `run_at` follows because it is both the range condition and the first
sort key; `id` is the tie-breaker. The database can walk the index in the order of the `ORDER BY` and stop
after `LIMIT` rows, so claiming stays fast however many `SUCCEEDED` rows accumulate. PostgreSQL
could use a smaller partial index (`WHERE status = 'QUEUED'`), but H2 has no partial indexes, so one
plain index keeps one migration for both databases. A second index serves the reaper
(`status, locked_until`).

## How to run

Requirements: JDK 21. No other tools are needed; the Gradle wrapper downloads Gradle.

```bash
./gradlew bootRun
```

This starts the application on port 8080 with an in-memory H2 database in PostgreSQL mode (data is
lost on restart). To run against PostgreSQL, start a database and use the `postgres` profile:

```bash
export JOBQUEUE_DB_URL=jdbc:postgresql://localhost:5432/jobqueue
export JOBQUEUE_DB_USER=jobqueue
export JOBQUEUE_DB_PASSWORD=change-me
./gradlew bootRun --args='--spring.profiles.active=postgres'
```

Flyway creates the schema on startup in both cases.

## Example session

Captured from the running application (built as a jar and started with
`--jobqueue.retry.base-delay=1s` so that retries are quick; the application was listening on a
different port than the 8080 shown below, the ids and timestamps are real). Output of `curl` is
unchanged except that long `Date` and `Transfer-Encoding` headers were dropped.

Enqueue a job that always succeeds:

```
$ curl -i -X POST localhost:8080/api/jobs -H "Content-Type: application/json" -d '{"type":"log.message","payload":{"message":"hello queue"}}'
HTTP/1.1 201
Location: /api/jobs/1
Content-Type: application/json

{"id":1,"type":"log.message","payload":{"message":"hello queue"},"status":"QUEUED","attempts":0,"maxAttempts":5,"runAt":"2026-12-01T14:05:10.963027Z","lockedBy":null,"lockedUntil":null,"lastError":null,"createdAt":"2026-12-01T14:05:10.963027Z","finishedAt":null}

$ curl -s localhost:8080/api/jobs/1
{"id":1,"type":"log.message","payload":{"message":"hello queue"},"status":"SUCCEEDED","attempts":1,"maxAttempts":5,"runAt":"2026-12-01T14:05:10.963027Z","lockedBy":null,"lockedUntil":null,"lastError":null,"createdAt":"2026-12-01T14:05:10.963027Z","finishedAt":"2026-12-01T14:05:11.544455Z"}
```

Enqueue a flaky job that fails twice and succeeds on the third attempt:

```
$ curl -s -X POST localhost:8080/api/jobs -H "Content-Type: application/json" -d '{"type":"flaky","payload":{"failTimes":2},"maxAttempts":4}'
{"id":2,"type":"flaky","payload":{"failTimes":2},"status":"QUEUED","attempts":0,"maxAttempts":4,"runAt":"2026-12-01T14:05:11.194519Z","lockedBy":null,"lockedUntil":null,"lastError":null,"createdAt":"2026-12-01T14:05:11.194519Z","finishedAt":null}

$ curl -s localhost:8080/api/jobs/2      # a moment later: failed twice, waiting for the third attempt
{"id":2,"type":"flaky","payload":{"failTimes":2},"status":"QUEUED","attempts":2,"maxAttempts":4,"runAt":"2026-12-01T14:05:14.742980Z","lockedBy":null,"lockedUntil":null,"lastError":"IllegalStateException: Simulated failure on attempt 2 (configured to fail the first 2)","createdAt":"2026-12-01T14:05:11.194519Z","finishedAt":null}

$ curl -s localhost:8080/api/jobs/2      # later: succeeded on attempt 3 (lastError keeps the history)
{"id":2,"type":"flaky","payload":{"failTimes":2},"status":"SUCCEEDED","attempts":3,"maxAttempts":4,"runAt":"2026-12-01T14:05:14.742980Z","lockedBy":null,"lockedUntil":null,"lastError":"IllegalStateException: Simulated failure on attempt 2 (configured to fail the first 2)","createdAt":"2026-12-01T14:05:11.194519Z","finishedAt":"2026-12-01T14:05:15.071909Z"}
```

A job that runs out of attempts ends `DEAD`, and a manual retry puts it back in the queue with
`attempts` reset (this demo job is built to fail five times, so it will die again; a retry only
helps when the cause of the failure is fixed):

```
$ curl -s -X POST localhost:8080/api/jobs -H "Content-Type: application/json" -d '{"type":"flaky","payload":{"failTimes":5},"maxAttempts":2}'
{"id":3,"type":"flaky","payload":{"failTimes":5},"status":"QUEUED","attempts":0,"maxAttempts":2,"runAt":"2026-12-01T14:05:11.305156Z","lockedBy":null,"lockedUntil":null,"lastError":null,"createdAt":"2026-12-01T14:05:11.305156Z","finishedAt":null}

$ curl -s localhost:8080/api/jobs/3      # used both attempts
{"id":3,"type":"flaky","payload":{"failTimes":5},"status":"DEAD","attempts":2,"maxAttempts":2,"runAt":"2026-12-01T14:05:12.572901Z","lockedBy":null,"lockedUntil":null,"lastError":"IllegalStateException: Simulated failure on attempt 2 (configured to fail the first 5)","createdAt":"2026-12-01T14:05:11.305156Z","finishedAt":"2026-12-01T14:05:12.703785Z"}

$ curl -s -X POST localhost:8080/api/jobs/3/retry
{"id":3,"type":"flaky","payload":{"failTimes":5},"status":"QUEUED","attempts":0,"maxAttempts":2,"runAt":"2026-12-01T14:05:19.729924Z","lockedBy":null,"lockedUntil":null,"lastError":"IllegalStateException: Simulated failure on attempt 2 (configured to fail the first 5)","createdAt":"2026-12-01T14:05:11.305156Z","finishedAt":null}
```

Errors are RFC 7807 problem details:

```
$ curl -s -X POST localhost:8080/api/jobs/1/retry      # job 1 is not DEAD
HTTP/1.1 409
Content-Type: application/problem+json
{"detail":"Job 1 is SUCCEEDED; only DEAD jobs can be retried","status":409,"title":"Job state conflict"}

$ curl -s localhost:8080/api/jobs/99
{"detail":"Job 99 does not exist","status":404,"title":"Job not found"}

$ curl -s -X POST localhost:8080/api/jobs -H "Content-Type: application/json" -d '{"payload":{}}'
{"detail":"Request validation failed","status":400,"title":"Validation failed","errors":{"type":"must not be blank"}}
```

Statistics (after the retried job had died again):

```
$ curl -s localhost:8080/api/stats
{"countsByStatus":{"QUEUED":0,"RUNNING":0,"SUCCEEDED":2,"DEAD":1},"oldestQueuedAgeSeconds":null}
```

### API summary

| Request | Result |
|---|---|
| `POST /api/jobs` body `{"type", "payload"?, "runAt"?, "maxAttempts"?}` | `201` with `Location` and the job; `400` when invalid |
| `GET /api/jobs/{id}` | `200` or `404` |
| `GET /api/jobs?status=&type=&page=&size=` | paged, newest first (`page` from 0, `size` 1 to 100) |
| `POST /api/jobs/{id}/retry` | `200` for a `DEAD` job; `409` for any other status; `404` |
| `GET /api/stats` | count per status and the age in seconds of the longest-waiting due `QUEUED` job (`null` when none) |
| `GET /actuator/health` | health check |

Demo handlers (payload fields in parentheses): `log.message` (`message`), `flaky` (`failTimes`),
`slow` (`millis`), `counter.increment` (`counter`, `key`; idempotent by `key`). A job of any other
type is accepted by the API and goes straight to `DEAD` when a worker reaches it.

## Configuration reference

All settings are under `jobqueue.*` and can be set in `application.properties`, as command line
arguments or as environment variables. Invalid values stop the application at startup.

| Property | Default | Meaning |
|---|---|---|
| `jobqueue.enabled` | `true` | Start worker threads and the reaper. `false` leaves the API running but processes nothing (used by tests). |
| `jobqueue.worker-count` | `4` | Number of worker threads. |
| `jobqueue.poll-interval` | `500ms` | Pause of an idle worker before it polls again. |
| `jobqueue.batch-size` | `5` | Maximum jobs per claim. |
| `jobqueue.lease-duration` | `60s` | How long a claimed job belongs to a worker before the reaper may take it back. |
| `jobqueue.shutdown-timeout` | `20s` | How long shutdown waits for running jobs. Keep it below `spring.lifecycle.timeout-per-shutdown-phase` (30s). |
| `jobqueue.reaper-interval` | `10s` | Delay between reaper runs. |
| `jobqueue.retry.max-attempts` | `5` | Default attempts for jobs that do not set `maxAttempts`. |
| `jobqueue.retry.base-delay` | `2s` | Delay after the first failure. |
| `jobqueue.retry.max-delay` | `5m` | Cap of the exponential delay (jitter comes on top). |
| `jobqueue.retry.jitter-ratio` | `0.2` | Random extra delay, up to this fraction of the delay. |
| `JOBQUEUE_DB_URL`, `JOBQUEUE_DB_USER`, `JOBQUEUE_DB_PASSWORD` | none | Used by the `postgres` profile only. |

## Project structure

```
src/main/java/dev/yefymovych/jobqueue
  DurableJobQueueApplication.java     entry point
  config/    JobQueueProperties       validated settings; ClockConfig: microsecond clock and random source
  job/       Job, JobStatus           data and allowed transitions
             JobRepository            all SQL: claim, outcomes, reaper query, listing
             JobService               what the REST API does (enqueue, retry, stats)
  worker/    JobHandler, HandlerRegistry   handlers by job type
             JobProcessor             runs one job, records the outcome (no transaction)
             BackoffPolicy            exponential backoff with jitter
             Reaper                   returns expired leases to the queue
             WorkerPool               worker threads, reaper timer, graceful shutdown
  handlers/  log.message, flaky, slow, counter.increment (demo handlers)
  api/       JobController, request and response records, ApiExceptionHandler (RFC 7807)
src/main/resources
  db/migration/V1__create_jobs.sql, V2__create_demo_counters.sql
  application.properties, application-postgres.properties
src/test/java/dev/yefymovych/jobqueue
  support/   MutableClock, FixedRandom, StubHandler, ClaimScenarios, base class for database tests
  job/ worker/ api/ config/ handlers/ postgres/    tests
```

## Running the tests

```bash
./gradlew build      # compiles, runs all tests, builds the jar
./gradlew test       # tests only
```

Tests use H2 with the worker pool switched off and a clock the test moves by hand, so each step of
the queue is driven explicitly; concurrency tests wait on latches, never on `Thread.sleep`.
`PostgresQueueTest` uses Testcontainers with `postgres:17-alpine`. It needs Docker and is skipped
automatically (`@Testcontainers(disabledWithoutDocker = true)`) where Docker is not available. The CI
workflow in `.github/workflows/ci.yml` runs the whole build, including that test, on GitHub Actions.

## Design decisions

**Why a database-backed queue.** Many applications already have a relational database. Putting the
queue in it means a job can be enqueued in the same transaction as the business change that caused it
(no "saved but never enqueued" or the reverse), there is nothing new to operate, and the state of the
queue can be inspected and repaired with SQL. The cost is throughput: polling and row locks do not scale
to the rates of a dedicated broker. A broker such as Kafka or RabbitMQ is the better tool when you need
very high message rates, many independent consumer groups reading the same stream (Kafka), replay of
history, fan-out and routing (RabbitMQ), or when queue load must not compete with the database that serves your
users. For thousands of jobs per minute, not millions per second, a table is enough.

**Why `SKIP LOCKED`.** Plain `SELECT ... FOR UPDATE` would make concurrent workers queue up behind each
other on the same rows. A claim with optimistic locking would make them race and retry. `SKIP LOCKED` lets each
worker take the next unlocked rows immediately, so workers scale without coordinating and the claim stays one
short statement.

**Why handlers run outside the transaction.** A transaction that stays open while user code runs holds a
connection from a small pool and keeps row locks for the whole duration. A slow or hung handler would exhaust the
pool and block everything else. It would also tie the job's result to the handler's database work in a way that
does not generalise (a handler that calls an HTTP API cannot be rolled back anyway). So the claim is one
short transaction, the handler runs with no transaction open, and the outcome is a second short transaction.
The price is the window in between, which is exactly what leases and idempotent handlers cover.

**Why leases instead of heartbeats.** A lease is a deadline written once at claim time
(`locked_until`); recovery is a single `UPDATE` on expired deadlines. Heartbeats need a background
thread per running job that keeps extending the deadline, and extra writes for every running job. The
trade-off of leases is that the lease must be longer than the longest job (and than `batch-size` times
that, see limitations); a job that legitimately runs longer would be taken over while still running.
The ownership check on every outcome `UPDATE` makes such a takeover safe for the queue's state, though not
for the job's side effects.

**Why at-least-once and not exactly-once.** A worker can crash after the job's side effects happened but
before it writes the result; nothing outside the handler's own system can tell. The queue can either
re-run the job (at-least-once) or risk losing it (at-most-once). Exactly-once would need the handler's side
effects and the queue update to be one atomic operation, which is only possible when both live in the same
database transaction. The practical answer is at-least-once delivery plus idempotent handlers: running a
handler twice must have the same effect as running it once. `CounterIncrementHandler` shows the pattern:
it records an idempotency key and the increment in one transaction, so a repeated delivery changes nothing.

**Counting attempts at claim time.** If `attempts` were incremented only on failure, a job that crashes the whole
worker (for example out of memory) would never fail "properly" and would loop forever. Counting at claim time
means every claim uses up an attempt, so such a job reaches `DEAD`.

**Other choices.** `JdbcClient` and plain SQL instead of JPA, because the SQL is the point and is easier
to explain line by line. Timestamps are `TIMESTAMP WITH TIME ZONE`, passed as `OffsetDateTime` because the PostgreSQL driver
does not bind `Instant`, and the clock ticks in microseconds because databases store microseconds
(nanosecond values would not round-trip). Check constraints in the schema make impossible rows (a running job
without a lease, a finished job without `finished_at`) fail at the database.

## Limitations and possible next steps

- **Lease versus batch size.** A worker runs its batch one job after another, but all leases start at claim time. The lease must exceed `batch-size` times the longest job, otherwise the reaper takes over jobs that are still waiting in a worker's batch. Claiming one job at a time, or extending the lease right before each job, would remove the constraint.
- **Long jobs.** A job that runs longer than the lease is taken over while still running and may execute twice at the same time. Heartbeats (periodic lease extension) would fix that at the cost of complexity.
- **Errors that are not exceptions.** A handler that throws an `Error` (for example `OutOfMemoryError`) is not caught by the processor and ends its worker thread; the job is recovered by the lease, but the pool shrinks. A supervisor that restarts dead workers is a next step.
- **Polling.** Idle workers poll every `poll-interval`. PostgreSQL `LISTEN/NOTIFY` could wake workers on enqueue and allow a longer poll interval.
- **No priorities, queues or rate limits**; all jobs share one ordering (`run_at`, `id`).
- **Housekeeping.** Finished jobs stay in the table forever. A scheduled clean-up of old `SUCCEEDED` rows (and partitioning for large volumes) is needed in production.
- **No authentication** on the API, and the payload size is limited to 10,000 characters.
- **Metrics.** Only the health endpoint is exposed; queue depth, retry counts and job durations would be natural Micrometer metrics.
- **Shutdown depends on the timeout.** Jobs that do not finish within `jobqueue.shutdown-timeout` are interrupted and recovered through their lease.

## About

Built by Yaroslav Yefymovych as a learning project.
