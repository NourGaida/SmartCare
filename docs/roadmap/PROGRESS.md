# SmartCare roadmap progress

The December 7 hardening was based on `026de74` and used TASK 03's separate-JVM topology. The December 11 recovery branch integrates the hardening against `22b01f3`, preserving main's single-JVM topology and Web Push. The [historical report](../mlops-release-report.md) gives the earlier evidence. See the [current runbook](../../deploy/README.md) for the release candidate.

Driven by [`docs/prompts/2026-12-roadmap-master-prompt.md`](../prompts/2026-12-roadmap-master-prompt.md).
One task per pull request, in the order below. Every task PR updates this file.

## Decisions recorded at the first run (2026-12-05)

| Item | Value |
| --- | --- |
| Checkpoint policy | `merge-only` (chosen at the first run; replaces the decision sheet's default `design+merge` and the `CLAUDE.md` rule "stop at the end of each phase"). Claude stops when a task's PR is ready to merge, and always before production-server changes, anything involving secrets, a failing gate whose fix changes behaviour outside the task, an undecided design question, or a task gated on `LLM_APPROVED`. |
| Merge policy | `team-merges`: the team reviews and merges every PR. |
| Deadline | none |
| Server inputs (`SERVER_HOST`, `SSH_KEY_PATH`, `DOMAIN`, `LIGHTSAIL_RAM_GB`, `LETSENCRYPT_EMAIL`) | to be asked at TASK 02; secrets are never written here |
| `LLM_APPROVED` | `no`: tasks 11 to 13 are skipped until the supervisor approves the AI layer |

## Task 07B implementation (2026-12-07)

`feat/web-push` was created from verified main `2c84e14`. Backend and frontend implementation
and focused tests are complete; real-browser delivery and full-stack verification remain
pending. See [ADR-0016](../decisions/ADR-0016-web-push.md) and
[evidence](../evidence/2026-12-web-push-backend/README.md). Nothing was committed, pushed or deployed.

The frontend follow-up adds permission-on-click shared switches, ID-only subscription tracking,
ordered sign-out cleanup, generic worker notifications and a real staff `#alerts` route.
See the [frontend guide](../frontend/web-push.md) and
[frontend evidence](../evidence/2026-12-web-push-frontend/README.md). Deployment work was not performed.

Inspection correction: Task 04 is merged at `2c84e14`; Task 03 has eight unmerged commits on
`origin/feat/separate-jvms` through `026de74` (its old row below is historical). Task 07's
alert-lifecycle work remains unstarted in the inspected remote. Task 07B needs Task 03's
subscription collection grant when the branches integrate. Existing linked worktrees were
left untouched, and only the main checkout was used.

Completion tooling adds owner-only key generation and a disposable CI HTTPS receiver that
checks the real detector's exact stored alert payload. See [latest evidence](../evidence/2026-12-07-web-push/README.md)
and [local draft PR](../PR-web-push.md). Local Java/frontend/fixture checks pass; hosted CI
and complete release smoke have not run. Web Push remains **UNVERIFIED** until real-device
evidence exists. Production operations remain with the deployment owner.

## Tasks

| # | Task | Branch | Status | PR | Date | Note |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | 01 Integrate MLOps branch, WildFly 42.0.1.Final, CI | `chore/integrate-production-mlops` | merged (`caa5640`) | [#21](https://github.com/NourGaida/SmartCare/pull/21) | 2026-12-05 | Merge, NUL fix, Python CI job, README restored, WildFly 42.0.1; local checks pass, MongoDB/MQTT tests, image builds and release-smoke are CI-ONLY. |
| 2 | 04 Bounded reads, authorization matrix, audit trail | `feat/bounded-reads-authz-audit` | PR open, waiting for team review and merge | [#22](https://github.com/NourGaida/SmartCare/pull/22) | 2026-12-05 | Bounded lists, server CSV export, open alerts first; authorization matrix over every route (API 18/134, IAM 7/27, 0 failures); request IDs; insert-only audit trail; PBKDF2 600,000 with upgrade; counters behind ADMIN. Local: `mvn verify`, `node --test`. CI-ONLY: MongoDB tests, full stack. UNVERIFIED: database-level append-only (TASK 03). Retention of `audit_events` left to the team. |
| 3 | 02 First production deploy, backups, runbook | `fix/cd-manual-dispatch` + server work | not started | | | needs 04 merged and the server inputs |
| 4 | 03 Separate JVMs, one DB account per JVM | `feat/separate-jvms` | not started | | | needs 02 done |
| 5 | 05 No-loss ingestion | `feat/no-loss-ingestion` | not started | | | needs 03 merged |
| 6 | 06 Device lifecycle, admin API, MQTT TLS | `feat/device-lifecycle-admin` | not started | | | needs 05 merged |
| 7 | 07 Alert lifecycle, explainability, live updates | `feat/alert-lifecycle` | not started | | | needs 06 merged |
| 8 | 08 Observability, lite | `feat/observability-lite` | not started | | | needs 07 merged |
| 9 | 09 MLOps data, features, training gates | `feat/mlops-data-features` | not started | | | needs 08 merged |
| 10 | 10 Model registry, serving, release, drift | `feat/mlops-registry-serving` | not started | | | needs 09 merged |
| 11 | 11 MCP operations assistant | `feat/mcp-ops-assistant` | blocked | | | `LLM_APPROVED = no` |
| 12 | 12 Explainable alert and scoped tokens | `feat/mcp-explain-alert` | blocked | | | `LLM_APPROVED = no` |
| 13 | 13 Monitoring tools and one approved write | `feat/mcp-monitoring-ack` | blocked | | | `LLM_APPROVED = no` |
| 14 | 14 Load, security and failure-injection tests | `feat/load-security-tests` | not started | | | needs 10 merged (13 if Phase 5 runs); CI-ONLY |
| 15 | 15 Disaster recovery and remaining deliverables | `feat/dr-deliverables` | not started | | | needs 14 merged |
