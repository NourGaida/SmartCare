# Deployment runbook

The release candidate uses one WildFly JVM and two WARs in
`deploy/docker-compose.yml`. Undertow listens on host ports 80 and 443. Elytron
terminates TLS. MongoDB, Mosquitto, ML services, and WildFly management remain
private. The [Windows HTTPS setup](../docs/connected-care.md) uses a separate
development configuration. The December 7 two-JVM topology requires its own
migration and approval.

## Prepare a release on Ubuntu

Keep `CD_ENABLED` disabled pending operator approval. Keep the SSH host key
verified independently and set `AWS_HOST`, `AWS_SSH_PRIVATE_KEY`, and
`AWS_SSH_KNOWN_HOSTS` in the GitHub production environment. Set
`SMARTCARE_PUBLIC_HOST` to the same DNS name in GitHub and on the host.

1. Select one successful **main push CI run**. Download its
   `smartcare-release-SHA`, `smartcare-runtime-SHA`, and
   `smartcare-runtime-images-SHA` artifacts. Put the WAR bundle, `runtime.json`,
   and image checksum into a protected release directory. Verify
   `sha256sum --check --strict SHA256SUMS` there. Verify the image archive with
   `sha256sum --check --strict runtime-images.sha256` before loading it.
2. Take an operator-controlled backup of MongoDB, the Compose volumes, current
   release and image manifests, and the private TLS and host environment
   files. Use a consistent database backup and validate restoration in a
   separate disposable environment. Protect and restrict backup access.
   Record disk, memory, and CPU headroom and approve a maintenance window
   before a runtime-image change.
3. Prepare the exact source checkout named by `runtime.json` and set
   `SMARTCARE_RUNTIME_ROOT` in the protected host env file. Compare the runtime
   config digest with the manifest before starting containers. Load the
   tested images and apply the image tags Compose expects. The manifest's
   image IDs are Docker image configuration digests.

   ```bash
   bundle=/srv/smartcare/incoming/approved-release
   set -a; . /srv/smartcare/smartcare.env; set +a
   cd "$SMARTCARE_RUNTIME_ROOT"
   (
     cd "$bundle"
     sha256sum --check --strict SHA256SUMS
     sha256sum --check --strict runtime-images.sha256
   )
   export SMARTCARE_RUNTIME_CONFIG_SHA
   SMARTCARE_RUNTIME_CONFIG_SHA=$(python3 deploy/scripts/release-manifest.py config-digest "$bundle" .)
   manifest() {
     python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); print(d["images"][sys.argv[2]])' "$bundle/runtime.json" "$1"
   }
   docker image load -i "$bundle/runtime-images.tar.gz"
   docker image tag "$(manifest wildfly)" smartcare/wildfly-native:42.0.1.Final-jdk25
   docker image tag "$(manifest detector)" smartcare/workers:local
   docker image tag "$(manifest ml-api)" smartcare/workers-ml:local
   docker compose --env-file deploy/versions.env --env-file /srv/smartcare/smartcare.env \
     -f deploy/docker-compose.yml up -d --no-build --force-recreate wildfly mongodb mosquitto detector
   sha=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["commit"])' "$bundle/runtime.json")
   EXPECTED_SHA="$sha" bash deploy/scripts/deploy-release.sh "$bundle"
   ```

   Compose uses the pinned MongoDB and Mosquitto registry digests in
   `versions.env`. The script verifies all required running image IDs, the
   Compose source and configuration digest, and the exact JAR/WAR checksums.
   This release procedure expects the default rule-only stack. The manifest
   records the model tested by CI and leaves activation disabled.
4. Verify both deployments, HSTS and the private listener bindings. Confirm
   that `/srv/smartcare/releases/current` resolves to the selected SHA. The
   activation path probes the public hostname with trusted TLS and requires
   HTTP 200, a healthy JSON body, and HSTS before advancing the pointer.
   The host must be able to resolve and reach that endpoint.

Use the operator-controlled checkpoint instead of starting a one-JVM stack
over a verified two-JVM environment. Database volume migration and privilege
changes require a compatible backup and restore drill. Current code keeps
main's MongoDB account and Web Push collection permissions.

### Rollback

