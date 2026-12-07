
# SmartCare integration report

**Branch** `feat/mlops-production-hardening`

**Production baseline** `026de742c6d67956280b1a1029e17454ee505b06`

**Verification date** 2026-12-07, Africa/Tunis

## Executive summary

The integration preserves the deployed two-JVM design and adds checksummed data preparation, reproducible model comparisons, MLflow lifecycle controls, pinned inference, bounded MQTT processing, a MongoDB notification outbox, monitoring and authorized experimental prediction history. The existing production endpoint answered the read-only live checks. Release installation and model activation require operations approval and the remaining release gates.

## Initial repository state and consolidation

The recovered worktree was on `feature/wildfly-ci` with existing edits to `.gitignore` and `iot/README.md`. The new branch lives in an isolated clone and starts at the deployed commit. Fetched `origin/main` at `2c84e14` is its ancestor, eight commits behind it. The deployed branch already contains TASK 04 bounded reads and authorization work and TASK 03 split JVMs and least-privilege credentials. PR #23 covers the separate Web Push changes and overlaps Compose, frontend service workers and alert ingestion. The GitHub issues list identified #12 as open. [Initial audit](mlops-audit.md) · [Open issues](https://github.com/NourGaida/SmartCare/issues) · [Open pull requests](https://github.com/NourGaida/SmartCare/pulls)

The audit identified a Certbot hook executable-parsing defect, duplicated feature engineering, optional checking before legacy joblib loading, unbounded and synchronous ML MQTT handling, a MongoDB-to-MQTT notification gap, and missing lifecycle, monitoring and portal components.

## Requirements and evidence

| Requirement | Status | Evidence |
| --- | --- | --- |
| Two WildFly JVMs, native TLS, private IAM, TASK 03 and TASK 04 controls | ALREADY IMPLEMENTED | Deployed Git ancestry preserves the controls. Production handover supplied TLS evidence. HTTPS health returned 200 and the unauthenticated predictions route returned 401 during this review. |
| Certificate hook and keystore rollback | IMPLEMENTED AND TESTED | Mocked Certbot shell execution, quoted paths, deployment reload failure and mismatched fingerprints. |
| Dataset versioning and validation | IMPLEMENTED AND TESTED | Deterministic manifests, split and source checksums, unusable-window tests and successful validation of all 53 official BIDMC files. |
| Shared features and final test partition | IMPLEMENTED AND TESTED | One ordered feature extractor, window validation, recording partition isolation, threshold and hyperparameter selection on validation. |
| MLflow tracking and pinned lifecycle | IMPLEMENTED AND TESTED | Ten tracked runs, a registry lifecycle integration test, candidate gates, explicit export and rollback of test aliases, digest and schema rejection. Remote tracking documented. |
| Performance comparison | IMPLEMENTED AND TESTED | Synthetic and real-data benchmark reports, confusion matrices where labels exist, Linux container HTTP benchmark. |
| Bounded serving and MQTT retry | IMPLEMENTED AND TESTED | Queue and payload bounds, stale/duplicate handling, expiry, retries, reconnect and failure isolation tests. |
| MongoDB measurement-to-MQTT reconciliation | IMPLEMENTED AND TESTED | Atomic pending marker, partial index, restart test and idempotent same-boot sequence processing. |
| Prediction persistence under failures | IMPLEMENTED BUT NOT FULLY TESTED | Bounded retries and duplicate-safe storage. Broker acknowledgement and durable MongoDB prediction storage are separate boundaries; process termination can discard in-memory retries. |
| Private metrics and drift | IMPLEMENTED AND TESTED | Bounded histograms and PSI tests, Linux container readiness and exporter checks. |
| Grafana development configuration | IMPLEMENTED BUT NOT FULLY TESTED | Provisioned dashboard and validated merged Compose configuration. Grafana runtime acceptance is pending. |
| Authorized frontend and issue #12 | IMPLEMENTED AND TESTED | Own and assigned histories, authenticated model status, safe expiry and static-only service-worker caching. Route instrumentation does not include patient metric labels. |
| Native staging workflow | IMPLEMENTED AND TESTED | Two WildFly JVMs with native TLS, authenticated MQTT, MongoDB, a rule alert with ML disabled, 11 authorized shadow predictions after activation, and an uncached prediction response. |
| Full GitHub Actions and deployment approval | BLOCKED | Hosted run, complete image vulnerability verification and operator deployment authorization remain required. |
| Production ML capacity, real anomaly outcomes and external tracking credentials | BLOCKED | Comparable production host measurements, adjudicated labels and remote credentials are external dependencies. |
| Automatic training, promotion and infrastructure purchase | NOT APPLICABLE | Each experimental model is selected explicitly. |

