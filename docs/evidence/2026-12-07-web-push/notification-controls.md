# Notification control fix — 2026-12-07

Branch `feat/web-push`, baseline `a519f0d`. The existing uncommitted local-smoke fixes,
worktrees, demo accounts/data and VAPID keys were preserved. Nothing committed, pushed,
merged or deployed to production. The local demo remains running.

## Diagnosis before implementation

- `frontends/shared/server-portal.mjs::notificationControls` creates one controller and
  calls `mountPushSwitches` for both patient `#logout/#mobile-logout` areas and the staff
  workspace's `[data-logout]` controls. The two copies share the same renderer and state.
- `mountPushSwitches::render` labelled every non-on state Notifications: off, including
  blocked and unsupported, and disabled blocked/unsupported controls. It offered no explicit
  Enable notifications action or unblock help. Transient check errors became permanently
  disabled unsupported controls. Its click catch also collapsed controller failures to off.
- `createPush::enable` already invoked `Notification.requestPermission()` before its first
  await, authenticated key fetch, service-worker readiness and subscription POST. There was
  no confirmed network-before-permission bug. The old renderer disabled the clicked button
  immediately before calling enable; the new path requests permission before that render too.
- Only an actual `Notification.permission === 'denied'` produced a blocked controller state.
  A browser provider NotAllowedError alone did not prove denied permission. The UI made
  that distinction difficult to see, and generic error messages hid the failing component.
- Patient `portal.mjs` and staff `shared/portal.mjs` register their scoped `./sw.js` with
  `updateViaCache: 'none'`. The worker fetch paths are network-first with `cache: 'no-store'`;
  old cached modules are a fallback on network failure. The original demo module matched
  checkout source exactly after UTF-8 decoding. No stale served module was found. An
  already-open Edge page's in-memory modules/cache could not be inspected.
- Browser inventory again reported `The browser access host is unavailable`. No profile
  files, saved permission or Edge permission dialogs were inspected. The user's actual
  transition to denied/no visible prompt therefore remains an observation, not a reproduced
  Edge-profile diagnosis. No browser security setting was changed or warning bypassed.

## Changes and privacy

The shared controller now reports its current state and whether an unavailable condition
can be retried. Off/default and granted-without-binding render Enable notifications.
Dismissal keeps that action. A successful authenticated CSRF-aware POST and opaque ID are
required for Notifications: on. Header/sidebar busy state and click guards prevent duplicates.

Genuine denied permission renders Notifications: blocked and a visible How to unblock
button. It expands synchronized, accessible Edge instructions: View site information >
Site settings > Notifications > Allow, reload, then Enable notifications. Focus refresh
rechecks changed permission without requesting it and clears old blocked text even when
the earlier permission promise rejected. Instructions follow
[Microsoft Support](https://support.microsoft.com/en-gb/edge/manage-website-notifications-in-microsoft-edge?nochrome=true).

Permission-request, invalid/missing VAPID, worker, provider, session and subscription API
errors have separate messages. Only safe status/code checks select those messages; raw
exception messages, endpoints and keys are never logged or displayed. A provider
NotAllowedError with granted permission stays retryable off. Existing CSRF, registration
rollback, ID-only persistence, cleanup-before-IAM logout and push/click delivery remain intact.
Worker handler changes are limited to cache versions: patient v12, staff v11.

## Local validation

| Command/check | Result |
| --- | --- |
| New regressions against original code: `node --test --test-concurrency=1 frontends/tests/push.test.mjs` | 32 total, 26 pass / 6 fail, reproducing the ambiguous label, missing help and nonretryable errors. |
| Same focused suite after final fix | 33 passed, 0 failed/skipped, 455.209 ms. Includes dismissal/retry, real denial/help/settings refresh, a rejected prompt followed by granted permission (no stale blocked text), already granted, direct permission timing with enabled click source, duplicate rapid clicks, provider NotAllowedError, worker/VAPID/API failures, POST rollback, CSRF, sign-out and unchanged worker delivery/clicks. |
| `node --test --test-concurrency=1 (Get-ChildItem -LiteralPath frontends\tests -Filter '*.test.mjs').FullName` | 138 passed, 0 failed/skipped, 3978.9115 ms. |
| JDK 25 `mvn --batch-mode --no-transfer-progress -f middleware/pom.xml -pl api -am package -DskipTests` | Final packaging BUILD SUCCESS, 16.153 s. API and passive core only; Java tests were not rerun for this frontend-only change. |
| Running demo redeployment | Backed up the previous API WAR under ignored target, copied the new API WAR and requested deployment through its existing `.dodeploy` marker. No image/container recreation or IAM redeployment. |
| Live HTTP | Served fixed push.mjs equals checkout UTF-8 source byte-for-byte; both worker versions match; normal Windows HTTPS and Mongo health pass. Demo environment file SHA-256 comparison was unchanged, without printing values or the hash. |
| Secrets/diff | Targeted secret check and `git diff --check` passed; see final git state. |

Logs are ignored under `target/web-push/permission-*.log`. No hosted CI or full-stack
release smoke was rerun for this frontend-only change. Previous local smoke evidence is
separate. Real-browser delivery remains **UNVERIFIED**: no actual notification was observed.

## Patient portal observation

1. Open `https://localhost:19443/smartcare/frontends/frontoffice/#alerts` and press
   Ctrl+Shift+R to load the fixed frontend. Sign in if required.
2. Click Enable notifications beside Sign out (header or sidebar). Choose Allow in Edge.
   Already-granted permission registers without another prompt. Both controls should show
   Notifications: on only once registration succeeds. Dismissal leaves Enable available.
3. If it says blocked, use How to unblock and change this exact origin's Notifications
   setting to Allow. The site cannot override Edge's saved/managed denial. Other error
   messages identify the failed stage and allow retry where appropriate.
4. Use the existing demo Alert command for a fresh confirmed alert and observe the generic
   notification, click destination and sign-out suppression. These remain manual checks.

It is not established that saved permission is the only remaining browser prerequisite;
actual Edge permission and provider delivery could not be observed. The server-side config
is present and the running demo serves the new code. Use [the demo commands](local-run.md)
to trigger alerts or stop only this demo.

[Final worktree/status output](notification-git-state.txt).
