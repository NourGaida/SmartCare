# SmartCare user manual

## Notifications

Web Push is **UNVERIFIED** until the deployment team records real-device checks. It is
optional; always use the alerts page to review stored alerts.

Sign in to the patient or staff app and find the Notifications switch beside Sign out.
Turn it on explicitly and accept the browser permission prompt. Opening the page never
prompts. The switch turns on only after registration succeeds. If permission is blocked,
allow notifications for SmartCare in browser/device settings and try again. An unavailable
message means this browser/context or the server cannot currently use push.

On iPhone/iPad, add SmartCare to the Home Screen, open that installed app, then enable
notifications there. Installed-PWA behavior requires physical testing.

A newly confirmed rule alert may show exactly:

> SmartCare: a new alert needs your attention.

The notification contains no name or measurements. Tap it to open this app's alerts page;
sign in again if required. Patient destination: `/smartcare/frontends/frontoffice/#alerts`.
Staff destination: `/smartcare/frontends/backoffice/#alerts`. Root-hosted apps use `/#alerts`
on their respective origin. The active patient and currently assigned active professionals
are eligible recipients. Resolution and ML predictions do not send notifications.

Turn the switch off to disable this browser's subscription. Sign out also removes its server
registration and browser subscription before ending the session. If cleanup reports an error,
retry while signed in before handing a shared device to someone else. Already-unsubscribed
browsers can sign out normally. Browser permission can remain granted after sign-out.

Delivery is best-effort. Network, device settings, restart or queue overflow can prevent a
notification; the stored alert remains available. Server key rotation may require disabling
and re-enabling notifications. See [control details](frontend/web-push.md) and the
[device checklist](evidence/2026-12-07-web-push/device-checklist.md).
