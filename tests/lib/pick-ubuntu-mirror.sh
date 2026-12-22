#!/usr/bin/env bash
# Usage: MDMESH_TEST_UBUNTU_MIRROR="URL [URL...]" tests/lib/pick-ubuntu-mirror.sh IMAGE
# Prints the mirror that IMAGE's apt should use now (for ubuntu-mirror.sh): of several, the fastest, each timed on the
# host for up to 5 s on Ubuntu's universe package index (19 MB). The speeds go to stderr. Prints nothing for an image
# that isn't Ubuntu or when the variable is empty; one mirror is used as it is.
#
# Why: any one mirror is slow at times (under 200 kB/s), for minutes or hours, and may turn slow during a job, so the
# suites ask before each container. apt can't do this: it leaves a mirror that fails or stalls, never a slow one.
set -euo pipefail
case "${1:?usage: pick-ubuntu-mirror.sh IMAGE}" in *ubuntu*) ;; *) exit 0 ;; esac
read -ra mirrors <<< "${MDMESH_TEST_UBUNTU_MIRROR:-}"
[ "${#mirrors[@]}" -gt 1 ] || { echo "${mirrors[*]}"; exit 0; }
best=${mirrors[0]} top=0
for m in "${mirrors[@]}"; do
  # A download cut off at 5 s still reports its speed; an error (no connection, a 404) counts as 0.
  rc=0
  bps=$(curl -fs -o /dev/null --max-time 5 -w '%{speed_download}' "${m%/}/dists/noble/universe/binary-amd64/Packages.gz") || rc=$?
  case "$rc" in 0|28) bps=${bps%%.*} why= ;; *) bps=0 why=" (curl error $rc)" ;; esac
  echo "Ubuntu mirror $m: $((bps / 1000)) kB/s$why" >&2
  if [ "$bps" -gt "$top" ]; then best=$m top=$bps; fi
done
echo "Ubuntu mirror: using $best, the fastest now" >&2
[ "$top" -ge 1000000 ] || echo "::warning::Every Ubuntu mirror is slow now (the best: $((top / 1000)) kB/s)" >&2
echo "$best"
