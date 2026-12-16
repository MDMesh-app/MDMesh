#!/usr/bin/env bash
# release/changelog-section.sh's --history and --unchanged against a fixture repository.
#
# Usage: tests/changelog/section-test.sh
#
# Checks that --history fails while a tag older than the release has no section (a patch not merged forward) or two,
# and ignores tags older than the file's oldest section; and that --unchanged passes a new released section but fails
# an edited, re-dated or dropped one, or a line under Unreleased (it belongs in changes/); and that --fragments passes
# fragments but fails a file towncrier would render wrongly or not at all; and that --check passes a release candidate's
# tag only while it points at the run's commit. Needs: bash, git.
set -euo pipefail
HERE=$(cd -P -- "$(dirname -- "$0")" && pwd)
S="$HERE/../../release/changelog-section.sh"
WORK=$(mktemp -d)
cleanup() { rm -r -- "$WORK"; }
trap cleanup EXIT
FAILS=0
fail() { FAILS=$((FAILS + 1)); printf 'FAIL: %s\n' "$*" >&2; }
# expect WANT_RC PATTERN NAME ARGS...: the script exits WANT_RC and its output matches PATTERN.
expect() {
  local want="$1" pat="$2" name="$3" out rc=0; shift 3
  out=$(CHANGELOG="$WORK/CHANGELOG.md" "$S" "$@" 2>&1) || rc=$?
  [ "$rc" = "$want" ] || fail "$name: exited $rc, wanted $want: $out"
  grep -qE -- "$pat" <<< "$out" || fail "$name: said: $out"
}
notes() { printf '# Changelog\n\n## Unreleased\n\n%s## v1.1.0 — 2026-02-01\n\nFixes\n- b\n\n## v1.0.0 — 2026-01-01\n\nNew\n- a\n' "$1"; }

cd "$WORK"
git init -q .
notes "" > CHANGELOG.md
git add -A && git -c user.name=t -c user.email=t@example.com commit -qm base
for t in v0.9.0 v1.0.0 v1.1.0 v1.1.1; do git tag "$t"; done

expect 1 'v1[.]1[.]1 [(]0 sections[)]' 'a patch not merged forward' --history v1.2.0
expect 0 'from v1[.]0[.]0 to before v1[.]1[.]1' 'only older tags, not v0.9.0' --history v1.1.1
notes $'## v1.1.1 — 2026-02-02\n\nSecurity\n- c\n\n' > CHANGELOG.md
expect 0 'has its one' 'the patch merged forward' --history v1.2.0
notes $'## v1.1.1 — 2026-02-02\n\n- c\n\n## v1.1.1 — 2026-02-02\n\n- c\n\n' > CHANGELOG.md
expect 1 'v1[.]1[.]1 [(]2 sections[)]' 'a section twice' --history v1.2.0

notes $'## v1.1.1 — 2026-02-02\n\nSecurity\n- c\n\n' > CHANGELOG.md
expect 0 'unchanged, and Unreleased is empty' 'a new section' --unchanged HEAD
notes $'Fixes\n- a new line\n\n' > CHANGELOG.md
expect 1 'lines under Unreleased' 'a line under Unreleased' --unchanged HEAD
notes $'<!-- pending #1 -->\n\n' > CHANGELOG.md
expect 1 'lines under Unreleased' 'a pending marker under Unreleased' --unchanged HEAD
notes "" | sed 's/^- b$/- b\n- a line a merge put here/' > CHANGELOG.md
expect 1 'v1[.]1[.]0 section changed' 'a line added to a released section' --unchanged HEAD
notes "" | sed 's/2026-01-01/2026-01-02/' > CHANGELOG.md
expect 1 'v1[.]0[.]0 section changed' 'a released section re-dated' --unchanged HEAD
notes "" | sed '/^## v1.0.0/,$d' > CHANGELOG.md
expect 1 "no '## v1[.]0[.]0' section" 'a released section dropped' --unchanged HEAD

git -c user.name=t -c user.email=t@example.com tag -a v1.2.0-rc.1 -m 'Testing: #1'
expect 0 'release candidate: no CHANGELOG.md section' 'a release candidate on its commit' --check v1.2.0-rc.1 HEAD
git -c user.name=t -c user.email=t@example.com tag -a v1.2.0-beta.1 -m x
expect 1 'a release candidate is vX.Y.0-rc.N' 'a suffix other than -rc.N' --check v1.2.0-beta.1 HEAD
git -c user.name=t -c user.email=t@example.com commit -q --allow-empty -m next
expect 1 'v1[.]2[.]0-rc[.]1 no longer points at HEAD' 'a release candidate moved off the commit' --check v1.2.0-rc.1 HEAD
expect 1 'not an annotated tag' 'a release candidate not fetched' --check v1.2.0-rc.2 HEAD

mkdir -p frag
printf '# x\n' > frag/README.md
printf 'A fix.\n' > frag/401.fixes.md
printf 'More.\n' > frag/kiosk-reboot.under-the-hood.1.md
expect 0 'every file in changes/ is a fragment' 'fragments' --fragments frag
for bad in x.fixes x.fixes.txt x.fixes.md.orig .x.fixes.md; do
  printf 'A line.\n' > "frag/$bad"
  expect 1 "changes/[.]?x[.]fixes.* is not a fragment" "a file named $bad" --fragments frag
  rm -- "frag/$bad"
done
printf ' \n\n' > frag/9.fixes.md
expect 1 'changes/9[.]fixes[.]md is empty' 'an empty fragment' --fragments frag
rm -- frag/9.fixes.md
mkdir frag/sub.fixes.md
expect 1 'changes/sub[.]fixes[.]md is not a fragment' 'a directory' --fragments frag
rmdir frag/sub.fixes.md

[ "$FAILS" = 0 ] || { echo "$FAILS failed" >&2; exit 1; }
echo "changelog-section --history, --unchanged, --fragments and --check of a release candidate: ok"
