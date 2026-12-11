# SmartCare two-JVM release runbook

The deployment baseline supplied for `smartcare-health.me` is commit `026de742c6d67956280b1a1029e17454ee505b06` in `/home/ubuntu/SmartCare-two-jvms`. WildFly 42.0.1.Final on JDK 25 runs one Edge/API JVM and one IAM JVM. Undertow and Elytron serve native HTTPS on the edge. The handover records a Let's Encrypt certificate, SSL Labs A+, TLS 1.2/1.3 with X25519MLKEM768, forward secrecy, year-long HSTS, HTTPS redirects, CSP, DNSSEC and CAA restricted to Let's Encrypt with wildcard issuance prohibited. This evidence applies to the deployed baseline. The integration branch requires its own acceptance results.

MongoDB 8, Mosquitto, WildFly management and IAM introspection use private interfaces. MongoDB accounts and service-token files are scoped to each JVM. The broker binds to host loopback, with per-identity ACLs. The rule detector runs in the default stack. The `ml` and `monitoring` profiles require staging and resource approval.

## Stage and verify a release

Use the `smartcare-release-SHA` artifact from the exact successful CI run. Check the PR review, full CI, vulnerability reports and native release-smoke result first. Run first on an isolated host configured like production. On the production host, schedule this procedure with the operator after approval.

```bash
data=/srv/smartcare
checkout=/home/ubuntu/SmartCare-two-jvms
sha="${SMARTCARE_RELEASE_SHA:?export the reviewed full commit SHA}"
bundle=/home/ubuntu/releases/smartcare-release-$sha
cd "$checkout"
test "$(cat "$data/stack-layout")" = two-jvm
(cd "$bundle" && sha256sum -c SHA256SUMS)
test "$(jq -r .commit "$bundle/release.json")" = "$sha"
old_api=$(basename "$(readlink -f "$data/releases/current-api")")
old_iam=$(basename "$(readlink -f "$data/releases/current-iam")")
old_pair=$(basename "$(readlink -f "$data/releases/current")")
printf '%s\n' "rollback: pair=$old_pair api=$old_api iam=$old_iam"
docker stats --no-stream smartcare-wildfly smartcare-wildfly-iam smartcare-mongodb smartcare-mosquitto smartcare-detector
```

Create a protected backup directory on approved encrypted storage. The MongoDB data and certificate backup are sensitive. The example captures the active database and release pointers without replacing volumes. Use the deployment's consistent backup procedure or an approved maintenance window when a point-in-time cross-collection snapshot is required.

```bash
umask 077
backup="/home/ubuntu/backups/smartcare-$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -p "$backup"
docker exec smartcare-mongodb sh -c 'exec mongodump --archive --gzip --authenticationDatabase admin --username "$MONGO_INITDB_ROOT_USERNAME" --password "$MONGO_INITDB_ROOT_PASSWORD" --db smartcare' > "$backup/mongo.archive.gz"
gzip -t "$backup/mongo.archive.gz"
sudo tar -czf "$backup/host-state.tar.gz" -C / srv/smartcare/tls srv/smartcare/secrets srv/smartcare/smartcare.env etc/letsencrypt
sudo chmod 0600 "$backup/host-state.tar.gz"
printf '%s\n' "$old_pair" "$old_api" "$old_iam" > "$backup/releases.txt"
(cd "$backup" && sudo sha256sum mongo.archive.gz host-state.tar.gz releases.txt > SHA256SUMS)
```

The integration requires the existing API role's index and update permissions on `measurements`. Its new partial index contains only pending notifications. Existing records without the marker remain valid. The WAR script validates the bundle, verifies the endpoints and restores compatible prior WARs on failure.

```bash
test "$(id -un)" = ubuntu
SMARTCARE_DATA_DIR="$data" SMARTCARE_PUBLIC_HOST=smartcare-health.me EXPECTED_SHA="$sha" \
  "$checkout/deploy/scripts/deploy-release.sh" "$bundle"
"$checkout/deploy/scripts/verify-public.sh" smartcare-health.me
docker stats --no-stream smartcare-wildfly smartcare-wildfly-iam smartcare-mongodb smartcare-mosquitto smartcare-detector
```

Use the CI-backed, versioned deployment checkout when applying approved Compose or worker-image changes. Render Compose against the existing secret file using `config --quiet`. Re-creating the Edge/API container to install new Compose environment/network settings can briefly interrupt ingress. Approve and stage that step separately from WAR installation. Keep the existing volume names, TLS directory and plaintext-to-HTTPS redirects.

```bash
# Review the new tracked deployment definition in a separate checkout at the CI SHA.
release_checkout=/home/ubuntu/releases/source-$sha
git clone --no-checkout https://github.com/NourGaida/SmartCare.git "$release_checkout"
git -C "$release_checkout" checkout --detach "$sha"
compose=(docker compose --env-file "$release_checkout/deploy/versions.env" \
  --env-file "$data/smartcare.env" -f "$release_checkout/deploy/docker-compose.yml")
"${compose[@]}" config --quiet
# When approved, roll out the new Edge/API environment and independently rebuild the rule worker.
"${compose[@]}" up -d --no-deps --build --wait wildfly detector
```

