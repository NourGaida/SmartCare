# SmartCare — Implementation Status

**Integration branch:** `feat/production-mlops-integration` (from `feature/wildfly-ci`, tree-identical to the reviewed two-WAR migration).
**Baseline tag:** `backup/wildfly-migration-wip`.
**Historical entries below:** 2026-12-01.
**Environment:** Windows 11, JDK 25 (Amazon Corretto 25.0.5), Maven 3.10, Node 22.17, Python 3.13; local MongoDB + Mosquitto containers already running (not started/recreated by this work).

## Integration progress · 2026-12-07

Branch `feat/mlops-production-hardening` starts at deployed two-JVM SHA `026de74` and includes merged TASK 04 changes. Public health returned HTTP 200 and an unauthenticated prediction request returned 401. The deployment handover supplies the production TLS and renewal evidence. [Baseline audit](mlops-audit.md)

| Phase | Status | Evidence |
| --- | --- | --- |
| 0. Audit and baseline | IMPLEMENTED AND TESTED | GitHub refs refreshed, PR #23 overlap reviewed, issue #12 listed open and local suites inventoried. |
| 1. Production consolidation | IMPLEMENTED AND TESTED | Deployed Git ancestry preserved. Certbot hook construction and keystore restoration verified with shell mocks. |
| 2. Reproducible data | IMPLEMENTED AND TESTED | Synthetic regeneration and all 53 official BIDMC checksums confirmed. Recording partitions and feature parity tested. |
| 3. Tracking and lifecycle | IMPLEMENTED AND TESTED | SQLite MLflow tracking, digest verification, gates, alias rollback and export exercised. |
| 4. Comparison | IMPLEMENTED AND TESTED | Five algorithms evaluated separately on synthetic and BIDMC test partitions. BIDMC supports exploratory score diagnostics. |
| 5. Reliable serving | IMPLEMENTED AND TESTED | Worker failure tests, Mongo outbox restart test and Java MQTT reconnection test. |
| 6. Monitoring | IMPLEMENTED BUT NOT FULLY TESTED | Private counters and PSI tests pass. Dashboard runtime verification is a staging gate. |
| 7. Portal integration | IMPLEMENTED AND TESTED | Native two-JVM smoke, real Mongo authorization matrix, model-status probe and frontend cache controls exercised. |
| 8. Release verification | IMPLEMENTED BUT NOT FULLY TESTED | Native staging passed. The release report records the remaining container-security, hosted CI and production gates. |

[Release report](mlops-release-report.md) · [ML operations](iot/mlops.md) · [Deployment runbook](../deploy/README.md)

## Historical implementation status

## Task 07B checkpoint (2026-12-07)

Branch `feat/web-push`, current main baseline `2c84e14`. The metadata above and the phase
history below describe earlier work. **Web Push remains UNVERIFIED** until physical-device
evidence exists. Backend, shared PWA controls, owner key tooling and the isolated CI HTTPS
smoke are implemented locally, uncommitted and unpublished. No production was accessed.

Local: Maven verify BUILD SUCCESS (133 passed, 1 existing MQTT skip; Mongo-dependent classes
did not run without Mongo), frontend 129/129, deployment Node 8/8, Linux key-file test 1/1
including actual mode 0600. Bash syntax, YAML/Compose configuration and targeted secret
checks passed. Hosted CI and the complete real-detector release-smoke have NOT RUN for
this change; the local Docker engine is stopped. See [completion evidence](evidence/2026-12-07-web-push/README.md).

Task 03 is still unmerged and needs the API-only subscription collection grant and its
directory-view constructor preserved. Keep the PR draft until Task 07 merges, then adapt
the single first-insert hook and rerun affected checks without rewriting published history.
ADR-0016 is free on fetched main; recheck at publication. The original handoff appendix is
unavailable; `docs/prompts/2026-12-web-push.md` has not been fabricated.

Local testing follow-up: all four release-smoke assertion steps passed, including one real
detector-created alert -> one HTTPS push -> exact decrypted stored alert ID, HTTPS checks
and rollback. The local overlay used cached MongoDB 8.3.17 because the pinned 8.0.10 download
failed. A separate trusted-HTTPS Windows demo is running for user observation. Real-provider
browser delivery remains **UNVERIFIED**. [Details](evidence/2026-12-07-web-push/local-run.md).

