#!/usr/bin/env bash
# CI (release-smoke): checks the privileges of smartcare-api and smartcare-iam on the running
# MongoDB (TASK 03, D5 and D6; deploy/mongo/smartcare-roles.json). Passwords reach the container
# by variable name only. Exit 1 when any account can do more, or less, than its role says.
set -euo pipefail

# CI only. A "denied" check runs the real command (dropDatabase, drop, delete, update), so on a
# database where a privilege was wrongly granted it would destroy data; the "allowed" insert
# also leaves a privilege.check audit event that nobody can delete. GitHub Actions sets CI=true.
if [ "${CI:-}" != true ]; then
  echo "mongo-privileges.sh: CI only (CI=true); never run it against a database that holds real data" >&2
  exit 2
fi

here="$(cd "$(dirname "$0")" && pwd)"
container="${SMARTCARE_MONGO_CONTAINER:-smartcare-mongodb}"
: "${MONGO_API_PASSWORD:?}" "${MONGO_IAM_PASSWORD:?}"
export MONGO_API_PASSWORD MONGO_IAM_PASSWORD

docker cp "$here/mongo-privileges.js" "$container:/tmp/mongo-privileges.js" >/dev/null
status=0
for account in api iam; do
  docker exec -e SMARTCARE_ACCOUNT="$account" -e MONGO_API_PASSWORD -e MONGO_IAM_PASSWORD \
    "$container" mongosh --quiet /tmp/mongo-privileges.js || status=1
done
docker exec "$container" rm -f /tmp/mongo-privileges.js
exit "$status"
