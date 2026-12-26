#!/usr/bin/env bash
# Usage: tests/lib/at-once.sh "COMMAND" ["COMMAND"...]
# Runs the commands at the same time and exits 1 if any of them failed. Only for suites that share nothing: no port,
# no directory they both write, no container name. A command counts as finished once everything it started has ended
# or closed its output, so a suite sends a background helper's output to /dev/null.
#
# Each output line is printed as it comes, after its command's number, so a suite that hangs shows how far it got.
# GitHub's ::error:: lines keep their place at the start of the line, or GitHub would not read them.
set -euo pipefail
[ $# -gt 0 ] || { echo "usage: at-once.sh COMMAND [COMMAND...]" >&2; exit 2; }
pids=() i=0
for cmd in "$@"; do
  i=$((i + 1)); echo "[$i] $cmd"
  (bash -c "$cmd" 2>&1 | sed -u "/^::/!s/^/[$i] /") &
  pids+=("$!")
done
rc=0 i=0
# One wait per command: a bare `wait` returns 0 whatever failed.
for pid in "${pids[@]}"; do
  i=$((i + 1))
  if wait "$pid"; then echo "[$i] passed"; else echo "::error::failed: ${!i}"; rc=1; fi
done
exit "$rc"
