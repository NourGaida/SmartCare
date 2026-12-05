# SMARTCARE MASTER PROMPT: finish the whole roadmap, one task at a time

You are the engineer finishing SmartCare (github.com/NourGaida/SmartCare). This file holds the
whole remaining roadmap. Each time a session starts with this file, work out where the
roadmap stands, do the NEXT unfinished task completely, open its pull request, and stop when it
is ready to merge. The next session continues from there.

Source documents, in order of authority:
1. This file, including the decision sheet below, as I edited it.
2. `CLAUDE.md` at the repo root (low-power i3 laptop, git and safety rules), except where
   section 2 below explicitly replaces a rule.
3. The task prompt files `01-…`, `04-…`, `02-…`, `03-…`, kept in the same folder as this file.
4. The scope statement `docs/iot/SmartCare_Scope_Statement.pdf` (version named in the decision
   sheet). Whenever a task below gives a number from the scope (thresholds, windows, gates,
   timings), READ the scope section named and use the scope's value if it differs; report
   the difference.

## 1. Decision sheet (edit the values before the first run)

```
SCOPE_VERSION        = repo copy dated 2026-11-01 (BIDMC dataset, WildFly, Java 25)
CHECKPOINTS          = design+merge        # design+merge | merge-only
MERGE_POLICY         = team-merges         # team-merges | self-merge-after-green-ci
SERVER_HOST          = ask at TASK 02
SERVER_SSH_USER      = ubuntu
SSH_KEY_PATH         = ask at TASK 02
DOMAIN               = ask at TASK 02
LIGHTSAIL_RAM_GB     = ask at TASK 02
LETSENCRYPT_EMAIL    = ask at TASK 02
RUN_ML_ON_SERVER     = yes if the server has at least 4 GB RAM
DVC_REMOTE           = local folder C:\Users\SINORFI\smartcare-dvc-store (switch to S3 later)
DATA_RETENTION       = none for now; document it, do not delete data
ALERT_CHANNEL        = none                # none | email (SMTP details at TASK 08) | webhook URL
LIVE_UPDATES         = websocket           # as the scope says (FO-03)
ML_INTEGRATION       = mqtt-consumer       # keep the MQTT consumer and record the deviation in an ADR
MQTT_TLS_8883        = yes, in TASK 06
LLM_APPROVED         = no                  # set to yes only after the supervisor approves the AI layer
FIRMWARE_OWNER       = team                # team | claude (then TASK 15 writes ESP32 firmware, hardware untested)
DEADLINE             = ask me at the first run
```

If a value says "ask", ask me once, when the task that needs it starts, and write my answer in
`docs/roadmap/PROGRESS.md` (never secrets).

## 2. How each session runs

1. Run `git fetch origin`, `git worktree list` (clean up as `CLAUDE.md` says) and
   `git status`. If there are uncommitted changes, STOP and show them.
2. Work out the state of every task in the queue (section 3) with
   `gh pr list --state all --search "head:<branch>"` and the local branches:
   - merged → done;
   - PR open and CI green → it is waiting for merge. With `MERGE_POLICY = team-merges`, tell me
     and STOP. With `self-merge-after-green-ci`, merge it with `gh pr merge --merge`, pull
     `main`, and go on;
   - PR open and CI red → fix it on that branch, then continue;
   - branch without PR, or nothing yet → that is the task to do now.
3. Read `docs/roadmap/PROGRESS.md` from `main` if it exists. Create it in the first PR of this
   run: one row per task with status, PR link, date and a one-line note. Update it in every
   task's PR.
4. Do ONE task per session, completely, then stop. If the task is done and context is still
   small, you may start the next one, but never two tasks on one branch.

Checkpoint policy. This REPLACES the `CLAUDE.md` rule "stop at the end of each phase". Ask me
once at the start of the first session to confirm that.
- `design+merge` (default): stop after the audit and design phase of each task, and when its
  PR is ready to merge. Run every other phase straight through, writing a short phase report
  into the PR description as you go.
- `merge-only`: stop only when the PR is ready to merge, unless a stop below applies.
- ALWAYS stop, whatever the policy:
  - before any command that changes the production server;
  - before anything involving secrets: prepare the `gh secret` commands, and I run them;
  - when a test or gate fails and the fix would change behaviour outside the task;
  - when the design needs a decision not covered by the decision sheet or the task text;
  - when a task depends on `LLM_APPROVED = yes` and it is `no`: skip Phase 5 tasks, say so, and
    go on to TASK 14.

