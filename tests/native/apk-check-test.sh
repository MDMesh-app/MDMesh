#!/usr/bin/env bash
# The T2 rig's release-APK check (apk_fetch_check in tests/native/lib/host.sh): a fetched APK passes, GitHub's rate
# limit or its asset CDN's HTTP 618 in the guest's install log is a WARN SKIP, and any other failure (a 404, say) still
# fails. `guest install-log` is stubbed with a file.
#
# Usage: tests/native/apk-check-test.sh
# Needs bash and coreutils; no docker, no network, no root.
set -euo pipefail
unset CDPATH
HERE=$(cd -P -- "$(dirname -- "$0")" && pwd)
OUT=$(mktemp -d)
trap 'rm -rf -- "$OUT"' EXIT
# shellcheck source=tests/native/lib/host.sh
. "$HERE/lib/host.sh"
guest() { [ "$1" = install-log ] && cat "$OUT/install.log"; }
FAILS=0

# case_ NAME OUT_LINE LOG_LINE WANT_FAILS WANT_LOG: the run's output and install log, then the check's FAIL count and
# the start of what it logged.
case_() {
  local before=$CHECK_FAILS got
  printf '%s\n' "$2" > "$OUT/run.out"; printf 'ALTER ROLE\n%s\n' "$3" > "$OUT/install.log"; : > "$OUT/t2.log"
  apk_fetch_check run 2>/dev/null
  got=$(sed -E 's/^\[t2 [^]]*\] +//' "$OUT/t2.log")
  if [ $((CHECK_FAILS - before)) != "$4" ] || [ "${got#"$5"}" = "$got" ]; then
    echo "FAIL [$1]: fails $((CHECK_FAILS - before)) (want $4), logged '$got' (want '$5...')" >&2; FAILS=$((FAILS + 1))
  fi
}
nofetch='  · Could not download the release manifest or its signature (details in /var/log/mdmesh-install.log)'
case_ fetched '  ✓ release agent APK fetched: manifest signature verified' '' 0 'PASS run fetched'
case_ rate-limit '  · GitHub refused the release lookup for o/r (HTTP 403: a rate limit; a GITHUB_TOKEN raises it)' '' 0 \
  'WARN SKIP run fetched and verified the release APK: GitHub'"'"'s rate limit'
case_ cdn-618 "$nofetch" 'curl: (22) The requested URL returned error: 618' 0 \
  'WARN SKIP run fetched and verified the release APK: GitHub'"'"'s asset CDN refused the download (CDN 618 jwt'
case_ 404 "$nofetch" 'curl: (22) The requested URL returned error: 404' 1 'FAIL run fetched and verified the release APK (got '"'"'no: · Could not download'
case_ 6180 "$nofetch" 'curl: (22) The requested URL returned error: 6180' 1 'FAIL run fetched'
case_ no-log "$nofetch" '' 1 'FAIL run fetched'

[ "$FAILS" = 0 ] || exit 1
echo "apk-check-test: 6 cases passed"
