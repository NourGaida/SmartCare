# TASK 07B: SmartCare, Web Push notifications

 ## 0. Context
 Start from an up-to-date `main` on a new branch `feat/web-push`. Task 07
 (alert lifecycle and
 live updates) may not be merged yet: build against the current code, keep the
 pull request in
 DRAFT, and rebase on `main` once Task 07 is merged.

 Today there is no push code anywhere. Verify these facts before relying on
 them:
 - The detector publishes `SUSTAINED_ANOMALY_CONFIRMED` and `ANOMALY_RESOLVED`
 on
      `smartcare/v1/detection/events`. `DetectionEventHandler` (API WAR) receives
 them on the MQTT
   callback thread and calls `AlertRepository.confirm()`, an upsert keyed on
 the event ID.
 - `CareRepository.isAssigned()` and the `assignments` collection (index

`ix_assignment_patient`)
  say which professionals are assigned to a patient. A patient's `userId` is
their `patientId`.
- `SecurityFilter` authenticates through the IAM and enforces `X-CSRF-Token`
on writes.
  `@Audited` and `AuditTrail.require()` audit actions (Task 04, ADR-0015).
- `SchemaInitializer` creates collections and indexes. Settings are read with
`System.getenv`
  and passed to the `smartcare-wildfly` container from
`/srv/smartcare/smartcare.env`.
- PWAs: `frontends/frontoffice/` and `frontends/backoffice/`, each with its
own `sw.js` (cache
  only), both using the session panel in `frontends/shared/server-
portal.mjs`. The CSP in
  `deploy/wildfly/smartcare-native.cli` is `connect-src 'self'; worker-src
'self'`.
- The scope makes Web Push optional (section 2.4) and forbids patient-facing
ML notifications.


## 1. Ground rules
- Follow `CLAUDE.md`: no git worktrees, no subagents, one heavy command at a
time.
- Never push to `main`, never force-push, never merge a pull request: the
team merges.
- Never print, log or commit a secret, a VAPID private key, a subscription's
`p256dh` or `auth`,
  or a push endpoint. CI uses throwaway keys generated inside the job.
- Production server: you do not touch it. The VAPID keys are generated there
later by the
  deployment owner with the script you write.
- Stop at the end of each phase and wait for my "continue".

## 2. PHASE A: Audit and decisions (read-only)
1. Check every fact in section 0 against the code and report any difference.
2. Ask me these decisions, showing the default in brackets:
   - how to encrypt and sign: [JDK only: ECDH P-256, HKDF-SHA256, AES-128-
GCM,
     `SHA256withECDSAinP1363Format`, `java.net.http.HttpClient`], or
`zerodep-web-push-java`
       after checking its maintenance; not `nl.martijndwars:web-push`
(BouncyCastle);
   - `VAPID_SUBJECT`: [a `mailto:` address of the team; ask me for it];
   - who is notified: [the patient and the professionals assigned to them];
   - notify on resolution: [no];
   - queue and retries: [1,000 alerts, one worker, 3 attempts with backoff,
TTL 3600];

   - pushes lost on restart: [accepted and documented].
3. Propose the plan with the files to create and change. Then STOP.

## 3. PHASE B: Back end (API WAR, package `com.smartcare.api.push`)
1. `PushConfig`: `VAPID_PUBLIC_KEY`, `VAPID_PRIVATE_KEY`, `VAPID_SUBJECT`,
   `PUSH_ENDPOINT_ALLOWLIST`. If a key is missing, push is disabled: routes
answer 404, nothing
   is queued.
2. `PushSubscriptionRepository`: collection `push_subscriptions` (`userId`,
`endpoint`,
   `p256dh`, `auth`, `createdAt`, `lastSuccessAt`, short `userAgent`),
created in
   `SchemaInitializer` with a unique index on `endpoint` and an index on
`userId`.
3. `PushResource`, session required:
   - `GET /push/public-key`;
   - `POST /me/push-subscriptions`: identity from the session only; the same
endpoint again is
        updated and given to the current user; at most 10 per user; the endpoint
must be an
     `https` URL whose host matches the allowlist (default:
`fcm.googleapis.com`,
        `updates.push.services.mozilla.com`, `web.push.apple.com`,
`*.notify.windows.com`); no IP
     literals; 400 otherwise;
   - `GET /me/push-subscriptions`: own list, without `p256dh` and `auth`;
   - `DELETE /me/push-subscriptions/{id}`: own subscriptions only, 404
otherwise;
   - audit `push.subscribe` and `push.unsubscribe` with the subscription ID
only.
4. `AlertRepository.confirm()` returns `true` only when the upsert inserted a
new alert. In
   `DetectionEventHandler`, only for `SUSTAINED_ANOMALY_CONFIRMED` and only
when it returns
   `true`, call `pushDispatcher.enqueue(alertId)`. This is the only change to
alert code.
5. `PushDispatcher`: a bounded queue drained by one worker from WildFly's
   `ManagedExecutorService`. `enqueue` never blocks; a full queue drops the