The release script serializes activations and automatically restores the
previous WAR pair on a failed deployment or public check. A first-install
failure withdraws the candidate WARs and keeps the archived bundle for
diagnosis. An exact same-SHA reinstall checks the existing WAR bytes and
health. A different artifact under the same SHA requires a separately
reviewed release decision.

For rollback across runtime versions, restore the previous, verified Compose
checkout, image IDs, and config digest first. Run that version's release
procedure against the previous archived bundle and verify the final SHA,
HTTPS, IAM, storage, and MQTT health. Restore the database only when a
compatible application/configuration rollback cannot be completed. An
application rollback alone does not roll back data, configuration, or images.

### Certificate renewal and DNS

The domain A record maps to the Lightsail address. The PTR may resolve the
same address to an AWS hostname. Undertow is WildFly's HTTP server and Elytron
provides its SSL context. The optional `Server` response header does not
identify the process that owns the HTTPS listener. Confirm that mapping with
the host's published ports, Undertow listener status, and the keystore.

Run `bootstrap-host.sh` only for an approved new host, then prepare the
protected `smartcare.env`, broker accounts, and ACME webroot before startup.
For a production certificate, run `sudo bash deploy/scripts/issue-certificate.sh`
with the authorized Certbot email configured. The hook needs a valid
trust chain and a matching DNS SAN, verifies the generated PKCS#12 before
replacement, and restores the prior keystore on failed reload or verification.
Use the controlled fixture with `bash deploy/tests/certificate-hook.sh`. Check
the host's `certbot.timer` and renewal logs. Use a disposable ACME environment
for renewal rehearsals. Check the public TLS SAN, expiry, and trust chain after
approved production renewal.

### ML activation and resource checks

The baseline release leaves the experimental profile stopped. Before a
separate activation, confirm CPU, memory and disk headroom for the worker
and FastAPI caps, review the model policy, and record the approved version and
manifest digest from its independent approval record. Keep the model
artifact directory protected. Its location, version, and manifest digest
are supplied through `SMARTCARE_ML_MODEL_DIR`, `SMARTCARE_MODEL_VERSION`, and
`SMARTCARE_MODEL_MANIFEST_SHA256`.

```bash
compose_ml=(docker compose --env-file deploy/versions.env --env-file /srv/smartcare/smartcare.env
  -f deploy/docker-compose.yml -f deploy/compose.ml-release.yml --profile ml)
"${compose_ml[@]}" up -d --no-build ml-api ml-consumer
"${compose_ml[@]}" exec -T ml-api python -c 'import urllib.request; print(urllib.request.urlopen("http://127.0.0.1:8001/health/ready", timeout=5).status)'
```

Use authorised synthetic verification accounts in staging before requesting
production activation. For model rollback, restore the previous approved
pins and recreate the private scorer with `up -d --no-deps --force-recreate ml-api`
through the same Compose wrapper. If approval or compatibility is uncertain,
stop `ml-consumer` and `ml-api`. Keep the rule detector running.

## Optional Task 07B backend

Compose forwards `VAPID_PUBLIC_KEY`, `VAPID_PRIVATE_KEY`, `VAPID_SUBJECT` and
`PUSH_ENDPOINT_ALLOWLIST` to the API JVM. Blank keys keep push disabled; existing release smoke
needs no push or production credentials. Keys use unpadded base64url: an uncompressed 65-byte
P-256 public point and a 32-byte private scalar. Deployment supplies a monitored team contact
URI for VAPID_SUBJECT; no address is provided by this repository. Never commit actual keys.

See [ADR-0016](../docs/decisions/ADR-0016-web-push.md) for defaults, failure behavior, limits and
the Task 03 Mongo privilege prerequisite. When Task 03 merges, carry these variables onto the
edge/API JVM only and add the subscription collection grant before running its schema initializer.
The IAM JVM needs neither VAPID keys nor subscription access. The API needs outbound HTTPS to
the configured public push services. Do not enable a browser-facing feature until its frontend
and real-browser checks are complete.

## Owner-only key generation

Production operations belong to the deployment owner. Web Push remains **UNVERIFIED**
until real-device evidence exists. No production operations were performed.