The two new data paths are the indexed pending notification marker on measurement documents and the separate retry queue for MQTT prediction persistence. The broker's write ACL keeps model output on the experimental topic. The Edge/API performs IAM-backed reads and asks the private scorer for sanitized model availability. [Architecture and failure handling](iot/mlops.md)

## Dataset preparation

| Dataset | Version | Measurements | Train / validation / test windows |
| --- | --- | ---: | ---: |
| SmartCare simulator | `synthetic-34cac9fc6c401a9a` | 1,536 | 696 / 174 / 174 |
| PhysioNet BIDMC 1.0.0 | `bidmc-bffa0227683f3eeb` | 25,492 | 17,611 / 3,816 / 3,687 |

The manifest version includes normalized measurement SHA-256, feature and preprocessing versions and configuration. Split membership is assigned before windowing. Synthetic partitions are stratified by scenario and isolated by simulated recording. BIDMC isolates its published recording IDs. BIDMC excluded one pre-origin row and had 128 rows with missing measurements. Synthetic preparation observed 12 duplicate rows and 36 rows with missing signals. The offline policy uses complete consecutive windows and records missing data instead of imputing it. No newly acquired raw dataset or model binary is tracked on the integration branch. [Provenance and acquisition](iot/data-collection.md)

## Synthetic reference outcomes

All measurements came from clean source commit `d55834d35143ba30feae4c48e121d23156734819` with Python 3.13.5 and scikit-learn 1.9.1. The test partition contains 174 scored seconds and four eligible events. PR-AUC is average precision. False alarms per hour are normalized over 148 scored normal seconds.

| Model | ROC-AUC | PR-AUC | Precision | Recall | F1 | Specificity | False alarms/h | Events detected | Sustained delay |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Duration rule | — | — | 1.000 | 0.154 | 0.267 | 1.000 | 0.0 | 2 / 4 | 10 s |
| Isolation Forest | 0.979 | 0.906 | 0.686 | 0.923 | 0.787 | 0.926 | 121.6 | 2 / 4 | 0 s |
| Novelty LOF | 1.000 | 1.000 | 1.000 | 0.923 | 0.960 | 1.000 | 0.0 | 2 / 4 | 0 s |
| One-class SVM | 1.000 | 1.000 | 1.000 | 0.923 | 0.960 | 1.000 | 0.0 | 2 / 4 | 0 s |
| Linear autoencoder | 1.000 | 1.000 | 1.000 | 1.000 | 1.000 | 1.000 | 0.0 | 4 / 4 | 0 s |

The synthetic fixture scripts just two anomaly scenarios. The linear autoencoder was the strongest engineering challenger on that fixture and exported as a validated local candidate. The production rule detector owns alerts, and Isolation Forest remains the experimental ML baseline. Detection delays are conditional on a detected sustained episode.

## BIDMC exploratory outcomes

BIDMC has no reference labels for this anomaly task. Flagged fractions describe behavior at the validation threshold and cannot estimate sensitivity or specificity.

| Model | Test windows flagged | Mean / p50 / p95 / p99 inference ms | CPU seconds | Peak process RSS MiB | Artifact bytes | Training seconds |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Duration rule | 25.68% | 0.0027 / 0.0023 / 0.0032 / 0.0078 | 0.031 | 331.2 | — | 0 |
| Isolation Forest | 26.77% | 2.987 / 2.951 / 3.246 / 3.526 | 0.297 | 215.2 | 2,156,826 | 0.100 |
| Novelty LOF | 2.79% | 1.190 / 1.000 / 2.212 / 2.386 | 0.125 | 329.5 | 4,538,837 | 1.510 |
| One-class SVM | 35.20% | 0.742 / 0.697 / 1.057 / 1.197 | 0.078 | 449.4 | 123,344 | 0.720 |
| Linear autoencoder | 6.70% | 0.603 / 0.588 / 0.753 / 0.869 | 0.063 | 326.6 | 29,383 | 0.008 |

## Synthetic resource comparison

