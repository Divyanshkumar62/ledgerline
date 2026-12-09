# Changelog

## [Unreleased]

### Added
- **Sweep out of a striped account (ADR-016):** `POST /api/v1/accounts/{id}/sweeps` (`description`, `toAccountId`, `amountMinor`, `Idempotency-Key` required) moves an explicit amount into a plain account in one journal entry. Every stripe and the destination are locked in canonical order before balances are read, so no stripe is overdrawn and sweeps cannot deadlock with transfers. More than the balance → 422; parent or stripe as destination → 400.
- **CSV settlement matching (ADR-016):** `POST /api/v1/accounts/{id}/settlement-matches` with a `text/csv` body of `reference,amount_minor` lines returns each line as `MATCHED`, `UNMATCHED` or `AMOUNT_MISMATCH` (with the booked amount). Read-only; a malformed or duplicate line rejects the file with its line number.
- **Hot-account striping (ADR-014):** `stripeCount` on `POST /api/v1/accounts` splits a receive-only account into 1 to 64 stripes. Transfers are routed to one stripe chosen deterministically from the idempotency key; `GET /accounts/{id}` returns the summed balance and the statement merges the stripes by `seq`. Debits of a striped account and direct use of a stripe are rejected; CHECK constraints and a trigger (migration V7) enforce receive-only in the database.
- New benchmark scenario `LockingStrategyBenchmark.hotSinkStriping`: many sources paying one sink, unstriped vs 1 (control) / 4 / 8 / 16 stripes.

### Changed
- `AccountResponse` gains `stripeCount` and `parentAccountId`; `CreateAccountRequest` gains the optional `stripeCount`.

### Fixed
- Redis in-flight leases (ADR-015) are released only by their holder (per-request token + atomic compare-and-delete); a request whose lease expired can no longer delete a later request's lease. `complete()` no longer deletes the lease.
- Redis idempotency fast path (ADR-015) now **defaults to off** (it shipped on) and uses a 50 ms command timeout (was 2 s), so a hung Redis costs milliseconds before the DB fallback instead of seconds. `docker-compose.yml` enables it explicitly.
- Redis tests now prove the fast path is actually used (they passed even with Redis bypassed), and the new `RedisOutageTest` kills Redis mid-stampede: still exactly one ledger effect, no failures.
- `POST /admin/accounts/{id}/book-missing-posting` on a drifted striped parent returned 500 (the V7 trigger rejected the posting). It now returns 400 and points to `rebuild-balance`, the correct repair: a parent holds no postings, so its true balance is 0.

## [0.1.0] — 2026-10-20

First complete release of the v0.1 scope ([documentation](docs/README.md)).

### Added
- **Double-entry ledger:** accounts, journal entries, postings, `BIGINT` minor units, one currency per entry.
- **Zero-sum enforced twice:** in the domain (`JournalEntry.create`) and by a `DEFERRABLE INITIALLY DEFERRED` PostgreSQL constraint trigger. Postings and journal entries are immutable (triggers).
- **Three concurrency strategies** behind one interface, all proven by stress and deadlock tests:
  - ordered pessimistic locking (**default**)
  - optimistic + full-jitter retry
  - atomic conditional update

  The default was chosen from measured benchmark data (ADR-002).
- **DB-first idempotency:** `Idempotency-Key` is required, scoped to the authenticated client. Concurrent duplicates wait and replay (`X-Cache-Lookup: HIT-IDEMPOTENT`). A reused key with a different payload returns 422.
- **Transactional outbox:** `TransferCompleted` / `LedgerDriftDetected` are written in the ledger transaction and published to Kafka at-least-once with `event_id` for consumer dedup.
- **Self-audit:** incremental checkpoints, one `REPEATABLE READ` snapshot per account. A drifted account is frozen (`423`) and alerted once.
- **Retention:** published outbox rows and idempotency keys older than 7 days are purged; ledger history never is.
- **Observability:**
  - Prometheus metrics (`/actuator/prometheus`)
  - MDC log correlation (`trace_id`, `idempotency_key`, accounts)
  - `X-Trace-Id`
  - health probes
- **Chaos and load proof:**
  - Kafka outage (30 s)
  - Toxiproxy connection resets
  - injected drift
  - k6 steady state: p99 25–28 ms at 200 req/s before auth; target p99 < 50 ms (latest authenticated run 74 ms on a slowed host, re-measurement pending)
- **One-command run:** `docker compose up --build` starts PostgreSQL, Kafka and the app, then a walkthrough that checks each guarantee.
- **API-key authentication** (Spring Security, stateless): only a SHA-256 of each key is stored, roles are CLIENT/ADMIN, revocation is immediate, and there's a bootstrap admin from configuration.
- **Owner-only accounts:** a client can only read or move its own accounts; anything else is a 404, and idempotency keys are scoped per client.
- **Multi-currency transfers** (`POST /api/v1/fx-transfers`):
  - zero-sum enforced per currency (domain and database)
  - conversion through per-currency FX clearing accounts at a client-supplied rate
  - exact minor-unit maths, half-even rounding, every conversion recorded
- **Account statement** (`GET /api/v1/accounts/{id}/postings`): newest first, keyset pagination, and the balance after every line from one consistent snapshot.
- **Admin repair and unfreeze:**
  - freeze, rebuild the balance from postings, or book a missing posting against an adjustment account
  - unfreeze only when the account audits clean
  - every action audited with who and why, and published as an event
- **Docs:**
  - 13 ADRs
  - architecture diagrams
  - flows
  - learning notes
  - benchmark data with hardware specs
  - bug write-ups

### Deferred (see architecture roadmap)
Redis idempotency fast path, CSV settlement matching, hot-account striping, OpenTelemetry tracing, Debezium CDC, per-client rate limiting, key rotation endpoint.
