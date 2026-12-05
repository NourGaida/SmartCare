# ADR-0015 — Bounded reads and the audit trail

- Status: Proposed (2026-12-05); accepted when PR #22 (TASK 04) is merged. Retention is left open for the team.
- Date: 2026-12-05
- Related: [TASK 04 prompt](../prompts/2026-12-bounded-reads-authz-audit.md), [route table and design](../evidence/2026-12-bounded-reads-authz-audit/route-table.md), [API contract](../api/contract.md)
- Supersedes: none

## Context
- Four list routes loaded every matching row into memory: patient measurements (self and professional), patient alerts and predictions. One patient with months of 1 Hz readings could exhaust the API's heap. Both PWAs built their CSV exports in the browser from those full lists.
- Authorization was in the resources, but nothing proved that every route enforced it, or that a new route could not ship without a rule.
- No audit trail existed: nothing recorded who read or changed a patient's data. Requests had no ID, so the API's log lines and IAM's could not be correlated.
- `Pbkdf2PasswordHasher` used 210,000 PBKDF2-HMAC-SHA256 iterations; OWASP recommends 600,000.
- `/health/ingestion` was public and returned traffic and rejection counters.

## Decision

### Bounded reads
- Measurements, predictions and exports take `from` and `to` (ISO-8601, UTC, half-open). The default window is the last 24 hours; a window over 7 days is refused with `400 window_too_large`.
- `limit` defaults to 500 and is capped at 2000 (a larger value is capped, not refused). Paging uses an opaque cursor (time and row ID), newest first, so pages never overlap or skip a row while new rows arrive. The patient filter always comes from the session or the path, never from the cursor.
- Indexes `{patientId, acquiredAt: -1, _id: -1}`, `{patientId, confirmedAt: -1, _id: -1}` and `{assignmentId, createdAt: -1, _id: -1}` replace their two-field prefixes, so a page is read in index order with no in-memory sort.
- Exports are server-side: `GET /me/measurements/export` and `GET /patients/{id}/measurements/export` stream CSV, oldest first, read in pages of 1000 rows, for a window of at most 7 days. Cells that a spreadsheet could run as a formula are prefixed with `'`.
- Alerts (user decision, 2026-12-05): no default window. The list is newest first, capped by `limit`, with cursor paging and an optional window. `status=open` returns every unacknowledged or unresolved alert, however old, with no window. The professional's card counts use the same query condition, so the count and the open list cannot disagree. Both PWAs show the open alerts first, then the capped history.

### Authorization matrix
- Every route of both WARs is a row of a table-driven matrix (`ApiAuthorizationMatrix`, `IamAuthorizationMatrix`), with its access rule and its audit expectation. It runs against MongoDB with two patients, two professionals, an admin, an expired session and an anonymous caller.
- Routes are found by reflection over the compiled classes. A route missing from the matrix fails the build (`ApiRouteGuardTest`, `IamRouteGuardTest`), and so does an `@Audited` annotation that disagrees with its row.

### Request IDs
- A servlet filter in each WAR keeps a valid incoming `X-Request-Id` (a UUID or 32 hex characters), otherwise generates a UUID, and returns it in the response header.
- While the request runs, the ID is appended to the thread name (` rid=<id>`), so every WildFly log line of the request carries it without changing the log format. The API forwards it to IAM on introspection, and IAM keeps it.

### Audit trail
- Collection `audit_events`, one document per event:
  - `_id` (UUID), `at`, `requestId`, `service` (`api`, `iam`);
  - `actor` {`userId`, `role`}, `client` (`X-SmartCare-Client`, default `web`), `action`;
  - `target` {`type`, `id`, `patientId`}, `outcome` (`allowed` below 400, `denied` for 4xx, `error` for 5xx) and `status`.
  - A `$jsonSchema` validator refuses any other field at every level.
  - Indexes on `at`, `{actor.userId, at}` and `{target.patientId, at}`.
