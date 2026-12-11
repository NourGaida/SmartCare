# Task 07B backend evidence — 2026-12-07

Baseline: verified remote main `2c84e14538265a3808d5cf7293771ae1b500925c`.
Work branch: `feat/web-push`, single main checkout. Starting diff/index were clean.
Two pre-existing detached worktrees were preserved. No commits, pushes, merges or production
access occurred. No frontend file was changed. No new Maven dependency was added.

Environment: Windows PowerShell, Temurin JDK 25.0.5, Maven 3.10.1. Commands below show Maven
arguments; execution used the installed Maven executable and explicitly selected that JDK.
Build/test commands ran sequentially, without `-T`, subagents or background work.

## Local commands and results

1. `git status --short --branch`, `git diff --stat`, `git diff --cached --stat`,
   `git worktree list`, branch/caller inspection: clean original `feat/mlops-validation`
   at `a832562`; no local edits to discard.
2. `git fetch --no-tags origin main feat/separate-jvms`,
   `git switch -c feat/web-push origin/main`: main remained `2c84e14`.
   Task 03 remained unmerged at `026de74`; Task 07 had no published feature branch.
3. `mvn --batch-mode --no-transfer-progress -f middleware/pom.xml -pl api -am -DskipTests compile`:
   **BUILD SUCCESS**, no runtime dependency added. The first sandbox invocation could not
   resolve Maven Central; the same local build succeeded with normal dependency-cache access.
4. Focused tests:

   ```powershell
   mvn --batch-mode --no-transfer-progress -f middleware/pom.xml -pl api -am `
     '-Dtest=Push*Test,WebPushCryptoTest,DetectionPushTest,ApiRouteGuardTest,IngestionHealthSourceTest' `
     '-Dsurefire.failIfNoSpecifiedTests=false' test
   ```

   **BUILD SUCCESS**: 29 tests, 0 failures, 0 errors, 0 reported skips. The database-dependent
   `PushMongoTest` class aborted in BeforeAll because localhost MongoDB was unavailable and
   therefore contributed zero tests; its four tests are NOT verified locally. It explicitly
   fails on unavailable MongoDB when `CI=true`. An earlier focused run also passed the crypto,
   config and route guard subset (7 tests). A PowerShell argument-quoting typo was corrected
   before that successful run; it executed no tests.

5. `mvn --batch-mode --no-transfer-progress -f middleware/pom.xml verify`, with
   `MONGODB_URI=mongodb://localhost:27017` and `MQTT_BROKER_URL=tcp://localhost:1883`:
   first attempt failed API test discovery on a stale compiled class
   `com.smartcare.api.auth.PatientMeasurementsResourceTest`, referencing the old
   `com.smartcare.persistence.MongoProvider`. That source is absent from current main.
   Core (18) and IAM (15) reported no failures in this attempt.
6. Preserved all three modules' generated `target/classes` and `target/test-classes` directories
   under ignored `target/web-push/compiled-before-clean-<UUID>/`, with absolute path boundary
   checks before each move. No source or old artifact was deleted. Repeated the same full
   `verify` from fresh classes: **BUILD SUCCESS**, 55.172 seconds. Core: 18 tests; IAM: 15;
   API: 101, of which one existing MQTT integration test was skipped. Zero failures/errors.
   Several Mongo-dependent classes, including the authorization matrix and schema tests,
   contributed zero tests after BeforeAll assumptions; the totals are NOT database coverage.
   Raw local logs: `target/web-push/maven-verify.log` and `maven-verify-fresh.log` (ignored).
7. Read both WAR ZIP inventories: API has 16 compiled push classes (including nested classes),
   IAM has zero. Neither WAR has obsolete API auth/persistence classes from the old branch.
   Both `middleware/api/target/api-1.0.war` and `middleware/iam/target/iam-1.0.war` were built.
8. `git diff --check`: passed. `git diff --name-only -- frontends`: empty.
9. Compose parsing: `docker compose ... config --no-interpolate --quiet` could not validate
   existing bind mounts containing unexpanded `${...:-...}` colons. Retried with an isolated
   empty Docker configuration directory, `deploy/versions.env` and an ignored
   `target/web-push/compose-check.env` containing throwaway configuration-check values only:
   `docker --config target/web-push/docker-config compose --env-file deploy/versions.env
   --env-file target/web-push/compose-check.env -f deploy/docker-compose.yml config --quiet`
   **passed**. VAPID keys/contact stayed blank. No Docker engine or stack operation was run.
10. Removed the new feature branch's inherited origin/main upstream with
    `git branch --unset-upstream`, so a future upstream push cannot target main implicitly.

## Coverage verified locally

- RFC 8291 Appendix A: shared secret, PRK_key, IKM, PRK, CEK, nonce, complete 86-byte header,
  ciphertext and complete Section 5 body match the published values byte for byte.
- VAPID ES256 signature independently verifies with the advertised public key; audience,
  expiry, subject and 64-byte P1363 signature are checked. Fixtures use public RFC example
  material and an RFC documentation URI, never deployment keys or an invented team contact.
- Missing either key: all authenticated routes return 404, offers do not queue or start a
  worker, and a confirmed alert still persists.
- Real SecurityFilter/resource/AuditFilter chain: authentication on all four routes, expired
  session rejection, missing/wrong CSRF rejection on both writes, session-derived ownership.
- Registration/update/transfer, ownership isolation, 10-subscription cap (including concurrent
  registration and transfers), short stored User-Agent, private metadata and write-ahead
  audit failure preserving state.
- HTTPS hostname allowlist and wildcard boundary validation; IP/unknown/encoded/trailing-dot
  host, credential, fragment and non-default-port rejection.
- Actual AlertRepository upsert-result handling via Mongo driver result doubles, with one
  offer on first insertion and none on replay, resolution or ML prediction.
- Recipient revocation/inactive account scenarios at dispatch and retry using controlled
  repository doubles. Real Mongo predicates are additionally covered in the CI-only class.
- Decrypting each outbound body yields exactly the specified alertId-only UTF-8 JSON.
  Headers, fresh encryption material, 201 metadata update/counter, 404/410 audited expiry,
  permanent/redirect failures, network retry, Retry-After seconds/date, retry exhaustion and
  oversized Retry-After handling.
- Queue capacity 1000, prompt overflow offer, push_dropped and absence of recipient queries
  or HTTP during offers. Exactly one managed task, cancellation and no executor shutdown.
- All four counters remain behind the existing ADMIN check.

## Not run / unresolved

MongoDB integration, live WildFly managed execution/HTTP routing, Docker builds, Compose stack,
release-smoke, real browser delivery and GitHub Actions are **UNVERIFIED / CI-ONLY**, not passed
checks. No CI workflow was dispatched. The existing CI Java job includes all new tests.

Task 03's unmerged least-privilege API role must gain the subscription collection grant and
its privilege test before deploying the combined tree. Preserve its user_directory constructor
change; the existing view already contains every field needed for recipient eligibility.
Task 07 integration must preserve the boolean first-insert result and the single offer hook.
No durable/no-loss guarantee is made for the deliberately in-memory queue.
