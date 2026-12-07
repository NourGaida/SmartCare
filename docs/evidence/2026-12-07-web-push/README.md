# Task 07B completion evidence — 2026-12-07

Latest live check: [Chrome delivery investigation](delivery-investigation.md). An isolated
fresh rule alert reached provider acceptance (HTTP 201 success path, sent +1 and updated
lastSuccessAt). The original alert has no per-alert status record. Chrome receipt/worker/
Windows display remain UNVERIFIED; a separate local display check was requested.

Latest diagnosis: [granted permission and attempt tracing](granted-permission.md).
39 focused / 144 full frontend tests pass. The demo now keeps Enable results visible and
shows stage/error-only details. Actual Edge trace and real delivery remain UNVERIFIED.

Latest UI follow-up: [notification control diagnosis and fix](notification-controls.md).
33 focused / 138 full frontend tests pass; the fixed API WAR serves both PWAs in the
existing demo. Edge's saved permission and actual notification delivery remain UNVERIFIED.

Latest follow-up: [local full smoke and interactive demo](local-run.md). All release-smoke
assertions passed locally with a documented cached MongoDB version override; the exact
pinned-image run and real-browser delivery remain UNVERIFIED. Earlier results below are
the previous completion checkpoint.

**Web Push: UNVERIFIED pending real devices.** Branch `feat/web-push`, HEAD/main
`2c84e14538265a3808d5cf7293771ae1b500925c`. No commit, push, PR publication, merge or
production operation was performed. Existing uncommitted feature work was preserved.

## Local results

Commands ran sequentially in the main checkout. JDK 25, Maven 3.10.1 and Node were used.
Logs under ignored `target/web-push/` are local only; do not upload runtime fixtures.

| Command / check | Actual result |
| --- | --- |
| `mvn --batch-mode --no-transfer-progress -f middleware/pom.xml verify` with JDK 25, `MONGODB_URI=mongodb://localhost:27017`, `MQTT_BROKER_URL=tcp://localhost:1883` | BUILD SUCCESS, 53.029 s. Core 18, IAM 15, API 101 total: 133 passed, 1 existing MQTT integration skipped. Both WARs rebuilt. Log: `target/web-push/completion-java.log`. |
| Mongo-dependent Java classes | Several abort before any test because local Mongo is absent (reported as 0 tests). Their ownership/quota/audit/first-upsert integration coverage is UNVERIFIED locally. CI starts Mongo and the push test helper fails unavailable Mongo when CI=true. A successful local verify does not establish those checks. |
| `node --test --test-concurrency=1 (Get-ChildItem -LiteralPath 'frontends\tests' -Filter '*.test.mjs').FullName` | 129 passed, 0 failed/skipped, 1926.9562 ms. Log: `target/web-push/completion-frontend.log`. |
| `node --test --test-concurrency=1 deploy/tests/push/contracts.test.mjs deploy/tests/push/fake-push.test.mjs deploy/tests/push/vapid-keys.test.mjs` | Final rerun: 8 passed, 0 failed/skipped, 7804.7907 ms. Includes independent RFC 8291 vector, VAPID signature, real local HTTPS/default distrust/explicit certificate trust, decryption, derived Topic and duplicate rejection, full/partial key refusal and output privacy. Log: `target/web-push/deployment-push-tests.log`. |
| `wsl -d Ubuntu-22.04 -- python3 '/mnt/c/projet cot/SmartCare/deploy/tests/push/test_vapid_permissions.py'` | 1 passed, 0.148 s. Native Linux temporary file: actual mode 0600, valid generated lengths, full/partial refusal and no key output. Windows Node tests cannot establish POSIX permissions by themselves. |
| Git Bash `bash -n` on `vapid-keys.sh`, `prepare-ci.sh`, `release-smoke.sh` | Passed. Local ShellCheck unavailable; its CI gate has NOT RUN. |
| Python/PyYAML parsing workflow and production/CI Compose | Passed. Merged CI Compose JSON checked with dummy values; fixture source resolves to the real file, trust override belongs to API runtime. No containers started. |
| `docker --config target/web-push/docker-config manifest inspect node:22.17.0-bookworm-slim` | Public registry returned a valid OCI image index; tag exists. No image build or stack started. |
| `node deploy/tests/push/secret-check.mjs` and `git diff --check` | Passed at final review (391 text files before the final git-state capture). Targeted scan includes tracked and untracked nonignored text; it reports paths/reasons only. Not a comprehensive secret-scanner certification. |

## Full stack and hosted CI

`docker info` failed because the local Docker Desktop Linux engine pipe is absent. Full
release-smoke was **NOT RUN locally**. It is wired into the existing hosted workflow, but
**no hosted run exists for this unpublished change**. Real detector → Mongo alert → Java
HTTPS → independent Node receiver is therefore UNVERIFIED as an integrated stack.

The prepared CI smoke signs in a synthetic patient owning sc-ci-001, assigns an active
professional with no subscription, registers ONE patient subscription with CSRF and publishes
out-of-range raw readings. It compares decrypted bytes with the actual Mongo alert UUID and
requires exactly one HTTPS request, VAPID, aes128gcm, TTL 3600 and high urgency. CI uploads
only `assertion.json` booleans/counts. Certificate/private fixtures stay under RUNNER_TEMP;
the truststore override is CI API-only. Normal production TLS is unchanged.

## Review and remaining gates

The remote check found main `2c84e14`, Task 03 at `026de74` (eight unmerged commits), no
published Task 07 alert-lifecycle branch, and no published `feat/web-push`. ADR-0016 is the
next free number on that main; recheck at PR publication. Task 03 needs the subscription
collection privilege and directory-view integration. Task 07 must merge before this draft
becomes ready, followed by rebase/hook adaptation/affected checks. Never force-push or rewrite
published history; coordinate a fresh branch if an already-published draft needs rebasing.

The original December 5 handoff appendix was not available in the checkout or supplied
conversation. The requested `docs/prompts/2026-12-web-push.md` was not invented. The three
actual implementation requests are archived separately. Ask the handoff owner for the original.

The deployment owner must supply the monitored VAPID contact, run production key/configuration
and rotation operations, review outbound HTTPS/DNS, and arrange safe nonproduction device
tests. Physical-device evidence follows the [checklist](device-checklist.md). No personal data,
credentials, subscription endpoints, auth keys or raw headers belong in this directory.

`git worktree list` still shows the pre-existing detached `SmartCare-https-test` and
`SmartCare-main-docs` worktrees. Neither was modified or removed; all feature work used the
main checkout. The feature diff was reviewed for secrets, capability endpoints and scope.

## Files changed in the completion step

- Deployment: `deploy/scripts/vapid-keys.sh`, `deploy/.env.example`, `deploy/docker-compose.yml`,
  `deploy/README.md`.
- CI fixture and tests: `.github/workflows/ci.yml`, `deploy/tests/push/compose.yml`,
  `prepare-ci.sh`, `release-smoke.sh`, `fake-push.mjs`, `fake-push.test.mjs`,
  `vapid-keys.test.mjs`, `test_vapid_permissions.py`, `contracts.test.mjs`, `secret-check.mjs`.
- Backend adjustment: `middleware/api/src/main/java/com/smartcare/api/push/PushConfig.java`
  and its test, to treat an empty optional allowlist as the agreed provider defaults.
- Documentation: API contract, user manual Notifications, deploy README, changelog,
  implementation status, roadmap/index/root README/attribution, ADR-0016, current prompt,
  this evidence/checklist and local draft PR. Earlier backend/frontend files are retained.
- [Final git output](git-state.txt) includes all modified paths and untracked feature directories.
