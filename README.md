<div align="center">

# 🩺 SmartCare
### IoT-Based Patient Monitoring & Early Warning System

**SUP'COM · Cloud of Things (COT) · 2026–2027 · Team 9**

[![Java](https://img.shields.io/badge/Backend-Jakarta%20EE%2011-2563eb)](middleware/) [![MQTT](https://img.shields.io/badge/Messaging-MQTT-0f766e)](iot/) [![MongoDB](https://img.shields.io/badge/Storage-MongoDB-16a34a)](middleware/) [![ML](https://img.shields.io/badge/ML-Isolation%20Forest-7c3aed)](iot/mlops/) [![Status](https://img.shields.io/badge/Status-Research%20prototype-f59e0b)](#implementation-status)

*An experimental end-to-end platform for physiological measurement ingestion, monitoring, anomaly detection and future early-warning workflows.*

</div>

> [!IMPORTANT]
> **Academic prototype, not a medical device.** Simulated vital signs, anomaly labels and model predictions are for engineering evaluation only, not diagnosis, clinical triage or patient care.

The connected patient and supervision portals, registration, local test accounts
and MQTT sensor scenarios are available through the [connected Windows setup](docs/connected-care.md).

## Contents

- [Overview](#overview)
- [Architecture](#architecture)
- [Implementation status](#implementation-status)
- [MQTT ingestion and reliability](#mqtt-ingestion-and-reliability)
- [MongoDB persistence and ingestion records](#mongodb-persistence-and-ingestion-records)
- [MLOps and experimental results](#mlops-and-experimental-results)
- [Repository layout](#repository-layout)
- [Quick start (Windows PowerShell)](#quick-start-windows-powershell)
- [Backend API](#backend-api)
- [Testing and CI](#testing-and-ci)
- [Security, limitations and roadmap](#security-limitations-and-roadmap)
- [Team and attribution](#team-and-attribution)

## Overview

SmartCare aims to connect a wearable/edge sensing device to a reliable cloud-backed monitoring platform. The **current input is a Python simulator**; an **ESP32 + MAX30102** hardware source is planned. Measurements travel over MQTT to a Jakarta EE application on **WildFly 42 (Java 25)**, which validates them, resolves the patient from device ownership and stores them in MongoDB. A rule-based detector turns persisted readings into alerts, and an experimental Isolation Forest scores the same readings in **shadow mode**: its predictions are stored and shown to nobody as clinical alerts.

The backend is split into two independently deployed WARs over one shared library:

| Artifact | Context root | Responsibility |
|---|---|---|
| `iam-1.0.war` | `/iam` | Identity: sign-up, sign-in, sessions, CSRF tokens and session introspection for the API |
| `api-1.0.war` | `/smartcare` | MQTT ingestion, care API, alerts, experimental predictions and the two PWAs |
| `core-1.0.jar` | embedded in both WARs | Passive shared library: MongoDB access, collection names and the API–IAM security contract |

| Role | Portal and access |
| --- | --- |
| Patient | [Patient portal](frontends/frontoffice/README.md) for registration, own readings and history, sensor status and own rule alerts. |
| Professional | [Supervision portal](frontends/backoffice/README.md) for assigned patients, their readings and alerts, acknowledgement, and sensor simulation. |
| Administrator | [Supervision portal](frontends/backoffice/README.md) with an administrative workspace for accounts, assignments, devices and model status. The connected clinical routes require a patient or assigned professional. Administrative data and model status still need backend integration. |

**Design principles:** backend-owned identity, device ownership and persistence; identity (IAM) deployed separately from the application API; MQTT QoS 1 with application-level deduplication; separation of validation from anomaly detection; asynchronous ML so ingestion never blocks on inference, and ML that can never raise a clinical alert; browser access through backend APIs rather than direct MQTT.

## Architecture

### Services at runtime

The production stack is defined in [`deploy/docker-compose.yml`](deploy/docker-compose.yml). WildFly is the only public service. MongoDB and Mosquitto stay on the private Compose network. The two ML services run only with the `ml` Compose profile.

```mermaid
flowchart LR
    Browser["Patient, professional or administrator"]
    Simulator["Python simulator"]
    Hardware["ESP32 + MAX30102 (planned)"]

    subgraph Host["Compose host"]
        subgraph WildFly["WildFly 42 · Java 25 · ports 80 and 443"]
            API["api-1.0.war · /smartcare<br/>PWAs, care API, MQTT ingestion"]
            IAM["iam-1.0.war · /iam<br/>sign-in and sessions"]
            API -->|"session introspection<br/>with service token"| IAM
        end
        MQ[("Mosquitto<br/>per-identity ACL")]
        DB[("MongoDB")]
        Detector["Rule detector"]
        Consumer["ML consumer · shadow"]
        FastAPI["FastAPI · shadow"]
    end

    Browser -->|"HTTPS"| API
    Browser -->|"HTTPS"| IAM
    Simulator -->|"raw/deviceId"| MQ
    Hardware -.-> MQ
    MQ -->|"raw, detection events, ML predictions"| API
    API -->|"persisted/deviceId, rejected/deviceId"| MQ
    API <--> DB
    IAM <--> DB
    MQ -->|"persisted"| Detector
    Detector -->|"detection/events"| MQ
    MQ -.->|"persisted"| Consumer
    Consumer -.->|"POST /predict"| FastAPI
    Consumer -.->|"ml/predictions"| MQ
```

**Data path:** `Simulator → Mosquitto → api-1.0.war (validation, owner resolution, deduplication) → MongoDB`. After each insert the API republishes the reading for the rule detector and the shadow ML consumer, and stores the alerts and predictions they send back. The portals sign in through `iam-1.0.war`; `api-1.0.war` checks every session with IAM before serving data. The former Node-RED validation gateway is retired; its flow is archived in [`docs/archive/node-red-gateway/`](docs/archive/node-red-gateway/).

### From code to deployment

```mermaid
flowchart LR
    Push["Push or pull request"] --> CI["CI: Java, frontend, simulator<br/>and Python tests"]
    CI --> Bundle["Release bundle smartcare-release-SHA<br/>core-1.0.jar, api-1.0.war, iam-1.0.war,<br/>release.json, SHA256SUMS"]
    Bundle --> Smoke["release-smoke: full stack, patient flow,<br/>HTTPS checks, rollback of a broken release"]
    Bundle --> CD["CD after CI on main: verify the bundle,<br/>deploy both WARs, roll back the pair on failure"]
    CD -.-> Host["Production host (not yet verified)"]
```

CI builds the three artifacts once and uploads them as one bundle. CD ([`deploy.yml`](.github/workflows/deploy.yml)) deploys that exact bundle with [`deploy/scripts/deploy-release.sh`](deploy/scripts/deploy-release.sh); it never rebuilds. [CI workflow](.github/workflows/ci.yml) · [Production stack](deploy/)

## Implementation status

| Subsystem | Current state | Evidence in repository |
|---|---|---|
| MQTT simulator, seven scenarios | **Implemented** | [`iot/simulator/`](iot/simulator/) |
| Production broker: accounts per service and device, deny-by-default ACL | **Configured**, ACL contract tested in CI | [`deploy/mosquitto/`](deploy/mosquitto/) · [`deploy/tests/`](deploy/tests/) |
| Raw-message validation, owner resolution and deduplicated persistence | **Implemented in `api-1.0.war`, tests included** | [`middleware/api/.../ingestion/`](middleware/api/src/main/java/com/smartcare/api/ingestion/) |
| Node-RED validation gateway | **Retired**, flow archived | [`docs/archive/node-red-gateway/`](docs/archive/node-red-gateway/) |
| MongoDB schemas, indexes and repositories | **Implemented, tests included** | [`middleware/api/.../persistence/`](middleware/api/src/main/java/com/smartcare/api/persistence/) · [`middleware/iam/`](middleware/iam/) |
| Authentication and sessions | **Implemented in `iam-1.0.war`** | [`middleware/iam/`](middleware/iam/) |
| Care routes: readings, alerts, devices, assignments, simulations | **Implemented in `api-1.0.war`** | [`docs/api/contract.md`](docs/api/contract.md) |
| Rule-based duration detector and rule alerts | **Implemented**; the API verifies events and stores alerts | [`iot/detection/`](iot/detection/) |
| Synthetic and BIDMC datasets, Isolation Forest, MLflow | **Implemented; offline evaluation recorded** | [`iot/mlops/`](iot/mlops/) |
| Shadow ML scoring and stored predictions | **Implemented, experimental**; read API for patients | [`iot/mlops/api/`](iot/mlops/api/) · [`MyPredictionsResource`](middleware/api/src/main/java/com/smartcare/api/MyPredictionsResource.java) |
| Patient and supervision PWAs | **Server-backed sign-in and care data**; predictions not yet displayed | [`frontends/`](frontends/) |
| Release bundle CI, release smoke and bundle-based CD | **Configured** | [`.github/workflows/`](.github/workflows/) |
| WildFly-native HTTPS on the production host | **Configured, not yet verified on the host** | [`deploy/wildfly/`](deploy/wildfly/) |
| ESP32/MAX30102 acquisition | **Planned** | Hardware scope |

The detailed, evidence-backed tracker is [`docs/implementation-status.md`](docs/implementation-status.md).

## MQTT ingestion and reliability

```mermaid
flowchart TB
    Raw["MQTT raw message<br/>smartcare/v1/raw/deviceId"] --> Validate["api-1.0.war validation<br/>schema, identifiers, timestamp, ranges, topic"]
    Validate -->|"invalid"| Rejected["Counted by reason<br/>notice on smartcare/v1/rejected/deviceId"]
    Validate --> Owner["Owner resolved from device ownership"]
    Owner --> Store["MongoDB insert<br/>unique deviceId + bootId + sequence"]
    Store -->|"redelivery"| Duplicate["Counted as duplicate"]
    Store -->|"saved"| Persisted["smartcare/v1/persisted/deviceId<br/>with opaque assignmentId"]
```

### MQTT topics

| Topic | Producer → consumer | Purpose |
|---|---|---|
| `smartcare/v1/raw/{deviceId}` | Simulator or device → `api-1.0.war` | Original sensor reading |
| `smartcare/v1/rejected/{deviceId}` | `api-1.0.war` → observers | Minimised rejection notice with its reason |
| `smartcare/v1/persisted/{deviceId}` | `api-1.0.war` after each insert → rule detector, ML consumer | Saved reading with the opaque `assignmentId` of its resolved owner |
| `smartcare/v1/detection/events` | Rule detector → `api-1.0.war` | Rule-based confirmation and resolution events |
| `smartcare/v1/ml/predictions` | ML consumer → `api-1.0.war` | Experimental shadow predictions |

Raw messages use **JSON**, **MQTT QoS 1** and **retain=false**. QoS 1 means *at least once*, not exactly once: duplicate delivery is possible and handled at the application/database layer.

### Example measurement

```json
{
  "schemaVersion": 1,
  "deviceId": "sc-001",
  "bootId": "c0f2e7a5-97bc-4f5b-aed9-859f16c38b6a",
  "sequence": 1,
  "acquiredAtUtc": "2026-11-08T20:00:00Z",
  "heartRate": 78,
  "spo2": 98,
  "quality": "good",
  "reason": null,
  "clockStatus": "synced",
  "source": "simulated"
}
```

`deviceId` identifies a device, `bootId` distinguishes device restarts and `sequence` identifies a logical sample within a boot. The **unique logical ingestion key is `(deviceId, bootId, sequence)`**. The device payload intentionally has **no `patientId`**: ownership is resolved by the backend rather than trusted from an MQTT publisher.

### Validation stages

1. **Validation:** the MQTT receiver in `api-1.0.war` subscribes to `smartcare/v1/raw/#` and checks the JSON, payload size, schema version, identifiers, timestamp, quality, clock status, source, physiological ranges, missing-data format and the topic/device match. A rejected message is counted with its reason and a minimised notice is published on `smartcare/v1/rejected/{deviceId}`.
2. **Ownership:** the patient is resolved server-side from device ownership.
3. **Persistence:** `MeasurementRepository` inserts the measurement using the MongoDB unique index. Redeliveries are classified as duplicates instead of creating a second record.
4. **Notification:** after a successful insert, the API republishes the reading on `smartcare/v1/persisted/{deviceId}` with an opaque `assignmentId`, a one-way hash of the resolved device–patient assignment, so that downstream windows never mix two patients.
5. **Observability:** `IngestionCounters` tracks received, saved, duplicate, rejected and failed-store messages, the connection state and rejection counts by reason, exposed to the `ADMIN` role at `/smartcare/api/admin/ingestion` with the audit write failures; the public `/smartcare/api/health/ingestion` reports only `status` and `connected`.

**Rule alerts.** The detector reads the persisted-reading notifications and publishes confirmation or resolution events. The API checks each event against a stored measurement and creates or updates the alert in MongoDB. Patients can read their own alerts. Assigned professionals can read and acknowledge them. [Event handler](middleware/api/src/main/java/com/smartcare/api/ingestion/DetectionEventHandler.java) · [Alert repository](middleware/api/src/main/java/com/smartcare/api/persistence/AlertRepository.java) · [Care routes](middleware/api/src/main/java/com/smartcare/api/CareResource.java)

### Simulator test scenarios

| Scenario | Intended behavior |
|---|---|
| `normal` | Normal-range HR and SpO₂ |
| `spike` | Short extreme HR spike |
| `sustained` | Persistently elevated HR / reduced SpO₂ |
| `missing` | Sequence gaps without published samples |
| `duplicates` | Repeated logical measurements |
| `disconnect` | MQTT connection interruption / reconnect |
| `invalid` | Null measurements with invalid quality and reason |
| `all` | Run the available scenarios |

Detailed contract and ingestion audit: [`docs/iot/message-contract.md`](docs/iot/message-contract.md) · [`docs/mqtt-ingestion-audit.md`](docs/mqtt-ingestion-audit.md).

## MongoDB persistence and ingestion records

The `middleware/` Maven reactor builds `core-1.0.jar`, `iam-1.0.war` and `api-1.0.war`. `SchemaInitializer` (API) and `IdentitySchemaInitializer` (IAM) define database validators and indexes in database `smartcare`.

| Collection | Current purpose |
|---|---|
| `measurements` | Physiological records, with a unique index on `(deviceId, bootId, sequence)` |
| `devices`, `device_ownership` | Device registry and device-to-patient ownership |
| `users`, `sessions`, `login_attempts` | Accounts, server sessions and counters for failed sign-ins (IAM) |
| `assignments` | Professional-to-patient assignments |
| `alerts` | Rule-alert episodes confirmed from detector events |
| `simulation_runs` | Sensor simulations started from the supervision portal |
| `ml_predictions` | Experimental shadow predictions; unique `predictionId`, `clinicalAlert` pinned to `false` |

**Ingestion outcomes:** a valid new record is saved; a previously seen `(deviceId, bootId, sequence)` is counted as a duplicate; an invalid message is rejected with a reason; a storage error is tracked separately. This is critical because MQTT can retransmit messages after connection failures.

The ingestion health endpoint provides operational counters, **not** a patient history API. Patient history is served by `GET /smartcare/api/me/measurements` (see [Backend API](#backend-api)).

## MLOps and experimental results

### Offline pipeline

```mermaid
flowchart LR
    A["Seven simulator scenarios"] --> B["3840 synthetic records; 210 sessions"]
    B --> C["Clean and deduplicate; rolling window of 5"]
    C --> D["Ten numerical features"]
    D --> E["Session-level train, validation and test split"]
    E --> F["StandardScaler and Isolation Forest"]
    F --> G["Threshold selected on validation"]
    G --> H["Test metrics and joblib model"]
    H --> I["MLflow experiment"]
```

The synthetic dataset was generated from the existing simulator with deterministic seeds and virtual time. The model was trained on **1,638 normal training windows** using `StandardScaler` and `IsolationForest(n_estimators=200, random_state=42)`. Ten features describe rolling heart-rate and SpO₂ windows: means, standard deviations, minima, maxima and deltas. The split is **by session**, not by individual measurement, to reduce leakage.

| Split | Feature windows | Sessions | Anomaly windows |
|---|---:|---:|---:|
| Train | 2,079 | 126 | 441 |
| Validation | 429 | 26 | 89 |
| Test | 462 | 28 | 100 |

The training script chooses a threshold on **validation** (recorded threshold `0.0754979655`) and then evaluates on the held-out test set. Higher anomaly scores indicate more anomalous windows.

### Recorded model performance

![Model metrics](docs/assets/ml_metrics.png)

| Metric | Validation | Test |
|---|---:|---:|
| Precision | 0.8409 | **0.8571** |
| Recall | 0.8315 | **0.8400** |
| F1-score | 0.8362 | **0.8485** |
| ROC-AUC | 0.9666 | **0.9687** |
| Average precision | 0.8997 | **0.9218** |
| False positives | 14 | 14 |
| False negatives | 15 | 16 |

![Test confusion matrix](docs/assets/confusion_matrix.png)

**Interpretation:** Of 100 anomaly-labeled test windows, 84 were detected and 16 missed; 14 normal windows were flagged incorrectly. These labels come from synthetic scenario/rule generation, so these figures **do not establish clinical sensitivity or generalization to real patients**. The result is an engineering baseline, not a validated medical model.

**Artifacts:** [`iot/mlops/reports/evaluation.json`](iot/mlops/reports/evaluation.json), [`iot/mlops/models/isolation_forest.joblib`](iot/mlops/models/isolation_forest.joblib). The local joblib bundle stores the estimator, feature ordering and threshold. MLflow logging is implemented in `train.py`; registry deployment and production monitoring are not complete. [Model card](docs/iot/model-card.md)

### Real data (BIDMC)

The repository includes synthetic experiments and a separate BIDMC pipeline with preprocessing, training, evaluation and MLflow tracking with SQLite. The BIDMC bundle served by FastAPI uses the 95th percentile of validation scores as its threshold. The score describes how unusual a window looks to the model. [BIDMC preprocessing](iot/mlops/src/preprocess_real.py) · [BIDMC training](iot/mlops/src/train_real.py) · [MLflow tracking](iot/mlops/src/log_real_mlflow.py) · [BIDMC bundle](iot/mlops/models/bidmc/isolation_forest_bidmc.joblib) · [BIDMC evaluation](iot/mlops/reports/bidmc/evaluation_real.json) · [Dataset provenance](docs/iot/data-collection.md)

### Shadow scoring and stored predictions

With the `ml` Compose profile, the MQTT consumer reads `smartcare/v1/persisted/+`, groups readings into five-reading windows per device, boot and assignment, and calls FastAPI `POST /predict`. FastAPI always returns `mode: "shadow"` and `clinicalAlert: false`, and can refuse to serve a model whose SHA-256 does not match `SMARTCARE_MODEL_SHA256`. The consumer publishes each result on `smartcare/v1/ml/predictions`; `api-1.0.war` stores it in `ml_predictions` and serves a patient's own predictions at `GET /smartcare/api/me/predictions`. Predictions never create alerts, and the rule detector runs independently of the ML services. [Consumer](iot/mlops/api/mqtt_inference.py) · [FastAPI](iot/mlops/api/main.py)

**Next ML priorities:** display experimental predictions in the portals with clear labelling, harden the consumer (bounded queues, retries, reconnection) and add metrics, version datasets and models with manifests and a registry, compare against the duration detector, add drift monitoring, and validate on more realistic data.

## Repository layout

```text
SmartCare/
├── .github/workflows/            # ci.yml (tests, release bundle, release smoke), deploy.yml (CD)
├── CLAUDE.md                     # rules for coding agents
├── attribution.md
├── deploy/                       # production stack: Compose, WildFly image, broker ACL, release scripts
├── docker/                       # local HTTPS profile (nginx) and WildFly proxy image
├── docs/
│   ├── api/                      # HTTP API contract
│   ├── archive/                  # retired Node-RED gateway
│   ├── frontend/                 # API proposal and access verification
│   ├── https-pwa/                # local HTTPS and PWA guide
│   ├── iot/                      # message contract, model card, reports
│   ├── prompts/                  # AI-assistance provenance
│   └── assets/                   # README result charts
├── iot/
│   ├── broker/                   # local Mosquitto Compose profiles
│   ├── simulator/                # scenarios and tests
│   ├── detection/                # temporal/duration detector
│   └── mlops/
│       ├── src/                  # datasets, features, preprocessing, training
│       ├── api/                  # FastAPI shadow service and MQTT consumer
│       ├── data/                 # raw and processed CSVs
│       ├── models/               # local model bundles
│       ├── reports/              # evaluation reports
│       └── tests/
├── middleware/
│   ├── core/                     # core-1.0.jar: passive shared library
│   ├── iam/                      # iam-1.0.war at /iam: identity and sessions
│   └── api/                      # api-1.0.war at /smartcare: ingestion, care API, PWAs
├── frontends/
│   ├── frontoffice/              # patient PWA
│   ├── backoffice/               # staff/admin PWA
│   ├── shared/
│   └── tests/
└── scripts/                      # local setup and verification helpers
```

## Quick start (Windows PowerShell)

### Prerequisites

Docker Desktop, Python 3.13 (the version used in CI and in the `python:3.13.5` worker containers) for the simulator, detector and MLOps environments, Node.js 22 for frontend tests, Maven 3.9+, JDK 25 and WildFly 42. Run the commands from the repository root, with Maven on your PATH and `JAVA_HOME` pointing to JDK 25.

### 1. Connected portals

Start Docker Desktop, then set `$wildfly` to your installed WildFly directory.

```powershell
py -3.13 -m venv .venv-simulator
.\.venv-simulator\Scripts\python.exe -m pip install -r iot/simulator/requirements.txt
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\init-local-care.ps1

$wildfly = 'C:\path\to\wildfly-42.0.1.Final'
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\start-local-care.ps1 -WildFlyHome $wildfly -JavaHome $env:JAVA_HOME -Maven mvn
```

`init-local-care.ps1` prepares the local MongoDB container. `start-local-care.ps1` starts Mosquitto on port 1885, builds the WARs, deploys `iam-1.0.war` and `api-1.0.war` to WildFly on port 8085, waits for both health checks and starts the rule detector.

| Screen | Local URL |
| --- | --- |
| Patient | <http://localhost:8085/smartcare/frontends/frontoffice/> |
| Supervision | <http://localhost:8085/smartcare/frontends/backoffice/> |
| Sensor simulation | <http://localhost:8085/smartcare/frontends/backoffice/#simulation> |

The connected guide covers local test sign-in, simulations and the HTTP integration test. The HTTPS guide covers TLS setup and PWA installation. [Connected Windows guide](docs/connected-care.md) · [HTTPS setup](docs/https-pwa/README.md)

### 2. MQTT broker and simulator on their own

The development broker accepts anonymous connections on `127.0.0.1:1883` only.

```powershell
docker compose -f iot/broker/docker-compose.yml up -d
.\.venv-simulator\Scripts\python.exe iot/simulator/simulator.py --host localhost --port 1883 --scenario normal
```

To observe all SmartCare topics:

```powershell
docker exec -it smartcare-mosquitto mosquitto_sub -h localhost -t "smartcare/v1/#" -v
```

The simulator guide lists the remaining scenarios and their expected output. [Simulator guide](iot/simulator/README.md)

### 3. Build the release artifacts

```powershell
mvn -f middleware/pom.xml clean package
```

This produces `middleware/core/target/core-1.0.jar`, `middleware/iam/target/iam-1.0.war` and `middleware/api/target/api-1.0.war`. Deploy both WARs to the same WildFly with the same `SMARTCARE_SERVICE_TOKEN` in its environment; [`start-local-care.ps1`](scripts/start-local-care.ps1) does this locally and [`deploy-release.sh`](deploy/scripts/deploy-release.sh) on the production host. With the connected profile, check <http://localhost:8085/smartcare/api/health>, `/smartcare/api/health/database`, `/smartcare/api/health/ingestion` and <http://localhost:8085/iam/api/health/ready>. [Middleware guide](middleware/README.md)

### 4. Production stack

[`deploy/`](deploy/) runs WildFly, MongoDB, Mosquitto and the rule detector with Docker Compose; `--profile ml` adds the shadow ML services. Release WARs are not baked into the image: `deploy-release.sh` installs the bundle built by CI. The image versions are pinned in [`deploy/versions.env`](deploy/versions.env) and the host secrets are described in [`deploy/.env.example`](deploy/.env.example).

CD needs the GitHub environment `production` with the secrets `AWS_HOST`, `AWS_SSH_PRIVATE_KEY` and `AWS_SSH_KNOWN_HOSTS` and the variables `AWS_USER` and `SMARTCARE_PUBLIC_HOST`.

CD is switched off until the server is ready: the deploy job runs only when the **repository** variable `CD_ENABLED` is `true` (Settings → Secrets and variables → Actions → Variables). Until then every merge to `main` still runs CI, and the CD run shows the deploy job as skipped. It must be a repository variable, not a `production` environment variable, because GitHub evaluates the job's `if:` before it loads the environment. TASK 02 sets it.

### 5. Reproduce the offline ML pipeline

The inference and test dependencies are pinned in [`iot/mlops/requirements-test.txt`](iot/mlops/requirements-test.txt). Training also needs MLflow, which is not pinned yet. Then run:

```powershell
python iot/mlops/src/generate_dataset.py
python iot/mlops/src/preprocess.py
# In another terminal, start MLflow tracking:
python -m mlflow server --backend-store-uri sqlite:///mlflow.db --host 127.0.0.1 --port 5000
# With MLflow running:
python iot/mlops/src/train.py
```

MLflow UI: <http://127.0.0.1:5000>. The model training script expects this tracking endpoint; do not run it without the server unless you change the tracking configuration.

## Backend API

The full contract, with roles and error formats, is in [`docs/api/contract.md`](docs/api/contract.md).

**`api-1.0.war`**, paths relative to `/smartcare/api`:

| Method | Path | Meaning |
|---|---|---|
| `GET` | `/health`, `/health/database`, `/health/ingestion` | Application liveness, MongoDB readiness and MQTT connection state (`status` and `connected` only) |
| `GET` | `/admin/ingestion` | Ingestion counters and audit write failures, role `ADMIN` |
| `GET` | `/me/measurements`, `/me/alerts`, `/me/devices`, `/me/latest-simulation` | Patient data scoped to the session |
| `GET` | `/me/predictions` | The patient's own experimental shadow predictions |
| `GET` | `/patients`, `/patients/{patientId}/measurements`, `/patients/{patientId}/alerts`, `/patients/{patientId}/latest-simulation` | Professional access, scoped to assigned patients |
| `POST` | `/patients/{patientId}/alerts/{alertId}/acknowledgements` | Acknowledge an alert |
| `POST`, `GET` | `/patients/{patientId}/simulations`, `/patients/{patientId}/simulations/{id}` | Start and follow a sensor simulation |

**`iam-1.0.war`**, paths relative to `/iam/api`:

| Method | Path | Meaning |
|---|---|---|
| `POST` | `/auth/signup`, `/auth/login` | Patient sign-up; sign in and set the session cookie |
| `POST` | `/auth/logout` | Invalidate the session using the cookie and `X-CSRF-Token` |
| `GET` | `/session` | Read the signed-in account, role, expiry and CSRF token |
| `GET` | `/health`, `/health/ready` | IAM liveness and readiness |
| `POST` | `/internal/sessions/introspect` | Internal: used by the API to check a session; requires `X-SmartCare-Service-Token` and, by default, a loopback caller |

### Middleware configuration

| Variable | Default | Purpose |
|---|---|---|
| `MONGODB_URI` | `mongodb://localhost:27017` | MongoDB connection |
| `MONGODB_DATABASE` | `smartcare` | Database |
| `MONGODB_SERVER_SELECTION_TIMEOUT_MS` | `2000` | Fail fast when MongoDB is unreachable |
| `MQTT_ENABLED` | `true` | Enable the MQTT receiver |
| `MQTT_BROKER_URL` | `tcp://localhost:1883` | Broker URI |
| `MQTT_TOPIC` | `smartcare/v1/raw/#` | Subscription |
| `MQTT_REJECTED_TOPIC_PREFIX` | `smartcare/v1/rejected` | Prefix for rejection notices |
| `MQTT_CLIENT_ID` | `smartcare-middleware` | Receiver client identifier |
| `MQTT_USERNAME`, `MQTT_PASSWORD` | unset | Broker credentials (required by the production broker) |
| `MQTT_QOS` | `1` | Subscription QoS |
| `MQTT_CLEAN_SESSION` | `false` | Session persistence |
| `MQTT_ACCEPTED_CLOCK_STATUS` | `synced` | Accepted clock states |
| `SMARTCARE_SERVICE_TOKEN` | unset | Shared API–IAM secret; set the same value for both WARs. Without it, session checks fail closed |
| `SMARTCARE_IAM_URL` | WildFly's own HTTP listener on `127.0.0.1` | IAM base URL used by the API for introspection |
| `SMARTCARE_SESSION_SECURE` | unset | Set to `true` behind HTTPS so the session cookie is `Secure` |

See [`middleware/README.md`](middleware/README.md) for further details.

## Testing and CI

```powershell
# Backend (integration tests require MongoDB on 27017 and Mosquitto on 1883)
mvn -f middleware/pom.xml clean verify

# Simulator
python -m unittest iot.simulator.tests.test_simulator -v

# Rule detection, ML inference and the broker ACL contract
python -m pip install -r iot/mlops/requirements-test.txt
python -m pytest iot/detection/tests iot/mlops/tests deploy/tests

# Frontend
node --test frontends/tests/*.test.mjs
```

GitHub Actions ([`ci.yml`](.github/workflows/ci.yml)) runs six jobs on every push and pull request:

| Job | What it checks |
|---|---|
| `java` | `mvn verify` with MongoDB and Mosquitto, no skipped tests, the boundary between the two WARs, and the upload of `smartcare-release-<sha>` |
| `frontend` | Required files, JavaScript syntax and the Node test suites |
| `simulator` | Simulator scenarios on Python 3.13 |
| `python` | Rule detection, ML inference and broker ACL tests on Python 3.13 with pinned dependencies, no skipped tests |
| `deploy-config` | Deployment scripts, pinned image tags and the production Compose file |
| `release-smoke` | Starts the production stack from the release bundle, runs a patient flow through IAM, API and MQTT, checks HTTPS and rolls back a broken release |

The release bundle `smartcare-release-<sha>` contains `core-1.0.jar`, `api-1.0.war`, `iam-1.0.war`, `release.json` and `SHA256SUMS`. CD ([`deploy.yml`](.github/workflows/deploy.yml)) runs only after a successful CI run for a push to `main`, and only while the repository variable `CD_ENABLED` is `true`.

## Security, limitations and roadmap

**Production profile:** WildFly is the only public service (port 80 for ACME and redirects, 443 for HTTPS with HSTS). MongoDB and Mosquitto stay on the private Compose network, and the Mosquitto host port binds to `127.0.0.1` unless physical devices must connect. The production broker disables anonymous access and gives each service and device its own account; the ACL limits each identity to its topics, and the ML account can only read persisted readings and write predictions. MongoDB uses a least-privilege application user. Secrets come from the host environment file and GitHub environment secrets, never from the repository. [Broker ACL](deploy/mosquitto/acl) · [ACL contract test](deploy/tests/test_broker_security.py)

**Local profiles:** the development brokers in `iot/broker/` accept anonymous connections and bind to `127.0.0.1` only. The local HTTPS profile is described in the [HTTPS guide](docs/https-pwa/README.md).

**Current limitations:** hardware acquisition is pending; experimental predictions are not shown in the portals; the first production deployment and its trusted TLS certificate are not yet verified; the synthetic ML evaluation is for engineering use only.

**Priority roadmap:** (1) verify the first production deployment and its trusted TLS certificate, (2) validate ESP32/MAX30102 acquisition over an authenticated TLS MQTT listener, (3) display experimental predictions in the portals with clear labelling, (4) harden the ML consumer and add metrics, (5) version datasets and models with manifests and a registry, (6) add backups, monitoring and drift checks.

## Team and attribution

Optional Task 07B [Web Push](docs/decisions/ADR-0016-web-push.md) includes the API-WAR backend
and shared PWA notification controls. It is disabled without VAPID keys. Web Push remains
**UNVERIFIED** until real-device evidence exists; see the [frontend guide](docs/frontend/web-push.md), [API contract](docs/api/contract.md) and
[deployment integration notes](deploy/README.md).

**SUP'COM · COT · Team 9** — Nour Gaïda · Hadil Karous · Nour Shili.

This project uses third-party libraries and AI-assisted development. The required academic integrity declaration, prompt journal and code provenance are maintained in [`attribution.md`](attribution.md). Contributions should be reviewed and updated each sprint.

---

*Built for learning about dependable IoT ingestion, distributed systems, data engineering and MLOps—not for clinical deployment.*