## December 7 MLOps checkpoint

See the [recovered report](mlops-release-report.md) for validation scoped to the separate-JVM staging checkout.

## Legend
`PASS` verified with evidence · `PARTIAL` partly done · `FAIL` broken · `NOT IMPLEMENTED` · `BLOCKED` needs external access · `NOT VERIFIED` done but not yet exercised.

## Honest scope note
Sections 4–21 constitute a large multi-phase program (MLflow lifecycle, dataset re-engineering, FastAPI/MQTT re-architecture, WildFly Elytron HTTPS+ACME, prediction-persistence pipeline, immutable-release CI/CD, production migration, monitoring). This file is updated per Section 22 as phases complete. It records only what has actually been done and tested; nothing here is claimed as passing without a command + result.

## Phase status

| Phase (Section) | Status | Evidence / Notes |
|---|---|---|
| 1. Protect Git state & baseline (§2) | PASS | Migration content intact (`git diff backup/wildfly-migration-wip feature/wildfly-ci` empty; trees `dc0aec2…`). Remotes fetched. Integration branch `feat/production-mlops-integration` created. |
| 2. Analyze & integrate branches (§2) | PARTIAL | `origin/feature/mlops-mqtt-inference` and `origin/feat/connected-care` already merged (0 commits ahead). `origin/feat/mlops-validation` net-new value **integrated by reconciliation** (not blind merge): `requirements-test.txt`, `tests/test_mqtt_inference.py` (base + V1), `tests/test_inference.py`, `main.py` `load_model` hardening, `mqtt_inference.py` import-safety/`REQUEST_TIMEOUT_SECONDS`. Still pending: `docs/iot/mlops-validation.md`, model-status frontend, and that branch's `ci.yml`/`server-portal.mjs` edits. |
| 3. Fix confirmed blockers (§6, §8) | PARTIAL | §6 **DONE**. §8 missing-file **DONE**; image build **NOT VERIFIED**. |
| §12/§13 inference hardening (subset) | PARTIAL | Import-safe consumer + safe model loading + request hardening + clinical-safety tests **DONE** (below). Consumer concurrency/resilience **NOT IMPLEMENTED**. |
| §14 patient-isolation window identity | PARTIAL (core DONE) | Trusted opaque assignmentId attached by Java and keyed on by the consumer — verified both sides (below). |
| §14 prediction persistence + read API | PARTIAL (backend DONE) | Consumer publishes → API persists to `ml_predictions` (idempotent, shadow-safe) → patient-scoped IAM-protected `GET /api/me/predictions` — all verified, cross-patient isolation proven. Frontend visualisation still NOT IMPLEMENTED. |
| §16 MQTT/Mongo least-privilege | PARTIAL (policy DONE) | Deny-by-default ACL, anonymous disabled, per-identity scopes, least-privilege Mongo user — pinned by a static contract test. Runtime enforcement NOT VERIFIED (needs a live broker). |
| 4,5,7,9,10,11,16–21 (architecture, HTTPS, dataset/MLflow, security, CI/CD, migration, monitoring) | NOT IMPLEMENTED / BLOCKED | Several BLOCKED locally (Lightsail, DNS, TLS, GitHub Actions, prod Mongo). See "Next phases" + "Externally blocked". Note §10 feature-parity and §11 threshold-reproducibility are **partially covered by existing tests**. |

## Resolved this session (with evidence)

### §6 — Failing `IngestionConfigTest` (two assertions)
- **Root cause:** production default moved to `smartcare/v1/raw` (Node-RED removed; the Java receiver validates), but two *fallback* assertions still expected `smartcare/v1/validated`.
- **Files:** `middleware/api/src/test/java/com/smartcare/api/ingestion/IngestionConfigTest.java` (test only; `IngestionConfig.java` default `DEFAULT_TOPIC = "smartcare/v1/raw/#"` is authoritative and unchanged).
- **Change:** line 21 (`deriveTopicPrefix("#")`) and line 40 (`config.topicPrefix()` under blank config) now expect `smartcare/v1/raw`. Wildcard-stripping assertions (`validated/#`→`validated`) kept — coverage not weakened.
- **Evidence:** `JAVA_HOME=JDK25 MONGODB_URI=mongodb://localhost:27017 mvn -f middleware/pom.xml test` → `IngestionConfigTest` 5/5; **api module 81/81, core + iam green, BUILD SUCCESS**. Status: **PASS**.

