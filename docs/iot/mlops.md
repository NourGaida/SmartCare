
# SmartCare experimental ML operations

The rule detector owns rule-based alerts. The optional ML profile scores eligible five-second windows and records experimental predictions for engineering evaluation. It has a distinct MQTT topic, collection and set of authorized read routes.

```mermaid
flowchart LR
    Device["Sensor simulator"] -->|"QoS 1 raw"| MQTT["Mosquitto"]
    MQTT --> Edge["WildFly Edge/API"]
    Edge -->|"Validated measurement + pending marker"| Mongo["MongoDB"]
    Mongo -->|"Pending notifications"| Edge
    Edge -->|"QoS 1 persisted, trusted assignment"| MQTT
    MQTT --> Rules["Duration detector"]
    Rules -->|"Rule events"| MQTT
    MQTT -.-> Worker["Bounded ML worker"]
    Worker -.->|"Private HTTP /predict"| Scorer["FastAPI"]
    Worker -.->|"QoS 1 experimental predictions"| MQTT
    Edge -->|"Store rule events and experimental predictions"| Mongo
    Edge <-->|"Private session introspection"| IAM["WildFly IAM"]
    Browser["Patient and professional portals"] <-->|"Same-origin HTTPS"| Edge
```

## Prepare, train and compare

Install the pinned training dependencies and follow [dataset preparation](data-collection.md). Use the same configuration, Git SHA, dataset manifest and Python 3.13 to reproduce an experiment. Training verifies split hashes and recording membership before fitting. The last sample labels the synthetic window. Synthetic training uses normal windows, with hyperparameters and threshold selected on validation. BIDMC has no anomaly ground truth, so its first configured candidate and validation score p95 are fixed in advance for each model family. The final test set is evaluated once per protocol after selection.

```bash
python -m pip install -r iot/mlops/requirements-train.txt
python -m iot.mlops.data_pipeline --config iot/mlops/config/synthetic.json --output iot/mlops/work/synthetic
export MLFLOW_TRACKING_URI=sqlite:///iot/mlops/work/mlflow.db
python -m iot.mlops.experiment --dataset iot/mlops/work/synthetic --output iot/mlops/work/synthetic-run
python -m iot.mlops.registry compare 'SmartCare anomaly detection · synthetic'
python -m mlflow server --backend-store-uri "$MLFLOW_TRACKING_URI" --host 127.0.0.1 --port 5000
```

The default backend is a SQLite database in the experiment output directory. Open the UI on loopback. For an approved remote server set `MLFLOW_TRACKING_URI` to its private HTTPS endpoint and provide its service credential through the environment or credential store. Use an access-controlled artifact backend. The CI workflow uses an ephemeral database and uploads only metrics, plots and manifests. The manual [ML experiments workflow](../../.github/workflows/ml-experiments.yml) supports full synthetic and BIDMC comparisons.

The harness records dataset and preprocessing versions, source SHA, dependency versions, ordered feature and serving contracts, training duration, hyperparameters and threshold. It writes test metrics, a score histogram, and a confusion matrix when labels exist. PR-AUC is average precision. False alarms per hour use rising edges over scored normal exposure. An episode is a contiguous run of positive, scored seconds within a recording. The sustained-delay statistic considers detected episodes of at least five scored seconds. The duration-rule comparator uses the existing detector and its default duration and consecutive-count gates. The linear autoencoder uses PCA reconstruction error. The historical scripts and committed outputs under `iot/mlops/src` and `iot/mlops/reports` preserve earlier experiments.

## Register and approve a model

Training logs candidates while registry selection is an explicit operator step. The gate file controls dataset eligibility, metric floors, false-positive ceiling, regression tolerance, latency, peak memory and artifact size. Validation checks immutable dataset provenance, required metrics, digest integrity and inference compatibility. The gate policy SHA and baseline run ID are recorded on the model version. Treat synthetic gate results as engineering evidence. BIDMC lacks reference outcomes required by the current policy.

```bash
candidate_run="${SMARTCARE_CANDIDATE_RUN:?set the completed MLflow run ID}"
baseline_run="${SMARTCARE_BASELINE_RUN:?set the baseline run ID on the same manifest}"
version=$(python -m iot.mlops.registry register "$candidate_run")
python -m iot.mlops.registry validate "$version" \
  --baseline-run "$baseline_run" --gates iot/mlops/config/promotion-gates.json
python -m iot.mlops.registry select "$version" challenger
# After review by the model owner
python -m iot.mlops.registry select "$version" champion
python -m iot.mlops.registry export "$version" "iot/mlops/work/model-releases/$version"
```

