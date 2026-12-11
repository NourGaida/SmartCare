# SmartCare integration validation, 11 December 2026

**RECOVERED** · The original tip is `56f3f30be416fca3e439a83f4452092abb379d70`
on `recovery/nour-gaida-mlops-20261207`. A complete Git bundle was restored
into an independent bare repository and all 18 commits were counted from
`026de74`. The original outer and nested checkouts were retained. The
integration branch is `feat/mlops-production-hardening-integration`, based
on freshly fetched `22b01f3ecef7b69f4d24c528548813b34a0f4871`.
[Original-to-replayed commit map](../contributions/NOUR_GAIDA_SMARTCARE.md)

The corrective source commits are `1e287aacc1ec7b547affa865cc7a00dd217f8f76`
for prediction durability and `f257599eb705aeee1602f9b6797f7202ae20f6b6`
for the TLS and release gates. Validation ran on those source changes.

## Test results

| Status | Check | Result |
| --- | --- | --- |
| FIXED AND TESTED | Java, MongoDB and MQTT | Maven verify on Java 25. Core 18, IAM 31 and API 161 passed. Zero skipped or failed. The broker test restarts the prediction subscriber after an unacknowledged transient write failure and requires successful redelivery. |
| VERIFIED | Python, simulator, rule detection, model contracts, shadow behavior and broker policy | 151 passed, 23 subtests passed. The tested local environment used scikit-learn 1.9.1 and FastAPI 0.163.1. The host install of the complete pinned environment timed out. The staging worker uses the declared FastAPI runtime pin. |
| VERIFIED | Frontend | 147 passed, including prediction markup and current Web Push service-worker cache coverage. The separate real-server-driver harness skipped all 15 scenarios because no configured `SMARTCARE_SERVER_DRIVER` was available. |
| FIXED AND TESTED | Native WildFly, TLS and redirects | Both WARs report OK. The management CLI reports `smartcareSSC` on the native Undertow listener. The staging CA validates the SAN and chain under TLS 1.2 and 1.3. HTTP preserves path and query, HTTPS root uses the exact relative front-office location, and HTTPS returns HSTS. |
| FIXED AND TESTED | Coordinated activation and rollback | Initial valid activation, byte-identical same-SHA verification and rollback of a partial, deliberately invalid API WAR succeeded in isolated staging. Initial activation with invalid TLS left no active release. |
| FIXED AND TESTED | Certificate and CD regression fixtures | Shell parsing and controlled hook success, chain failure, missing SAN, reload failure, and served-fingerprint mismatch. Public health verifies a bounded final success and rejects a 503 even with HSTS. Five manifest tests cover the matching runtime and refusal of wrong images, config, WARs or ML activation. |
| VERIFIED | CI and Compose configuration | Actionlint and production, monitoring and pinned-model Compose validation passed. Archive publishing and SSH CD remain hosted checks. |
| VERIFIED | Isolated synthetic path | With ML off, authenticated MQTT reached MongoDB and produced one rule-detector episode. With ML on, the authorized read returned 14 distinct shadow predictions, the assigned professional read succeeded, and other scopes were rejected. Both portals and the static prediction module were served from the API WAR. |
| VERIFIED | Model reproducibility | The deterministic synthetic fixture prepared 384 measurements and produced an Isolation Forest and rule MLflow run. The checked BIDMC 1.0.0 input yielded 25,492 measurements, 53 distinct recordings, and 17,611 / 3,816 / 3,687 windows across train / validation / test. The Isolation Forest experiment was rerun and tracked locally. The staged scorer served a synthetic bundle selected by an independent manifest digest. |
| VERIFIED | Source scanning | Gitleaks reported zero findings on the staged source after verification of the two public RFC 8291 test vectors. The exception is limited to the generic-key rule, the exact values and the fixture paths. A different synthetic value in the same fixture was detected. No Gitlinks, deployment keys, private datasets, or generated outputs were in the new staged changes. |
| BLOCKED | Image approval | Trivy found two critical and 29 high-severity OS findings in the Bookworm worker base. Both worker scans reported five high-severity Python findings at older package versions. The rebuilt image reports msgpack 1.2.3, setuptools 82.0.1 and urllib3 2.8.0 as installed, and `pip check` passed. The rescan still reports older versions and warns about third-party SBOM accuracy. Reconcile that evidence before clearing the package findings. WildFly's complete scan and OS-only retry timed out. A compatible, rescanned base and another native smoke are release gates. |
| NOT VERIFIED | Host-side release, capacity and operations | Exact GitHub artifact rollout, Lightsail capacity under concurrent load, backup and restore on representative data, certificate renewal timer, physical device and real-provider Web Push delivery. |

