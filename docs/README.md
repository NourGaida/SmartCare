# SmartCare documentation

Task 07B remains **UNVERIFIED** pending real devices. Latest:
[completion evidence](evidence/2026-12-07-web-push/README.md),
[device checklist](evidence/2026-12-07-web-push/device-checklist.md),
[user manual: Notifications](user-manual.md#notifications),
[local draft PR](PR-web-push.md).

Task 07B backend: [Web Push ADR](decisions/ADR-0016-web-push.md),
[API contract](api/contract.md), [deployment integration](../deploy/README.md),
[local evidence](evidence/2026-12-web-push-backend/README.md).

Task 07B frontend: [notification controls and routes](frontend/web-push.md),
[frontend test evidence](evidence/2026-12-web-push-frontend/README.md).

Cross-cutting documentation for the SmartCare repository. Component-specific documentation stays next to the code it describes.

## Architecture

SmartCare is an IoT patient-monitoring prototype. The current data path is:

```
Python simulator / ESP32 (planned)
        │  MQTT smartcare/v1/raw/{deviceId}
        ▼
Mosquitto broker (per-identity ACL)
        │
        ▼
api-1.0.war on WildFly: validation, owner resolution, deduplication ──► MongoDB
        │  smartcare/v1/persisted/{deviceId}
        ▼
Rule detector and shadow ML consumer ──► detection events and predictions back to the API
        │
        ▼
Frontoffice and backoffice PWAs (served by api-1.0.war, sessions from iam-1.0.war)
```

The backend is the authority for ownership, persistence, business rules, alerts, access control and API exposure. The browser never connects to MQTT directly. The former Node-RED validation gateway is retired and archived in [`archive/node-red-gateway/`](archive/node-red-gateway/). The root [README](../README.md#architecture) has the full architecture and deployment diagrams.

## Repository layout

| Path | Contents |
| --- | --- |
| `frontends/frontoffice/` | Patient PWA |
| `frontends/backoffice/` | Professional and administrator PWA |
| `frontends/shared/` | Shared auth, domain rules and UI helpers |
| `frontends/tests/` | Node test suites and integration driver example |
| `docs/frontend/` | API proposal and access-verification scenarios |
| `middleware/core/` | `core-1.0.jar`: passive shared library (persistence, configuration) |
| `middleware/iam/` | `iam-1.0.war` at `/iam`: identity and sessions |
| `middleware/api/` | `api-1.0.war` at `/smartcare`: MQTT ingestion, care API, PWAs |
| `deploy/` | Production stack: Compose, WildFly image, broker ACL, release scripts |
| `iot/broker/` | Local Mosquitto Compose profiles |
| `iot/simulator/` | Python MQTT simulator |
| `iot/detection/` | Rule-based detector |
| `iot/mlops/` | Offline ML pipeline, FastAPI shadow service and MQTT consumer |
| `broker/` | Placeholder README; broker files remain under `iot/broker/` and `deploy/mosquitto/` |
| `scripts/` | Local setup and verification helpers |
| `docs/` | This index, decision records, evidence and historical task prompts |

The target domain names (`www.smartcare.test`, `frontoffice.smartcare.test`, `backoffice.smartcare.test`, `api.smartcare.test`, `iam.smartcare.test`, `admin.smartcare.test`) are organisational targets. The current deployment serves `api-1.0.war` at `/smartcare` and `iam-1.0.war` at `/iam` on one WildFly.

## Local development

The root README's [Quick start](../README.md#quick-start-windows-powershell) is the reference. In short:

1. `scripts/init-local-care.ps1` prepares the local MongoDB container.
2. `scripts/start-local-care.ps1` starts Mosquitto, builds `core-1.0.jar`, `iam-1.0.war` and `api-1.0.war`, deploys both WARs to a local WildFly 42.0.1.Final and starts the rule detector.
3. Build alone: `mvn -f middleware/pom.xml clean package`. Maven uses `JAVA_HOME`; on the lab PC, set `$env:JAVA_HOME='C:\Program Files\Amazon Corretto\jdk25.0.5_0'` before `mvn` if Maven reports Java 17. Without MongoDB on `localhost:27017` and Mosquitto on `localhost:1883` the integration tests are skipped locally; the CI `java` job starts both and fails on any skipped test. See [`middleware/README.md`](../middleware/README.md).

The PWAs call the IAM and API WARs; the HTTP contract is in [`api/contract.md`](api/contract.md) and the original proposal in [`frontend/api-proposal.md`](frontend/api-proposal.md).

## Documentation index

- [Repository README](../README.md)
- [Middleware](../middleware/README.md)
- [Core module](../middleware/core/README.md)
- [IAM module](../middleware/iam/README.md)
- [API module](../middleware/api/README.md)
- [Frontends](../frontends/README.md)
- [Frontoffice](../frontends/frontoffice/README.md)
- [Backoffice](../frontends/backoffice/README.md)
- [IoT](../iot/README.md)
- [Broker placeholder](../broker/README.md)
- [Scripts](../scripts/README.md)
- [Production stack](../deploy/)
- [MQTT message contract](iot/message-contract.md)
- [HTTP API contract](api/contract.md)
- [API proposal](frontend/api-proposal.md)
- [Access verification](frontend/access-verification.md)
- [Implementation status](implementation-status.md)
- [MLOps operations](iot/mlops.md)
- [MLOps integration and release evidence](mlops-release-report.md)
- [Evidence](evidence/)

Historical task prompts are kept verbatim in [`prompts/`](prompts/). They describe the state of the repository at the time they were executed. Rules for coding agents working in this repository are in the root [`CLAUDE.md`](../CLAUDE.md).

## HTTPS/PWA rollout index

Reading order for the `feature/https-pwa` work (local HTTPS profile; the production stack terminates TLS in WildFly itself, see [`../deploy/`](../deploy/)). Steps 08 to 13 were planned but their documents were never written; anything not yet run is marked `UNVERIFIED` inside the documents that exist. The [step index](https-pwa/README.md) is the reference.

1. [00 — Overview and request flow](https-pwa/00-overview.md)
2. [01 — Phase A audit](https-pwa/01-audit.md)
3. [02 — Hostnames](https-pwa/02-hostnames.md)
4. [03 — Local CA and wildcard certificate](https-pwa/03-local-certificates.md)
5. [04 — nginx TLS](https-pwa/04-nginx-tls.md)
6. [05 — Secure session cookie](https-pwa/05-session-cookie-security.md)
7. [06 — WildFly proxy forwarding](https-pwa/06-wildfly-proxy.md)
8. [07 — HTTPS verification](https-pwa/07-https-verification.md)
9. 08 to 13 — PWA manifest and icons, service worker, registration and install UX, login in installed mode, PWA verification, phone access: **not written**
10. [14 — Consolidated troubleshooting](https-pwa/14-troubleshooting.md)
11. [Clearing browser state and local DNS routing](https-pwa/clear-browser-state.md)
12. [Backend live verification through HTTPS](https-pwa/backend-live-verification.md)
13. [Security hygiene audit](https-pwa/security-hygiene.md)
14. [Screenshots to capture](https-pwa/screenshots-todo.md)
15. [Phase B PR draft](https-pwa/PR-phase-b.md)
16. [Evidence](https-pwa/evidence/)
17. [CHANGELOG](CHANGELOG.md) · [GLOSSARY](GLOSSARY.md) · [Decision records](decisions/) · [Prompt log](prompts/00-master-prompt.md)

Also available: [short HTTPS/PWA architecture note](https-pwa.md). Planned later: `docs/pwa-audit/` (Lighthouse reports) and `docs/pwa-test-checklist.md` (manual phone checklist).