### §8 — Detector image build blocker (missing `iot/mlops/requirements-test.txt`)
- **Root cause:** `deploy/detector/Dockerfile:12` `COPY iot/mlops/requirements-test.txt` but the file was absent from the migration branch (it lives on `feat/mlops-validation`).
- **Change:** added `iot/mlops/requirements-test.txt` (authoritative pins from `feat/mlops-validation`). Dockerfile greps out `pytest`/`httpx` for the runtime layer — runtime/test split is in place.
- **Evidence:** file now present at the COPY path. Actual `docker build` of the detector image: **NOT VERIFIED** (heavy/network; to run in Docker phase).

### §12/§13 (partial) — MQTT inference consumer hardening + safe model loading
- **§13 import-safe entrypoint:** `iot/mlops/api/mqtt_inference.py` module-level `connect()`/`loop_forever()` wrapped in `main()` + `if __name__ == "__main__"`. Verified: `from iot.mlops.api import mqtt_inference` returns instantly, opens no broker connection. Added `REQUEST_TIMEOUT_SECONDS`. Migrated V1 `normalise()`/env/auth retained.
- **§12 safe artifact loading:** adopted `main.load_model()` (rejects a scikit-learn version-mismatched or truncated/corrupt artifact).
- **Tests integrated** (base + migration's V1 persisted): `iot/mlops/tests/test_mqtt_inference.py`, `iot/mlops/tests/test_inference.py`.
- **Evidence:** `pip install -r iot/mlops/requirements-test.txt` (fastapi 0.165.0, scikit-learn 1.9.1, numpy 2.5.5, pandas 3.1.1, pydantic 2.14.4); `python -m pytest iot/mlops/tests iot/detection/tests iot/simulator/tests` → **99 passed, 1 skipped (opt-in CPU timing), 23 subtests**. Status: the two §12/§13 items **PASS**; the remaining §13 items (bounded queues, non-blocking callbacks, retries/backpressure, reconnection, dedup/idempotency, buffer expiry) are **NOT IMPLEMENTED**.

### §12 (FastAPI request hardening) + §15 (clinical safety) — tests added
- **Real bug fixed:** non-finite input (`NaN`/`Infinity`) was rejected by pydantic but FastAPI's default handler echoed the raw value and the 422 body failed to serialize → **HTTP 500**. Added a `RequestValidationError` handler that drops the un-serialisable `input`/`ctx`, so non-finite input is a clean **422** (the §12 "NaN/Infinity → 500" finding).
- Added `allow_inf_nan=False` on `heartRate`/`spo2`; `deviceId` max length 64; measurements list hard cap 128; **model checksum** (sha256) computed at load, exposed in `/model-info` + `/health/ready`, and optionally verified against `SMARTCARE_MODEL_SHA256` (refuse to serve a non-approved artifact — §11/§12); **liveness** `/health/live` and **readiness** `/health/ready`.
- §15 regressions: `/predict` returns `clinicalAlert:false`/`mode:shadow` even for extreme input; `/model-info` `clinicalValidation:false`; the shadow consumer never calls `publish()`; the rule detector source has no ML coupling (`mqtt_inference`/`iot.mlops.api`/`/predict` absent).
- Already present on `feat/mlops-validation` and now under test here: bounds/required-field 422s, window-size/consecutive-timestamp checks, **offline↔online feature parity (§10)**, **threshold = recorded validation p95 (§11)**, version/corruption model rejection, latency gate.
- **Evidence:** `python -m pytest iot/mlops/tests iot/detection/tests iot/simulator/tests` → **113 passed, 1 skipped, 23 subtests** (new files `test_inference_hardening.py`, `test_clinical_safety.py`). Status: these §12/§15 items **PASS**.
- Still **NOT IMPLEMENTED** (§12/§13): async/non-blocking inference workers, bounded queues + backpressure, bounded retries, broker reconnection, buffer expiry/memory caps, structured logs + correlation IDs + Prometheus metrics, concurrency limits.

## Next phases (not yet done — honest)
- Remaining §13 consumer concurrency/resilience hardening (workers, queues, retries, reconnection, buffer expiry) + §12 observability (structured logs, correlation IDs, metrics).
- §5/§14 MQTT contracts, patient-isolation window identity (device+boot+assignment) + prediction persistence pipeline.
- §7 WildFly Elytron HTTPS + ACME + security headers (several parts BLOCKED: trusted TLS for `smart-care.duckdns.org`, DNS).
- §9–§11 dataset re-engineering (patient-level splits, SHA-256 manifests), shared feature module + parity tests, MLflow lifecycle.
- §12 FastAPI hardening + §15 clinical-safety regression tests.
- §16 MQTT/MongoDB least-privilege security; §17 immutable-release CI/CD; §18 migration scripts (local dry-run only); §19–§20 resource limits + monitoring + controlled training.

## Externally blocked (cannot verify locally)
AWS Lightsail access, DNS for `smart-care.duckdns.org`, trusted/ACME TLS issuance, GitHub Actions execution, production MongoDB existing-volume auth migration. These remain `BLOCKED`/`NOT VERIFIED` until run in their real environment.

## §14 — patient-isolation window identity (core IMPLEMENTED + tested)
**Problem (was):** `MqttReceiver.notifyDetector()` republished the raw device payload (only `deviceId`+`bootId`); the consumer keyed V1 windows by `(deviceId, "boot:"+bootId)`, so a reassignment mid-boot could mix two patients in one window.
**Implemented (cross-stack):**
1. **Java** — `AssignmentId.of(deviceId, patientId)` mints a one-way, opaque, deterministic id from the **server-resolved** owner (never the device-supplied patientId). `MeasurementStore.storedPatientId()` (default method; overridden by `MeasurementRepository` via `findByKey`) reads back the authoritative stored owner; `MeasurementMessageHandler.assignmentId()` derives the id; `MqttReceiver.notifyDetector()` enriches the persisted payload through `PersistedMessage.withAssignmentId()`. Unowned → no id (no leak, no false grouping).
2. **Python** — `normalise()` keys V1 windows by `device + boot + assignment` (`"boot:<b>|asg:<id>"`); a changed assignment starts a separate window, so patients can't share one. Backward compatible (messages without an id fall back to boot-only).
3. **Tests (all green):** `AssignmentIdTest` (opaque/deterministic/changes-on-reassignment/null-unowned), `PersistedMessageTest` (enrich/no-op/malformed), `MeasurementMessageHandlerTest` (handler derives id from resolved owner), `MeasurementOwnershipRepositoryTest.storedPatientId…` (Mongo: returns resolved owner), Python `test_reassignment_within_a_boot_isolates_windows_by_assignment`.
**Scope note:** the id is per-`(device,patient)`; re-assignment to the *same* patient across a gap relies on the existing boot/gap window reset rather than a per-interval id.

## §14 — prediction persistence (IMPLEMENTED + tested) · §16 — least-privilege (policy + test)
**Prediction pipeline (persist half):** the shadow consumer publishes each scored window to `smartcare/v1/ml/predictions` (deterministic opaque `predictionId` for idempotency, `assignmentId`, window bounds, score/threshold, model checksum, `mode=shadow`, `clinicalAlert` hard-false). The API subscribes and `PredictionMessageHandler` persists to the `ml_predictions` collection via `MlPredictionRepository`. Untrusted-payload safety: `clinicalAlert` is stored false and `createdAt` is server-stamped regardless of the message; the Mongo validator also pins `clinicalAlert ∈ {false}`. Idempotent on the unique `predictionId` index.
- **Evidence:** Java `mvn -f middleware/pom.xml test` → **98/98 BUILD SUCCESS** (`ml_predictions` created with validator + `uq_prediction_id`/device/assignment indexes; `PredictionMessageHandlerTest`, `MlPredictionRepositoryTest`). Python **122 passed, 1 skipped** (consumer publish + schema + idempotent id tests).
- **Read API (DONE):** `MyPredictionsResource` serves `GET /api/me/predictions`, patient-only (401/403 enforced), deriving the caller's own assignment identities from the authoritative ownership of devices they have held and querying `ml_predictions` by those ids. `MyPredictionsResourceTest` proves a patient sees only their own predictions — including only their own period of a device later reassigned to another patient; the response is labelled experimental/shadow and omits `patientId`/`assignmentId`. Java suite now **102/102**.
- **Still NOT IMPLEMENTED:** the frontend visualisation of experimental predictions (clearly-labelled, per §15).

**§16 least-privilege:** `deploy/mosquitto/{acl,mosquitto.conf}` already deny anonymous and scope each identity (ML read-only + predictions-write-only; only the detector writes rule events; devices write only their own raw topic; Mongo `smartcare-app` is readWrite on one db). Added the `ml/predictions` grants and a static contract test (`deploy/tests/test_broker_security.py`, 6 assertions) so widening a credential fails CI. Runtime ACL enforcement is **NOT VERIFIED** locally (needs a configured broker, which I was asked not to start).

## Section 24 — Final verdict (as of 2026-12-01, branch `feat/production-mlops-integration`)
Evidence-backed answers to the 15 questions:
1. **Ready for commit?** YES — the work done here is committed in focused commits under `NOURSHILI-debug`.
2. **Ready for push?** Holding — not pushed per instruction; branch is push-ready (no `main` changes).
3. **Ready for reviewed PR?** PARTIAL — the done slices are PR-ready; the program as a whole is not complete.
4. **Full local CI-equivalent verification passed?** PARTIAL — Java `mvn test` 81/81 + core/iam; Python `pytest` 113 passed/1 skipped; frontend 96/96 (migration phase). NOT run locally: Docker image builds, compose-up profiles, shellcheck (Bash unavailable here), GitHub Actions.
5. **Node-RED removed from new architecture?** YES (two-WAR migration; flows archived to `docs/archive/node-red-gateway/`).
6. **Caddy Basic-Auth dependency removed?** PARTIAL — not in the new runtime definition; WildFly-native HTTPS serving of the portals is NOT VERIFIED locally.
7. **WildFly HTTPS validated?** NO — §7 Elytron/ACME NOT IMPLEMENTED; BLOCKED (trusted TLS/DNS).
8. **Complete IoT-to-ML pipeline functional?** PARTIAL — ingestion→persist→shadow-scoring handlers unit-tested; full broker-to-API e2e NOT VERIFIED (no container e2e run).
9. **Predictions persisted and access-controlled?** PARTIAL (backend complete) — published, persisted to `ml_predictions` (idempotent, shadow-safe, assignment-isolated), and served by a patient-scoped IAM-protected `GET /api/me/predictions` with cross-patient isolation proven. Only the frontend visualisation remains.
10. **Model reproducible and versioned?** PARTIAL — threshold = recorded validation p95 and checksum pinning tested; full dataset manifests/DVC (§9) NOT IMPLEMENTED.
11. **MLflow integrated?** NO — §11 NOT IMPLEMENTED.
12. **CI/CD and rollback complete?** PARTIAL — migration added build-once/release-bundle + release-smoke jobs; immutable-release provenance and isolated rollback test NOT VERIFIED here.
13. **Production migration safe?** NOT VERIFIED — runbook/scripts partly exist (`deploy/scripts/*`); existing-volume Mongo auth migration BLOCKED (needs isolated prod-copy).
14. **What remains before Lightsail deployment?** §7 HTTPS/ACME, §14 prediction-persistence pipeline (window-identity isolation now DONE), §16 MQTT/Mongo least-privilege, §9–§11 dataset/MLflow, §17 immutable releases, §18 migration dry-run on a prod-copy, §19–§20 resource limits + monitoring.
15. **Which claims remain externally unverified?** Everything requiring Lightsail, DNS, trusted TLS, GitHub Actions, and the production Mongo volume (see "Externally blocked").
