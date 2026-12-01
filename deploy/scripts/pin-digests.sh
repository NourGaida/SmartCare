#!/usr/bin/env bash
# Resolves every image tag in deploy/versions.env to its registry digest and prints a
# versions file with tag@sha256 references. Review the output and commit it as versions.env.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
while IFS= read -r line; do
  case "$line" in
    *_IMAGE=*)
      name="${line%%=*}"; ref="${line#*=}"; ref="${ref%%@*}"
      docker pull --quiet "$ref" >/dev/null
      digest=$(docker image inspect --format '{{index .RepoDigests 0}}' "$ref")
      echo "$name=$ref@${digest#*@}" ;;
    *) echo "$line" ;;
  esac
done < "$here/../versions.env"