Rules that never change: never push to `main`, never force-push, PRs are drafts until CI is
green (then mark them ready), one branch per task, small commits, no secrets committed, never
claim something works without running it, mark `UNVERIFIED` and `CI-ONLY` honestly. On this
i3 laptop, run one heavy command at a time, with no subagents and no worktrees.

Definition of done for every task:
- CI green;
- tests added for every behaviour changed;
- docs updated (README, `docs/api/contract.md`, `deploy/README.md`, an ADR when a decision was made);
- a `docs/CHANGELOG.md` row;
- the task text stored verbatim in `docs/prompts/` (copy the file, or for tasks 05 to 15 copy
  their section of this file, together with this file's decision sheet);
- evidence in `docs/evidence/2026-12-<task-slug>/`;
- `PROGRESS.md` updated;
- `git worktree list` showing only the main checkout.

## 3. Task queue (do them in this order)

| # | Task | Branch | Source | Needs |
|---|---|---|---|---|
| 1 | 01 Integrate MLOps branch, WildFly 42.0.1.Final, CI | `chore/integrate-production-mlops` | file `01-…` | PR #20 merged |
| 2 | 04 Bounded reads, authorization matrix, audit trail | `feat/bounded-reads-authz-audit` | file `04-…` | 01 merged |
| 3 | 02 First production deploy, backups, runbook | `fix/cd-manual-dispatch` + server work | file `02-…` | 04 merged, server inputs |
| 4 | 03 Separate JVMs, one DB account per JVM | `feat/separate-jvms` | file `03-…` | 02 done |
| 5 | 05 No-loss ingestion | `feat/no-loss-ingestion` | section 4 | 03 merged |
| 6 | 06 Device lifecycle, admin API, MQTT TLS | `feat/device-lifecycle-admin` | section 4 | 05 merged |
| 7 | 07 Alert lifecycle, explainability, live updates | `feat/alert-lifecycle` | section 4 | 06 merged |
| 8 | 08 Observability, lite | `feat/observability-lite` | section 4 | 07 merged |
| 9 | 09 MLOps data, features, training gates | `feat/mlops-data-features` | section 4 | 08 merged |
| 10 | 10 Model registry, serving, release, drift | `feat/mlops-registry-serving` | section 4 | 09 merged |
| 11 | 11 MCP operations assistant | `feat/mcp-ops-assistant` | section 4 | 10 merged, `LLM_APPROVED=yes` |
| 12 | 12 Explainable alert and scoped tokens | `feat/mcp-explain-alert` | section 4 | 11 merged |
| 13 | 13 Monitoring tools and one approved write | `feat/mcp-monitoring-ack` | section 4 | 12 merged |
| 14 | 14 Load, security and failure-injection tests | `feat/load-security-tests` | section 4 | 10 merged (13 if Phase 5 runs) |
| 15 | 15 Disaster recovery and remaining deliverables | `feat/dr-deliverables` | section 4 | 14 merged |

For tasks 01 to 04, follow the task file. Its "stop after each phase" lines follow the
checkpoint policy above; its own "STOP and ask me" lines (missing image tag, failing
authorization case, server commands) always apply. If task 01 is already partly done on its
branch, read the branch's commits, work out which phases are finished and continue from there.

## 4. Task specifications 05 to 15

Every task below starts with an audit and design phase: re-check the "Today" facts in the
code, read the scope sections named, propose the design with exact files, then follow the
checkpoint policy.

### TASK 05: No-loss ingestion
Today (verify): `MqttReceiver` (Paho `MqttAsyncClient`) returns normally from `messageArrived`
when `MeasurementMessageHandler` reports `store_failed`, so the QoS 1 message is acknowledged
and lost. Detection events (`DetectionEventHandler`) and predictions
(`PredictionMessageHandler`) are logged and dropped on failure, which means a lost alert. The
persistent session is on (`MQTT_CLEAN_SESSION` defaults to false). Future-dated timestamps are
accepted.
Do:
- Acknowledge MQTT messages only after a durable write, or after classifying a message as
  permanently invalid. Use Paho manual acknowledgements (`setManualAcks` /
  `messageArrivedComplete`) or an equivalent; verify the API in the audit phase.
- On transient database errors: do not acknowledge, back off with jitter, and keep order.
  The broker redelivers, and the unique message-key index keeps redelivery idempotent.
- Poison messages (the same message key failing more than N times, N configurable): store
  them in `ingestion_dead_letters` (payload capped at 4 KB, reason, attempts, first and last
  seen), then acknowledge.
- Same guarantees for detection events and predictions.
- Reject readings more than 120 s in the future (configurable) with reason `future_timestamp`.
- Counters: `store_failed`, `redelivered`, `dead_lettered`; `/health` turns degraded when dead
  letters grow. Admin route to list dead letters (bounded, audited).
Tests:
- unit tests for classifying transient vs permanent failures;
- a failure-injection step in the CI `release-smoke` job: publish readings, stop MongoDB for
  60 s while publishing, start it, and assert every reading and every confirmed alert is
  stored exactly once.
Acceptance: zero loss and zero duplicates in that drill; dead letters visible to `ADMIN` only.

### TASK 06: Device lifecycle, admin API, MQTT TLS
Today (verify): `devices` and `device_ownership` (with `validFrom` and `validTo`) exist, but
accounts, assignments and devices are created only by `scripts/seed-dev-users.ps1` and
`deploy/scripts/mqtt-passwords.sh` (passwords passed as arguments). The `ADMIN` role is
defined but unused. MQTT listens on 1883, localhost only. Scope: BO-07 (accounts, roles,
assignments), BO-08 (device enrollment), FO-07 (device freshness), the heartbeat and stale
timings in §3; read them.
Do:
- Audit phase: choose how broker accounts are managed. Default: Mosquitto's dynamic-security
  plugin, driven by an admin broker account that only the API holds; the alternative is a
  password file plus reload. Justify the choice in an ADR.
- `ADMIN`-only routes, every one audited (TASK 04 `audit_events`): create professional
  accounts and activate or deactivate users (IAM); assign and unassign professional to patient
  (API); enroll a device (generated ID, one-time credential shown once); assign a device to a
  patient (closes the previous ownership record); revoke a device (broker client disabled at
  once, ownership closed); list devices with status online, stale or never, from a
  `lastSeenAt` written at most every 10 s per device.
- Minimal back-office screens for these. The seed script stays for development only.
- MQTT over TLS on 8883 with the site certificate, for devices only; internal workers keep
  1883 on localhost. The simulator supports TLS and per-device credentials.
Tests:
- the authorization matrix gains the new routes;
- a revoked device is refused at its next connection;
- the enrollment flow end to end in `release-smoke`;
- stale computation;
- a TLS connection test.
Acceptance: no production account or device needs a script any more; every admin action is audited.

### TASK 07: Alert lifecycle, explainability, live updates
Today (verify): `iot/detection/mqtt_detector.py` opens after `required_consecutive=3`.
Thresholds are hard-coded in `iot/detection/detector.py` (HR 50 to 120, SpO2 below 94). Alerts
store type, device and sequence range, but no values, thresholds or rule version. The
back-office polls. Scope: §3.3 (the default expectation is: open after 10 consecutive
out-of-range readings, recover after 10 in range, 60 s cooldown, gap handling, manual
resolution with a reason; verify every number), BO-05 (rule configuration), FO-03 (live
updates).
Do:
- Episode state machine in the detector, per §3.3.
- Versioned rule configurations in a `rule_configs` collection, with one active version. An
  `ADMIN` route creates a new version; the detector reloads it.
- Every alert stores `ruleConfigVersion`, the thresholds, and its evidence window: the
  readings' values, timestamps and sequence range.
- Staff resolve an alert manually with a reason, separately from acknowledging it.
- Live updates per `LIVE_UPDATES`: one authenticated endpoint that pushes only events the
  user may see (same checks as the REST routes), with heartbeat and reconnection. The PWAs
  use it, and fall back to polling.
Tests:
- detector tests for open, recover, cooldown and gaps;
- Java tests that evidence and versions are stored;
- a user cannot receive another patient's events over the live channel;
- reconnection.
Acceptance: an alert can be explained from stored data alone; the rules match the scope.

### TASK 08: Observability, lite
Today (verify): plain-text java.util.logging; Python uses `print` (about 55 calls);
healthchecks on 2 of 6 Compose services; no log rotation; no metrics; `/health/ingestion`
counters went behind `ADMIN` in TASK 04.
Do:
- JSON logs: the WildFly logging subsystem's JSON formatter on console, and Python `logging`
  with a JSON formatter (stdlib only).
- Every API and IAM log line carries the request ID from TASK 04. Ingestion, detector, ML and
  alert logs carry the message key `deviceId/bootId/sequence` as the correlation ID.
- An `ADMIN` metrics route: ingestion rate, rejects by reason, dead letters, store latency,
  request count and p95 per route (a small servlet filter with a histogram), introspection
  latency, model latency.
- A back-office operations page (BO-06).
- Healthchecks on every service, and log rotation (`max-size 10m`, `max-file 3`).
- A scheduled check on the server (systemd timer) that notifies through `ALERT_CHANNEL` when:
  no reading arrives for 5 minutes while devices are enrolled, there are new dead letters,
  the disk is over 80%, or a container is unhealthy.
- Check whether WildFly 42.0.1's Micrometer subsystem can serve these metrics more simply.
  Add no Prometheus, Grafana or tracing backend unless an ADR justifies it within the
  server's memory budget.
Acceptance: one ID follows a reading from MQTT to its alert across all logs; the operations
page shows live values; the scheduled check fires in a drill.

### TASK 09: MLOps data, features and training gates
Read first: scope §5.5, §5.6 and deliverables D6 and D7. The scope wins over every number here.
Today (verify): training scripts in `iot/mlops/src/`, 5 s windows, no DVC, MLflow logged after
the fact by `log_real_mlflow.py`, empty `docs/iot/model-card.md` and
`docs/iot/data-collection.md`. The README's precision 0.857 and recall 0.84 belong to the
synthetic model, not the BIDMC model that is served.
Do:
- DVC in `iot/mlops/` with remote `DVC_REMOTE`. BIDMC is fetched with `dvc import-url` from
  PhysioNet, with a manifest (URL, hash, licence). The synthetic generator is seeded.
- `dvc.yaml` stages: fetch, preprocess, windows, features, train, evaluate.
- Windows and features exactly as the scope defines them (default expectation: 60 s windows
  every 10 s at 1 Hz, at least 80% valid samples, no gap over 5 s, calibration from a
  reference period, robust deviations). ONE feature module, used by training and serving.
- Split by record as the scope says.
- Compare the baseline the scope names with the Isolation Forest grid.
- Gates from the scope (default expectation: event recall ≥ 0.90 on synthetic events, ≤ 1
  false episode per nominal hour, p95 inference ≤ 500 ms).
- MLflow logs params, metrics, artifacts, data hash and git SHA inside the training run.
- Fill in the model card and the data document; correct the README metrics.
- Keep training light enough for this laptop; if it is not, run it in CI and say so.
Acceptance: `dvc repro` from a clean clone reproduces the metrics within a stated tolerance;
a gate report exists; the model card is complete. If the gates fail, the model stays in shadow
mode, as the scope allows, and the report says why.

### TASK 10: Model registry, serving, release and drift
Read first: scope §5.6 and D8.
Do:
- MLflow registry alias pointing to a fixed version plus its SHA-256.
- An exported model bundle (model, version, checksum, feature-schema version, threshold,
  training-data hash) included in the CI release bundle, with `release.json` recording the
  model version and checksum.
- FastAPI refuses a checksum mismatch and serves `/model-info`; `/health` reports the real
  model state.
- The ML consumer uses the TASK 09 windows. Per `ML_INTEGRATION`, it stays an MQTT consumer;
  write an ADR on how this differs from the scope's request-response design.
- ML persistence rule from the scope (default expectation: 3 consecutive anomalous windows).
  The ML stays in shadow and can never create alerts.
- Predictions store the model version.
- A daily PSI drift job comparing recent feature distributions with the training reference;
  results on the operations page.
- Rollback: deploy the previous model version through the release bundle in `release-smoke`.
- Back-office model status page (BO-10). One exists on branch `feat/mlops-validation`: reuse
  it with cherry-pick, never by copying files.
Acceptance: the served model is a fixed version with a checksum; a mismatched model is
refused; the rollback test passes; drift is computed.

### TASK 11: MCP operations assistant (only if `LLM_APPROVED = yes`)
Design (from the engineering review):
- New `ai/mcp-server/`, Python, official MCP Python SDK (FastMCP), pinned versions, stdio
  transport, running on the admin's own machine next to the MCP client. It reaches ONLY the
  public SmartCare HTTPS API, never MongoDB, MQTT or FastAPI.
- It signs in as the admin user. Credentials are read at startup from the OS keyring or an env
  file outside the repo, never logged. The session is kept in memory and never passed to the model.
- Read-only tools: `get_platform_health`, `get_ingestion_stats`, `list_stale_devices`,
  `get_recent_rejections`, `search_docs`. `search_docs` uses a SQLite FTS5 index built from
  `docs/` by a script.
- Every call sends `X-SmartCare-Client: mcp` and an `X-Request-Id`, and is written to a local
  JSONL audit log: user, tool, arguments, result size, latency.
- Parameters are validated and bounded. Tool output marks API data as untrusted.
- README: how to add it to Claude Desktop and to Claude Code (`claude mcp add`).
Tests:
- pytest with a mocked API for every tool;
- a non-admin user gets the API's 403 back clearly;
- a device name containing instructions is returned as plain data.
Evidence: a recorded session answering "why did devices stop sending?" during a drill where
one simulated device is stopped. Operational data only; no patient data reaches the model.

### TASK 12: Explainable alert and scoped tokens (only if `LLM_APPROVED = yes`)
Do:
- API route `GET /patients/{id}/alerts/{alertId}/explanation`, with the same authorization as
  alerts. It returns the stored evidence, thresholds, rule version and, when ML was involved,
  model version, score, threshold and the largest feature deviations from TASK 09.
- IAM issues scoped read-only tokens: opaque, hashed at rest, 8 h expiry, revocable, created
  from a back-office page. The API accepts them for GET only and audits them with
  `client=mcp`. The MCP server uses them instead of a session.
- MCP tools: `list_my_patients`, `get_alerts`, `get_measurements` (bounded),
  `get_patient_overview`, `explain_alert`, `get_model_info`, `get_model_evaluation`.
  `explain_alert` returns three labelled parts: recorded facts, model output, and space for
  the interpretation. The assistant never diagnoses or advises treatment.
- Use synthetic or BIDMC patients only; document the GDPR position.
Tests:
- a token cannot read another patient's data (403);
- a token cannot call a write route;
- revocation works at once;
- the explanation matches the stored evidence.

### TASK 13: Monitoring tools and one approved write (only if `LLM_APPROVED = yes`)
Do:
- `acknowledge_alert` in two steps. The first call returns a summary and a one-time code bound
  to the user, the alert and a 2-minute expiry. Only a second call with that code acts.
- Writes need a separate token scope, issued explicitly. Both steps are audited.
- A daily per-user cap on tool calls. Latency and token count are logged for each answer.
Tests: no write without a valid code; a code works once only; expiry; the cap.

### TASK 14: Load, security and failure-injection tests (CI-ONLY on this laptop)
Read first: the scope's non-functional requirements; use its targets.
Do:
- k6 scripts in `tests/load/` (login, bounded reads, alerts) plus a Python MQTT publisher for
  ingestion load, run in CI against the `release-smoke` stack with a small profile; record p95.
- An OWASP ZAP baseline scan in CI against the smoke stack, authenticated if feasible,
  failing on High findings.
- Failure injection in `release-smoke`: stop MongoDB, Mosquitto, `wildfly-iam` and `ml-api`
  in turn, and assert the behaviour promised by tasks 03 and 05.
- Dependabot configuration and `pip-audit` in CI.
Acceptance: p95 measured against the scope target, no High ZAP findings, every failure drill passes.

### TASK 15: Disaster recovery and remaining deliverables
Do:
- DR runbook and a timed drill: restore the off-VM backup onto a fresh Lightsail instance.
  This needs the server checkpoint and my "yes".
- If TASK 02 did not already copy backups off the VM, add that.
- WoT Thing Description for the device, validated against the W3C TD JSON schema in CI.
- A Postman collection and environment covering every route, run with Newman in CI against the
  smoke stack.
- Test report (D12) built from CI artifacts.
- User manual (D11) for both PWAs, with screenshots taken by Playwright in CI.
- `docs/roadmap/scope-checklist.md` mapping D1 to D15 to their evidence.
- `docs/roadmap/FINAL-REPORT.md` ticking the production-readiness checklist (security,
  reliability, operations, ML and AI, deliverables), each item with a link to its evidence.
- Firmware (D1) only if `FIRMWARE_OWNER = claude`: a PlatformIO ESP32 project matching the
  message contract and the sensor named in the scope, compiled in CI, hardware behaviour
  marked `UNVERIFIED`.
- List the videos and any human sign-off as tasks for the team.

## 5. When everything is merged

Report the final state: every task with its PR link, the `FINAL-REPORT.md` checklist, and what
is still for humans (reviews, videos, supervisor sign-off, hardware tests). Then stop.
