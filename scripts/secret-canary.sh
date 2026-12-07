#!/usr/bin/env bash
#
# T1's secret canary: fails when a secret the run handled (a password, token or device secret) is in its logs. It names
# the secret and the file, never the value.
#
# Usage: scripts/secret-canary.sh SECRETS_FILE LOG_PATH...
# SECRETS_FILE holds name=value lines (scripts/agent-v1-e2e.sh writes them when E2E_SECRETS_FILE is set). Each LOG_PATH
# is a file or a directory, searched recursively.
set -euo pipefail
[ $# -ge 2 ] || { echo "usage: $0 SECRETS_FILE LOG_PATH..." >&2; exit 2; }
secrets=$1; shift
fail(){ echo "::error::secret canary: $*"; exit 1; }
[ -s "$secrets" ] || fail "no secrets in '$secrets', so nothing to check (did the suite export them?)"
# Each path must hold a non-empty file to search, else a failed log collection would pass.
for p in "$@"; do [ -n "$(find "$p" -type f ! -name 'localhost_access_log*' -size +0c -print -quit 2>/dev/null)" ] \
  || fail "no logs to search at $p"; done
n=0 found=0
while IFS= read -r line || [ -n "$line" ]; do
  n=$((n + 1)) name=${line%%=*} value=${line#*=}
  [ "$name" != "$line" ] && [ -n "$name" ] && [ -n "$value" ] || fail "line $n of $secrets is not name=value"
  # The value goes to grep on stdin, never on a command line; any case, as a hash may be logged in lower case. Tomcat's
  # access log is skipped: it records request lines (a QR key in a /qr/ URL, say), and the server image still keeps
  # Tomcat's stock AccessLogValve. Search it too once the image drops that valve.
  files=$(printf '%s\n' "$value" | grep -rliF -f - --exclude='localhost_access_log*' -- "$@") || [ $? = 1 ] \
    || fail "grep could not read the logs"
  while IFS= read -r f; do
    [ -z "$f" ] || { echo "::error::secret canary: $name is in $f"; found=1; }
  done <<< "$files"
done < "$secrets"
[ "$found" = 0 ] || fail "secrets in the logs (named above): log ids or logFingerprint, never the value"
echo "secret canary: none of $n secrets in $*"