The experiment uses five-second windows and a one-second stride with
recording-level partitioning, ten shared features and BIDMC validation p95.
The academic scope names 60-second windows, a ten-second stride, different
splits, personal-reference features, an initial p99 threshold and DVC.
The team and instructor must confirm the accepted deviations. The BIDMC
annotations available here do not establish clinical anomaly labels.
[MLOps procedure](../iot/mlops.md) · [Scope statement](../iot/SmartCare_Scope_Statement.pdf)

## Production checks

On 11 December 2026, the current domain resolved to `51.21.227.80` and its
PTR resolved to the AWS host name. Public HTTP redirected to the equivalent
HTTPS URL. The HTTPS root redirected to the front office, HSTS was present
and ingestion health returned HTTP 200. The trusted public certificate
expires on 7 March 2027 at 15:46:33 Tunis time. The observed SSH endpoint had
previously rejected the existing identities. The active SHA, running
topology, private model state and backup evidence remain unverified.

The production owner can collect the missing evidence with these read-only
commands. TLS termination requires checking the listener and deployment
status on the host. A DNS PTR or a missing HTTP server banner alone cannot
establish the path.

Windows PowerShell:

```powershell
Resolve-DnsName smartcare-health.me -Type A -DnsOnly
Resolve-DnsName 80.227.21.51.in-addr.arpa -Type PTR -DnsOnly
curl.exe -sS -o NUL -D - https://smartcare-health.me/smartcare/api/health
ssh -o StrictHostKeyChecking=yes -i 'C:\path\to\authorized-key' ubuntu@51.21.227.80
```

Ubuntu, after authenticated access:

```bash
docker ps -a --format '{{.Names}} {{.Image}} {{.Status}} {{.Ports}}'
ss -ltnH
docker network ls
for unit in caddy nginx apache2 haproxy certbot.timer; do
  printf '%s ' "$unit"; systemctl is-active "$unit" || true
done
systemctl list-timers certbot.timer --all --no-pager
docker stats --no-stream --format '{{.Name}} {{.MemUsage}} {{.CPUPerc}}'
for id in $(docker ps -q --filter name=smartcare); do
  docker inspect --format '{{.Name}} {{.Image}}' "$id"
done
readlink -f /srv/smartcare/releases/current
grep -E '^[[:space:]]*"(commit|ciRunId|builtAt|validationStatus)"[[:space:]]*:' \
  /srv/smartcare/releases/current/{release,runtime}.json
for name in smartcare-wildfly smartcare-wildfly-iam; do
  docker exec "$name" /opt/jboss/wildfly/bin/jboss-cli.sh --connect --command=deployment-info
done
docker exec smartcare-wildfly /opt/jboss/wildfly/bin/jboss-cli.sh --connect \
  --command='/subsystem=undertow/server=default-server/https-listener=https:read-attribute(name=ssl-context)'
openssl s_client -connect 127.0.0.1:443 -servername smartcare-health.me \
  -verify_hostname smartcare-health.me -verify_return_error -brief </dev/null
curl -fsS -o /dev/null -w 'database HTTP %{http_code}\n' https://smartcare-health.me/smartcare/api/health/database
curl -fsS -o /dev/null -w 'ingestion HTTP %{http_code}\n' https://smartcare-health.me/smartcare/api/health/ingestion
if docker ps --format '{{.Names}}' | grep -qx smartcare-ml-api; then
  docker exec smartcare-ml-api python -c 'import urllib.request; print(urllib.request.urlopen("http://127.0.0.1:8001/health/ready",timeout=4).read().decode())'
fi
```

Check the Lightsail firewall and verify the latest backup and a dated restore
record through the operator's backup system. Share only release metadata and
status outputs. [Deployment and rollback runbook](../../deploy/README.md)