- Never stored: measurement values, acknowledgement notes, emails, passwords, cookies, session IDs, CSRF tokens and the service token. The matrix tests assert this on the stored documents.
- What is audited:
  - **IAM:** signup, login success, login failure, throttled login and logout, refusals included.
  - **API:** every professional read of a patient's data, every export (a patient's own included), every acknowledgement and simulation start, and every 401 or 403 on a patient route. A patient reading their own data is audited only when refused.
  - **Not audited:** the health routes, the session route, introspection and the admin counters.
- One request writes one event. Each WAR writes through one class, `AuditTrail`, which only inserts; no code path updates or deletes an event. Writes are synchronous.
- Failure policy:
  - A state change (acknowledgement, simulation start, signup, successful login, logout) writes its event before the change. If that write fails, the request answers `503 audit_unavailable` and nothing changes.
  - A read or a refusal answers as usual when its event cannot be written. The failure is logged as a WARNING and counted (`auditWriteFailures` in `GET /admin/ingestion` for the API).
  - Trade-off: a missing read event is a gap in the record, while a failed read would deny a patient or a clinician their data during an outage. Since the audit trail and the data share one MongoDB, a failed audit write usually means the read fails too.
- Append-only enforcement is **UNVERIFIED** until TASK 03 gives each JVM its own MongoDB account without update or delete rights on `audit_events`. Until then, insert-only is a property of the code (one class, insert only), not of the database.
- Retention: **open**, for the team to decide. The options are a TTL index on `at` or a periodic archive; the duration depends on the medical-data obligations that apply to the deployment.

### IAM and operational hardening
- New password hashes use 600,000 iterations. The encoded hash keeps its own count, so older hashes still verify. On a successful login, a hash with a lower count is replaced with a compare-and-set on the old hash. Unit tests pass a lower count through the constructor.
- `/health`, `/health/database` and `/health/ingestion` stay public with status only. The ingestion counters move to `GET /admin/ingestion`, for the `ADMIN` role.

## Alternatives considered
- **Offset paging (`skip`):** rejected. It duplicates or skips rows while readings arrive, and it gets slower with the offset.
- **Clamping a window over 7 days instead of refusing it:** rejected. The caller would silently receive less data than asked for.
- **Asynchronous audit queue:** rejected. It loses events on a crash and cannot stop a state change when its event cannot be written.
- **Failing reads when the audit write fails:** rejected for availability, as explained above. The counter makes the failures visible.
- **Audit in the application log only:** rejected. It cannot be queried by patient or actor, and it is not structured enough to prove that no value or secret is recorded.
- **Argon2id or bcrypt:** not adopted. Either needs a new runtime dependency, which the task excludes without approval. PBKDF2 at the OWASP count with an upgrade path is compliant.

## Consequences
- Positive: memory per request is bounded by `limit` or by the export page. In three CI runs, the 50,000-row test read each 2000-row page in at most 22 ms with under 1 MB of retained heap, against 38.9 MB for the former single list (see the evidence).
- Positive: the matrix guards every route, a new route needs a row, and every audited case is checked by request ID.
- Positive: one request ID ties together the response, the API and IAM log lines, and the audit events.
- Negative: the clients must page. The PWAs now ask for a window and load older pages on demand.
- Negative: when MongoDB rejects audit writes, state changes stop (`503`) while reads continue without a record, so those read events are lost.
- Negative: each login costs one 600,000-iteration derivation, and a login with an older hash costs a second one, once.
- Open: retention of `audit_events`; database-level append-only (TASK 03).

## References
- [Route table, frontend calls and design](../evidence/2026-12-bounded-reads-authz-audit/route-table.md)
- [Matrix results and 50,000-row numbers](../evidence/2026-12-bounded-reads-authz-audit/README.md)
- [API contract](../api/contract.md)
- OWASP Password Storage Cheat Sheet (PBKDF2-HMAC-SHA256: 600,000 iterations)
