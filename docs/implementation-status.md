# SmartCare — Implementation Status

**Integration branch:** `feat/production-mlops-integration` (from `feature/wildfly-ci`, tree-identical to the reviewed two-WAR migration).
**Baseline tag:** `backup/wildfly-migration-wip`.
**Last updated:** 2026-12-01.
**Environment:** Windows 11, JDK 25 (Amazon Corretto 25.0.5), Maven 3.10, Node 22.17, Python 3.13; local MongoDB + Mosquitto containers already running (not started/recreated by this work).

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
| 4–21. (architecture, HTTPS, MLOps, security, CI/CD, migration, monitoring) | NOT IMPLEMENTED | Scoped as subsequent phases; see "Next phases". |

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

## Next phases (not yet done — honest)
- Remaining §13 consumer hardening (non-blocking workers, bounded queues, retries/backpressure, reconnection, buffer expiry) and §12 FastAPI request hardening (finite checks, 422s, limits).
- §5/§14 MQTT contracts, patient-isolation window identity (device+boot+assignment), prediction persistence pipeline.
- §7 WildFly Elytron HTTPS + ACME + security headers (several parts BLOCKED: trusted TLS for `smart-care.duckdns.org`, DNS).
- §9–§11 dataset re-engineering (patient-level splits, SHA-256 manifests), shared feature module + parity tests, MLflow lifecycle.
- §12 FastAPI hardening + §15 clinical-safety regression tests.
- §16 MQTT/MongoDB least-privilege security; §17 immutable-release CI/CD; §18 migration scripts (local dry-run only); §19–§20 resource limits + monitoring + controlled training.

## Externally blocked (cannot verify locally)
AWS Lightsail access, DNS for `smart-care.duckdns.org`, trusted/ACME TLS issuance, GitHub Actions execution, production MongoDB existing-volume auth migration. These remain `BLOCKED`/`NOT VERIFIED` until run in their real environment.
