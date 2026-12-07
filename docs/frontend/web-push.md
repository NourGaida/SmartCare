# SmartCare Web Push controls

Task 07B adds shared notification controls to both authenticated PWAs. The switch appears beside
Sign out in the shared session panel and each clinical desktop/mobile sign-out area. Page load
does not request notification permission. Enabling is an explicit user action.

| State | Meaning and action |
| --- | --- |
| unsupported | This device/browser/context or server cannot currently use push. A message explains unavailability. Missing server VAPID keys are handled here. |
| blocked | The browser actually reports `Notification.permission === 'denied'`. The control says Notifications: blocked and provides How to unblock with Edge instructions. |
| off | No confirmed current-user binding for this app. Click Enable notifications. A dismissed/default prompt leaves this action available; granted permission skips the prompt and registers directly. |
| on | Permission is granted, this app has a browser subscription, and its retained subscription ID belongs to the signed-in account on the API. |

On iPhone/iPad, add SmartCare to the Home Screen and open the installed app before enabling.
This includes iPads presenting a desktop user agent. See the [WebKit explanation](https://webkit.org/blog/13966/webkit-features-in-safari-16-4/#web-push-on-ios-and-ipados).
Actual installed-device testing is still UNVERIFIED.

The header and sidebar controls share one operation and cannot issue duplicate requests.
Permission is requested in the click before disabling its source button, network requests or
service-worker readiness awaits. No page-load/focus refresh requests permission. Only a
successful server registration shows Notifications: on. A provider NotAllowedError while
permission remains granted is a retryable provider error, not a blocked site permission.
Service-worker, VAPID and API failures have separate messages; transient failures keep
Enable notifications available. Raw exception messages, endpoints and keys are never shown.
The latest Enable result survives a focus refresh. Expand Notification details to inspect
its in-memory stage/error-name trace: permission read/result, worker activity/scope match,
subscription presence, subscribe, registration and subsequent refresh. No endpoint, key,
ID, URL or raw exception is recorded there. A granted requestPermission promise result is
honored even before the synchronous permission getter updates; an actual denied getter
still prevents subscribing.

For a genuinely blocked site, click How to unblock. In Edge select View site information
beside the address bar, then Site settings > Notifications > Allow. Reload SmartCare and
click Enable notifications. See [Microsoft's instructions](https://support.microsoft.com/en-gb/edge/manage-website-notifications-in-microsoft-edge?nochrome=true).

## Enable, disable and shared devices

Enable requests permission directly from the click, fetches the authenticated public key,
uses `PushManager.subscribe({userVisibleOnly:true,applicationServerKey})`, then registers
endpoint/keys through the existing same-origin, no-store, CSRF-aware API helper. A failed
POST rolls back the browser subscription and leaves the switch off. Granting permission
by itself never turns the switch on.

The backend intentionally lists only safe metadata and never returns an endpoint or keys.
The frontend therefore retains the returned opaque subscription ID under a PWA-scoped storage
key. This is a narrow exception to the frontend's no-persistence convention: the value is only
the ID, never an endpoint, key, account identity, token, session, measurement or alert. State
checks verify it against the current account's server list. With storage unavailable the ID
lasts only in memory. After a reload/cleared storage, an unidentifiable browser subscription
is revoked and the switch stays off; enable again to establish a confirmed binding. The old
server record can subsequently expire through the backend's 404/410 handling.

Disable deletes the retained ID on the API with CSRF, then unsubscribes in the browser and
closes this app's displayed notifications. Missing server/browser subscriptions are harmless.
Sign out waits for a pending enable and this cleanup **before** ending the IAM session.
If cleanup fails, browser revocation is still attempted and sign-out reports a retryable error;
the authenticated session stays available for retry. This prevents a successful logout from
silently leaving a known server binding. Unsupported browsers can still sign out normally.

## Notification clicks and authentication

Both workers display exactly:

`SmartCare: a new alert needs your attention.`

The alert UUID is the notification tag. No patient name, values or explanation is displayed.
Notification payloads cannot supply a navigation URL.

| PWA | WAR-layout click destination | Root-hosted destination |
| --- | --- | --- |
| Patient | `/smartcare/frontends/frontoffice/#alerts` | `/#alerts` on the patient app origin |
| Staff | `/smartcare/frontends/backoffice/#alerts` | `/#alerts` on the staff app origin |

The worker navigates/focuses a same-origin window within its own scope or opens that scope's
alerts page. The patient route already existed. The staff `#alerts` route is added in this
follow-up: it loads only the professional's current assignments and uses the existing
patient-scoped alert APIs, with links to `#patient/{id}` for acknowledgement. Assignments are
reloaded while polling, and a removed assignment is not rendered. ADMIN retains its existing
session panel rather than gaining clinical access.

Clicks preserve normal IAM login and role checks. Alerts links survive session expiry and
reauthentication; explicit Sign out clears the pending alerts destination. No worker reads
authenticated data or bypasses the login form.

## Static caching and verification

Both static allowlists include `../shared/push.mjs`. Cache names are
`smartcare-patient-static-v13` and `smartcare-supervision-static-v12`. API, sessions, keys,
subscription responses and clinical data are not cached.

Run root frontend suites sequentially from PowerShell:

```powershell
node --test --test-concurrency=1 (Get-ChildItem frontends/tests -Filter '*.test.mjs').FullName
```

[Evidence and limits](../evidence/2026-12-web-push-frontend/README.md) record the local results.
Live HTTP integration, installed browser UX, delivery through public push services and deployment
were not run in this step. Task 03's backend Mongo permission dependency remains as documented
in [ADR-0016](../decisions/ADR-0016-web-push.md).
