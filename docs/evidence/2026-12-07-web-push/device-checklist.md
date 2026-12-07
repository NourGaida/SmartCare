# Real-device checklist — all NOT RUN

Web Push remains **UNVERIFIED**. Use synthetic accounts/readings in an owner-approved test
deployment with valid HTTPS, configured VAPID and outbound provider access. Never use personal
patient data. Test both patient and assigned active professional where possible.

| Platform | Status | Preparation |
| --- | --- | --- |
| Android Chrome | NOT RUN | Current supported Chrome; allow SmartCare notifications. |
| Desktop browser | NOT RUN | Supported browser with push; record browser/OS versions. |
| Installed iPhone PWA, if available | NOT RUN | Add SmartCare to Home Screen, open the installed app, then enable. Also verify ordinary Safari explains installation without prompting. |

Repeat this sequence for each available platform:

1. Sign in. Confirm page load does not prompt; explicitly enable the Notifications switch,
   accept permission and confirm it shows on. Check blocked-permission guidance separately.
2. Close the app/windows. Have the test/deployment owner trigger a fresh sustained rule
   anomaly through the real detector and confirm an alert was stored. Do not inject push directly.
3. Observe exactly `SmartCare: a new alert needs your attention.` with no name or measurements.
   Check one notification per confirmed alert; replay/resolution/ML should add none.
4. Tap it. Confirm the correct PWA opens its alerts page: patient
   `/smartcare/frontends/frontoffice/#alerts`, staff `/smartcare/frontends/backoffice/#alerts`;
   root-hosted apps use their own origin's `/#alerts`. Repeat with an existing app window.
   An expired session must require normal login before showing alerts.
5. Disable and re-enable, then Sign out. Confirm server deletion and browser unsubscribe
   precede logout. Trigger another fresh rule alert and confirm this device receives none.
   Sign in as a different synthetic account on the shared device; push must remain off until
   explicitly enabled. Exercise already-unsubscribed cleanup and a failed cleanup/retry.

Record date, platform/browser versions, app role, pass/fail per step, release/commit reference
and whether an existing window was focused. Save only redacted screenshots and boolean/count
results here. Exclude names, email addresses, account/alert IDs, clinical values, endpoints,
cookies, keys and raw network headers. Public push delivery, locked-device OS behavior,
installed iOS UX and shared-device sign-out remain physical-device checks. Deployment owner
retains configuration, rollout and rotation operations.
