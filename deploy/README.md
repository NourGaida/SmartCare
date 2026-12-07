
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
