#!/usr/bin/env bash
# fill.sh DIR TAG: runs docker/server.Dockerfile's build stage online with DIR as its m2 context, then copies the
# repository it filled back into DIR. DIR is left as it was when the build fails.
set -euo pipefail
dir=$1 tag=$2
# A healthy fill takes under a minute. The bound lets the action's second attempt run inside the job's 20 minutes when
# Maven hangs without output (one T1 run on main hung for all 20). timeout signals its whole process group, docker build
# included, and BuildKit cancels the build when its client goes.
limit=8m
rc=0
timeout --kill-after=30s "$limit" \
  docker build --target build --build-context m2="$dir" -f docker/server.Dockerfile -t "$tag" . || rc=$?
if [ "$rc" = 124 ] || [ "$rc" = 137 ]; then
  msg="the online Maven build ran past its $limit limit and was stopped"
  echo "::error::$msg"
  [ -z "${GITHUB_STEP_SUMMARY:-}" ] || echo "Server Maven repository: $msg" >> "$GITHUB_STEP_SUMMARY"
fi
[ "$rc" = 0 ] || exit "$rc"
id=$(docker create "$tag")
trap 'docker rm "$id" >/dev/null; docker rmi "$tag" >/dev/null' EXIT
docker cp "$id:/root/.m2/repository/." "$dir/"
# Records of failed lookups are no cache: Maven would not retry them for a day (as tests/native/lib/host.sh).
find "$dir" -type f \( -name '*.lastUpdated' -o -name resolver-status.properties \) -delete
du -sh "$dir"
