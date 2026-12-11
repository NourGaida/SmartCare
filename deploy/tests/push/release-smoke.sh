#!/usr/bin/env bash
# Called from release-smoke after the patient is signed in and owns sc-ci-001.
set +x
set -euo pipefail
[ "${CI:-}" = true ] && [ "${SMARTCARE_PUBLIC_HOST:-}" = localhost ] || { echo 'push-ci: disposable localhost CI only' >&2; exit 1; }
case "$(realpath "${SMARTCARE_DATA_DIR:?}")" in "$(realpath "${RUNNER_TEMP:?}")"/*) ;; *) echo 'push-ci: invalid CI data directory' >&2; exit 1;; esac
fixture="${PUSH_CI_DIR:?}"
jar="${1:?patient cookie jar required}"
patient="${2:?patient ID required}"
base=https://localhost
c() { curl -fsS --insecure --noproxy '*' --max-time 15 --cookie "$jar" --cookie-jar "$jar" "$@"; }
field() { node -e 'const fs=require("fs"); const v=JSON.parse(fs.readFileSync(0,"utf8")); process.stdout.write(String(v[process.argv[1]]));' "$1"; }
csrf=$(c "$base/iam/api/session" | field csrfToken)

# There is intentionally no professional subscription in this exactly-one-request scenario.
curl -fsS --insecure --noproxy '*' --max-time 15 -H 'Content-Type: application/json' \
  -d '{"name":"CI Push Professional","email":"ci-push-pro@example.test","password":"ci-push-test-password-123"}' \
  "$base/iam/api/auth/signup" > "$fixture/professional.json"
docker exec smartcare-mongodb mongosh --quiet -u "$MONGO_ROOT_USERNAME" -p "$MONGO_ROOT_PASSWORD" \
  --authenticationDatabase admin smartcare --eval "
    const pro = db.users.findOne({email:'ci-push-pro@example.test'});
    if (!pro || !pro.active || !db.users.findOne({userId:'$patient',role:'PATIENT',active:true})) quit(1);
    db.users.updateOne({_id:pro._id},{\$set:{role:'PROFESSIONAL'}});
    db.assignments.insertOne({professionalId:pro.userId,patientId:'$patient',createdAt:new Date()});
    if (db.device_ownership.countDocuments({deviceId:'sc-ci-001',patientId:'$patient',validTo:null}) !== 1) quit(1);
    if (db.alerts.countDocuments({patientId:'$patient'}) !== 0) quit(1);"

c -H 'Content-Type: application/json' -H "X-CSRF-Token: $csrf" --data-binary "@$fixture/subscription.json" \
  "$base/smartcare/api/me/push-subscriptions" > "$fixture/registered.json"
subscription=$(field id < "$fixture/registered.json")
c "$base/smartcare/api/me/push-subscriptions" > "$fixture/subscriptions.json"
node -e 'const fs=require("fs"); if(JSON.parse(fs.readFileSync(process.argv[1])).subscriptions.length!==1) process.exit(1);' "$fixture/subscriptions.json"
docker exec smartcare-mongodb mongosh --quiet -u "$MONGO_ROOT_USERNAME" -p "$MONGO_ROOT_PASSWORD" \
  --authenticationDatabase admin smartcare --eval "
    const pro=db.users.findOne({email:'ci-push-pro@example.test'});
    if(db.push_subscriptions.countDocuments()!==1 || db.push_subscriptions.countDocuments({userId:pro.userId})!==0) quit(1);"

boot=$(node -e 'console.log(require("crypto").randomUUID())')
started=$(node -e 'console.log(Date.now()-60000)')
alert=''
for sequence in $(seq 1 40); do
  # Consecutive one-second acquisition timestamps, all in the past, avoid CI scheduling gaps.
  node -e 'const fs=require("fs"); fs.writeFileSync(process.argv[1], JSON.stringify({schemaVersion:1,
    deviceId:"sc-ci-001",bootId:process.argv[2],sequence:Number(process.argv[3]),
    acquiredAtUtc:new Date(Number(process.argv[4])+Number(process.argv[3])*1000).toISOString(),
    heartRate:75,spo2:93,quality:"good",reason:null,clockStatus:"synced",source:"simulated"}));' \
    "$fixture/reading.json" "$boot" "$sequence" "$started"
  docker exec -i -e DEVICE_PASSWORD smartcare-mosquitto sh -c \
    'exec mosquitto_pub -h 127.0.0.1 -u sc-ci-001 -P "$DEVICE_PASSWORD" -t smartcare/v1/raw/sc-ci-001 -q 1 -s' < "$fixture/reading.json"
  c "$base/smartcare/api/me/alerts?status=open" > "$fixture/alerts.json"
  alert=$(node -e 'const fs=require("fs"); const a=JSON.parse(fs.readFileSync(process.argv[1])).alerts.find(a=>a.bootId===process.argv[2]&&a.source==="rule-detector"); if(a)process.stdout.write(a.id);' "$fixture/alerts.json" "$boot")
  [ -z "$alert" ] || break
  sleep 0.5
done
[ -n "$alert" ] || { echo 'push-ci: detector did not persist a confirmed alert' >&2; exit 1; }
docker exec smartcare-mongodb mongosh --quiet -u "$MONGO_ROOT_USERNAME" -p "$MONGO_ROOT_PASSWORD" \
  --authenticationDatabase admin smartcare --eval "
    if(db.alerts.countDocuments({patientId:'$patient',bootId:'$boot'})!==1 ||
       !db.alerts.findOne({_id:'$alert',patientId:'$patient',bootId:'$boot',source:'rule-detector'})) quit(1);"

passed=false
for attempt in $(seq 1 30); do
  if docker exec smartcare-push-ci node /test/fake-push.mjs assert /fixture "$alert" > "$fixture/assertion.json" 2>/dev/null; then passed=true; break; fi
  sleep 1
done
[ "$passed" = true ] || { echo 'push-ci: encrypted HTTPS request verification failed' >&2; exit 1; }
# Detect retries/duplicate notifications, not merely the first arrival.
sleep 5
docker exec smartcare-push-ci node /test/fake-push.mjs assert /fixture "$alert" > "$fixture/assertion.json"
c -X DELETE -H "X-CSRF-Token: $csrf" "$base/smartcare/api/me/push-subscriptions/$subscription" >/dev/null
cat "$fixture/assertion.json" # Boolean/count evidence only; no keys, endpoint, headers or identities.
