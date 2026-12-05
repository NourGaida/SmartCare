# Evidence: TASK 01, integrate the production MLOps branch, WildFly 42.0.1.Final, CI

Branch `chore/integrate-production-mlops`, recorded 2026-12-05 on the team's i3 laptop
(8 GB RAM, about 400-560 MB free during the run, Docker Desktop stopped).
Personal paths are replaced by `<REPO>` and `<USER>`.

| Step | What | Where it ran | Result | File |
| --- | --- | --- | --- | --- |
| B7 | `quay.io/wildfly/wildfly:42.0.1.Final-jdk25` exists (`docker manifest inspect`) | local | exists: amd64, arm64, s390x, ppc64le | [b7-wildfly-42.0.1-manifest.txt](b7-wildfly-42.0.1-manifest.txt) |
| C1 | `mvn -f middleware/pom.xml clean verify` on JDK 25 | local, without MongoDB and Mosquitto | BUILD SUCCESS: core 8, iam 11, api 64 passed, 0 failures; the 11 MongoDB/MQTT integration classes did not run | [c1-maven-verify-and-war-boundaries.txt](c1-maven-verify-and-war-boundaries.txt) |
| C1 | MongoDB and Mosquitto integration tests, 0 skipped | **CI-ONLY** (`java` job) | see the PR's CI run | |
| C1 | WAR-boundary checks on `core-1.0.jar`, `iam-1.0.war`, `api-1.0.war` | local (PowerShell port of the CI step, same 16 assertions) | 16/16 pass | [c1-maven-verify-and-war-boundaries.txt](c1-maven-verify-and-war-boundaries.txt) |
| C2 | `node --test frontends/tests/*.test.mjs` | local, Node 22.17.0 | 96 pass, 0 fail, 0 skipped | [c2-frontend-tests.txt](c2-frontend-tests.txt) |
| C3 | `python -m unittest iot.simulator.tests.test_simulator` | local, Python 3.13.5 (CI moved from 3.12 to 3.13 in this PR) | 27 tests OK | [c3-simulator-tests.txt](c3-simulator-tests.txt) |
| C4 | `pytest iot/detection/tests iot/mlops/tests deploy/tests` with `SMARTCARE_MEASURE_INFERENCE=1` | local, Python 3.13.5 (CI moved from 3.12 to 3.13 in this PR) | 96 passed, 0 skipped | [c4-python-tests.txt](c4-python-tests.txt) |
| C5 | `docker compose ... config` | local (client-side) | passes with CI's placeholder values; the task's literal command stops on the first required secret, by design | [c5-compose-config.txt](c5-compose-config.txt) |
| C6 | Build the `detector` and `wildfly` images on 42.0.1.Final | **CI-ONLY** (`deploy-config`, `release-smoke`) | not run: no RAM for Docker Desktop | [c6-c7-images-and-actionlint.txt](c6-c7-images-and-actionlint.txt) |
| C7 | `actionlint` on both workflows | **UNVERIFIED** (not installed) | substitute: both files parse as YAML, every `needs` exists | [c6-c7-images-and-actionlint.txt](c6-c7-images-and-actionlint.txt) |
| — | Dead links, NUL bytes, `42.0.0.Final` references, pinned 42.0.1 tags, `requirements-test.txt` | local | 0 failures | [c-static-acceptance.txt](c-static-acceptance.txt) |
| — | Every pinned Python requirement installs from a prebuilt wheel on CPython 3.13, Linux x86_64 | local (pip dry run, `--only-binary=:all:`) | 11/11 pinned and all transitive dependencies are wheels | [python-3.13-wheels.txt](python-3.13-wheels.txt) |
| — | Full stack: patient flow, HTTPS/HSTS, rollback of a broken release | **CI-ONLY** (`release-smoke`) | see the PR's CI run | |
