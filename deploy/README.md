# Deployment notes

The current main baseline deploys IAM and API WARs in one WildFly JVM using
`deploy/docker-compose.yml`. Task 03's separate-JVM deployment is unmerged.
Do not treat this note as evidence of a production deployment.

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
