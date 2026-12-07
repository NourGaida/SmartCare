# Granted-permission diagnosis — 2026-12-07

Branch `feat/web-push`, baseline `a519f0d`, preserving all earlier uncommitted work.
No commit, push, merge or production operation. Only the local demo API WAR was updated.
The demo, its Mongo data, accounts, VAPID keys, broker and detector remain in place.

## Observations and limits

The user reports Edge's console permission is granted and inspected two successful GETs:
public-key and own subscriptions. A registration POST was not verified. In a follow-up,
the user saw "Permission was not granted; notifications remain off", then ordinary off
text after focus, but could not confirm whether the first message belonged to the latest click.

The running demo's original UTF-8 push module matched the checkout byte-for-byte. Its
permission-not-granted message occurs only before worker lookup, getSubscription,
subscribe or the registration POST. Thus the reported message identifies the permission
guard for that observed attempt, but it does not identify every later click's result.
Two GET 200s alone can be an ordinary state refresh, not an Enable transaction.

Read-only demo Mongo counts at diagnosis: zero push.subscribe audit events and zero stored
subscriptions. These establish no stored registration, not a successful subscription POST.
No endpoint, encryption material, account identity or raw audit record was read or captured.

Browser access host remained unavailable. The native Edge window was then refused by the
URL-verification guard. No further UI action was attempted. Actual Edge service-worker
activity/scope, getSubscription result and subscribe outcome could not be read directly.
The user was asked for a new attempt's private-safe stage trace after redeployment.

## Confirmed code defects and fixes

1. Enable discarded the return value of requestPermission and immediately reread its
   synchronous getter. A test reproduced the wrong off result when the promise grants
   before that getter changes. Enable now honors the granted result; already-granted
   permission still skips requesting again. An actual denied getter still stops subscribing.
   This is a reproduced code defect, not proof of Edge's internal update timing on that click.
2. A successful focus GET/list check replaced a failed/default Enable outcome with generic
   off text. Tests reproduced that loss. The latest non-on attempt message now survives
   focus while permission is unchanged; a new attempt replaces it. A genuine denial's old
   text is cleared when permission changes, preserving the earlier regression fix.
3. Notification details exposes fixed stages and allowlisted error names only. Its trace
   distinguishes initial/observed permission and request result, active/matching worker,
   subscription present/absent, subscribe start/resolution/error, POST start/confirmation,
   and refresh-on/off. No raw exception, subscription, endpoint, key, ID or URL is retained.
   The trace is memory-only, shared by both controls, and is not logged or sent anywhere.

The latest failure also shows its stage and sanitized error name below the button.
Background refresh keeps the attempt message visible. Full details remain readable even
while a browser subscribe promise is still pending. Normal CSRF and sign-out cleanup remain.

## Local checks

| Check | Actual result |
| --- | --- |
| Three new regressions against previous served code | 36 focused tests: 33 passed, 3 failed (granted result discarded, error cleared by focus, default outcome cleared by focus). |
| Final `node --test --test-concurrency=1 frontends/tests/push.test.mjs` | 39 passed, 0 failed/skipped, 506.4849 ms. |
| Final full frontend suite, sequential PowerShell file expansion | 144 passed, 0 failed/skipped, 2573.8081 ms. |
| Granted-permission mock trace | permission-granted, active matching worker, absent subscription, subscribe-ok, register-ok, enable-on, refresh-on; exactly one CSRF-aware POST and no permission request. This is mock coverage, not an observed Edge trace. |
| Scope/privacy regressions | Wrong scope stops before getSubscription/subscribe/POST; unknown or sensitive error names become Error; the exposed trace contains exactly stage/errorName fields. |
| JDK 25 API/core package with `-DskipTests` | BUILD SUCCESS, 6.502 s. No Java tests rerun for this frontend-only change. |
| Local redeployment | Previous API WAR backed up under ignored target; updated only the demo API WAR through its existing deployment marker. No image/container or IAM recreation. Environment file hash unchanged, without printing it. |
| Live HTTP | Fixed push module matches checkout byte-for-byte; normal Windows HTTPS/database health pass. Worker versions: patient v13, staff v12. |

Raw local test logs remain ignored under `target/web-push/granted-*.log`. Hosted CI and
release smoke were not rerun for this frontend-only correction. Real-provider notification
delivery remains **UNVERIFIED** because no notification was observed.

## Next actual browser click

Reload the patient portal with Ctrl+Shift+R, click Enable once and expand Notification details.
Only stage/error lines are needed. A granted attempt should reach subscribe-ok (unless an
existing subscription is reused), register-ok, enable-on and refresh-on. The first absent
completion or named failure identifies where to investigate next. Do not infer subscribe
success or a POST from the two state-check GETs.
