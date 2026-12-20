#!/usr/bin/env bash
# release/liquibase-unchanged.py against a fixture repository.
#
# Usage: tests/liquibase/unchanged-test.sh
#
# Checks that it passes an untouched tree, a new changeSet at the end and a property with a new name, and fails, naming
# the changeSet, property or file, an edited, removed or self-closing-edited changeSet, a changed or removed changelog
# property, a released property name defined again, a changed sqlFile, a removed changelog and a changed
# logicalFilePath; and that it refuses a tree with no tags. Needs: bash, git, python3.
set -euo pipefail
HERE=$(cd -P -- "$(dirname -- "$0")" && pwd)
S="$HERE/../../release/liquibase-unchanged.py"
WORK=$(mktemp -d)
cleanup() { rm -r -- "$WORK"; }
trap cleanup EXIT
FAILS=0
fail() { FAILS=$((FAILS + 1)); printf 'FAIL: %s\n' "$*" >&2; }
# expect WANT_RC PATTERN NAME: the script exits WANT_RC and its output matches PATTERN.
expect() {
  local want="$1" pat="$2" name="$3" out rc=0
  out=$("$S" 2>&1) || rc=$?
  [ "$rc" = "$want" ] || fail "$name: exited $rc, wanted $want: $out"
  grep -qE -- "$pat" <<< "$out" || fail "$name: said: $out"
}
L=m/src/main/resources/liquibase
changelog() {
  printf '<?xml version="1.0" encoding="UTF-8"?>\n'
  printf '<databaseChangeLog xmlns="http://www.liquibase.org/xml/ns/dbchangelog" logicalFilePath="%s">\n' "$1"
  printf '    <property name="url" value="http://a" context="c"/>\n'
  printf '    <changeSet id="1" author="a">\n        <sql>CREATE TABLE t (id int);</sql>\n    </changeSet>\n'
  printf '    <changeSet id="2" author="a"><sqlFile path="two.sql" relativeToChangelogFile="true"/></changeSet>\n'
  printf '    <changeSet id="3" author="b"/>\n%s</databaseChangeLog>\n' "$2"
}
reset() { git checkout -q HEAD -- . && git clean -qfd; }

cd "$WORK"
git init -q .
expect 1 'no released changeSets' 'no tags'
mkdir -p "$L"
changelog db.changelog.xml "" > "$L/db.changelog.xml"
echo 'SELECT 2;' > "$L/two.sql"
git add -A && git -c user.name=t -c user.email=t@example.com commit -qm base
git tag v1.0.0

expect 0 '^ok$' 'untouched'
changelog db.changelog.xml $'    <changeSet id="4" author="a"><sql/></changeSet>\n' > "$L/db.changelog.xml"
echo 'SELECT 5;' > "$L/five.sql"
expect 0 '^ok$' 'a new changeSet and a new file'
reset
sed -i 's|^    <property .*|&\n    <property name="url2" value="http://b"/>|' "$L/db.changelog.xml"
expect 0 '^ok$' 'a new property'
reset
sed -i 's|http://a|http://b|' "$L/db.changelog.xml"
expect 1 'property name=url changed [(]released in v1[.]0[.]0[)]' 'a changed property value'
reset
sed -i '/<property /d' "$L/db.changelog.xml"
expect 1 'property name=url removed' 'a removed property'
reset
sed -i 's|^    <property .*|    <property name="url" value="http://b"/>\n&|' "$L/db.changelog.xml"
expect 1 'property name=url changed' 'a released property name defined again before it'
reset
sed -i 's|^    <property .*|&\n    <property name="url" value="http://b"/>|' "$L/db.changelog.xml"
expect 1 'property name=url changed' 'a released property name defined again after it'
reset
sed -i 's/id int/id bigint/' "$L/db.changelog.xml"
expect 1 'changeSet id=1 author=a changed [(]released in v1[.]0[.]0[)]' 'an edited changeSet'
reset
sed -i 's/    <changeSet id="1" author="a">/    <changeSet id="1" author="a" >/' "$L/db.changelog.xml"
expect 1 'changeSet id=1 author=a changed' 'an edited start tag'
reset
sed -i 's|<changeSet id="3" author="b"/>|<changeSet id="3" author="b" />|' "$L/db.changelog.xml"
expect 1 'changeSet id=3 author=b changed' 'an edited self-closing changeSet'
reset
sed -i '/id="2"/d' "$L/db.changelog.xml"
expect 1 'changeSet id=2 author=a removed' 'a removed changeSet'
reset
echo 'SELECT 22;' > "$L/two.sql"
expect 1 'two[.]sql: changed' 'a changed sqlFile'
reset
git rm -q "$L/two.sql"
expect 1 'two[.]sql: removed' 'a removed sqlFile'
reset
changelog other.xml "" > "$L/db.changelog.xml"
expect 1 "logicalFilePath 'db.changelog.xml' became 'other.xml'" 'a new logicalFilePath'
reset
git rm -q "$L/db.changelog.xml"
expect 1 'db[.]changelog[.]xml: removed' 'a removed changelog'
reset

[ "$FAILS" = 0 ] || { printf '%s failed\n' "$FAILS" >&2; exit 1; }
echo "liquibase-unchanged: all cases pass"