Registry versions carry candidate, validated, challenger, champion or archived lifecycle tags. Named aliases point to the corresponding selected versions. Choose a single operator for transitions. `rollback` restores the previous champion alias after validation checks. Runtime only uses its explicit version and manifest digest. Apply the previous pins with the [deployment rollback instructions](../../deploy/README.md#ml-activation-and-resource-checks) to switch a running instance. Retain the exported copy and recorded pins for every deployed version.

A new release contains a skops artifact plus a manifest with the ordered feature schema, algorithm, model version, dataset checksum, Git SHA, decision threshold, dependencies and input/output contract. The serving loader checks the independently supplied manifest digest and the model digest, then checks types against an explicit allowlist and performs a score probe. The built-in historical BIDMC artifact has one compiled-in SHA-256 and is verified before deserialization. Production serving has no MLflow dependency.

## Inference and failure recovery

FastAPI serves `POST /predict` on the private ML network. The request has a bounded device identifier and exactly five successive one-second measurements with `timestampSeconds`, `heartRate` and `spo2`. The response includes a score, threshold, experimental flag, model version and checksum. `mode` is always `shadow` and `clinicalAlert` is always false. Invalid input returns 422, an oversized request 413 and saturation 429. A failed model load keeps liveness available, and readiness and inference return 503. API request concurrency and body size are set through `SMARTCARE_ML_MAX_CONCURRENCY` and `SMARTCARE_ML_MAX_REQUEST_BYTES`.

The MQTT worker keys a window by device, boot and trusted assignment. Missing measurements, unsuitable quality and gaps break windows. Duplicate or out-of-order input is discarded. Defaults are 256 buffers, 128 queued messages, 8 KiB per message, 120 seconds for buffer lifetime and measurement staleness, and three attempts with bounded exponential backoff and jitter. `SMARTCARE_ML_MAX_BUFFERS`, `SMARTCARE_ML_MAX_QUEUE`, `SMARTCARE_ML_MAX_MQTT_BYTES`, `SMARTCARE_ML_BUFFER_TTL_SECONDS`, `SMARTCARE_ML_STALE_SECONDS` and `SMARTCARE_ML_MAX_ATTEMPTS` expose those limits. `SMARTCARE_ML_WINDOW_SIZE` must match the active feature contract. A full queue drops new ML work and increments a metric. The outcome ID is stable across publishes of the same window and MongoDB deduplicates it.

The API records a measurement's pending MQTT notification in the same MongoDB insert and retries in bounded batches. It clears the marker after broker acknowledgement. A crash between publish and marker clearance can redeliver the reading. A dedicated prediction subscriber uses a persistent QoS 1 session. It acknowledges after a journalled MongoDB write, an idempotent duplicate, or a terminal validation rejection. A storage exception leaves the delivery unacknowledged for broker redelivery after reconnect or WAR restart. Raw ingestion and rule detection use independent processing. Broker queue limits, session expiry, persistence flush intervals, and the worker's bounded volatile input state still limit availability through prolonged outages or a broker crash.

The academic scope describes 60-second windows, ten-second stride, approximate
60/20/20 recording splits, baseline-calibrated features, an initial p99
threshold, and DVC. This implementation uses a five-second window, one-second
stride, approximate 70/15/15 partitions, the shared ten-feature schema, and
BIDMC validation p95. Checksummed manifests and MLflow establish provenance
for the engineering experiments. DVC and any accepted deviations still
require confirmation. The BIDMC Open Data Commons Attribution licence
requires citation and attribution. Keep downloaded data and run outputs in
local or approved artifact storage. [PhysioNet source](https://physionet.org/content/bidmc/1.0.0/)

## Monitoring and drift

Minimal production monitoring uses the public HTTPS health endpoint, operator-only container health and resource checks, and optional private inference metrics. The Grafana overlay is for development and staging. Add the staging HTTPS URL to `deploy/monitoring/api-targets.yml` when its certificate is trusted by the probe. Prometheus and the probe have no published ports. Grafana binds to loopback and uses an operator-supplied password.

```bash
export SMARTCARE_GRAFANA_PASSWORD="${SMARTCARE_GRAFANA_PASSWORD:?set a development password}"
docker compose --env-file deploy/versions.env --env-file "$SMARTCARE_DATA_DIR/smartcare.env" \
  -f deploy/docker-compose.yml -f deploy/compose.monitoring.yml --profile ml --profile monitoring up -d
```

The dashboard covers API and inference availability, request latency, throughput, errors, MQTT connectivity, queue pressure, RSS, model version, score distributions, drift and rule detector availability. Metric dimensions contain version and histogram buckets. Inference logs use aggregate event names and opaque correlation IDs.

Each packaged model stores training histogram counts and quantile breakpoints. Online Population Stability Index uses 250-window blocks, a 0.5 pseudocount per bin and a 0.20 warning threshold. Quantile boundaries reflect training distributions and collapse ties, which can hide changes within constant-valued features. The legacy artifact lacks a drift reference. Monitor rejection and missing-sample rates for data quality, feature PSI for input drift, and score PSI for prediction drift. Network conditions and device fleets can change these distributions. Performance degradation requires later evaluation against appropriate ground truth. Drift tracking never selects or retrains a model.