| Model | Mean / p50 / p95 / p99 inference ms | CPU seconds | Peak process RSS MiB | Artifact bytes | Training seconds |
| --- | ---: | ---: | ---: | ---: | ---: |
| Duration rule | 0.0033 / 0.0025 / 0.0077 / 0.0101 | 0.016 | 336.9 | — | 0 |
| Isolation Forest | 3.143 / 3.014 / 3.925 / 4.346 | 0.281 | 212.7 | 2,120,036 | 0.161 |
| Novelty LOF | 0.733 / 0.702 / 0.923 / 1.028 | 0.078 | 324.9 | 181,971 | 0.025 |
| One-class SVM | 0.586 / 0.566 / 0.696 / 0.871 | 0.063 | 333.2 | 43,211 | 0.009 |
| Linear autoencoder | 0.536 / 0.520 / 0.622 / 0.683 | 0.063 | 331.9 | 29,381 | 0.006 |

The rule latency covers one raw detector update. ML latency covers one feature row per estimator call, with 100 calls per model. Peak RSS measures the shared sequential experiment process and includes interpreter, libraries and transient training memory. Windows process CPU time has limited precision over these short runs. Container measurements below capture serving separately.

## Linux inference service benchmark

Docker Desktop, the original Python 3.13.5 Linux base, one CPU and 512 MiB cap per run. A host HTTP client sent 200 requests at each concurrency. Peak MiB comes from the container memory cgroup and includes startup. CPU seconds are the container delta across all three load runs. At four clients the default two-request concurrency limit returned bounded 429 responses.

| Model | p95 at 1 / 2 / 4 clients | Successful rps at 2 clients | 429s at 4 clients | Container peak MiB | CPU seconds |
| --- | ---: | ---: | ---: | ---: | ---: |
| Legacy BIDMC Isolation Forest | 36.0 / 47.6 / 65.0 ms | 69.6 | 32 / 200 | 143.4 | 6.96 |
| Pinned BIDMC Isolation Forest | 32.4 / 29.2 / 37.6 ms | 145.3 | 22 / 200 | 166.1 | 3.48 |
| Pinned synthetic linear autoencoder | 26.6 / 24.0 / 23.1 ms | 297.4 | 10 / 200 | 165.6 | 1.31 |

Repeat with `python -m iot.mlops.benchmark_http --url http://127.0.0.1:8001/predict --requests 200 --concurrency 2` from a machine allowed to reach the test inference endpoint. The rule-only production cap is 2,560 MiB and the profile adds 768 MiB across two containers. These measurements support staging experiments. Production CPU, MongoDB and JVM headroom require measurement on an equivalent 4 GiB, 2 vCPU host under concurrent load.

## MLflow runs

| Model | Synthetic | BIDMC |
| --- | --- | --- |
| Duration rule | `ddcb23c74d024fe79c3d89c2abe8f972` | `40224d759bbd4e76aa8ac1d839a6ff53` |
| Isolation Forest | `a27749b412ee4f10906e806aecfe5bff` | `3148eef32fd245229470e7526a1d1a33` |
| Novelty LOF | `8fa6ac553bd048a7a07cae0bb17ef15f` | `aac4780735084987a122ec351fbdbe4e` |
| One-class SVM | `7f975660697344eca72eaf5e98227388` | `53ab021ce1814d918e86e3f13a246786` |
| Linear autoencoder | `a876f63c061149de97a00c7420f3b8b8` | `138e512458924709a1ad311eef4cc88c` |

The local MLflow UI can load `iot/mlops/work/comparison.mlflow.db`. Reports and plots are under `iot/mlops/work/comparison-synthetic/` and `iot/mlops/work/comparison-bidmc/`. Training logs dependency pins, configuration, datasets, model artifacts, contracts and figures. [Tracking and registry commands](iot/mlops.md)

## Verification and security