item and counts
   `push_dropped`. The worker loads the alert, computes recipients at send
time (the patient and
   the professionals assigned now, active accounts only; add
   `CareRepository.assignedProfessionals(patientId)`), and sends one message
per subscription.
   Payload: exactly `{"alertId":"<id>"}`. Headers: `TTL: 3600`, `Urgency:
high`, a `Topic`

   derived from the alert ID. 201: set `lastSuccessAt`, count `push_sent`.
404 or 410: delete
   the subscription, count `push_expired`. 429 or 5xx: retry with backoff,
honour
   `Retry-After`, then count `push_failed`. No redirects followed.
6. Expose the four counters next to the ingestion counters, behind `ADMIN`.
7. Tests: subscriptions only for the session user; a patient cannot subscribe
another user;
   the allowlist refuses internal addresses and unknown hosts; professionals
receive pushes only
   for assigned patients and unassignment stops them; ML predictions,
resolutions and replays
   queue nothing; 410 deletes the subscription; 429 is retried; a full queue
never blocks the
   handler; the payload bytes contain only `alertId`; no key or endpoint in
logs or audit
   events; if JDK-only, the RFC 8291 Appendix A test vector byte for byte.


## 4. PHASE C: Front end (both PWAs)
1. `frontends/shared/push.mjs`: `state()` returns `unsupported`, `blocked`,
`off` or `on`;
   `enable()` runs only from a click: permission, public key,
`pushManager.subscribe` with
   `userVisibleOnly: true`, then POST with the CSRF header; `disable()`
DELETEs, then
   unsubscribes in the browser.
2. A switch in the session panel of `frontends/shared/server-portal.mjs`,
next to Sign out,
   showing the state. On iPhone and iPad outside an installed app, explain
that notifications
   need the app added to the home screen. Sign out calls `disable()` first.
3. Both `sw.js`: a `push` listener showing "SmartCare: a new alert needs your
attention." with
   the alert ID as `tag`; a `notificationclick` listener that focuses an open
window of the app
   or opens its alerts page. Add `push.mjs` to each `STATIC` list and bump
the cache name.
4. `frontends/tests/push.test.mjs`: the four states, no permission request
without a click,
   the CSRF header, the fixed notification text and the click target, with
mocks.


## 5. PHASE D: Deployment and CI
1. `deploy/scripts/vapid-keys.sh`: generates a P-256 key pair with `openssl`
on the server,
   appends `VAPID_PUBLIC_KEY` and `VAPID_PRIVATE_KEY` (base64url) to

   `/srv/smartcare/smartcare.env`, keeps mode 0600, prints neither key, and
refuses to run if
   keys already exist (new keys invalidate every subscription).
2. `deploy/.env.example` (empty values) and the `smartcare-wildfly`
environment in
   `deploy/docker-compose.yml`, all optional. If Task 03 is merged, only the
API's WildFly gets
   them.
3. CI `release-smoke`: a small fake push service container that records
requests, over HTTPS
   with a throwaway certificate trusted only by the CI API container (no
switch that disables
   TLS checks in production code); throwaway VAPID keys; the allowlist set to
the fake host;
   `mongosh` seed of a patient owning `sc-ci-001` and an assigned
professional; a subscription
   posted through the API with a key pair generated in the job; out-of-range
readings from
   `sc-ci-001` until the detector opens an alert. Assert exactly one request
arrived, with a
   VAPID `Authorization` header and `Content-Encoding: aes128gcm`, that
decrypts to only
   `{"alertId":"<the new alert>"}`.


## 6. PHASE E: Docs and pull request
- ADR with the next free number at PR time: the sending choice, the payload
rule, the
  allowlist, the in-memory queue and its trade-off.
- `docs/api/contract.md` (four routes), a "Notifications" section in the user
manual,
  `deploy/README.md` (key generation, rotation, outbound HTTPS to push
services, no inbound
  port), `docs/implementation-status.md` (push `UNVERIFIED` until the manual
check),
  `docs/CHANGELOG.md`.
- Store this prompt verbatim as `docs/prompts/2026-12-web-push.md`.
- Open a DRAFT pull request. Mark it ready only after Task 07 is merged and
you have rebased.

## 7. Acceptance criteria
- [ ] One notification per new rule alert per subscription of the patient and
assigned
      professionals; nothing for ML predictions, resolutions or replays.
- [ ] The payload test passes; no health data anywhere in a push.
- [ ] Unassignment stops pushes; 404 and 410 delete subscriptions.
- [ ] The MQTT handler never waits for a push.

- [ ] Both PWAs: the switch, permission only after a click, sign out
unsubscribes, the click
      opens the alerts page.
- [ ] CI green, including the `release-smoke` push check.
- [ ] No secret, key or endpoint in the repository, logs or audit trail.
- [ ] Docs updated; `git worktree list` shows only the main checkout.

## 8. Output format
After each phase, reply with: (1) files changed, (2) commands run and their
results,
(3) assumptions, (4) anything I must do by hand. Then wait for my "continue".
