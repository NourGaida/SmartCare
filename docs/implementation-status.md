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
| 2. Analyze & integrate branches (§2) | PARTIAL | `origin/feature/mlops-mqtt-inference` and `origin/feat/connected-care` already merged (0 commits ahead). `origin/feat/mlops-validation` (1 commit ahead of `3489a35`) holds net-new value: `requirements-test.txt`, `tests/test_mqtt_inference.py` (123-line base), `tests/test_inference.py`, `docs/iot/mlops-validation.md`, model-status frontend. Its edits to `mqtt_inference.py`/`main.py`/`ci.yml`/`server-portal.mjs` overlap migrated files → need manual reconciliation (not merged yet). |
| 3. Fix confirmed blockers (§6, §8) | PARTIAL | §6 **DONE** (see below). §8 missing-file **DONE**; image build **NOT VERIFIED**. |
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

## Next phases (not yet done — honest)
- Reconcile `feat/mlops-validation` net-new tests onto the migrated code (`test_mqtt_inference.py` base vs. migrated `mqtt_inference.py`; `test_inference.py`; `requirements-test.txt` already taken).
- §5/§13/§14 MQTT contracts, patient-isolation window identity (device+boot+assignment), prediction persistence pipeline.
- §7 WildFly Elytron HTTPS + ACME + security headers (several parts BLOCKED: trusted TLS for `smart-care.duckdns.org`, DNS).
- §9–§11 dataset re-engineering (patient-level splits, SHA-256 manifests), shared feature module + parity tests, MLflow lifecycle.
- §12 FastAPI hardening + §15 clinical-safety regression tests.
- §16 MQTT/MongoDB least-privilege security; §17 immutable-release CI/CD; §18 migration scripts (local dry-run only); §19–§20 resource limits + monitoring + controlled training.

## Externally blocked (cannot verify locally)
AWS Lightsail access, DNS for `smart-care.duckdns.org`, trusted/ACME TLS issuance, GitHub Actions execution, production MongoDB existing-volume auth migration. These remain `BLOCKED`/`NOT VERIFIED` until run in their real environment.
