# TASK 04 evidence: bounded reads, authorization matrix, audit trail

PR #22, branch `feat/bounded-reads-authz-audit`. Design: [ADR-0015](../../decisions/ADR-0015-bounded-reads-and-audit-trail.md). Contract: [docs/api/contract.md](../../api/contract.md).

| File | What it shows |
| --- | --- |
| [route-table.md](route-table.md) | Phase A: every route, its access rule and boundedness before TASK 04, the frontend calls, and the design adopted |
| [matrix-results.md](matrix-results.md) | Phases C and D: every authorization case of both WARs, with the audit events it wrote, from CI |
| this file | The 50,000-row numbers, the release-smoke checks, and which checks ran where |

## 50,000-row test (memory and latency)

`BoundedReadsTest.fiftyThousandRowsArePagedAndExportedWithBoundedMemory`, MongoDB 8 in CI. One patient has 50,000 readings over 7 days.

- **Control:** the test first loads them as the pre-TASK 04 code did, every row in one list.
- **Paging:** it then reads the same window through `findPage` with `limit=2000`, following `nextCursor` to the end, and checks that no row is missing or repeated.
- **Export:** it streams the 7-day CSV export twice, once timed and once with heap sampling.
- **Heap measure:** retained heap after `System.gc()`. While paging it is read after each page; during the export, about every 256 KB written.

| CI run (commit) | pages | first / mean / max page (ms) | export (ms, bytes) | heap: one list / paged peak / export peak (MB) |
| --- | --- | --- | --- | --- |
| [47540704755](https://github.com/NourGaida/SmartCare/actions/runs/47540704755) (`98004c8`) | 25 | 11 / 9 / 14 | 523, 3,398,468 | 38.9 / 0.8 / 0.9 |
| [47544495877](https://github.com/NourGaida/SmartCare/actions/runs/47544495877) (`b495d4e`) | 25 | 17 / 11 / 22 | 387, 3,398,468 | 38.9 / 0.8 / 0.9 |
| [47545218341](https://github.com/NourGaida/SmartCare/actions/runs/47545218341) (`5788f0c`) | 25 | 8 / 6 / 8 | 279, 3,398,468 | 38.9 / 0.8 / 0.9 |

Raw line of the last run:

```text
TASK04-EVIDENCE bounded-reads rows=50000 insertMs=798 pages=25 limit=2000 firstPageMs=8 meanPageMs=6 maxPageMs=8 exportMs=279 exportBytes=3398468 unboundedListHeapMB=38.9 pagedPeakHeapMB=0.8 exportPeakHeapMB=0.9
```

The test fails if the paged or export peak reaches half of the one-list figure. Timings come from shared GitHub runners and vary between runs; the heap figures did not change.

## Release smoke (full stack, CI-ONLY)

The `release-smoke` job of run [47545218341](https://github.com/NourGaida/SmartCare/actions/runs/47545218341) deploys the release bundle on the native WildFly stack. It checks:

- **Public health:** `GET /smartcare/api/health/ingestion` returns only status and connection state: `{"status":"ok","connected":true}`.
- **Counters behind ADMIN:** `GET /smartcare/api/admin/ingestion` answers 401 to an anonymous caller, 403 to the CI patient and 200 to a seeded admin. The admin is a CI account that signs up, then MongoDB gives it the `ADMIN` role. The admin received:

  ```json
  {"connected":true,"received":15,"saved":15,"duplicate":0,"rejected":0,"storeFailed":0,"unowned":0,"ownershipConflict":0,"outOfOrder":0,"rejectedByReason":{},"auditWriteFailures":0,"lastRejectionReason":null,"lastMessageAt":"2026-12-05T17:02:13.044013939Z"}
  ```

- **Request ID and audit event:** the patient sent `GET /smartcare/api/patients` with its own `X-Request-Id`. The response header carried the same ID, and `audit_events` held exactly one event under it (`patients.list`, `denied`, 403, actor the CI patient, client `web`). The WildFly log line carried the ID in its thread name (the CI patient's random user ID is replaced by a placeholder here):

  ```text
  17:01:57,438 INFO  [com.smartcare.core.audit.AuditWriter] (default task-2 rid=c4b79548-18c0-4163-ba1d-3d8f212bb0b7) Audit api patients.list denied 403 actor=<CI patient userId> target=patients:null
  ```

- **Password hashing:** signup and login ran through IAM with the new 600,000-iteration hashes.

## Where each check ran

| Check | Laptop (Intel i3) | CI |
| --- | --- | --- |
| `mvn -f middleware/pom.xml verify`: build, unit tests, route guards, request ID and event tests, `PasswordHasherTest` with one real 600,000-iteration hash | ran: core 18, IAM 15, API 77 (1 skipped) | ran: core 18, IAM 31, API 128, 0 skipped |
| MongoDB tests: both authorization matrices, the audit failure policies, the `audit_events` validator, the hash upgrade, the 50,000-row test | CI-ONLY: MongoDB not running on the laptop, the classes report 0 tests run | ran, all passed |
| `node --test frontends/tests/*.test.mjs` (Node 22.17.0) | ran: 104 tests, 104 passed | ran |
| Full stack: release smoke, HTTPS, rollback | CI-ONLY | ran, passed |
| Append-only enforcement in MongoDB (no update or delete rights on `audit_events`) | **UNVERIFIED** until TASK 03 gives each JVM its own MongoDB account | **UNVERIFIED** |
| Dev seeders at 600,000 iterations (`scripts/seed-dev-users.ps1`, `scripts/seed-local-care.mjs`) | not run (they need MongoDB) | not run |
