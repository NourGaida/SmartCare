# Chrome delivery investigation — 2026-12-07

The user reported no Windows notification for an existing synthetic alert after Chrome
showed Notifications: on. The original UUID remains in the private local diagnostic files
and the received prompt; no subscription endpoint, key or authorization header is recorded
in this evidence. Branch remains `feat/web-push` at `a519f0d` plus preserved local changes.

## Original alert: direct evidence

- The stored record exists, source rule-detector, and belongs to the demo's only PATIENT
  account, matching the seeded synthetic patient. That patient is active.
- One currently eligible subscription belongs to that patient. Its stored User-Agent
  identifies Chrome. It was created at 22:13:37.033 Africa/Lagos, before the confirming
  measurement was received at 22:20:49.878. Logical confirmedAt is 22:19:41.110 because
  the demo trigger uses past acquisition timestamps. Neither field is an alert insertion log.
- One active professional is currently assigned; that professional has no subscription.
  There has been one subscribe audit event and no unsubscribe event in this demo database.
  This supports continuous eligibility, but current account/assignment queries are not a
  historical recipient snapshot for an earlier worker attempt.
- Original baseline counters: push_sent 2, push_failed 0, push_expired 0, push_dropped 0.
  These are cumulative for the current API instance, not keyed by alert.
- The subscription's baseline lastSuccessAt was 22:24:54.544, closely following a later
  alert's confirming measurement at 22:24:54.127. It retains only the latest success, so
  it does not prove a response for the original UUID.
- There are two stored rule alerts after the sole registration; sent=2 is consistent with
  acceptance of both. This is circumstantial correlation, not a per-alert HTTP record.
- Filtered API and detector logs contain no original-UUID match, and no disabled-push
  configuration warning was found. PushService deliberately logs neither provider status
  nor per-alert attempts. The absence of log matches does not establish absence of delivery.

All displayed times above and below use Africa/Lagos (UTC+1); Mongo stores UTC.

## Protected counters and temporary access

Automatic approval review initially rejected creation/elevation of a diagnostic account.
The user explicitly approved a temporary synthetic ADMIN account in sc07b-demo, followed
by disabling it. Only that new account was promoted; existing patient/professional accounts
were not changed. Its private credentials stayed in the protected OS temporary demo
directory. Counter reads used the normal authenticated ADMIN endpoint, with logout after
each snapshot. The diagnostic account was disabled after the reads; this was verified.

## One controlled retry

Baseline captured 22:36:30.434; final snapshot 22:40:47.319. Exactly one new boot/confirmed
rule alert was produced through the existing demo.ps1 Alert command, raw MQTT, measurement
persistence and the real detector. It was a fresh alert, not a replay of the original UUID:
replays intentionally do not enqueue. No sender/frontend redeployment was performed.

| Evidence | Before | After / change |
| --- | --- | --- |
| Patient rule alerts | 5 | 6: exactly one new alert |
| push_sent | 2 | 3: +1 |
| push_failed | 0 | 0 |
| push_expired | 0 | 0 |
| push_dropped | 0 | 0 |
| Patient subscriptions | 1 | 1, same createdAt |
| Subscribe/unsubscribe audit counts | 1 / 0 | unchanged |
| lastSuccessAt | 22:24:54.544 | 22:39:23.587 |
| New confirming measurement receivedAt | — | 22:39:22.991 |

Only one eligible subscription and one new alert existed in that window. PushService
increments sent and updates lastSuccessAt only after transport status 201. This establishes
provider acceptance of the isolated retry, about 0.596 seconds after its confirming reading
was stored. HTTP 201 is established from this success-only code path; a raw provider status
line is not persisted. It is not a retroactive recorded status for the original alert.

The user was not watching during this retry. Visible browser/Windows delivery is therefore
UNVERIFIED, not a failed observation. No second server retry was issued.

## Separate Chrome display check

The user was asked to reopen the patient portal in the same Chrome profile, then use
F12 > Application > Service workers > the patient scope ending
`/smartcare/frontends/frontoffice/` > Push once, with no payload needed. The existing push
handler always calls showNotification with the generic title, including for an empty payload.
This local emulation bypasses provider transport and encryption, changes no subscription,
and does not enqueue an alert or increment API push counters. Avoid Unregister/Clear storage.

[Chrome's service-worker debugging guide](https://developer.chrome.com/docs/devtools/progressive-web-apps)
documents the Push emulation control. If this local test displays the notification, it
validates worker display for that profile; real provider receipt/decryption is still a
separate question. If it fails, inspect the worker error name and Chrome/Windows display
permissions. [Chrome notification help](https://support.google.com/chrome/answer/3220216)
and [Windows notification settings](https://support.microsoft.com/en-us/windows/experience/notifications-and-do-not-disturb-in-windows)
describe those controls. Do Not Disturb can hide banners while routing notifications to
Notification Center, so it alone does not explain an empty center.

At this checkpoint no result of that local display test has been received. The first
unverified stage after the controlled provider acceptance is Chrome push receipt/decryption,
followed by worker execution and Windows display. No downstream failure is yet confirmed.

## Preservation and scope

The original alert, patient/professional accounts, existing Chrome subscription and keys
were preserved. One additional synthetic rule alert remains stored. No code change,
commit, push, merge, production operation, image rebuild or container restart was needed.
Raw safe snapshots and diagnostic helpers are ignored under target/web-push; no Java or
frontend suite was rerun for these live read-only checks and the single authorized trigger.
The demo remains running. Real-device end-to-end delivery remains **UNVERIFIED**.
