# TASK 04: SmartCare, bounded reads, a cross-patient authorization test matrix and an audit trail

## 0. Context
Prerequisite: the TASK 01 pull request is merged into `main` and CI is green. If not, STOP and
tell me. This task runs BEFORE the first production deploy (TASK 02), so the public server never
runs the unbounded-read bug.

Findings from the 2026-12-05 engineering review (re-check each before acting):
- `MeasurementRepository.findByPatientId` loads EVERY measurement of a patient into memory:
  no time window, no limit, no cursor. At 1 reading/s that is 86,400 rows per device per day,
  and the API runs with `-Xmx768m`. It serves `GET /me/measurements` (`PatientMeasurementsResource`)
  and `GET /patients/{patientId}/measurements` (`CareResource`).
- `AlertRepository.forPatient` is unbounded too (`/me/alerts`, `/patients/{id}/alerts`).
  `MyPredictionsResource` already caps at 500 (`MAX_LIMIT`): reuse its style.
- Object-level authorization is implemented: `CareResource.assigned()` → `CareRepository.isAssigned`
  plus an active-patient check; `/me/*` routes use the session user only;
  `AlertRepository.acknowledge` matches alert ID AND patient ID. But only
  `ConnectedCareResourceTest` covers it; there is no test for every route.
- Nothing records who read or changed patient data, logged in, or was denied. Acknowledgements
  store actor, time and note; that is the only accountability data.
- `Pbkdf2PasswordHasher` uses 210,000 PBKDF2-HMAC-SHA256 iterations; OWASP recommends 600,000.
  The hash string stores its own iteration count.
- `GET /smartcare/api/health/ingestion` is public and exposes traffic and rejection counters.
  The CI `release-smoke` job reads it anonymously (`.github/workflows/ci.yml`).
- Frontend tests call `api/me/measurements`, `api/me/alerts` and
  `api/patients/patient-001/measurements/export` (`frontends/tests/`).

Goal: every list route is bounded; every patient-data route has an automated allowed/denied
test, and a new route without one fails the build; security-relevant actions land in an
append-only audit collection with a request ID; password hashing meets current guidance;
operational counters are no longer public.

## 1. Ground rules
- Follow `CLAUDE.md` (low-power laptop: one heavy command at a time, no subagents, no
  worktrees; git and safety rules). If `CLAUDE.md` is missing, STOP.
- Branch: `feat/bounded-reads-authz-audit`, from an up-to-date `origin/main`.
- Never push to `main`, never force-push, never merge the PR.
- No new runtime dependencies unless you justify them in Phase A and I approve.
- Every user-visible change (default windows, new parameters, new error codes) is documented in
  `docs/api/contract.md` and covered by a test. Both PWAs keep working.

## 2. PHASE A: Audit and design (no changes)
1. List every JAX-RS route in both WARs: method, path, roles allowed, whether it takes a
   patient, alert, device or simulation identifier, whether it returns a list, and today's
   bound (none / cap). Present it as a table.
2. List every frontend call to those routes and what each screen needs (latest value, last
   24 h, full history, export).
3. Propose:
   - query parameters for list routes. My default: `from` and `to` (ISO-8601 UTC),
     `limit` (default 500, max 2000), an opaque `cursor`, results newest first, a `nextCursor`
     in the response, `400` for a window over 7 days, and a default window of the last 24 h
     when none is given;
   - the MongoDB indexes they need (for example `patientId` + `acquiredAt` descending), checked
     against the existing ones in `SchemaInitializer`;
   - the export route: server-side CSV, streamed page by page, window ≤ 7 days, audited;
   - the audit event schema. My default: `_id`, `at`, `requestId`, `actor` (userId, role),
     `client` (from the `X-SmartCare-Client` header, default `web`), `action`, `target` (type
     and id, patientId when relevant), `outcome` (`allowed`, `denied`, `error`) with HTTP status;
     no measurement values, passwords, cookies or tokens; indexes on `at`, `actor.userId`,
     `target.patientId`;
   - which actions are audited. My default: signup, login success, login failure, throttled
     login, logout (IAM); every professional read of another person's data, every export,
     every acknowledgement, every simulation start, and every 401/403 on a patient route (API);
   - how the matrix test discovers routes automatically (reflection over the JAX-RS resources)
     so an unlisted route fails the build.
Then STOP and wait for my "continue".

## 3. PHASE B: Bounded reads
1. Implement the agreed parameters on every list route (measurements, alerts, and predictions
   aligned to the same style) with indexes created by `SchemaInitializer`.
