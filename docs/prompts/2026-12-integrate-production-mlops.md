# TASK 01: SmartCare, merge the production MLOps branch into main, upgrade to WildFly 42.0.1.Final, make CI green

## 0. Context
Repo: github.com/NourGaida/SmartCare. Team convention: one branch per task, small atomic
commits, docs updated in the same commit series, every prompt stored verbatim in `docs/prompts/`.
Prerequisite: the TASK 00 pull request (`CLAUDE.md`) is merged into `main`.

Current state (verified by an audit on 2026-12-05; re-check before acting):
- `main` is at `8f3607f` ("modification de cahier de charge"). The two-WAR WildFly stack
  (PRs #13 to #16) is merged, but its CI/CD is not.
- `.github/workflows/deploy.yml` on `main` is the old single-WAR workflow. It checks
  `middleware/api/target/smartcare.war`, which no longer exists (Maven now builds
  `api-1.0.war` and `iam-1.0.war`), never deploys IAM, and health-checks host port 8080,
  which `deploy/docker-compose.yml` does not publish.
- `deploy/detector/Dockerfile` copies `iot/mlops/requirements-test.txt`, which is missing on
  `main`, so `docker compose up --build` fails.
- Commit `8f3607f` replaced `README.md` and `attribution.md` with the copies from
  `feat/mlops-validation` (old Node-RED/single-WAR architecture, links to files that do not
  exist) and deleted the `frontend` CI job.
- Branch `feat/production-mlops-integration` (Nour Shili) already contains the fixes: the CI
  that builds the release bundle (`smartcare-release-<sha>`: both WARs, `release.json`,
  `SHA256SUMS`), WAR-boundary checks, `deploy-config` and `release-smoke` jobs (full stack +
  rollback), the bundle-based `deploy.yml`, `iot/mlops/requirements-test.txt`, ML tests,
  prediction persistence (S14) and the least-privilege broker ACL (S16).
- That branch was built on a separate copy of the two-WAR commits, so merging it into `main`
  conflicts in 9 files: `.github/workflows/ci.yml`, `deploy/mosquitto/acl`,
  `iot/mlops/api/mqtt_inference.py`, and in `middleware/`: `MeasurementMessageHandler.java`,
  `MeasurementStore.java`, `MqttReceiver.java`, `SchemaInitializer.java`,
  `MeasurementMessageHandlerTest.java`, `core/.../CollectionNames.java`.
- TRAP: `README.md` and `attribution.md` will NOT conflict. The branch never changed them, so
  Git silently keeps the stale copies from `8f3607f`. The good versions are in `af5dca7`
  (identical to the branch versions).
- `middleware/api/src/main/java/com/smartcare/api/ownership/AssignmentId.java` (branch only)
  contains a raw NUL byte inside a string literal (`deviceId + "<NUL>" + patientId`). Git treats
  the file as binary. Replace it with the escape `"\0"`; the hashed bytes, and therefore every
  stored assignment ID, must stay identical.
- Not run by any CI job today: `iot/detection/tests` (35 tests), `iot/mlops/tests` (branch),
  `deploy/tests/test_broker_security.py` (branch).
- WildFly is pinned to `42.0.0.Final-jdk25`. The professor requires the latest release:
  WildFly 42.0.1.Final (released 2026-12-03).

Goal: one pull request that turns `main` into the integrated two-WAR + production-MLOps state
on WildFly 42.0.1.Final, with every test suite running in CI and the CI producing the release
bundle that `deploy.yml` deploys. No deployment to the server in this task.

## 1. Ground rules
- Follow `CLAUDE.md`: low-power laptop (one heavy command at a time, no subagents, no
  worktrees), git rules, safety rules. If `CLAUDE.md` is missing from your checkout, STOP and
  tell me.
- Branch: `chore/integrate-production-mlops`, created from an up-to-date `origin/main`.
- Never push to `main`, never force-push, never rewrite published history, never merge the PR.
- Do not change application behaviour beyond what resolving the conflicts requires. If two sides
  changed the same logic differently, keep both intents and explain it; if you cannot, STOP and ask.
- Report every assumption you make.

## 2. PHASE A: Audit (no changes)
1. `git fetch origin` and confirm `main`, `feat/production-mlops-integration` and `af5dca7`
   are as described above. Report anything that differs.
2. In a throwaway merge (`git merge --no-commit --no-ff`, then `git merge --abort`), list the
   real conflicts and every file that merges silently but differs from the branch version.
3. For each conflicted file, summarise in 1 to 3 lines what `main` has, what the branch has,
   and your proposed resolution.
4. Show `git diff af5dca7 8f3607f --stat` and say whether anything in Hadil's commit
   (`8f3607f`) must be kept: real scope or content changes rather than the stale copy. Quote
   the lines you would keep.
5. Report which tools are available on this laptop (Maven, JDK 25, Docker Desktop, Python
   3.12, Node 22, `gh`), the free RAM, and Docker Desktop's memory limit.
Then STOP and wait for my "continue".

## 3. PHASE B: Integrate
1. Create the branch and run `git merge --no-ff origin/feat/production-mlops-integration`.
2. Resolve the 9 conflicts as agreed in Phase A. For the Java files, keep the branch's S14/S16
   additions on top of the version merged in PRs #13 to #16.
3. Restore `README.md` and `attribution.md` from `af5dca7`, then re-apply only the parts of
   `8f3607f` I approved in Phase A. Every path the README links to must exist.
4. Fix the NUL byte in `AssignmentId.java` with the `"\0"` escape. Prove the output is
   unchanged with `AssignmentIdTest` plus one test pinning a known ID.
5. CI: keep the branch's `java`, `frontend`, `simulator`, `deploy-config` and `release-smoke`
   jobs. Add a `python` job running `iot/detection/tests`, `iot/mlops/tests` and
   `deploy/tests/test_broker_security.py` with pinned requirements, failing if any test is skipped.
6. `deploy.yml`: take the branch version (bundle-based). Do not add new secrets.
7. Upgrade WildFly to 42.0.1.Final in its own commit:
   - first confirm the image `quay.io/wildfly/wildfly:42.0.1.Final-jdk25` exists
     (`docker manifest inspect`). If it does not, STOP and tell me which 42.0.1 tags exist;
   - change `42.0.0.Final-jdk25` to `42.0.1.Final-jdk25` in `deploy/versions.env`,
     `deploy/wildfly/Dockerfile` (ARG), the `WILDFLY_IMAGE_TAG` default in
     `deploy/docker-compose.yml`, and `docker/Dockerfile.wildfly-proxy`;
   - update the local-install paths (`wildfly-42.0.1.Final`) in `README.md` and
     `docs/connected-care.md`;
   - leave historical evidence files and older ADRs unchanged.
Commit in small steps with clear messages. Then STOP and wait for my "continue".

## 4. PHASE C: Verify locally (sequentially, one command at a time)
1. Start only MongoDB and Mosquitto as CI does, run `mvn -f middleware/pom.xml verify`
   (0 failures, 0 skipped), then stop both containers. Confirm `iam-1.0.war`, `api-1.0.war`
   and `core-1.0.jar` exist and pass the WAR-boundary checks.
2. `node --test frontends/tests/*.test.mjs`
3. `python -m unittest iot.simulator.tests.test_simulator`
4. `python -m pytest iot/detection/tests iot/mlops/tests deploy/tests`
5. `docker compose -f deploy/docker-compose.yml --env-file deploy/versions.env config -q`
6. Build the `detector` image, then (separately) the `wildfly` image, on 42.0.1.Final.
7. `actionlint` on both workflows if available; otherwise mark it `UNVERIFIED`.
The full-stack `release-smoke` job runs only in CI. If a step is too heavy for this laptop,
skip it, mark it `CI-ONLY`, and continue.
Save the outputs under `docs/evidence/2026-12-integration/` and link them.

## 5. PHASE D: Pull request
- Push the branch and open a DRAFT pull request into `main`, titled
  "Integrate production MLOps branch, WildFly 42.0.1, restore README/CI". Body: summary,
  conflict resolutions, what was dropped from `8f3607f` and why, test results (local vs
  CI-ONLY), items marked `UNVERIFIED`, and the GitHub settings CD needs: environment
  `production` with secrets `AWS_HOST`, `AWS_SSH_PRIVATE_KEY`, `AWS_SSH_KNOWN_HOSTS` and
  variables `AWS_USER`, `SMARTCARE_PUBLIC_HOST`.
- Wait for the PR's CI run (`gh run watch`). If a job fails, read its log, fix it on the same
  branch and report the cause.
- Docs: add a row to `docs/CHANGELOG.md`, store this prompt verbatim as
  `docs/prompts/2026-12-integrate-production-mlops.md`, and update `docs/README.md` links if
  paths changed.

## 6. Acceptance criteria
- [ ] PR CI green: java, frontend, simulator, python, deploy-config, release-smoke.
- [ ] CI uploads `smartcare-release-<sha>` containing both WARs, `release.json` and `SHA256SUMS`.
- [ ] Stack, CI and release-smoke use WildFly 42.0.1.Final; `git grep -n '42\.0\.0\.Final'`
      only finds historical evidence and ADR files.
- [ ] `docker compose up --build` works: `requirements-test.txt` exists.
- [ ] README describes the two-WAR stack actually in the repo; no dead links.
- [ ] No NUL byte left in any source file (`git grep -P '\x00'` finds nothing).
- [ ] No secrets committed; `main` untouched; PR left as draft for team review.
- [ ] `git worktree list` shows only the main checkout.

## 7. Output format
After each phase, reply with: (1) files changed, (2) commands run and their results,
(3) assumptions, (4) anything I must do by hand. Then wait for my "continue".
