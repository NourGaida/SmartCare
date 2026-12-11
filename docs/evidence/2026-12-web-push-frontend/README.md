# Task 07B frontend evidence — 2026-12-07

Checkout: `feat/web-push`, HEAD `2c84e14`. The existing uncommitted Step 2 backend and documentation
edits were inspected and preserved. No branch switch, worktree creation, subagents, commit,
push, deployment, Docker operation, production access or Java source change occurred in this step.
The two pre-existing linked worktrees were left untouched; work used the main checkout only.

## Inspection and implementation

Before editing, read `CLAUDE.md`, the current diff/index, Step 2 `PushResource` responses,
shared session/auth/API code, both workers, both connected routers, shared styles and Node tests.
No additional frontend AGENTS.md/CLAUDE.md was found. The API returns `{publicKey}`, lists
`{subscriptions:[{id,createdAt,lastSuccessAt}]}`, returns metadata with an opaque ID on POST,
and returns 204 on own DELETE / 404 when missing or another owner. The API omits endpoint/keys
from responses, so the PWA retains only the returned opaque ID per scope.

Implemented shared state/permission/subscription control and accessible switches; CSRF-aware
DELETE support in the existing helper; cleanup before IAM logout; session-disposal protection;
the exact generic notification text and scoped click navigation in both workers. Cache versions
are patient v11 and supervision v10, with push.mjs on both static allowlists. Existing static
fetch behavior continues to exclude API/session/clinical data.

Patient `#alerts` was confirmed in the existing router. Staff initially only displayed alerts
under `#patient/{id}`. Because push contains only alertId, added a real professional `#alerts`
page over current assignments and existing patient-scoped alert reads. It links to patient
details for acknowledgement and stops polling on disposal. It adds no backend route or clinical
access for administrators. A valid alerts destination survives reauthentication; explicit
Sign out clears it.

## Local commands and results

```powershell
node --test --test-concurrency=1 frontends/tests/push.test.mjs
node --test --test-concurrency=1 frontends/tests/push.test.mjs frontends/tests/patient-history.test.mjs
node --test --test-concurrency=1 (Get-ChildItem frontends/tests -Filter '*.test.mjs').FullName
git diff --check
```

- Initial focused push run: 21 passed, zero failures/skips. Additional regression tests were
  then added for a real staff route mount, session disposal, unsupported-browser sign-out and
  reauthentication routing.
- Intermediate joint push/history run: 53 passed, zero failures/skips.
- Final complete root frontend suite: **129 tests passed, zero failures, cancellations or skips**,
  reported duration 1826.7217 ms. This includes 24 push tests. The earlier full passes (125 and
  127 tests) preceded the additional regressions; they are not the final total.
- All suites ran sequentially with `--test-concurrency=1`, one command at a time.
- Raw latest complete log: ignored `target/web-push/frontend-tests.log`.
- `git diff --check`: passed. No deployment validation or runtime operation was performed.

## What the tests establish

- Notification/PushManager/service-worker/API mocks cover unsupported, blocked, off and confirmed
  on; page load/state checking never prompts or subscribes. iPhone and desktop-mode iPad
  installation guidance is shown outside standalone mode.
- Permission is requested synchronously on enable before awaits. The real API helper sends
  same-origin/no-store requests, correct VAPID subscription options and CSRF on POST/DELETE.
- The only persisted value is the API's opaque subscription ID; no endpoint, browser keys,
  account ID or CSRF value is stored. Reload checks that ID against the signed-in account's
  server list. A mismatched shared-device binding is revoked rather than inherited.
- Registration failure rolls back the browser subscription and never checks the switch on.
  A session disposed during POST cannot persist a late response or update new controls.
- Disable handles server 204/404, absent browser subscriptions and unsubscribe=false when the
  browser subscription is already gone. The real shared portal callback and a pending-enable
  race both establish register/delete/unsubscribe before IAM logout. Failed cleanup prevents
  IAM logout while attempting browser revocation and retaining needed cleanup state.
- Browsers with a caching worker but no PushManager can still sign out.
- Switch role, accessible name, aria-checked, described live status, shared desktop/mobile
  state, blocked/unavailable messages and disposal are tested through DOM doubles.
- Both worker sources run in Node VM contexts. Push passes exactly
  `SmartCare: a new alert needs your attention.` to showNotification and uses alertId as tag.
  Clicks focus/navigate only the correct same-origin PWA window, or open that PWA's alerts
  destination. Wrong app/scope/origin windows and payload navigation URLs are not used.
- The actual staff `#alerts` mount uses the authenticated API, renders assigned patients'
  alerts, and disposes polling/listeners. Helpers skip an assignment removed between list and
  read and escape patient names. Existing API authorization remains in force.
- Existing worker static-cache exclusion, app/module reference, IAM routing, history, access
  and connected-care Node tests continue to pass.

## Exact destinations

| PWA | Standard WAR layout | Root-hosted layout |
| --- | --- | --- |
| Patient | `/smartcare/frontends/frontoffice/#alerts` | `/#alerts` on the patient origin |
| Staff | `/smartcare/frontends/backoffice/#alerts` | `/#alerts` on the staff origin |

The workers derive these from their registration scopes and do not fetch authenticated data.
The shared portal still checks the IAM session and role before mounting a clinical workspace.

## Remaining verification

Real browser rendering/accessibility checks, installed iOS/iPadOS permission UX, live backend
HTTP integration and public-provider push delivery are **UNVERIFIED**. Node mocks are not
evidence of delivery to an installed device. No CI workflow or release smoke was dispatched.
No WAR was rebuilt in the frontend step and no deployment work was started. Task 03's unmerged
Mongo subscription grant remains the backend integration dependency described in ADR-0018.

Changed files for this frontend step are listed in [files-changed.txt](files-changed.txt).