2. Add the server-side CSV export route the frontend test already expects, if we agreed on it.
3. Update both PWAs: history screens page through results, live views ask for the last window
   only, the export uses the server route. Update the frontend tests.
4. Tests: default window, explicit window, a window over 7 days refused, `limit` capped, cursor
   paging returns every row exactly once, and a large seeded dataset that proves memory stays
   bounded. Keep the dataset small enough for this laptop (about 50,000 rows); say if you
   would test more in CI.
Commit in small steps. Then STOP and wait for my "continue".

## 4. PHASE C: Cross-patient authorization matrix
1. A table-driven test over EVERY route found in Phase A, run against a real MongoDB as CI does,
   with seeded users: patient A, patient B, professional P assigned to A only, professional Q
   assigned to nobody, an admin, and an anonymous caller.
2. For each route, assert at least: anonymous → 401; wrong role → 403; P on B's data → 403
   with no patient detail in the body; P on A's data → 200; A on B's data through ANY
   parameter (path, query, body) → 403 or 404; acknowledging B's alert ID under A's path →
   404; a removed assignment → 403 on the next request; and a write without the CSRF header
   → 403.
3. A guard test fails the build when a route exists in the code but not in the matrix.
4. If any case fails, STOP, show me the failing route, and propose the fix before changing it.
Then STOP and wait for my "continue".

## 5. PHASE D: Audit trail and request IDs
1. Request ID: the API reads `X-Request-Id` if it is present and valid (UUID or 32 hex
   characters), otherwise generates one. It returns it in the response header, puts it in every
   log line of that request, and forwards it to IAM on introspection. IAM does the same for its
   own routes.
2. `audit_events`: written through one small class per WAR, never updated or deleted by any
   code path. Writes are synchronous. If an audit write fails on a state-changing action, the
   action fails with 503. If it fails on a read, the read succeeds and a counter is incremented
   (document this trade-off).
3. Record append-only enforcement as `UNVERIFIED` until TASK 03 gives each JVM its own MongoDB
   account without update or delete rights on `audit_events`. Say this in the PR.
4. Tests: each audited action writes exactly one event with the right fields; no secret or
   measurement value is ever written (assert on the stored document); the request ID matches
   the response header.
Then STOP and wait for my "continue".

## 6. PHASE E: IAM and operational hardening
1. PBKDF2: raise new hashes to 600,000 iterations. On a successful login with an older hash,
   rehash it with the new count. Unit tests may use a lower count through the constructor, so
   the suite stays fast on this laptop.
2. `/health/ingestion`: keep `/health` and `/health/database` public with status only; move the
   counters behind `ADMIN`. Update the CI `release-smoke` step to read them with a seeded admin
   session, and update any back-office screen that uses them.

## 7. PHASE F: Verify, PR and documentation
- Locally, one command at a time: `mvn -f middleware/pom.xml verify` with only MongoDB and
  Mosquitto running, then `node --test frontends/tests/*.test.mjs`. The full stack is `CI-ONLY`.
- Push and open a DRAFT PR, wait for CI with `gh run watch`, and fix failures on the branch.
- Docs: `docs/api/contract.md` (parameters, limits, export, error codes, request ID); a new ADR
  with the next free number for bounded reads and the audit trail (schema, what is audited,
  failure policy, retention left open for the team); a `docs/CHANGELOG.md` row; store this
  prompt verbatim as `docs/prompts/2026-12-bounded-reads-authz-audit.md` by copying the file I
  gave you.
- Evidence under `docs/evidence/2026-12-bounded-reads-authz-audit/`: the route table, matrix
  results, and memory and latency numbers for the 50,000-row test.

## 8. Acceptance criteria
- [ ] No list route returns more than its cap; a window over 7 days is refused; cursor paging
      is complete and has no duplicates.
- [ ] Every route is in the authorization matrix, all cases pass, and an unlisted route fails
      the build.
- [ ] Audited actions write exactly one event each, with no secrets or measurement values.
- [ ] The request ID is returned in the response and appears in logs and audit events.
- [ ] New password hashes use 600,000 iterations; older ones are upgraded on login.
- [ ] Ingestion counters require `ADMIN`; CI still passes.
- [ ] Both PWAs work; frontend tests pass; contract doc and ADR written.
- [ ] No secrets committed; `main` untouched; PR left as draft.
- [ ] `git worktree list` shows only the main checkout.

## 9. Output format
After each phase, reply with: (1) files changed, (2) commands run and their results,
(3) assumptions, (4) anything I must do by hand. Then wait for my "continue".