The four optional values in `.env.example` are empty. Blank allowlist configuration uses
the backend provider defaults. The owner prepares the existing environment file, then runs:

```sh
sudo bash deploy/scripts/vapid-keys.sh
```

The default destination is `/srv/smartcare/smartcare.env`. OpenSSL generates the P-256 pair
in the raw base64url format above. The script sets mode 0600 before appending and never
prints either key. Blank template assignments are allowed; any nonempty public **or** private
assignment refuses generation, including a partial pair. It does not source the file or
replace existing keys. The optional file argument is for disposable tests. Ensure its owner
is the intended deployment administrator; keep it out of source control.

Supply `VAPID_SUBJECT` as a monitored team contact URI at deployment. The defaults for an
empty `PUSH_ENDPOINT_ALLOWLIST` are `fcm.googleapis.com`, `updates.push.services.mozilla.com`,
`web.push.apple.com`, and `*.notify.windows.com`. An override is a comma-separated hostname
list. Wildcard matching requires a subdomain boundary. Permit DNS and outbound HTTPS/TCP 443
to those services. Endpoints require HTTPS/default port 443; literals and redirects are
rejected. Normal JDK certificate and hostname validation stays enabled in production.

## Rotation and restart

Browser subscriptions are restricted to the VAPID public key used when subscribing.
Replacing the server pair does not migrate them; delivery can fail until users disable and
re-enable notifications with the new key. Have users disable first where possible, securely
back up the configuration, and let the deployment owner deliberately remove both old key
assignments before regenerating. The script intentionally refuses automatic rotation.
Restart the API through the team's release procedure, have users re-enable and verify delivery.
An old server record may need owner-directed cleanup if it never receives 404/410.
Never put private keys in tickets, PRs, evidence or command transcripts.

The queue holds 1,000 alert IDs in memory: one managed worker, three total attempts and
TTL 3,600 seconds. There is no durable outbox. Pending pushes can be lost on restart or
overflow; the stored alert remains available on the alerts page. Replays do not re-enqueue.

## Integration gates

Task 03 remains unmerged at the 2026-12-07 remote check. Forward the four variables and any
CI test trust only to its API container when integrating. IAM needs neither VAPID keys nor
subscription access. Preserve its `user_directory` projection and add the subscription
schema/CRUD/index grants to `smartcareApi` and its privilege tests before deployment.

Keep the PR draft until Task 07 merges. Rebase unpublished feature history on current main,
adapt the single first-insert hook and rerun affected checks. Never force-push or rewrite
published history: if publication precedes that gate, coordinate a fresh branch and replacement
draft with the team. The team handles the merge.

## Disposable release smoke

`release-smoke` in `.github/workflows/ci.yml` adds `tests/push/compose.yml` only in CI. It
generates temporary VAPID/browser keys and a throwaway certificate under `RUNNER_TEMP`.
Only the CI API runtime mounts a copy of the JDK truststore with that certificate added.
The fake hostname is the sole push allowlist entry. Production Compose has no test trust
override. The fake HTTPS service publishes no host port.

The smoke registers one authenticated patient subscription; an assigned active professional
has none. Raw low-SpO2 readings pass through MQTT, persistence and the real rule detector.
The fixture independently verifies VAPID and aes128gcm, decrypts the request and compares
exact bytes with the actual newly stored alert ID. A quiet-period check rejects duplicates.
Only boolean/count assertions are uploaded; no keys, endpoints, headers or identities.
The workflow removes containers and volumes in its final cleanup.

See [completion evidence](../docs/evidence/2026-12-07-web-push/README.md) and the
[local smoke/demo follow-up](../docs/evidence/2026-12-07-web-push/local-run.md). All release-smoke
assertions passed locally with a cached MongoDB 8.3.17 override after Docker Hub failed to
download pinned 8.0.10. The exact pinned-image run and real-device delivery remain open.
The separate Windows demo uses normal providers and trusted localhost HTTPS; its scoped
Alert/Status/Stop commands are in that follow-up. No hosted run was initiated in this session.

## December 7 staging evidence

The recovered branch used a separate IAM JVM. Its validation and release constraints are recorded in the [December 7 report](../docs/mlops-release-report.md).
