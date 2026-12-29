#!/usr/bin/env python3
"""Unit tests for release/liquibase-unchanged.py.

Covers:
  - Normal append at EOF on the same release line (pass)
  - Maintenance backport merged forward into main (v0.6.5 vs v0.7.x) and maintenance
    branch development while a newer minor tag exists (pass)
  - Mid-file <changeSet> insertion before an already-released <changeSet> on the
    same ancestry line (fail, naming file, changeSet ID, position, and tag)
  - Reordering of already-released <changeSet> entries (fail)
  - Shared blob between a merged maintenance tag and a later same-line tag (still fails
    on mid-file insertion)
  - Historical byte immutability: modified/deleted <changeSet>, property, logicalFilePath,
    and namespace-prefixed <db:changeSet>/<db:property> (fail)
  - Unsupported <include> and <includeAll> elements (unprefixed and namespace-prefixed) fail closed
  - Shallow clone fail-closed guard when release ancestry cannot be verified (fail)
  - Actual repository changelogs against current git tags (pass)
"""

from __future__ import annotations

import os
import shutil
import stat
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent.parent
DEFAULT_SCRIPT = REPO_ROOT / "release" / "liquibase-unchanged.py"
CHANGELOG_REL = Path("server/src/main/resources/liquibase/db.changelog.xml")
PLUGIN_CHANGELOG_REL = Path("plugins/sample/src/main/resources/liquibase/sample.changelog.xml")


def _script_path() -> Path:
    return Path(os.environ.get("LIQUIBASE_UNCHANGED_SCRIPT", str(DEFAULT_SCRIPT)))


def _rmtree_force(path: Path) -> None:
    def _on_error(func, target, _exc):
        os.chmod(target, stat.S_IWRITE | stat.S_IREAD)
        func(target)

    shutil.rmtree(path, onerror=_on_error)


def _git(repo: Path, *args: str) -> str:
    proc = subprocess.run(
        ["git", "-C", str(repo), *args],
        check=True,
        capture_output=True,
        text=True,
    )
    return proc.stdout


def _commit_all(repo: Path, message: str) -> None:
    _git(repo, "add", "-A")
    _git(
        repo,
        "-c",
        "user.name=Test",
        "-c",
        "user.email=test@example.com",
        "commit",
        "-qm",
        message,
    )


def _make_changelog(
    changesets: list[tuple[str, str, str]],
    *,
    logical_file_path: str = "db.changelog.xml",
    properties: list[tuple[str, str]] | None = None,
) -> str:
    lines = [
        '<?xml version="1.0" encoding="UTF-8"?>',
        '<databaseChangeLog xmlns="http://www.liquibase.org/xml/ns/dbchangelog" '
        f'logicalFilePath="{logical_file_path}">',
    ]
    for name, value in (properties or []):
        lines.append(f'    <property name="{name}" value="{value}"/>')
    for cs_id, author, body in changesets:
        if body == "":
            lines.append(f'    <changeSet id="{cs_id}" author="{author}"/>')
        else:
            lines.append(f'    <changeSet id="{cs_id}" author="{author}">')
            lines.append(f"        <sql>{body}</sql>")
            lines.append("    </changeSet>")
    lines.append("</databaseChangeLog>")
    return "\n".join(lines) + "\n"


def _write_changelog(repo: Path, rel_path: Path, content: str) -> None:
    full = repo / rel_path
    full.parent.mkdir(parents=True, exist_ok=True)
    full.write_text(content, encoding="utf-8")


def _run_guard(repo: Path, *tags: str) -> tuple[int, str]:
    proc = subprocess.run(
        [sys.executable, str(_script_path()), *tags],
        cwd=str(repo),
        capture_output=True,
        text=True,
        check=False,
    )
    return proc.returncode, (proc.stdout + proc.stderr).strip()


