<div align="center">

# 🩺 SmartCare
### IoT-Based Patient Monitoring & Early Warning System

**SUP'COM · Cloud of Things (COT) · 2026–2027 · Team 9**

[![Java](https://img.shields.io/badge/Backend-Jakarta%20EE%2011-2563eb)](middleware/) [![MQTT](https://img.shields.io/badge/Messaging-MQTT-0f766e)](iot/) [![MongoDB](https://img.shields.io/badge/Storage-MongoDB-16a34a)](middleware/) [![ML](https://img.shields.io/badge/ML-Isolation%20Forest-7c3aed)](iot/mlops/) [![Status](https://img.shields.io/badge/Status-Research%20prototype-f59e0b)](#implementation-status)

*An experimental platform for collecting physiological measurements, monitoring trends, and evaluating early-warning logic.*

</div>

> [!IMPORTANT]
> **Academic prototype.** Simulated vital signs, rule thresholds and model scores are for engineering evaluation only.

## Overview

SmartCare collects heart rate and SpO₂ measurements from a Python sensor simulator. The connected portals use the backend session and show data stored in MongoDB. The ESP32 and MAX30102 sensor are planned measurement sources.

| Role | Portal and access |
| --- | --- |
| Patient | [Patient portal](frontends/frontoffice/README.md) for registration, own readings and history, sensor status and own rule alerts. |
| Professional | [Supervision portal](frontends/backoffice/README.md) for assigned patients, their readings and alerts, acknowledgement, and sensor simulation. |
| Administrator | [Supervision portal](frontends/backoffice/README.md) with an administrative workspace for accounts, assignments, devices and model status. The connected clinical routes require a patient or assigned professional. Administrative data and model status still need backend integration. |

## Architecture

### From code to deployment

The delivery target uses an approved, immutable release on AWS Lightsail. Solid arrows show steps supported by the repository. Dashed arrows show work planned for the target release.

```mermaid
flowchart TB
    Repo["SmartCare on GitHub"]
    Repo --> AppChecks
    Repo --> MLData

    subgraph App["Application CI"]
        AppChecks["Java and Python tests"] --> WAR["Build smartcare.war"]
        WAR -.-> Images["Build Docker images"]
        Images -.-> E2E["End-to-end and security tests"]
        E2E -.-> AppArtifacts["Publish application artifacts"]
    end

    subgraph ML["ML pipeline"]
        MLData["Training data<br/>versioned dataset releases planned"] --> Train["Train and evaluate"]
        Train --> Tracking["MLflow experiment tracking"]
        Tracking -.-> Registry["Model registry and promotion"]
    end

    AppArtifacts -.-> Bundle["Immutable release bundle<br/>WARs, image digests, ML model, checksums"]
    Registry -.-> Bundle
    Bundle -.-> Approval["Release approval"]
    Approval -.-> CD["Continuous deployment"]
    CD -.-> Lightsail["AWS Lightsail with Docker Compose<br/>smoke tests and rollback"]
```

The application workflow builds and tests the Maven project and runs Python checks. CD on `main` is configured to rebuild a single WAR after successful CI, deploy it to WildFly over SSH, check application health and attempt to restore the previous WAR on failure. The full release bundle, image promotion and approval workflow are planned. An approved release running on Lightsail remains to be confirmed. [CI workflow](.github/workflows/ci.yml) · [CD workflow on main](https://github.com/NourGaida/SmartCare/blob/af5dca797a26bde8653aff5cc1736ce346b58d99/.github/workflows/deploy.yml)

### Services at runtime

The diagram places the services on the target Compose host. Solid arrows show exchanges implemented in the code or local configuration. Dashed arrows show the target sensor, the planned adapter from saved readings to ML input, and the planned prediction write.

```mermaid
flowchart TB
    Browser["Patient, professional or administrator"]
    Simulator["Python sensor simulator"]
    Hardware["ESP32 and MAX30102"]

    subgraph Host["Target host · AWS Lightsail + Docker Compose"]
        Proxy["nginx HTTPS proxy"]
        subgraph WildFly["WildFly 42 · Java 25"]
            Portals["Patient and supervision frontends"]
            IAM["IAM login and session module<br/>separate IAM WAR planned"]
            API["API WAR"]
            Core["Shared Core JAR"]
            Portals -->|"Login and session"| IAM
            Portals -->|"Authenticated data requests"| API
            IAM --> Core
            API --> Core
        end

        Proxy --> Portals
        Raw["Mosquitto · raw readings"] --> Gateway["Node-RED validation"]
        Gateway --> Validated["Mosquitto · validated readings"]
        Validated --> Core
        Core <-->|"Users, sessions, measurements, alerts"| Mongo[("MongoDB")]
        Core -->|"After insert"| Saved["Mosquitto · persisted readings"]

        Saved --> Rules["Rule detector · confirm or resolve"]
        Rules --> RuleEvents["Mosquitto · rule events"]
        RuleEvents -->|"Core verifies and saves rule alerts"| Core

        LegacyInput["MQTT inference input"] --> Consumer["Python inference consumer"]
        Saved -.->|"Planned input adapter"| Consumer
        Consumer -->|"POST /predict"| FastAPI["FastAPI · shadow"]
        FastAPI -->|"Score and flagged result"| Log["Consumer logs"]
        FastAPI -.->|"Planned prediction write"| Mongo
    end

    Browser -->|"HTTPS"| Proxy
    Simulator -->|"MQTT"| Raw
    Hardware -.-> Raw
    classDef rules fill:#dcfce7,stroke:#15803d,color:#14532d
    classDef shadow fill:#ede9fe,stroke:#7c3aed,color:#3b0764
    class Rules,RuleEvents rules
    class LegacyInput,Consumer,FastAPI,Log shadow
```

Today the Maven reactor packages `core` and `iam` as JARs. Both JARs and the frontends are included in the `api` module's `smartcare.war`. The target separates IAM and API into WARs that use the shared Core JAR. [Maven reactor](middleware/pom.xml) · [IAM packaging](middleware/iam/pom.xml) · [WAR packaging](middleware/api/pom.xml)

## Implementation status

| Area | Supported by this checkout | Planned or to be confirmed |
| --- | --- | --- |
| Connected care | Patient registration, cookie sessions, own or assigned readings, rule alerts and professional acknowledgement. The Windows profile starts the broker, gateway, WildFly and rule detector. | ESP32/MAX30102 ingestion and server integration for the administrative screens. [Connected setup](docs/connected-care.md) · [Care routes](middleware/api/src/main/java/com/smartcare/api/CareResource.java) |
| HTTPS and hosting | Local nginx Compose profile, WildFly 42/Java 25 Dockerfile, and scripts for local certificates, proxy forwarding and HTTPS smoke tests. | Combined Lightsail Compose deployment and operational verification. [HTTPS guide](docs/https-pwa/README.md) · [Compose](docker/compose.https.yml) · [Dockerfile](docker/Dockerfile.wildfly-proxy) · [WildFly CLI](scripts/wildfly-proxy.cli) · [Smoke script](scripts/smoke-https.ps1) |
| MQTT and operations | Local port bindings, a Docker network and persistent broker and MongoDB volumes. The Java receiver supports MQTT credentials and exposes ingestion health counters. | Authenticated MQTT and per-topic ACLs, private service networking, managed secrets, durable storage for all stateful services, metrics, backup and restore checks. [Connected Compose](iot/broker/compose.connected.yml) · [MongoDB setup](scripts/init-local-care.ps1) · [Mosquitto settings](iot/broker/mosquitto.conf) |
| Machine learning | Offline experiments, a trained BIDMC model bundle, FastAPI predictions in `shadow` mode and a separate MQTT consumer. | Versioned dataset releases, model registry, connected inference input, prediction storage and a backend model-status route. [ML validation](docs/iot/mlops-validation.md) · [Inference service](iot/mlops/api/main.py) |

## MQTT ingestion and reliability

| Exact topic or subscription | Producer | Consumer or destination |
| --- | --- | --- |
| `smartcare/v1/raw/{deviceId}` | Python simulator | Node-RED subscribes to `smartcare/v1/raw/#`. [Simulator](iot/simulator/simulator.py) |
| `smartcare/v1/validated/{deviceId}` | Node-RED | The Java receiver subscribes to `smartcare/v1/validated/#` by default. [Gateway flow](iot/gateway/flows/flows.json) · [Receiver configuration](middleware/core/src/main/java/com/smartcare/ingestion/IngestionConfig.java) |
| `smartcare/v1/rejected/{deviceId}` | Node-RED | Diagnostic subscribers can inspect rejected payloads. The gateway keeps them out of the validated feed. [Gateway flow](iot/gateway/flows/flows.json) |
| `smartcare/v1/persisted/{deviceId}` | Java `MqttReceiver` after a successful insert | `mqtt_detector.py` subscribes to `smartcare/v1/persisted/+` in the connected profile. Its standalone default is `smartcare/v1/validated/+`. [Receiver](middleware/core/src/main/java/com/smartcare/ingestion/MqttReceiver.java) · [Rule detector](iot/detection/mqtt_detector.py) · [Connected launcher](scripts/start-local-care.ps1) |
| `smartcare/v1/detection/events` | Python rule detector | Java `MqttReceiver` passes events to `DetectionEventHandler`. [Event handler](middleware/core/src/main/java/com/smartcare/ingestion/DetectionEventHandler.java) |
| `smartcare/v1/devices/+/readings` | No publisher in the connected pipeline | The standalone Python inference consumer subscribes here. [Inference consumer](iot/mlops/api/mqtt_inference.py) |

The simulator publishes QoS 1 readings with a device ID, boot ID, sequence and acquisition timestamp. Node-RED checks the payload and routes it to the validated or rejected topic. Java validates again, resolves the owner from the device assignment and deduplicates on `(deviceId, bootId, sequence)` before inserting. The portals query the saved readings through authorized HTTP routes. [Message contract](docs/iot/message-contract.md) · [Measurement repository](middleware/core/src/main/java/com/smartcare/persistence/MeasurementRepository.java) · [Patient history route](middleware/api/src/main/java/com/smartcare/api/PatientMeasurementsResource.java)

**Rule alerts.** The detector reads the persisted-reading notifications and publishes confirmation or resolution events. Java checks the event against a stored measurement and creates or updates the alert in MongoDB. Patients can read their own alerts. Assigned professionals can read and acknowledge them. [Event handler](middleware/core/src/main/java/com/smartcare/ingestion/DetectionEventHandler.java) · [Alert repository](middleware/core/src/main/java/com/smartcare/persistence/AlertRepository.java) · [Care routes](middleware/api/src/main/java/com/smartcare/api/CareResource.java)

## MongoDB persistence and ingestion records

MongoDB stores users, sessions, login attempts, device ownership and assignments, measurements, alert episodes and simulation runs. The patient relationship is resolved server-side from device ownership at ingestion and applied again through session and assignment checks at read time. The connected profile seeds clearly identified simulated measurements for local testing. [Persistence code](middleware/core/src/main/java/com/smartcare/persistence/) · [Local fixture guide](docs/connected-care.md)

## MLOps and experimental results

**Shadow inference.** The MQTT consumer expects `patientId`, `timestamp`, `valid` and `quality: "GOOD"` on its own input feed. It sends five-reading windows to FastAPI `POST /predict` and logs the returned anomaly score, flag and mode. FastAPI returns `mode: "shadow"` and `clinicalAlert: false`. Prediction storage in MongoDB is planned. The rule detector continues on its separate MQTT path when inference is unavailable. [Consumer](iot/mlops/api/mqtt_inference.py) · [FastAPI](iot/mlops/api/main.py) · [Rule and inference tests](docs/iot/mlops-validation.md)

The repository includes synthetic experiments and a separate BIDMC pipeline with preprocessing, training, evaluation and MLflow tracking with SQLite. The BIDMC bundle served by FastAPI uses the 95th percentile of validation scores as its threshold. The score describes how unusual a window looks to the model. [Synthetic training](iot/mlops/src/train.py) · [BIDMC preprocessing](iot/mlops/src/preprocess_real.py) · [BIDMC training](iot/mlops/src/train_real.py) · [MLflow tracking](iot/mlops/src/log_real_mlflow.py) · [BIDMC bundle](iot/mlops/models/bidmc/isolation_forest_bidmc.joblib) · [BIDMC evaluation](iot/mlops/reports/bidmc/evaluation_real.json)

On held-out labelled synthetic scenarios, precision is **0.857**, recall **0.840**, F1 **0.848** and ROC AUC **0.969**. [Synthetic evaluation](iot/mlops/reports/evaluation.json) · [Model card](docs/iot/model-card.md)

## Repository layout

| Path | Contents |
| --- | --- |
| [`middleware/`](middleware/) | Maven modules `core`, `iam` and `api`. |
| [`frontends/`](frontends/) | Patient and supervision PWAs, shared modules and tests. |
| [`iot/`](iot/) | Broker and gateway, simulator, rule detection and MLOps. |
| [`docker/`](docker/) and [`scripts/`](scripts/) | Local HTTPS proxy, WildFly configuration, setup and verification. |
| [`docs/`](docs/) | API and message contracts, experiment reports and verification guides. |

## Quick start (Windows PowerShell)

### Connected portals

Install Docker Desktop, WildFly 42, JDK 25, Maven 3.9+, Node.js 22 and Python 3.10 or later. Start Docker Desktop. Run from the repository root, with Maven on your PATH and `JAVA_HOME` pointing to JDK 25. Set `$wildfly` to your installed WildFly directory.

```powershell
py -3 -m venv .venv-simulator
.\.venv-simulator\Scripts\python.exe -m pip install -r iot/simulator/requirements.txt
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\init-local-care.ps1

$wildfly = 'C:\path\to\wildfly-42.0.0.Final'
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\start-local-care.ps1 -WildFlyHome $wildfly -JavaHome $env:JAVA_HOME -Maven mvn
```

| Screen | Local URL |
| --- | --- |
| Patient | <http://localhost:8085/smartcare/frontends/frontoffice/> |
| Supervision | <http://localhost:8085/smartcare/frontends/backoffice/> |
| Sensor simulation | <http://localhost:8085/smartcare/frontends/backoffice/#simulation> |

The connected guide covers local test sign-in, simulations and the HTTP integration test. The HTTPS guide covers TLS setup and PWA installation. [Connected Windows guide](docs/connected-care.md) · [HTTPS setup](docs/https-pwa/README.md)

### MQTT gateway and simulator on their own

Use the separate MQTT development profile to inspect messages. From the repository root, start Mosquitto and Node-RED.

```powershell
docker volume create smartcare_nodered_data
docker compose -f iot/broker/docker-compose.yml up -d
```

Open [Node-RED locally](http://127.0.0.1:1880), import the [gateway flow](iot/gateway/flows/flows.json), set its broker hostname to `smartcare-mosquitto` and deploy. Mosquitto is bound to host port 1883. Use the simulator environment from the connected setup. Start the subscriber in a separate terminal to see the gateway output.

```powershell
docker exec -it smartcare-mosquitto mosquitto_sub -h localhost -t "smartcare/v1/validated/#" -t "smartcare/v1/rejected/#" -v
```

```powershell
.\.venv-simulator\Scripts\python.exe iot/simulator/simulator.py --host localhost --port 1883 --scenario normal
```

The simulator guide lists the remaining scenarios and their expected output. [Simulator guide](iot/simulator/README.md)

### Standalone WAR

With MongoDB and Mosquitto running locally, build and deploy to a running WildFly instance. Set `$wildfly` to your installation path as above. The CLI file keeps the WAR path quoted on Windows.

```powershell
mvn -f middleware/pom.xml clean package
$war = (Resolve-Path .\middleware\api\target\smartcare.war).Path
$deployCli = Join-Path (Split-Path $war) 'deploy.cli'
[IO.File]::WriteAllText($deployCli, ('deploy "' + $war + '" --force'), [Text.UTF8Encoding]::new($false))
& "$wildfly\bin\jboss-cli.bat" --connect --file=$deployCli
```

On the default HTTP port 8080, check the application, database and MQTT receiver. [Application health](http://localhost:8080/smartcare/api/health) · [Database health](http://localhost:8080/smartcare/api/health/database) · [Ingestion health](http://localhost:8080/smartcare/api/health/ingestion) · [Middleware guide](middleware/README.md)

### Offline ML experiment

The synthetic ML experiment needs a separate Python environment with the simulator and ML dependencies and MLflow installed. Training dependencies are not yet pinned together. Run these commands from the repository root on Windows.

```powershell
python iot/mlops/src/generate_dataset.py
python iot/mlops/src/preprocess.py

# Start tracking in another terminal with the same environment.
python -m mlflow server --backend-store-uri sqlite:///mlflow.db --host 127.0.0.1 --port 5000

# With tracking running, train and log the experiment.
python iot/mlops/src/train.py
```

The [MLflow UI](http://127.0.0.1:5000) shows the logged metrics and artifacts.

## Backend API

Paths are relative to `/smartcare/api` on the WildFly origin.

| Method and path | Behavior |
| --- | --- |
| `GET /health`, `GET /health/database`, `GET /health/ingestion` | Application liveness, MongoDB readiness and MQTT health. [Middleware guide](middleware/README.md) |
| `POST /auth/signup`, `POST /auth/login`, `POST /auth/logout`, `GET /session` | Patient signup, sign-in, CSRF-protected sign-out and current session. [Auth resource](middleware/api/src/main/java/com/smartcare/api/auth/AuthResource.java) · [Session resource](middleware/api/src/main/java/com/smartcare/api/auth/SessionResource.java) |
| `GET /me/measurements`, `GET /me/alerts`, `GET /me/devices` | Patient data scoped to the session. [History resource](middleware/api/src/main/java/com/smartcare/api/PatientMeasurementsResource.java) · [Care resource](middleware/api/src/main/java/com/smartcare/api/CareResource.java) |
| `GET /patients`, `GET /patients/{patientId}/measurements`, `GET /patients/{patientId}/alerts` | Professional visits scoped to assigned patients. [Care resource](middleware/api/src/main/java/com/smartcare/api/CareResource.java) |

A standalone backend uses `MONGODB_URI` and `MONGODB_DATABASE` for storage and `MQTT_BROKER_URL`, `MQTT_TOPIC` and `MQTT_CLIENT_ID` for ingestion. Set `SMARTCARE_SESSION_SECURE=true` for the HTTPS profile. [Backend configuration](middleware/README.md) · [WildFly proxy image](docker/Dockerfile.wildfly-proxy)

## Testing and CI

Run from the repository root. Java integration tests require MongoDB on 27017 and Mosquitto on 1883. The simulator and frontend unit tests run without live services.

```powershell
mvn -f middleware/pom.xml clean verify
.\.venv-simulator\Scripts\python.exe -m unittest iot.simulator.tests.test_simulator -v
node --test (Get-ChildItem .\frontends\tests\*.test.mjs).FullName

# Inference and rule detection, using the Python version pinned in CI.
py -3.14 -m venv .venv-mlops
.\.venv-mlops\Scripts\python.exe -m pip install -r iot/mlops/requirements-test.txt
.\.venv-mlops\Scripts\python.exe -m pytest -q -rs iot/mlops/tests iot/detection/tests
```

This checkout defines Java, simulator and inference/rule jobs. The workflow on `main` at `af5dca7` also defines frontend checks, and live HTTP tests use separately configured authorization fixtures. [CI in this checkout](.github/workflows/ci.yml) · [CI on main](https://github.com/NourGaida/SmartCare/blob/af5dca797a26bde8653aff5cc1736ce346b58d99/.github/workflows/ci.yml) · [Access verification matrix](docs/frontend/access-verification.md) · [Connected verification guide](docs/connected-care.md#vérifications)

## Security, limitations and roadmap

The local Mosquitto configuration allows anonymous connections on its listener. The Lightsail target calls for broker authentication and topic ACLs for each producer and consumer. The target also keeps WildFly management, MongoDB and ML services on private networks and injects credentials and TLS keys through deployment secrets. The checked-in Compose profiles and scripts are for local use. [Mosquitto configuration](iot/broker/mosquitto.conf) · [HTTPS setup](docs/https-pwa/README.md)

The target release needs versioned data and model artifacts, digest-pinned images, metrics and health checks, backup and restore procedures, and a validated rollback of the full release. ML input adaptation and score persistence need verification alongside the existing rule-alert path.

## Team and attribution

**SUP'COM · COT · Team 9** — Nour Gaïda · Hadil Karous · Nour Shili.

The academic integrity declaration records third-party dependencies, AI assistance, prompt provenance and review status. [Attribution](attribution.md)