- The existing frontend baseline passed 104 tests with 18 server-only skips. The simulator passed 27 tests. The baseline Python suite initially hit the FastAPI test client's missing `httpx2` dependency. With the test dependency installed, 96 baseline cases passed.
- The Java reactor passed 229 tests with zero failures or skips in 75 seconds on pinned MongoDB 8.0.10 and Mosquitto 2.0.21. The isolation matrices covered 148 API and 33 IAM cases. The run includes duplicate measurements, broker reconnection, outbox recovery and a transient prediction-store failure. [Java evidence summary](implementation-status.md)
- Python passed 124 tests in 17.2 seconds. Coverage reported 80% across the measured Python sources after adding the two lightweight CI experiment commands. FastAPI was 90%, the shared features 95%, MQTT inference 76% and the CLI experiment harness 94%. The registry test emitted a SQLAlchemy deprecation warning. All 27 simulator tests passed separately. Java and JavaScript coverage were outside these reports.
- Node reported 107 passes, 18 server-driver skips and zero failures in 0.88 seconds. The native local Compose smoke separately exercised the live API and static portal asset. Actionlint passed for the updated workflows, and Compose rendered the production, pinned-model and monitoring definitions. The Certbot fixture exercised success and both rollback cases.
- The isolated native stage used the pinned WildFly, MongoDB and Mosquitto images and synthetic fixtures. Both JVMs became ready over TLS. With ML off, a sustained scenario produced 37 persisted readings and one rule alert. With ML on, a fresh scenario produced 11 authorized predictions with versions and `Cache-Control: no-store`. The authenticated model-status route and the portal prediction JavaScript were served successfully. That stage validates flow and isolation. CI's exact-bundle rollback drill remains pending.
- The Python dependency audit reported no known vulnerabilities. The inherited worker base had 61 high and nine critical OS findings, with fixes listed for 46 findings. It was replaced by digest-pinned Python 3.13.18. The rebuilt image passed readiness and 50 of 50 private prediction requests at two concurrent clients, with p95 at 74.7 ms. Trivy timed out on the patched worker rescan and on the full and OS-only WildFly scans. The final runtime image vulnerability counts remain unverified.
- The first Gitleaks run flagged the existing Java token test fixture. The test now constructs its synthetic value at runtime. All three token tests passed after the change, and the repeated tracked-source scan reported no leaks.
- The experimental score paths avoid reporting patient identifiers, raw readings and scores in serving logs. The separate rule scope remains in the broker ACL. The status proxy returns only model availability, experimental labeling and version.

## Release status, rollback and limitations

The local branch retains the production base and adds individually reviewable commits. GitHub's configured repository and the authenticated contribution account were checked. A draft review description is available in the local checkout. The branch and review have not been published. The [deployment runbook](../deploy/README.md) contains backup, exact WAR rollout, HTTPS checks and independent model rollback instructions.

Required before activation are a reviewed release artifact, reviewed vulnerability output, production resource confirmation, and operator approval. Separate broker and database acknowledgements leave a residual prediction-loss window on restart. Monitoring detects distribution changes and operating failures. Longitudinal performance evaluation requires suitable labelled outcomes.

## Change inventory

<details>
<summary>Added files (39)</summary>

- `.dockerignore`
- `.gitattributes`
- `.github/workflows/ml-experiments.yml`
- `deploy/README.md`
- `deploy/compose.ml-release.yml`
- `deploy/compose.monitoring.yml`
- `deploy/monitoring/api-targets.yml`
- `deploy/monitoring/blackbox.yml`
- `deploy/monitoring/grafana/dashboards/smartcare-ml.json`
- `deploy/monitoring/grafana/provisioning/dashboards/smartcare.yml`
- `deploy/monitoring/grafana/provisioning/datasources/prometheus.yml`
- `deploy/monitoring/prometheus.yml`
- `deploy/tests/certificate-hook.sh`
- `docs/iot/mlops.md`
- `docs/mlops-audit.md`
- `docs/mlops-release-report.md`
- `frontends/shared/predictions.mjs`
- `frontends/tests/predictions.test.mjs`
- `iot/mlops/acquire_bidmc.py`
- `iot/mlops/benchmark_http.py`
- `iot/mlops/config/bidmc-1.0.0-sha256.txt`
- `iot/mlops/config/bidmc.json`
- `iot/mlops/config/ci-synthetic.json`
- `iot/mlops/config/experiment.json`
- `iot/mlops/config/promotion-gates.json`
- `iot/mlops/config/synthetic.json`
- `iot/mlops/data_pipeline.py`
- `iot/mlops/experiment.py`
- `iot/mlops/features.py`
- `iot/mlops/model_artifacts.py`
- `iot/mlops/observability.py`
- `iot/mlops/registry.py`
- `iot/mlops/requirements-ci.txt`
- `iot/mlops/requirements-train.txt`
- `iot/mlops/tests/test_data_pipeline.py`
- `iot/mlops/tests/test_model_lifecycle.py`
- `iot/mlops/tests/test_observability.py`
- `middleware/api/src/main/java/com/smartcare/api/ModelStatus.java`
- `middleware/api/src/test/java/com/smartcare/api/ModelStatusTest.java`

</details>

<details>
<summary>Modified files (50)</summary>