class LiquibaseUnchangedTests(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp_dirs: list[Path] = []

    def tearDown(self) -> None:
        for path in reversed(self._tmp_dirs):
            if path.exists():
                _rmtree_force(path)

    def _new_repo(self) -> Path:
        repo = Path(tempfile.mkdtemp(prefix="liquibase-unchanged-test-"))
        self._tmp_dirs.append(repo)
        _git(repo, "init", "-q", "-b", "main")
        _git(repo, "config", "user.name", "Test")
        _git(repo, "config", "user.email", "test@example.com")
        return repo

    def test_normal_append_at_eof_passes(self) -> None:
        repo = self._new_repo()
        cs1 = ("26.01.01-init", "alice", "CREATE TABLE t1 (id INT);")
        cs2 = ("26.02.01-col", "alice", "ALTER TABLE t1 ADD COLUMN a TEXT;")
        cs3 = ("26.03.01-idx", "bob", "CREATE INDEX idx_t1_a ON t1 (a);")
        cs4 = ("26.04.01-new", "bob", "ALTER TABLE t1 ADD COLUMN b INT;")

        _write_changelog(repo, CHANGELOG_REL, _make_changelog([cs1, cs2]))
        _commit_all(repo, "v0.6.0")
        _git(repo, "tag", "v0.6.0")

        _write_changelog(repo, CHANGELOG_REL, _make_changelog([cs1, cs2, cs3]))
        _commit_all(repo, "v0.7.0-rc.1")
        _git(repo, "tag", "v0.7.0-rc.1")

        # Working tree appends a new changeSet at EOF after v0.7.0-rc.1's last changeSet.
        _write_changelog(repo, CHANGELOG_REL, _make_changelog([cs1, cs2, cs3, cs4]))
        rc, out = _run_guard(repo)
        self.assertEqual(rc, 0, out)
        self.assertEqual(out, "ok")

    def test_mid_file_insertion_before_released_changeset_fails(self) -> None:
        repo = self._new_repo()
        cs1 = ("26.01.01-init", "alice", "CREATE TABLE t1 (id INT);")
        cs2 = ("26.02.01-col", "alice", "ALTER TABLE t1 ADD COLUMN a TEXT;")
        cs3 = ("26.03.01-idx", "bob", "CREATE INDEX idx_t1_a ON t1 (a);")
        cs_mid = ("26.02.15-inserted", "dev", "ALTER TABLE t1 ADD COLUMN mid INT;")
        cs_eof = ("26.04.01-eof", "dev", "ALTER TABLE t1 ADD COLUMN eof INT;")

        _write_changelog(repo, CHANGELOG_REL, _make_changelog([cs1, cs2]))
        _commit_all(repo, "v0.6.0")
        _git(repo, "tag", "v0.6.0")

        _write_changelog(repo, CHANGELOG_REL, _make_changelog([cs1, cs2, cs3]))
        _commit_all(repo, "v0.7.0-rc.1")
        _git(repo, "tag", "v0.7.0-rc.1")

        cases = [
            ("before_first_released", [cs_mid, cs1, cs2, cs3], "position 1", "26.01.01-init", "v0.6.0"),
            ("between_v060_changesets", [cs1, cs_mid, cs2, cs3], "position 2", "26.02.01-col", "v0.6.0"),
            ("before_rc1_last_changeset", [cs1, cs2, cs_mid, cs3], "position 3", "26.03.01-idx", "v0.7.0-rc.1"),
            ("mid_insert_with_valid_eof", [cs1, cs2, cs_mid, cs3, cs_eof], "position 3", "26.03.01-idx", "v0.7.0-rc.1"),
        ]
        for label, order, want_pos, want_next, want_tag in cases:
            with self.subTest(case=label):
                _write_changelog(repo, CHANGELOG_REL, _make_changelog(order))
                rc, out = _run_guard(repo)
                self.assertEqual(rc, 1, f"{label}: expected failure, got rc={rc}: {out}")
                self.assertIn(str(CHANGELOG_REL), out)
                self.assertIn("changeSet id=26.02.15-inserted author=dev", out)
                self.assertIn(want_pos, out)
                self.assertIn(f"changeSet id={want_next}", out)
                self.assertIn(f"released in {want_tag}", out)
                self.assertNotIn("26.04.01-eof", out)

    def test_reordered_released_changesets_fails(self) -> None:
        repo = self._new_repo()
        cs1 = ("26.01.01-init", "alice", "CREATE TABLE t1 (id INT);")
        cs2 = ("26.02.01-col", "alice", "ALTER TABLE t1 ADD COLUMN a TEXT;")
        cs3 = ("26.03.01-idx", "bob", "CREATE INDEX idx_t1_a ON t1 (a);")

        _write_changelog(repo, CHANGELOG_REL, _make_changelog([cs1, cs2, cs3]))
        _commit_all(repo, "v0.7.0-rc.1")
        _git(repo, "tag", "v0.7.0-rc.1")

        # Keep exact bytes of every changeSet, but swap cs2 and cs3.
        _write_changelog(repo, CHANGELOG_REL, _make_changelog([cs1, cs3, cs2]))
        rc, out = _run_guard(repo)
        self.assertEqual(rc, 1, out)
        self.assertIn(str(CHANGELOG_REL), out)
        self.assertIn("changeSet id=26.03.01-idx author=bob", out)
        self.assertIn("out of order", out)
        self.assertIn("changeSet id=26.02.01-col author=alice", out)
        self.assertIn("released in v0.7.0-rc.1", out)

    def test_maintenance_backport_v065_and_sibling_branch_pass(self) -> None:
        """Reproduces MDMesh's v0.6.4 -> v0.6.5 (maint/v0.6) merge-back into main (v0.7.x)."""
        repo = self._new_repo()
        cs1 = ("26.01.01-base", "lunacy", "CREATE TABLE t1 (id INT);")
        cs2 = ("26.06.04-reported-imeis", "lunacy", "ALTER TABLE t1 ADD COLUMN imeis TEXT;")
        cs_065 = ("26.12.17-users-default-admin-unset", "lunacy", "UPDATE t1 SET imeis = NULL;")
        cs_070_a = ("26.12.08-config-name-unique", "lunacy", "CREATE UNIQUE INDEX u1 ON t1 (id);")
        cs_070_b = ("26.12.15-config-refs", "lunacy", "ALTER TABLE t1 ADD COLUMN cfg INT;")
        cs_070_c = ("26.12.28-policies", "lunacy", "ALTER TABLE t1 ADD COLUMN policies JSONB;")
        cs_066 = ("26.12.29-maint-patch", "lunacy", "ALTER TABLE t1 ADD COLUMN patch INT;")
        cs_bad = ("26.12.20-bad-mid", "dev", "ALTER TABLE t1 ADD COLUMN bad INT;")

        # Base release v0.6.4 on main.
        _write_changelog(repo, CHANGELOG_REL, _make_changelog([cs1, cs2]))
        _commit_all(repo, "v0.6.4")
        _git(repo, "tag", "v0.6.4")

        # Maintenance branch maint/v0.6 ships v0.6.5 with cs_065 right after cs2.
        _git(repo, "checkout", "-qb", "maint/v0.6")
        _write_changelog(repo, CHANGELOG_REL, _make_changelog([cs1, cs2, cs_065]))
        _commit_all(repo, "v0.6.5")
        _git(repo, "tag", "v0.6.5")

        # Meanwhile main adds v0.7.0 feature migrations after cs2, then merges v0.6.5 placing cs_065 at EOF.
        _git(repo, "checkout", "-q", "main")
        _write_changelog(repo, CHANGELOG_REL, _make_changelog([cs1, cs2, cs_070_a, cs_070_b]))
        _commit_all(repo, "main features")

        merge = subprocess.run(
            [
                "git",
                "-C",
                str(repo),
                "-c",
                "user.name=Test",
                "-c",
                "user.email=test@example.com",
                "merge",
                "--no-commit",
                "--no-ff",
                "v0.6.5",
            ],
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertIn(merge.returncode, (0, 1), merge.stderr)
        _write_changelog(repo, CHANGELOG_REL, _make_changelog([cs1, cs2, cs_070_a, cs_070_b, cs_065]))
        _commit_all(repo, "Merge v0.6.5 into main")

        # 1. Before v0.7.0-rc.1 is tagged: main has cs_070_a/b before cs_065 (from maint/v0.6) -> MUST PASS.
        rc, out = _run_guard(repo)
        self.assertEqual(rc, 0, f"merged v0.6.5 on main before rc.1 should pass: {out}")
        self.assertEqual(out, "ok")

        # 2. Appending a new changeSet on main before rc.1 -> PASS.
        _write_changelog(repo, CHANGELOG_REL, _make_changelog([cs1, cs2, cs_070_a, cs_070_b, cs_065, cs_070_c]))
        rc, out = _run_guard(repo)
        self.assertEqual(rc, 0, out)
        self.assertEqual(out, "ok")

        # 3. Inserting before same-line v0.6.4's cs2 still FAILS.
        _write_changelog(repo, CHANGELOG_REL, _make_changelog([cs1, cs_bad, cs2, cs_070_a, cs_070_b, cs_065]))
        rc, out = _run_guard(repo)
        self.assertEqual(rc, 1, out)
        self.assertIn("26.12.20-bad-mid", out)
        self.assertIn("v0.6.4", out)

        # 4. Modifying or deleting v0.6.5's merged changeSet still FAILS byte immutability.
        cs_065_edited = (cs_065[0], cs_065[1], "UPDATE t1 SET imeis = '';")
        _write_changelog(repo, CHANGELOG_REL, _make_changelog([cs1, cs2, cs_070_a, cs_070_b, cs_065_edited]))
        rc, out = _run_guard(repo)
        self.assertEqual(rc, 1, out)
        self.assertIn("26.12.17-users-default-admin-unset", out)
        self.assertIn("changed (released in v0.6.5)", out)

        _write_changelog(repo, CHANGELOG_REL, _make_changelog([cs1, cs2, cs_070_a, cs_070_b]))
        rc, out = _run_guard(repo)
        self.assertEqual(rc, 1, out)
        self.assertIn("26.12.17-users-default-admin-unset", out)
        self.assertIn("removed (released in v0.6.5)", out)

        # Restore clean merge state and tag v0.7.0-rc.1 on main.
        _git(repo, "checkout", "-q", "HEAD", "--", ".")
        _git(repo, "tag", "v0.7.0-rc.1")

        # 5. After v0.7.0-rc.1: appending at EOF passes.
        _write_changelog(repo, CHANGELOG_REL, _make_changelog([cs1, cs2, cs_070_a, cs_070_b, cs_065, cs_070_c]))
        rc, out = _run_guard(repo)
        self.assertEqual(rc, 0, out)
        self.assertEqual(out, "ok")

        # 6. After v0.7.0-rc.1: inserting before cs_065 (now released on same-line v0.7.0-rc.1) FAILS.
        _write_changelog(repo, CHANGELOG_REL, _make_changelog([cs1, cs2, cs_070_a, cs_070_b, cs_bad, cs_065]))
        rc, out = _run_guard(repo)
        self.assertEqual(rc, 1, out)
        self.assertIn("26.12.20-bad-mid", out)
        self.assertIn("position 5", out)
        self.assertIn("26.12.17-users-default-admin-unset", out)
        self.assertIn("v0.7.0-rc.1", out)

        # 7. On maint/v0.6 (while v0.7.0-rc.1 exists on main): appending cs_066 passes; mid-insert fails.
        _git(repo, "checkout", "-q", "HEAD", "--", ".")
        _git(repo, "checkout", "-q", "maint/v0.6")
        _write_changelog(repo, CHANGELOG_REL, _make_changelog([cs1, cs2, cs_065, cs_066]))
        rc, out = _run_guard(repo)
        self.assertEqual(rc, 0, f"maint/v0.6 append should pass even when v0.7.0-rc.1 exists: {out}")
        self.assertEqual(out, "ok")

        _write_changelog(repo, CHANGELOG_REL, _make_changelog([cs1, cs2, cs_bad, cs_065]))
        rc, out = _run_guard(repo)
        self.assertEqual(rc, 1, out)
        self.assertIn("26.12.20-bad-mid", out)
        self.assertIn("v0.6.5", out)

    def test_shared_blob_from_maint_tag_and_same_line_tag_still_checks_order(self) -> None:
        """If v0.6.5 (maint) and v0.7.0-rc.1 (same-line) share the exact same changelog blob,
        deduplicating byte checks must NOT skip the same-line ordering check for v0.7.0-rc.1."""
        repo = self._new_repo()
        p1 = ("p1", "alice", "CREATE TABLE p1 (id INT);")
        p2 = ("p2", "alice", "ALTER TABLE p1 ADD COLUMN x INT;")
        p_mid = ("p_mid", "dev", "ALTER TABLE p1 ADD COLUMN mid INT;")

        _write_changelog(repo, PLUGIN_CHANGELOG_REL, _make_changelog([p1], logical_file_path="sample.changelog.xml"))
        _commit_all(repo, "v0.6.4")
        _git(repo, "tag", "v0.6.4")

        _git(repo, "checkout", "-qb", "maint/v0.6")
        _write_changelog(repo, PLUGIN_CHANGELOG_REL, _make_changelog([p1, p2], logical_file_path="sample.changelog.xml"))
        _commit_all(repo, "v0.6.5")
        _git(repo, "tag", "v0.6.5")

        _git(repo, "checkout", "-q", "main")
        (repo / "README.txt").write_text("main work\n", encoding="utf-8")
        _commit_all(repo, "main work")
        _git(repo, "-c", "user.name=Test", "-c", "user.email=test@example.com", "merge", "--no-ff", "-qm", "merge v0.6.5", "v0.6.5")
        _git(repo, "tag", "v0.7.0-rc.1")

        # Insert p_mid between p1 and p2: must fail against same-line v0.7.0-rc.1.
        _write_changelog(
            repo,
            PLUGIN_CHANGELOG_REL,
            _make_changelog([p1, p_mid, p2], logical_file_path="sample.changelog.xml"),
        )
        rc, out = _run_guard(repo)
        self.assertEqual(rc, 1, out)
        self.assertIn(str(PLUGIN_CHANGELOG_REL), out)
        self.assertIn("changeSet id=p_mid author=dev", out)
        self.assertIn("position 2", out)
        self.assertIn("changeSet id=p2 author=alice", out)
        self.assertIn("v0.7.0-rc.1", out)

    def test_modified_and_deleted_historical_changesets_fail(self) -> None:
        repo = self._new_repo()
        cs1 = ("1", "alice", "CREATE TABLE t (id INT);")
        cs2 = ("2", "alice", "ALTER TABLE t ADD COLUMN a TEXT;")
        cs3 = ("3", "bob", "")

        _write_changelog(repo, CHANGELOG_REL, _make_changelog([cs1, cs2, cs3], properties=[("url", "http://a")]))
        _commit_all(repo, "v1.0.0")
        _git(repo, "tag", "v1.0.0")

        # Modified SQL inside historical changeSet.
        _write_changelog(
            repo,
            CHANGELOG_REL,
            _make_changelog([("1", "alice", "CREATE TABLE t (id BIGINT);"), cs2, cs3], properties=[("url", "http://a")]),
        )
        rc, out = _run_guard(repo)
        self.assertEqual(rc, 1, out)
        self.assertIn("changeSet id=1 author=alice changed (released in v1.0.0)", out)

        # Deleted historical changeSet.
        _write_changelog(repo, CHANGELOG_REL, _make_changelog([cs1, cs3], properties=[("url", "http://a")]))
        rc, out = _run_guard(repo)
        self.assertEqual(rc, 1, out)
        self.assertIn("changeSet id=2 author=alice removed (released in v1.0.0)", out)

        # Modified logicalFilePath.
        _write_changelog(
            repo,
            CHANGELOG_REL,
            _make_changelog([cs1, cs2, cs3], logical_file_path="other.xml", properties=[("url", "http://a")]),
        )
        rc, out = _run_guard(repo)
        self.assertEqual(rc, 1, out)
        self.assertIn("logicalFilePath 'db.changelog.xml' became 'other.xml'", out)

        # Modified top-level property.
        _write_changelog(repo, CHANGELOG_REL, _make_changelog([cs1, cs2, cs3], properties=[("url", "http://b")]))
        rc, out = _run_guard(repo)
        self.assertEqual(rc, 1, out)
        self.assertIn("property name=url changed (released in v1.0.0)", out)

    def test_include_and_include_all_fail_closed(self) -> None:
        repo = self._new_repo()
        cs1 = ("1", "alice", "CREATE TABLE t (id INT);")
        cs2 = ("2", "alice", "ALTER TABLE t ADD COLUMN a TEXT;")

        _write_changelog(repo, CHANGELOG_REL, _make_changelog([cs1, cs2]))
        _commit_all(repo, "v1.0.0")
        _git(repo, "tag", "v1.0.0")

        cases = [
            (
                "unprefixed_include_between_released",
                '<?xml version="1.0" encoding="UTF-8"?>\n'
                '<databaseChangeLog xmlns="http://www.liquibase.org/xml/ns/dbchangelog" logicalFilePath="db.changelog.xml">\n'
                '    <changeSet id="1" author="alice">\n        <sql>CREATE TABLE t (id INT);</sql>\n    </changeSet>\n'
                '    <include file="extra.xml" relativeToChangelogFile="true"/>\n'
                '    <changeSet id="2" author="alice">\n        <sql>ALTER TABLE t ADD COLUMN a TEXT;</sql>\n    </changeSet>\n'
                "</databaseChangeLog>\n",
                "<include>",
            ),
            (
                "unprefixed_include_all_at_eof",
                '<?xml version="1.0" encoding="UTF-8"?>\n'
                '<databaseChangeLog xmlns="http://www.liquibase.org/xml/ns/dbchangelog" logicalFilePath="db.changelog.xml">\n'
                '    <changeSet id="1" author="alice">\n        <sql>CREATE TABLE t (id INT);</sql>\n    </changeSet>\n'
                '    <changeSet id="2" author="alice">\n        <sql>ALTER TABLE t ADD COLUMN a TEXT;</sql>\n    </changeSet>\n'
                '    <includeAll path="extra/" relativeToChangelogFile="true"/>\n'
                "</databaseChangeLog>\n",
                "<includeAll>",
            ),
            (
                "prefixed_db_include",
                '<?xml version="1.0" encoding="UTF-8"?>\n'
                '<db:databaseChangeLog xmlns:db="http://www.liquibase.org/xml/ns/dbchangelog" logicalFilePath="db.changelog.xml">\n'
                '    <db:changeSet id="1" author="alice">\n        <db:sql>CREATE TABLE t (id INT);</db:sql>\n    </db:changeSet>\n'
                '    <db:include file="extra.xml" relativeToChangelogFile="true"/>\n'
                '    <db:changeSet id="2" author="alice">\n        <db:sql>ALTER TABLE t ADD COLUMN a TEXT;</db:sql>\n    </db:changeSet>\n'
                "</db:databaseChangeLog>\n",
                "<include>",
            ),
            (
                "prefixed_db_include_all",
                '<?xml version="1.0" encoding="UTF-8"?>\n'
                '<db:databaseChangeLog xmlns:db="http://www.liquibase.org/xml/ns/dbchangelog" logicalFilePath="db.changelog.xml">\n'
                '    <db:changeSet id="1" author="alice">\n        <db:sql>CREATE TABLE t (id INT);</db:sql>\n    </db:changeSet>\n'
                '    <db:includeAll path="extra/" relativeToChangelogFile="true"/>\n'
                '    <db:changeSet id="2" author="alice">\n        <db:sql>ALTER TABLE t ADD COLUMN a TEXT;</db:sql>\n    </db:changeSet>\n'
                "</db:databaseChangeLog>\n",
                "<includeAll>",
            ),
        ]
        for label, xml_text, want_elem in cases:
            with self.subTest(case=label):
                _write_changelog(repo, CHANGELOG_REL, xml_text)
                rc, out = _run_guard(repo)
                self.assertEqual(rc, 1, f"{label}: expected fail-closed rc=1, got rc={rc}: {out}")
                self.assertIn(str(CHANGELOG_REL), out)
                self.assertIn(want_elem, out)

    def test_new_unreleased_changelog_with_include_fails_and_valid_passes(self) -> None:
        repo = self._new_repo()
        cs1 = ("1", "alice", "CREATE TABLE t (id INT);")

        _write_changelog(repo, CHANGELOG_REL, _make_changelog([cs1]))
        _commit_all(repo, "v1.0.0")
        _git(repo, "tag", "v1.0.0")

        new_rel = Path("plugins/newmod/src/main/resources/liquibase/newmod.changelog.xml")

        # Valid brand-new changelog (untracked, not in any tag) without includes must pass.
        _write_changelog(
            repo,
            new_rel,
            _make_changelog([("new-1", "alice", "CREATE TABLE n (id INT);")], logical_file_path="newmod.changelog.xml"),
        )
        rc, out = _run_guard(repo)
        self.assertEqual(rc, 0, f"valid new changelog should pass: {out}")
        self.assertEqual(out, "ok")

        # Tracked valid brand-new changelog also passes.
        _commit_all(repo, "add valid new changelog")
        rc, out = _run_guard(repo)
        self.assertEqual(rc, 0, f"committed valid new changelog should pass: {out}")
        self.assertEqual(out, "ok")

        include_cases = [
            (
                "unnamespaced_include",
                '<?xml version="1.0" encoding="UTF-8"?>\n'
                '<databaseChangeLog logicalFilePath="newmod.changelog.xml">\n'
                '    <include file="extra.xml" relativeToChangelogFile="true"/>\n'
                "</databaseChangeLog>\n",
                "<include>",
            ),
            (
                "unnamespaced_include_all",
                '<?xml version="1.0" encoding="UTF-8"?>\n'
                '<databaseChangeLog logicalFilePath="newmod.changelog.xml">\n'
                '    <includeAll path="extra/" relativeToChangelogFile="true"/>\n'
                "</databaseChangeLog>\n",
                "<includeAll>",
            ),
            (
                "default_ns_include",
                '<?xml version="1.0" encoding="UTF-8"?>\n'
                '<databaseChangeLog xmlns="http://www.liquibase.org/xml/ns/dbchangelog" logicalFilePath="newmod.changelog.xml">\n'
                '    <include file="extra.xml" relativeToChangelogFile="true"/>\n'
                "</databaseChangeLog>\n",
                "<include>",
            ),
            (
                "default_ns_include_all",
                '<?xml version="1.0" encoding="UTF-8"?>\n'
                '<databaseChangeLog xmlns="http://www.liquibase.org/xml/ns/dbchangelog" logicalFilePath="newmod.changelog.xml">\n'
                '    <includeAll path="extra/" relativeToChangelogFile="true"/>\n'
                "</databaseChangeLog>\n",
                "<includeAll>",
            ),
            (
                "prefixed_db_include",
                '<?xml version="1.0" encoding="UTF-8"?>\n'
                '<db:databaseChangeLog xmlns:db="http://www.liquibase.org/xml/ns/dbchangelog" logicalFilePath="newmod.changelog.xml">\n'
                '    <db:include file="extra.xml" relativeToChangelogFile="true"/>\n'
                "</db:databaseChangeLog>\n",
                "<include>",
            ),
            (
                "prefixed_db_include_all",
                '<?xml version="1.0" encoding="UTF-8"?>\n'
                '<db:databaseChangeLog xmlns:db="http://www.liquibase.org/xml/ns/dbchangelog" logicalFilePath="newmod.changelog.xml">\n'
                '    <db:includeAll path="extra/" relativeToChangelogFile="true"/>\n'
                "</db:databaseChangeLog>\n",
                "<includeAll>",
            ),
        ]
        # Verify rejection both for an untracked brand-new changelog and a tracked unreleased changelog.
        untracked_rel = Path("plugins/untrackedmod/src/main/resources/liquibase/untracked.changelog.xml")
        for target_rel in (new_rel, untracked_rel):
            for label, xml_text, want_elem in include_cases:
                with self.subTest(target=str(target_rel), case=label):
                    _write_changelog(repo, target_rel, xml_text)
                    rc, out = _run_guard(repo)
                    self.assertEqual(rc, 1, f"{target_rel}/{label}: expected rc=1, got rc={rc}: {out}")
                    self.assertIn(str(target_rel), out)
                    self.assertIn(want_elem, out)
            if target_rel == untracked_rel:
                (repo / untracked_rel).unlink()
            else:
                _git(repo, "checkout", "-q", "HEAD", "--", str(new_rel))

    def test_namespace_prefixed_changeset_and_property_byte_immutability(self) -> None:
        repo = self._new_repo()
        base_xml = (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<db:databaseChangeLog xmlns:db="http://www.liquibase.org/xml/ns/dbchangelog" '
            'logicalFilePath="db.changelog.xml">\n'
            '    <db:property name="url" value="http://a"/>\n'
            '    <db:changeSet id="1" author="alice">\n'
            "        <db:sql>CREATE TABLE t (id INT);</db:sql>\n"
            "    </db:changeSet>\n"
            '    <db:changeSet id="2" author="bob"/></db:databaseChangeLog>\n'
        )
        _write_changelog(repo, CHANGELOG_REL, base_xml)
        _commit_all(repo, "v1.0.0")
        _git(repo, "tag", "v1.0.0")

        # Untouched prefixed changelog passes.
        rc, out = _run_guard(repo)
        self.assertEqual(rc, 0, out)
        self.assertEqual(out, "ok")

        # Editing SQL inside a released prefixed <db:changeSet> must fail.
        _write_changelog(repo, CHANGELOG_REL, base_xml.replace("id INT", "id BIGINT"))
        rc, out = _run_guard(repo)
        self.assertEqual(rc, 1, out)
        self.assertIn("changeSet id=1 author=alice changed (released in v1.0.0)", out)

        # Editing a self-closing prefixed <db:changeSet/> adjacent to </db:databaseChangeLog> must fail.
        _write_changelog(
            repo,
            CHANGELOG_REL,
            base_xml.replace('<db:changeSet id="2" author="bob"/>', '<db:changeSet id="2" author="bob" />'),
        )
        rc, out = _run_guard(repo)
        self.assertEqual(rc, 1, out)
        self.assertIn("changeSet id=2 author=bob changed (released in v1.0.0)", out)

        # Editing a released prefixed top-level <db:property> must fail.
        _write_changelog(repo, CHANGELOG_REL, base_xml.replace("http://a", "http://b"))
        rc, out = _run_guard(repo)
        self.assertEqual(rc, 1, out)
        self.assertIn("property name=url changed (released in v1.0.0)", out)

    def test_shallow_clone_fails_closed(self) -> None:
        origin = self._new_repo()
        cs1 = ("1", "alice", "CREATE TABLE t (id INT);")
        cs2 = ("2", "alice", "ALTER TABLE t ADD COLUMN a TEXT;")

        _write_changelog(origin, CHANGELOG_REL, _make_changelog([cs1]))
        _commit_all(origin, "v1.0.0")
        _git(origin, "tag", "v1.0.0")

        _write_changelog(origin, CHANGELOG_REL, _make_changelog([cs1, cs2]))
        _commit_all(origin, "v1.1.0")
        _git(origin, "tag", "v1.1.0")

        shallow = Path(tempfile.mkdtemp(prefix="liquibase-shallow-test-"))
        self._tmp_dirs.append(shallow)
        subprocess.run(
            ["git", "clone", "-q", "--depth=1", f"file://{origin}", str(shallow)],
            check=True,
            capture_output=True,
            text=True,
        )
        _git(shallow, "fetch", "-q", "--no-tags", "--depth=1", "origin", "+refs/tags/v*:refs/tags/v*")

        rc, out = _run_guard(shallow)
        self.assertNotEqual(rc, 0, f"shallow clone must fail closed: {out}")
        self.assertIn("shallow", out.lower())

    def test_actual_repo_changelogs_against_current_tags_pass(self) -> None:
        all_tags = _git(REPO_ROOT, "tag", "-l", "v[0-9]*").split()
        self.assertIn("v0.6.5", all_tags, "expected v0.6.5 tag in repository")
        self.assertIn("v0.7.0-rc.1", all_tags, "expected v0.7.0-rc.1 tag in repository")
        rc, out = _run_guard(REPO_ROOT)
        self.assertEqual(rc, 0, out)
        self.assertEqual(out, "ok")


if __name__ == "__main__":
    unittest.main()
