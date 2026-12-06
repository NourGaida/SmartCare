#!/usr/bin/env bash
# Upgrade drill helpers for the CI job "upgrade-drill" (TASK 03): seed a running stack, take a
# snapshot of its data, and compare snapshots taken before and after each switch
# (one JVM -> two JVMs -> one JVM). CI only; never run against a production server.
#
#   upgrade-drill.sh seed               patient account and session, a device, measurements
#                                       published over MQTT by the simulator
#   upgrade-drill.sh snapshot <label>   counts, id fingerprints and what the seeded session
#                                       sees through the public listener -> $DRILL_DIR/<label>.json
#   upgrade-drill.sh compare <a> <b>    fails unless snapshot <b> still holds every seeded
#                                       document and session of snapshot <a>
#
# Environment: SMARTCARE_DATA_DIR (its smartcare.env holds the throwaway CI secrets),
# DRILL_DIR (work directory), DEVICE_PASSWORD, DRILL_NETWORK (Docker network of the broker,
# used by "seed" only).
set -euo pipefail

: "${SMARTCARE_DATA_DIR:?}" "${DRILL_DIR:?}"
set -a; . "$SMARTCARE_DATA_DIR/smartcare.env"; set +a
mkdir -p "$DRILL_DIR"
base=https://localhost
jar="$DRILL_DIR/patient.cookies"

c() { curl -sS --insecure --noproxy '*' --max-time 15 --cookie "$jar" --cookie-jar "$jar" "$@"; }
json() { python3 -c "import json,sys; print(json.load(sys.stdin)$1)"; }
mongo_root() {
  docker exec smartcare-mongodb mongosh --quiet -u "$MONGO_ROOT_USERNAME" -p "$MONGO_ROOT_PASSWORD" \
    --authenticationDatabase admin smartcare --eval "$1"
}
api_measurements() { c -f "$base/smartcare/api/me/measurements" | json '["measurements"].__len__()'; }

seed() {
  : "${DEVICE_PASSWORD:?}" "${DRILL_NETWORK:?}"
  echo "patient account and session"
  test "$(c -o /dev/null -w '%{http_code}' -H 'Content-Type: application/json' \
    -d '{"name":"Drill Patient","email":"drill-patient@example.test","password":"drill-password-123"}' \
    "$base/iam/api/auth/signup")" = 201
  c -f -o /dev/null -H 'Content-Type: application/json' \
    -d '{"email":"drill-patient@example.test","password":"drill-password-123"}' "$base/iam/api/auth/login"
  local user; user=$(c -f "$base/iam/api/session" | json '["userId"]')

  echo "device sc-drill-001 enrolled for $user"
  mongo_root "
    db.devices.insertOne({deviceId:'sc-drill-001',status:'ENROLLED',enrolledAt:new Date()});
    db.device_ownership.insertOne({deviceId:'sc-drill-001',patientId:'$user',validFrom:new Date(Date.now()-3600000),validTo:null});" >/dev/null

  echo "the simulator publishes; the API validates and stores"
  docker run --rm --network "$DRILL_NETWORK" -w /app/iot/simulator smartcare/workers:local \
    python simulator.py --host smartcare-mosquitto --scenario normal \
    --device-id sc-drill-001 --username sc-drill-001 --password "$DEVICE_PASSWORD"
  # Wait until the stored count stops moving, so later snapshots compare like with like.
  local previous=-1 current=0
  for _ in $(seq 1 30); do
    current=$(mongo_root "print(db.measurements.countDocuments({deviceId:'sc-drill-001'}))")
    [ "$current" -gt 0 ] && [ "$current" = "$previous" ] && break
    previous=$current; sleep 3
  done
  echo "seeded $current measurement(s)"; [ "$current" -gt 0 ]
}

snapshot() {
  local label="${1:?label}"
  mongo_root "
    const crypto = require('crypto');
    const out = { counts: {}, fingerprints: {} };
    for (const name of ['users', 'sessions', 'devices', 'device_ownership', 'measurements',
                        'alerts', 'assignments', 'audit_events']) {
      out.counts[name] = db.getCollection(name).countDocuments();
    }
    for (const name of ['users', 'sessions', 'devices', 'device_ownership', 'measurements']) {
      const ids = db.getCollection(name).find({}, { _id: 1 }).sort({ _id: 1 }).toArray()
        .map(d => String(d._id)).join(',');
      out.fingerprints[name] = crypto.createHash('sha256').update(ids).digest('hex');
    }
    print(JSON.stringify(out));" > "$DRILL_DIR/$label.mongo.json"
  local session status
  session=$(c "$base/iam/api/session" -w '\n%{http_code}')
  status="${session##*$'\n'}"; session="${session%$'\n'*}"
  python3 - "$DRILL_DIR/$label.mongo.json" "$status" "$session" "$(api_measurements || echo -1)" "$DRILL_DIR/$label.json" <<'PY'
import json, sys
mongo_file, status, session, measurements, out = sys.argv[1:]
snapshot = json.load(open(mongo_file))
snapshot["sessionStatus"] = int(status)
snapshot["sessionUser"] = json.loads(session).get("userId") if status == "200" else None
snapshot["apiMeasurements"] = int(measurements)
json.dump(snapshot, open(out, "w"), indent=2, sort_keys=True)
print(json.dumps(snapshot, sort_keys=True))
PY
}

compare() {
  local before="${1:?}" after="${2:?}"
  python3 - "$DRILL_DIR/$before.json" "$DRILL_DIR/$after.json" "$before" "$after" <<'PY'
import json, os, sys
a, b = (json.load(open(path)) for path in sys.argv[1:3])
label_a, label_b = sys.argv[3:5]
rows, failed = [], False
def check(name, ok, was, now):
    global failed
    failed |= not ok
    rows.append(f"| {label_a} -> {label_b} | {name} | {was} | {now} | {'ok' if ok else 'FAILED'} |")
# The seeded data must be exactly the same documents; the audit trail and the session store
# may only grow (release checks write audit events).
for name in ("users", "devices", "device_ownership", "measurements", "alerts", "assignments"):
    check(f"count {name}", a["counts"][name] == b["counts"][name], a["counts"][name], b["counts"][name])
for name in ("sessions", "audit_events"):
    check(f"count {name} (may grow)", b["counts"][name] >= a["counts"][name], a["counts"][name], b["counts"][name])
for name, digest in a["fingerprints"].items():
    if name != "sessions":
        check(f"ids {name}", digest == b["fingerprints"][name], digest[:12], b["fingerprints"][name][:12])
check("seeded session still valid", b["sessionStatus"] == 200 and b["sessionUser"] == a["sessionUser"],
      f"{a['sessionStatus']} {a['sessionUser']}", f"{b['sessionStatus']} {b['sessionUser']}")
check("measurements seen through the API", b["apiMeasurements"] == a["apiMeasurements"] > 0,
      a["apiMeasurements"], b["apiMeasurements"])
table = "\n".join(["| step | check | before | after | result |", "|---|---|---|---|---|", *rows])
print(table)
summary = os.environ.get("GITHUB_STEP_SUMMARY")
if summary:
    with open(summary, "a") as handle:
        handle.write(f"\n### Upgrade drill: {label_a} -> {label_b}\n\n{table}\n")
sys.exit(1 if failed else 0)
PY
}

case "${1:-}" in
  seed) seed ;;
  snapshot) snapshot "${2:-}" ;;
  compare) compare "${2:-}" "${3:-}" ;;
  *) echo "usage: $0 seed | snapshot <label> | compare <before> <after>" >&2; exit 64 ;;
esac
