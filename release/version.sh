#!/usr/bin/env sh
# semver X.Y.Z → monotonic Android versionCode (major*10000 + minor*100 + patch), with the patch at most 89.
# A release candidate X.Y.0-rc.N (N from 1 to 9) comes just below its release: code(X.Y.0) − 10 + N, so 0.7.0-rc.1 is
# 691, above every 0.6.x and below 0.7.0's 700 (RELEASING.md, Release candidates).
set -eu
v="${1:?usage: version.sh X.Y.Z | X.Y.0-rc.N}"
die() { echo "version.sh: $*" >&2; exit 1; }
rc=0
case $v in
  *-rc.[1-9]) rc=${v##*-rc.}; v=${v%-rc.*} ;;
  *-*) die "a release candidate is X.Y.0-rc.N, N from 1 to 9 (got '$1')" ;;
esac
printf '%s\n' "$v" | grep -Eqx '(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)' || die "not X.Y.Z (got '$1')"
IFS=. read -r MA MI PA <<INNER
$v
INNER
[ "$PA" -le 89 ] || die "patch $PA is above 89: its code would reach the next release's candidates (got '$1')"
[ "$rc" = 0 ] || [ "$PA" = 0 ] || die "release candidates are for X.Y.0 only (got '$1')"
[ "$rc" = 0 ] || rc=$((rc - 10))
echo $(( MA*10000 + MI*100 + PA + rc ))
