# Draft PR: Add optional Web Push for confirmed rule alerts (Task 07B)

Base: `main`. Head: `feat/web-push`. Publication: **not performed**; this is the reviewable
local draft. The session makes publication conditional on existing authorization, which has
not been supplied. No production operation or merge is requested here.

## Behavior

A first Mongo insert of a confirmed rule alert offers its ID to a bounded managed queue.
One worker resolves active current recipients and sends JDK-encrypted UUID-only Web Push.
Replays, resolution and ML predictions send nothing. Session-owned subscriptions use CSRF,
private write-ahead audit, an allowlist and a per-user cap. Push is disabled without VAPID.

Both PWAs share an accessible click-to-enable switch and remove subscriptions before logout.
Workers display the generic text and open their own alerts route through normal login.
Owner key-generation tooling refuses existing/partial keys and sets mode 0600. The isolated
release smoke independently verifies VAPID/TLS/encryption against a real detector alert;
production TLS validation is unchanged.

## Validation actually run locally

- Full Maven verify: BUILD SUCCESS; 133 passed, 1 existing MQTT integration skipped.
  Mongo-dependent classes report 0 tests without the unavailable local database.
- Frontend: 129 passed, no failures/skips.
- Deployment Node: 8 passed, no failures/skips (includes real local HTTPS and crypto).
- Native Linux key-file permissions/refusal test: 1 passed, actual mode 0600.
- Bash syntax, YAML/Compose parsing, fixture image-tag metadata, targeted secrets and
  whitespace checks passed. ShellCheck is hosted-only and has not run for this change.
- Full release-smoke NOT RUN: local Docker engine unavailable. Hosted CI NOT RUN: branch
  unpublished. These are required before treating the integration as validated.

Details and commands: [completion evidence](evidence/2026-12-07-web-push/README.md).

## Keep draft / remaining manual checks

- [ ] Publish only with branch-publication authorization, then obtain passing hosted Java,
  frontend/deployment and release-smoke checks, including Mongo-backed push tests.
- [ ] Wait for Task 07 to merge. Rebase unpublished history, adapt the single first-insert
  hook and rerun affected checks. Never force-push or rewrite published history; coordinate
  a fresh feature branch/replacement draft if publication occurred before this gate.
- [ ] Integrate Task 03's API-only env, `user_directory` constructor and `push_subscriptions`
  Mongo grants/privilege tests when its split deployment lands. IAM receives no push secrets.
- [ ] Recheck ADR-0016 remains the next free number at PR time.
- [ ] Deployment owner supplies monitored `VAPID_SUBJECT`, manages keys/rotation, confirms
  egress and normal TLS, and performs any rollout. No production credentials needed to test.
- [ ] Android Chrome, desktop and installed iPhone PWA evidence, if available, following the
  [device checklist](evidence/2026-12-07-web-push/device-checklist.md).
- [ ] Obtain original handoff appendix; `docs/prompts/2026-12-web-push.md` cannot be saved
  verbatim without it. Actual received requests are archived separately.

**Web Push remains UNVERIFIED until real-device evidence exists.** The team handles merge.
The in-memory queue can lose pending sends on restart/overflow; stored alerts remain available.
Key rotation requires browser re-subscription. No changes were made to production.