## Certificate renewal

The versioned issuance script registers an executable hook through `/usr/bin/env` so Certbot can parse the command. The installer compares the served fingerprint and restores the previous keystore on a failed reload or verification. Verify the configured lineage and dry-run in staging after changing a registered hook. The handover records a successful production dry-run with the corrected hook.

```bash
sudo certbot renew --dry-run --run-deploy-hooks
```

## Rollback

The release installer preserves SHA-addressed bundles and points `releases/current-api` and `releases/current-iam` to the verified versions. Reinstall the previous verified pair to roll back the application. If API and IAM previously ran different compatible releases, use the saved component SHAs and verify the contract version before restoring them individually with `--only`. Separately restore the approved prior Compose definition if its environment changed. Preserve live data and the two-JVM layout.

```bash
SMARTCARE_DATA_DIR="$data" SMARTCARE_PUBLIC_HOST=smartcare-health.me EXPECTED_SHA="$old_pair" \
  "$checkout/deploy/scripts/deploy-release.sh" "$data/releases/$old_pair"
"$checkout/deploy/scripts/verify-public.sh" smartcare-health.me
```

## ML activation and resource checks

The rule-only limits total 2,560 MiB. The ML profile adds 768 MiB, leaving about 768 MiB on a 4 GiB host before workloads exceed the published caps. Measure idle and p95 memory, swap, CPU and API latency under concurrent ingestion and portal traffic on an equivalent staging host. Test failure and rollback, including outbox backlog drain and ML reconnect pressure. Use a larger instance or a privately connected off-host worker if the measured workload cannot keep safe headroom. Training and MLflow run off-host.

On approved staging, an operator exports an explicit validated registry version and stores its bundle in a new, read-only release directory. Export the directory, version and manifest SHA as `SMARTCARE_ML_MODEL_DIR`, `SMARTCARE_MODEL_VERSION` and `SMARTCARE_MODEL_MANIFEST_SHA256`. Keep an authenticated record of the previous pins.

```bash
compose_ml=("${compose[@]}" -f "$release_checkout/deploy/compose.ml-release.yml" --profile ml)
"${compose_ml[@]}" config --quiet
"${compose_ml[@]}" up -d --build --wait ml-api ml-consumer
docker exec smartcare-ml-api python -c 'import urllib.request as u; print(u.urlopen("http://127.0.0.1:8001/health/ready", timeout=3).read().decode())'
"${compose_ml[@]}" stats --no-stream
```

To revert just the model, restore the previous three pins, then recreate only the inference API with `"${compose_ml[@]}" up -d --no-deps --force-recreate --wait ml-api`. The worker will retry against the private inference endpoint. To suspend scoring, stop `ml-consumer` and `ml-api`. Use [the MLOps runbook](../docs/iot/mlops.md) for registry approval, benchmark evidence and monitoring.

## Web Push operations

The main baseline described by this checkpoint uses one WildFly JVM. This branch's
two-JVM release runbook above is the integration target; Web Push belongs on its API JVM.

## Optional Task 07B backend

Compose forwards `VAPID_PUBLIC_KEY`, `VAPID_PRIVATE_KEY`, `VAPID_SUBJECT` and
`PUSH_ENDPOINT_ALLOWLIST` to the API JVM. Blank keys keep push disabled; existing release smoke
needs no push or production credentials. Keys use unpadded base64url: an uncompressed 65-byte
P-256 public point and a 32-byte private scalar. Deployment supplies a monitored team contact
URI for VAPID_SUBJECT; no address is provided by this repository. Never commit actual keys.

See [ADR-0016](../docs/decisions/ADR-0016-web-push.md) for defaults, failure behavior and limits.
On the two-JVM integration, carry these variables onto the edge/API JVM only; its `smartcareApi`
role includes the subscription collection grant required by the schema initializer. The IAM JVM
needs neither VAPID keys nor subscription access. The API needs outbound HTTPS to the configured
public push services. Do not enable a browser-facing feature until its frontend and real-browser
checks are complete.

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

## Integration gates (checkpoint recorded 2026-12-07)

Task 03 was unmerged at the 2026-12-07 remote check; it has since been integrated into the
two-JVM branch above. Keep the four variables and any CI test trust only on the API container.
IAM needs neither VAPID keys nor subscription access. Preserve the `user_directory` projection
and ensure the subscription schema/CRUD/index grants are present for `smartcareApi` before
deployment.

Task 07B has since merged into main in PR #23. Its original integration note was to adapt the
single first-insert hook and rerun affected checks without rewriting published history.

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