- `.github/workflows/ci.yml`
- `.gitignore`
- `README.md`
- `deploy/detector/Dockerfile`
- `deploy/docker-compose.yml`
- `deploy/scripts/install-certificate.sh`
- `deploy/scripts/issue-certificate.sh`
- `deploy/versions.env`
- `docs/README.md`
- `docs/api/contract.md`
- `docs/implementation-status.md`
- `docs/iot/data-collection.md`
- `docs/iot/model-card.md`
- `docs/roadmap/PROGRESS.md`
- `frontends/backoffice/server-care.mjs`
- `frontends/backoffice/sw.js`
- `frontends/frontoffice/server-history.mjs`
- `frontends/frontoffice/sw.js`
- `frontends/shared/care-api.mjs`
- `frontends/shared/forms.css`
- `iot/detection/duration_detector.py`
- `iot/detection/mqtt_detector.py`
- `iot/detection/temporal_detector.py`
- `iot/mlops/api/main.py`
- `iot/mlops/api/mqtt_inference.py`
- `iot/mlops/requirements-test.txt`
- `iot/mlops/src/features_real.py`
- `iot/mlops/src/generate_dataset.py`
- `iot/mlops/src/load_bidmc.py`
- `iot/mlops/src/log_real_mlflow.py`
- `iot/mlops/tests/test_clinical_safety.py`
- `iot/mlops/tests/test_inference.py`
- `iot/mlops/tests/test_inference_hardening.py`
- `iot/mlops/tests/test_mqtt_inference.py`
- `middleware/api/src/main/java/com/smartcare/api/MyPredictionsResource.java`
- `middleware/api/src/main/java/com/smartcare/api/ingestion/MeasurementMessageHandler.java`
- `middleware/api/src/main/java/com/smartcare/api/ingestion/MeasurementStore.java`
- `middleware/api/src/main/java/com/smartcare/api/ingestion/MqttReceiver.java`
- `middleware/api/src/main/java/com/smartcare/api/ingestion/PersistedMessage.java`
- `middleware/api/src/main/java/com/smartcare/api/ingestion/PredictionMessageHandler.java`
- `middleware/api/src/main/java/com/smartcare/api/persistence/MeasurementRepository.java`
- `middleware/api/src/main/java/com/smartcare/api/persistence/MlPrediction.java`
- `middleware/api/src/main/java/com/smartcare/api/persistence/MlPredictionRepository.java`
- `middleware/api/src/main/java/com/smartcare/api/persistence/SchemaInitializer.java`
- `middleware/api/src/test/java/com/smartcare/api/ingestion/MqttReceiverIntegrationTest.java`
- `middleware/api/src/test/java/com/smartcare/api/ingestion/PersistedMessageTest.java`
- `middleware/api/src/test/java/com/smartcare/api/persistence/MeasurementRepositoryTest.java`
- `middleware/api/src/test/java/com/smartcare/api/security/ApiAuthorizationMatrix.java`
- `middleware/api/src/test/java/com/smartcare/api/security/ApiAuthorizationMatrixTest.java`
- `middleware/core/src/test/java/com/smartcare/core/security/ServiceTokenTest.java`

</details>

## Implementation commits

- `8e2a7d5` docs(mlops): record recovered production baseline and gaps
- `3787bfc` fix(deploy): register executable Certbot hook and restore failed keystore
- `7ae839b` feat(data): prepare verified recording-isolated feature datasets
- `4592768` feat(mlops): track comparable experiments and gate registry promotions
- `6e30b45` feat(inference): serve pinned models and bound MQTT shadow scoring
- `d55834d` fix(mlops): replay valid sequence numbers for the rule benchmark
- `13a85da` fix(ingestion): reconcile persisted measurements and retry prediction writes
- `3a6817d` feat(portals): display authorized experimental prediction histories
- `08105c8` fix(deploy): preserve Linux entrypoints and exclude local build artifacts
- `f6a9263` feat(monitoring): provision private SmartCare metrics and dashboards
- `d56980e` fix(portals): label both measurement and prediction timestamps
- `4529218` fix(mlops): require the configured baseline and read registry aliases safely
- `e80bd76` perf(inference): add repeatable HTTP load measurements
- `9ed0244` test(ingestion): exercise recovery from a transient prediction store failure
- `b63c265` ci(mlops): gate reproducible training and native release checks
- `c7ae1d6` test(security): construct the synthetic token fixture at runtime
- `3792e65` fix(security): pin a patched Python worker base image
