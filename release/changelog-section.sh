#!/usr/bin/env bash
# One release's section of CHANGELOG.md, as its tag annotation and GitHub release notes must read it.
#   release/changelog-section.sh 1.2.3            print "v1.2.3", a blank line, then the body of "## v1.2.3 …"
#   release/changelog-section.sh --check v1.2.3[-rc.N] [SHA]
#       fail unless tag v1.2.3's annotation matches the CHANGELOG.md of the commit it tags, and (with SHA) that commit
#       is SHA. release.yml runs this in the gate job, at the start of the release job and before publishing. A release
#       candidate has no section, so only its tag and SHA are checked (RELEASING.md, Release candidates).
#   release/changelog-section.sh --history vX.Y.Z
#       fail unless every v* tag older than X.Y.Z, back to CHANGELOG.md's oldest '## v' section, has exactly one section
#       in CHANGELOG.md: a patch tagged from maint/vX.Y is merged forward before the next release. release.yml's gate.
#   release/changelog-section.sh --unchanged BASE
#       fail unless every '## v' section of BASE's CHANGELOG.md, heading and body, is still in CHANGELOG.md as it was.
#       A PR may add a released section (a release, a patch merged forward) but not change one, and Unreleased stays
#       empty: a PR's line is a file in changes/ (changes/README.md). t0-fast's changelog job.
#   release/changelog-section.sh --fragments [DIR]
#       fail unless every file in DIR (default changes/) but README.md is a fragment named <name>.<type>[.<n>].md with
#       some text in it. towncrier renders x.fixes, x.fixes.txt or a merge's x.fixes.md.orig too, and an empty file
#       as a bare "-"; it refuses an unknown type itself. t0-fast's changelog job.
# Tag with (RELEASING.md): n=$(release/changelog-section.sh 1.2.3) && git tag -a v1.2.3 --cleanup=whitespace -m "$n" SHA
# A released section may not contain HTML comments, so a leftover <!-- pending … --> marker fails here.
# Printing a section warns on stderr when it runs past 120 lines (RELEASING.md, Writing the notes).
# The comparison ignores CRs, trailing spaces and runs of blank lines.
set -euo pipefail

die() { echo "changelog-section: $*" >&2; exit 1; }

# CRs and trailing whitespace off, runs of blank lines squeezed to one, leading/trailing blank lines dropped.
norm() { awk '{ sub(/\r$/, ""); sub(/[ \t]+$/, "") }
  $0 == "" { blank = 1; next }
  { if (seen && blank) print ""; print; seen = 1; blank = 0 }'; }

# section VERSION < CHANGELOG.md
section() {
  local v="$1" re out n
  re="^## v${v//./[.]}([[:space:]]|\$)"
  out=$(sed 's/\r$//')
  n=$(printf '%s\n' "$out" | grep -cE "$re" || true)
  [ "$n" -gt 0 ] || die "no '## v$v' section in CHANGELOG.md"
  [ "$n" -eq 1 ] || die "'## v$v' appears $n times in CHANGELOG.md"
  # awk reads to the end (no exit): stopping early would leave printf writing to a closed pipe, and with pipefail
  # its SIGPIPE fails the script once CHANGELOG.md outgrows the pipe buffer.
  out=$(printf '%s\n' "$out" \
    | awk -v re="$re" '$0 ~ re { on = 1; next } on && /^## / { on = 0; done = 1 } on && !done' | norm)
  [ -n "$out" ] || die "the '## v$v' section in CHANGELOG.md is empty"
  if [[ "$out" == *'<!--'* ]]; then
    die "the '## v$v' section has an HTML comment. Drop the lines of PRs that didn't make it and remove every marker."
  fi
  printf 'v%s\n\n%s\n' "$v" "$out"
}

valid() { printf '%s' "$1" | grep -Eq '^[0-9]+\.[0-9]+\.[0-9]+$' || die "version must be X.Y.Z (got '$1')"; }

root=$(cd "$(dirname "$0")/.." && pwd)
file="${CHANGELOG:-$root/CHANGELOG.md}"
# The released versions in a CHANGELOG.md on stdin, one per line, as their headings list them.
versions() { sed -nE 's/\r$//; s/^## v([0-9]+\.[0-9]+\.[0-9]+)([[:space:]].*)?$/\1/p'; }
# heading VERSION < CHANGELOG.md: the section's heading line, as `section` finds it.
heading() { sed 's/\r$//; s/[ \t]*$//' | grep -E "^## v${1//./[.]}([[:space:]]|\$)"; }

if [ "${1:-}" = "--history" ]; then
  v="${2:?usage: changelog-section.sh --history vX.Y.Z}"; v="${v#v}"; valid "$v"
  have=$(versions < "$file")
  oldest=$(printf '%s\n' "$have" | sort -V | head -n 1)
  [ -n "$oldest" ] || die "no '## v' section in CHANGELOG.md"
  bad=""
  for t in $(git tag -l 'v*' | sed -n 's/^v//p' | grep -E '^[0-9]+\.[0-9]+\.[0-9]+$' | sort -V); do
    [ "$(printf '%s\n%s\n' "$oldest" "$t" | sort -V | head -n 1)" = "$oldest" ] || continue
    [ "$(printf '%s\n%s\n' "$t" "$v" | sort -V | head -n 1)" = "$t" ] && [ "$t" != "$v" ] || continue
    n=$(printf '%s\n' "$have" | grep -cxF "$t" || true)
    [ "$n" = 1 ] || bad="$bad v$t ($n sections)"
  done
  [ -z "$bad" ] || die "CHANGELOG.md needs exactly one section for each release before v$v:$bad. Merge a patch's tag forward (RELEASING.md, Patch releases)."
  echo "every release from v$oldest to before v$v has its one CHANGELOG.md section"
  exit 0
fi

if [ "${1:-}" = "--unchanged" ]; then
  base="${2:?usage: changelog-section.sh --unchanged BASE}"
  old=$(git show "$base:CHANGELOG.md") || die "no CHANGELOG.md at $base"
  new=$(cat "$file")
  bad=0
  for v in $(printf '%s\n' "$old" | versions); do
    a=$(printf '%s\n' "$old" | heading "$v"; printf '%s\n' "$old" | section "$v")
    if ! b=$(printf '%s\n' "$new" | section "$v"); then bad=1; continue; fi
    b="$(printf '%s\n' "$new" | heading "$v")"$'\n'"$b"
    [ "$a" = "$b" ] && continue
    echo "changelog-section: the released v$v section changed (- $base, + now). New lines go in changes/:" >&2
    diff -u <(printf '%s\n' "$a") <(printf '%s\n' "$b") | tail -n +3 >&2 || true
    bad=1
  done
  if printf '%s\n' "$new" | awk '/^## Unreleased/ { u = 1; next } /^## / { u = 0 } u && /[^ \t\r]/ { f = 1 } END { exit !f }'; then
    echo "changelog-section: CHANGELOG.md has lines under Unreleased. A PR's line is a file in changes/ (changes/README.md)." >&2
    bad=1
  fi
  [ "$bad" = 0 ] || exit 1
  echo "every released section of $base's CHANGELOG.md is unchanged, and Unreleased is empty"
  exit 0
fi

if [ "${1:-}" = "--fragments" ]; then
  dir="${2:-$root/changes}"
  bad=0
  for f in "$dir"/* "$dir"/.[!.]*; do
    [ -e "$f" ] || continue
    n=${f##*/}
    [ "$n" = README.md ] && continue
    if [ ! -f "$f" ] || ! printf '%s\n' "$n" | grep -Eqx '[^.].*\.[a-z-]+(\.[0-9]+)?\.md'; then
      echo "changelog-section: changes/$n is not a fragment: name it <name>.<type>.md (changes/README.md)" >&2; bad=1
    elif ! grep -q '[^[:space:]]' "$f"; then
      echo "changelog-section: changes/$n is empty: write the line in it, or delete it" >&2; bad=1
    fi
  done
  [ "$bad" = 0 ] || exit 1
  echo "every file in changes/ is a fragment"
  exit 0
