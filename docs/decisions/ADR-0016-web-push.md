# ADR-0016: Optional Web Push in the API WAR

Date: 2026-12-07. Status: implemented on `feat/web-push`, based on main `2c84e14`;
Web Push delivery remains **UNVERIFIED** pending real-device evidence.
0016 is the next free ADR number on fetched main at this checkpoint. Recheck at PR publication.

## Decision

Keep all new push code in `com.smartcare.api.push`. No runtime dependency is added.
JDK P-256 ECDH, HMAC-SHA256 and AES-GCM implement [RFC 8291](https://www.rfc-editor.org/rfc/rfc8291#appendix-A).
JDK ES256 in P1363 form signs [RFC 8292](https://www.rfc-editor.org/rfc/rfc8292) VAPID tokens.
Use a fresh encryption key pair and 16-byte salt for each attempt; signing keys are separate.
The Appendix A inputs, every intermediate result, header and ciphertext are checked byte for byte.

Missing either VAPID key disables every push route for authenticated callers (404), offers return
false, and no worker starts. Authentication and CSRF still apply before the resource runs.
Invalid keys, a mismatched key pair, missing/invalid contact, or invalid allowlist also disable
push with a generic warning. Ingestion does not depend on push being enabled.
`VAPID_SUBJECT` has no default: deployment supplies a monitored team contact URI.

Only the true Mongo upsert result for a first confirmed rule alert calls the queue. The queue
contains at most 1,000 alert IDs, and `offer` never waits for capacity. Overflow increments
`push_dropped`. One long-running task in WildFly's `DefaultManagedExecutorService` consumes
the queue; shutdown cancels that task without shutting down the container-owned executor.
No recipient query, encryption, HTTP call or retry runs on the MQTT callback.

The worker loads the stored alert and current active patient and assigned active professionals.
It snapshots their subscriptions and rechecks membership, account status and subscription owner
before every attempt. Unassignment, deactivation, unsubscribe or transfer suppresses subsequent
sends. An inactive/missing patient suppresses the whole alert. ADMIN is not a clinical recipient.
The encrypted UTF-8 plaintext is exactly `{"alertId":"<event UUID>"}`. No values or identities
are included. Resolution, acknowledgement and shadow ML predictions do not enqueue.

Requests carry TTL 3600, Urgency high and the UUID's 32 hexadecimal digits as a valid Topic.
201 counts `push_sent` and conditionally updates lastSuccessAt. 404/410 audits `push.unsubscribe`
and deletes only the same owner/credentials, then counts `push_expired`. A concurrent renewal
or transfer cannot be removed by an old response. 429/5xx and IO failures get at most three
total attempts with 1 s / 2 s backoff and Retry-After (seconds or HTTP date) as a minimum.
Retries are bounded by one hour from dispatch; a Retry-After beyond that ends delivery as failed.
Other responses, including redirects, are terminal. HTTP redirects and proxies are disabled;
connect/request timeouts are 10/20 seconds. Terminal dispatch/delivery errors count `push_failed`.
Counters are process-local, available only through the existing ADMIN ingestion route.

## Storage, security and audit

`SchemaInitializer` creates `push_subscriptions`, its validator, unique `endpoint` index and
`userId` index. `_id` is an opaque UUID; lastSuccessAt is nullable. User-Agent is printable
ASCII capped at 160 characters, stored but not returned. Lists return IDs/timestamps only.
An endpoint is canonicalized to lowercase HTTPS host, default port and original path/query.
Only port 443/default and configured exact or wildcard-domain hosts are accepted. IP literals,
credentials, fragments, trailing-dot/encoded hosts and unknown hosts are rejected without DNS.
The default wildcard requires a dot boundary and excludes the bare notify.windows.com host.

Identity comes solely from the verified IAM session. All accounts may manage their own push
subscriptions. Re-registering transfers the endpoint to the caller and resets metadata on
transfer. A single API JVM lock covers cap checks, endpoint reassignment and writes, enforcing
10 subscriptions per user even under simultaneous requests. A future multi-replica API needs
a database-wide quota mechanism before scaling. This deployment has one API JVM.

Every subscribe/unsubscribe mutation requires a synchronous write-ahead audit with action
`push.subscribe`/`push.unsubscribe` and target subscription ID only. Audit failure prevents
mutation. Failures/refusals are recorded by the existing response filter without request bodies
or raw path IDs. Endpoints and subscription encryption/authentication material are never returned,
logged by push code or included in audit events. Stored credentials remain sensitive database data.

## Consequences and dependencies

The volatile queue is best-effort: restart, overflow, a crash after insert but before offer,
or database failure during dispatch can lose a notification. Replays do not recover offers.
The Mongo alert is authoritative; push failure does not roll back alert persistence. A lost HTTP
response can cause retransmission; Topic helps replace pending notifications for the same alert.

Task 03 is not merged. Its `CareRepository` constructor changes from `users` to `user_directory`,
whose userId/role/active/displayName projection already supports these recipient queries. Preserve
that constructor change when integrating. Add `push_subscriptions` to Task 03's `smartcareApi`
Mongo role (find/insert/update/remove/createCollection/collMod/createIndex/dropIndex/listIndexes)
and privilege tests before deploying the combined changes. IAM needs no new collection grant.
Without that grant schema initialization can fail, so it is a deployment prerequisite even when
push is disabled. Do not widen API access to users or sessions.

Task 07 will also edit the alert handler/repository, schema, and authorization matrix. Preserve
the `confirm` insertion result and the one nonblocking offer after durable insertion. Episode
rules, manual resolution, evidence and the live channel remain Task 07's responsibility.

## Frontend follow-up (2026-12-07)

The shared `frontends/shared/push.mjs` controller distinguishes unsupported, blocked, off and
on. On means both a browser subscription and an API-confirmed ID in the current user's list;
notification permission alone is insufficient. Permission is requested synchronously from the
switch's explicit click, before network awaits. Failed registration rolls back the browser
subscription and never checks the switch on. The existing same-origin/no-store API helper
now supports CSRF-protected DELETE as well as POST.

A narrow storage exception retains just the opaque subscription ID, keyed by PWA scope in
localStorage. Endpoints, encryption material, user IDs, CSRF/session values and clinical data
are excluded. With unavailable storage, the ID lasts only in memory. A restored browser
subscription without a matching current-account ID is unsubscribed and shown off; enabling
again obtains a fresh confirmed binding. This avoids silently inheriting another account's
subscription on a shared device. The existing no-storage guard remains for every other module,
and runtime tests assert the exact stored ID-only value.

Shared session/desktop/mobile controls use a button with role=switch, aria-checked, an accessible
name and a described status message. Blocked permission and unavailable push are explained.
iPhone/iPad users outside an installed Home Screen app get installation guidance before any
permission request. Controls share state and are disposed with the authenticated workspace.

Sign out waits for an in-flight enable, deletes the known server ID with CSRF, unsubscribes
the browser, closes this app's displayed notifications, then calls IAM logout. A server 404
or already-missing browser subscription is harmless. Cleanup failure attempts browser revocation
but preserves the ID and/or authenticated session as needed for a retry. Browsers with service
workers but no PushManager can still sign out normally. A disposed session cannot persist a
late registration response or update a new account's controls.

The patient already had `#alerts`. Staff previously had only `#patient/{id}` alert details;
the ID-only push payload cannot select a patient. The follow-up adds a real professional
`#alerts` page over the existing current assignments and patient-scoped alert endpoints, with
links to each patient's details/acknowledgement. It polls through the existing helper, removes
patients when assignments change, and preserves role checks and login. An alerts deep link is
restored after reauthentication; explicit sign-out clears that pending destination.

Both service workers display exactly `SmartCare: a new alert needs your attention.` and tag
the notification with its alertId. Click navigation is constructed from the worker's own scope,
never from payload URLs: `/smartcare/frontends/frontoffice/#alerts` or
`/smartcare/frontends/backoffice/#alerts` in the WAR layout, and `/#alerts` on the app's own
origin in a root-hosted layout. Only a matching same-origin PWA window is navigated/focused;
otherwise a new window opens. API/session data remains outside static caches. The cache names
advance to patient v11 and supervision v10 and both allowlists include push.mjs.

Node mocks verify the controller, shared portal ordering, staff route and both worker handlers.
Real-browser layouts, installed iOS permission UX, managed runtime delivery and deployment
remain UNVERIFIED. The backend evidence records its earlier checkpoint separately.

## Deployment and verification follow-up

The owner-only OpenSSL script appends a pair to the existing environment file with mode
0600 and refuses any existing full or partial pair. No key is printed. Rotation is explicit:
old browser subscriptions are restricted to the previous application-server public key and
must be disabled/re-enabled for the new pair. Replacing environment values alone is insufficient.
The subject is a monitored team contact supplied at deployment, never an invented default.
Blank allowlist configuration selects provider defaults. Outbound HTTPS/443 requires DNS,
certificate and hostname validation; redirects remain disabled.

Release smoke adds a disposable fake HTTPS provider, fresh VAPID/browser keys and a fresh
TLS certificate. Only the CI API container trusts the additional certificate through a
copied truststore. Production trust is unchanged. Exactly one patient subscription receives
a real detector alert; the assigned professional has no subscription. Independent Node crypto
verifies VAPID and decrypts exact UUID-only bytes against the new Mongo alert ID. Hosted
execution is UNVERIFIED. Local HTTPS/crypto fixture tests passed and do not establish
public-provider/device delivery.
