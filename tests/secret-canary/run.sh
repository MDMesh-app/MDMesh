#!/usr/bin/env bash
# scripts/secret-canary.sh on logs of the test's own, with fake values: a planted secret fails and is named with its
# file, clean logs and Tomcat's access log (which the server image still writes) pass, and a missing secrets file, log
# path or a log path with nothing to search fails. No case's output ever contains a secret's value.
#
# Usage: tests/secret-canary/run.sh
# Needs bash and coreutils; no docker, no network, no root.
set -euo pipefail
unset CDPATH
ROOT=$(cd -P -- "$(dirname -- "$0")/../.." && pwd)
OUT=$(mktemp -d)
trap 'rm -rf -- "$OUT"' EXIT
FAILS=0

# Fake values: one with regex characters (matched as text only), one that starts with "-", one with "=" in it.
printf '%s\n' 'adminPassword=fake.pw*1' 'deviceSecret=-fakeDeviceSecret42' 'jwt=fake.jwt.sig==' > "$OUT/secrets"

# case_ NAME WANT_EXIT WANT_OUTPUT [SECRETS_FILE [LOG_PATH...]]: runs the canary on the logs case_ left in $OUT/logs
# (or the given paths) and checks its exit status, that its output has WANT_OUTPUT, and that it has no secret's value.
case_() {
  local name=$1 want_exit=$2 want=$3 secrets=${4:-$OUT/secrets} got rc=0 v
  shift $(($# < 4 ? $# : 4))
  got=$("$ROOT/scripts/secret-canary.sh" "$secrets" "${@:-$OUT/logs}" 2>&1) || rc=$?
  if [ "$rc" != "$want_exit" ] || [[ $got != *"$want"* ]]; then
    echo "FAIL [$name]: exit $rc (want $want_exit), output '$got' (want '...$want...')" >&2; FAILS=$((FAILS + 1))
  fi
  while IFS= read -r v; do
    [[ $got != *"${v#*=}"* ]] || { echo "FAIL [$name]: the output has the value of ${v%%=*}" >&2; FAILS=$((FAILS + 1)); }
  done < "$OUT/secrets"
}
logs() { rm -rf -- "$OUT/logs"; mkdir -p "$OUT/logs/tomcat-logs"; printf 'server started\n' > "$OUT/logs/compose.log"; }

logs
case_ clean 0 'none of 3 secrets in'
logs; printf 'auth for fakeXpwww1\n' >> "$OUT/logs/compose.log"
case_ regex-chars-are-text 0 'none of 3 secrets in'
logs; printf 'INFO login body {"password":"fake.pw*1"}\n' > "$OUT/logs/tomcat-logs/catalina.2026-12-01.log"
case_ planted 1 "adminPassword is in $OUT/logs/tomcat-logs/catalina.2026-12-01.log"
logs; printf 'login body {"password":"FAKE.PW*1"}\n' >> "$OUT/logs/compose.log"
case_ any-case 1 "adminPassword is in $OUT/logs/compose.log"
logs; printf 'checkin Bearer -fakeDeviceSecret42\n' >> "$OUT/logs/compose.log"
case_ leading-dash 1 "deviceSecret is in $OUT/logs/compose.log"
logs; printf 'Authorization: fake.jwt.sig==\n' >> "$OUT/logs/compose.log"
case_ equals-in-value 1 "jwt is in $OUT/logs/compose.log"
logs; printf 'GET /rest/public/qr/fake.jwt.sig== HTTP/1.1\n' > "$OUT/logs/tomcat-logs/localhost_access_log.2026-12-01.txt"
case_ access-log-skipped 0 'none of 3 secrets in'
logs; : > "$OUT/empty"
case_ no-secrets 1 'no secrets in' "$OUT/empty"
case_ no-logs 1 "no logs to search at $OUT/missing" "$OUT/secrets" "$OUT/logs" "$OUT/missing"
: > "$OUT/logs/compose.log"
case_ empty-log 1 "no logs to search at $OUT/logs/compose.log" "$OUT/secrets" "$OUT/logs/compose.log"
printf 'GET /qr/x HTTP/1.1\n' > "$OUT/logs/tomcat-logs/localhost_access_log.2026-12-01.txt"
case_ access-log-only 1 "no logs to search at $OUT/logs/tomcat-logs" "$OUT/secrets" "$OUT/logs/tomcat-logs"
logs; printf 'no-equals-sign\n' > "$OUT/bad"
case_ not-name-value 1 'line 1 of' "$OUT/bad"

[ "$FAILS" = 0 ] || exit 1
echo "secret-canary test: 12 cases passed"