fi

if [ "${1:-}" = "--check" ]; then
  tag="${2:?usage: changelog-section.sh --check vX.Y.Z[-rc.N]}"
  v="${tag#v}"; rc=${v#"${v%%-*}"}; v=${v%%-*}; valid "$v"; tag="v$v$rc"
  [ -z "$rc" ] || printf '%s' "$rc" | grep -Eqx -- '-rc\.[0-9]+' || die "a release candidate is vX.Y.0-rc.N (got '$tag')"
  [ "$(git cat-file -t "refs/tags/$tag" 2>/dev/null)" = tag ] \
    || die "$tag is not an annotated tag here (git fetch --force origin refs/tags/$tag:refs/tags/$tag)"
  if [ -n "${3:-}" ]; then
    [ "$(git rev-parse "refs/tags/$tag^{commit}")" = "$(git rev-parse "$3^{commit}")" ] \
      || die "$tag no longer points at $3, the commit this run checked out (the tag was moved)"
  fi
  [ -z "$rc" ] || { echo "$tag is a release candidate: no CHANGELOG.md section to match"; exit 0; }
  want=$(git show "refs/tags/$tag^{commit}:CHANGELOG.md" 2>/dev/null) || die "the commit $tag tags has no CHANGELOG.md"
  want=$(printf '%s\n' "$want" | section "$v" | norm)
  got=$(git tag -l --format='%(contents)' "$tag" \
    | sed -E '/^-----BEGIN (PGP SIGNATURE|SSH SIGNATURE|SIGNED MESSAGE)-----/,$d' | norm)
  if [ "$got" != "$want" ]; then
    echo "changelog-section: $tag's annotation differs from its CHANGELOG.md section (- tag, + changelog):" >&2
    diff -u <(printf '%s\n' "$got") <(printf '%s\n' "$want") | tail -n +3 >&2 || true
    echo "Re-tag from the changelog: RELEASING.md, \"If a changelog check fails\"." >&2
    exit 1
  fi
  echo "$tag annotation matches CHANGELOG.md"
  exit 0
fi

v="${1:?usage: changelog-section.sh X.Y.Z | --check vX.Y.Z | --history vX.Y.Z | --unchanged BASE | --fragments [DIR]}"
v="${v#v}"; valid "$v"
out=$(section "$v" < "$file")
printf '%s\n' "$out"
# A warning on stderr only, so `n=$(release/changelog-section.sh X.Y.Z)` still tags with the section as it is.
lines=$(printf '%s\n' "$out" | wc -l)
[ "$lines" -le 120 ] || echo "changelog-section: v$v's notes are $lines lines; aim for about 100 (RELEASING.md, Writing the notes)" >&2
