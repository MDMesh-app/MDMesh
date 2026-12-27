#!/usr/bin/env python3
"""Unit tests for scripts/config-knobs-check.py."""

from __future__ import annotations

import contextlib
import importlib.util
import io
import tempfile
import unittest
from pathlib import Path
from unittest import mock

SCRIPT_PATH = Path(__file__).resolve().parent / "config-knobs-check.py"


def load_module():
    spec = importlib.util.spec_from_file_location("config_knobs_check", SCRIPT_PATH)
    assert spec is not None and spec.loader is not None
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


ck = load_module()

MINIMAL_COMPOSE = """\
services:
  postgres:
    image: postgres:18
    entrypoint:
      - sh
      - -c
      - |
        echo "not an env: FOO"
    environment:
      POSTGRES_DB: ${DB_NAME:-mdmesh}
      POSTGRES_PASSWORD: ${DB_PASSWORD:?set}
  server:
    image: ghcr.io/mdmesh-app/mdmesh-server:latest
    environment:
      BASE_URL: ${BASE_URL:?set}
      SWAGGER_ENABLED: ${SWAGGER_ENABLED:-0}
      JAVA_OPTS: ${SERVER_JAVA_OPTS:-}
"""

MINIMAL_CONTEXT_XML = """\
<?xml version="1.0" encoding="UTF-8"?>
<Context>
    <Parameter name="base.url" value="${base.url}"/>
    <Parameter name="swagger.enabled" value="${swagger.enabled}"/>
    <Parameter name="JDBC.driver" value="${jdbc.driver}"/>
    <Parameter name="sql.init.script.path" value="${sql.init.script.path}"/>
</Context>
"""

MINIMAL_ENTRYPOINT = """\
#!/bin/sh
: "${BASE_URL:?required}"
: "${SWAGGER_ENABLED:=0}"
cat <<EOF
<Context>
    <Parameter name="JDBC.driver" value="org.postgresql.Driver"/>
    <Parameter name="base.url" value="${BASE_URL}"/>
    <Parameter name="swagger.enabled" value="${SWAGGER_ENABLED}"/>
</Context>
EOF
"""

MINIMAL_NATIVE = """\
#!/usr/bin/env bash
X_SWAGGER_ENABLED=$(root_param SWAGGER_ENABLED swagger.enabled 0)
cat <<EOF
<Context>
    <Parameter name="JDBC.driver" value="org.postgresql.Driver"/>
    <Parameter name="base.url" value="${BASE_URL}"/>
    <Parameter name="swagger.enabled" value="${X_SWAGGER_ENABLED}"/>
</Context>
EOF
"""


def write_fixture(
    root: Path,
    *,
    compose: str = MINIMAL_COMPOSE,
    release_compose: str = MINIMAL_COMPOSE,
    context_xml: str = MINIMAL_CONTEXT_XML,
    entrypoint: str = MINIMAL_ENTRYPOINT,
    native: str = MINIMAL_NATIVE,
) -> None:
    (root / "docker").mkdir(parents=True, exist_ok=True)
    (root / "server" / "conf").mkdir(parents=True, exist_ok=True)
    (root / "install").mkdir(parents=True, exist_ok=True)
    (root / "docker-compose.yml").write_text(compose, encoding="utf-8")
    (root / "docker-compose.release.yml").write_text(release_compose, encoding="utf-8")
    (root / "server" / "conf" / "context.xml").write_text(context_xml, encoding="utf-8")
    (root / "docker" / "entrypoint.sh").write_text(entrypoint, encoding="utf-8")
    (root / "install" / "install-native.sh").write_text(native, encoding="utf-8")


class ConfigKnobsCheckUnitTests(unittest.TestCase):
    def test_clean_fixture_passes_with_and_without_pyyaml(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            write_fixture(root)
            self.assertEqual(ck.check_config_knobs(root), [])
            with mock.patch.object(ck, "yaml", None):
                self.assertEqual(ck.check_config_knobs(root), [])

    def test_catches_knob_added_only_to_dev_compose(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            dev_compose = MINIMAL_COMPOSE + "      FEATURE_FLAG: ${FEATURE_FLAG:-0}\n"
            write_fixture(root, compose=dev_compose)
            errors = ck.check_config_knobs(root)
            self.assertEqual(len(errors), 5)
            self.assertTrue(any("docker-compose.release.yml" in e and "FEATURE_FLAG" in e for e in errors))
            self.assertTrue(any("docker/entrypoint.sh" in e and "FEATURE_FLAG" in e for e in errors))
            self.assertTrue(any("docker/entrypoint.sh" in e and "feature.flag" in e for e in errors))
            self.assertTrue(any("server/conf/context.xml" in e and "feature.flag" in e for e in errors))
            self.assertTrue(any("install/install-native.sh" in e and "feature.flag" in e for e in errors))

    def test_catches_knob_added_only_to_context_xml(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            ctx = MINIMAL_CONTEXT_XML.replace(
                "</Context>",
                '    <Parameter name="audit.retention" value="${audit.retention}"/>\n</Context>',
            )
            write_fixture(root, context_xml=ctx)
            errors = ck.check_config_knobs(root)
            self.assertEqual(len(errors), 4)
            self.assertTrue(any("docker/entrypoint.sh" in e and "audit.retention" in e for e in errors))
            self.assertTrue(any("install/install-native.sh" in e and "audit.retention" in e for e in errors))
            self.assertTrue(any("docker-compose.yml" in e and "AUDIT_RETENTION" in e for e in errors))
            self.assertTrue(any("docker-compose.release.yml" in e and "AUDIT_RETENTION" in e for e in errors))

    def test_catches_non_server_compose_drift(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            rel_compose = MINIMAL_COMPOSE.replace("      POSTGRES_PASSWORD: ${DB_PASSWORD:?set}\n", "")
            write_fixture(root, release_compose=rel_compose)
            errors = ck.check_config_knobs(root)
            self.assertEqual(len(errors), 1)
            self.assertIn("POSTGRES_PASSWORD", errors[0])
            self.assertIn("docker-compose.release.yml", errors[0])

    def test_ignores_commented_out_xml_parameters_in_shell_scripts(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            native = MINIMAL_NATIVE.replace(
                '<Parameter name="swagger.enabled" value="${X_SWAGGER_ENABLED}"/>',
                '<!-- <Parameter name="swagger.enabled" value="${X_SWAGGER_ENABLED}"/> -->',
            )
            write_fixture(root, native=native)
            errors = ck.check_config_knobs(root)
            self.assertTrue(any("install/install-native.sh" in e and "swagger.enabled" in e for e in errors))

    def test_ignores_shell_hash_comments_and_non_context_xml_parameters(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            # Shell `#` comment line or stray `<Parameter>` outside `<Context>...</Context>` must not satisfy the guard.
            native = (
                "#!/usr/bin/env bash\n"
                '# Removed <Parameter name="swagger.enabled" value="0"/>\n'
                '# Value of <Parameter name="$1" value="..."/>\n'
                'echo \'<Parameter name="swagger.enabled" value="0"/>\'\n'
                "cat <<EOF\n"
                "<Context>\n"
                '    <Parameter name="JDBC.driver" value="org.postgresql.Driver"/>\n'
                '    <Parameter name="base.url" value="${BASE_URL}"/>\n'
                '    # <Parameter name="swagger.enabled" value="0"/>\n'
                "</Context>\n"
                "EOF\n"
            )
            write_fixture(root, native=native)
            parsed = ck.parse_shell_xml_params(root / "install" / "install-native.sh")
            self.assertEqual(parsed, {"JDBC.driver", "base.url"})
            errors = ck.check_config_knobs(root)
            self.assertTrue(any("install/install-native.sh" in e and "swagger.enabled" in e for e in errors))

    def test_stdlib_compose_parser_handles_quoted_and_commented_list_envs(self) -> None:
        compose = (
            "services:\n"
            "  server:\n"
            "    environment:\n"
            '      - "FOO"\n'
            "      - 'BAR'\n"
            "      - BAZ # trailing comment\n"
            '      - "QUX=val#notcomment" # comment\n'
            "      - PLAIN=1\n"
        )
        parsed = ck._parse_compose_envs_stdlib(compose)
        self.assertEqual(parsed["server"], {"FOO", "BAR", "BAZ", "QUX", "PLAIN"})

    def test_stdlib_compose_parser_skips_sequence_and_env_block_scalars(self) -> None:
        compose = (
            "services:\n"
            "  postgres:\n"
            "    entrypoint:\n"
            "      - sh\n"
            "      - -c\n"
            "      - |\n"
            "        environment:\n"
            "          FAKE_FROM_ENTRYPOINT: 1\n"
            "    environment:\n"
            "      REAL_PG_ENV: 1\n"
            "  server:\n"
            "    environment:\n"
            "      MULTILINE_CERT: |\n"
            "        FAKE_INSIDE_MULTILINE: 1\n"
            "      BASE_URL: https://mdm.example\n"
        )
        parsed = ck._parse_compose_envs_stdlib(compose)
        self.assertEqual(parsed["postgres"], {"REAL_PG_ENV"})
        self.assertEqual(parsed["server"], {"MULTILINE_CERT", "BASE_URL"})

    def test_real_repo_passes_and_stdlib_matches_pyyaml(self) -> None:
        repo_root = Path(__file__).resolve().parent.parent
        self.assertEqual(ck.check_config_knobs(repo_root), [])
        with mock.patch.object(ck, "yaml", None):
            self.assertEqual(ck.check_config_knobs(repo_root), [])
        if ck.yaml is not None:
            for fname in ("docker-compose.yml", "docker-compose.release.yml"):
                p = repo_root / fname
                with_yaml = ck.parse_compose_envs(p)
                stdlib = ck._parse_compose_envs_stdlib(p.read_text(encoding="utf-8"))
                self.assertEqual(stdlib, with_yaml, f"stdlib fallback diverged from PyYAML on {fname}")

    def test_main_exit_codes(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            write_fixture(root)
            with contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(ck.main(["--root", str(root)]), 0)
            (root / "install" / "install-native.sh").write_text("#!/usr/bin/env bash\n", encoding="utf-8")
            with contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(ck.main(["--root", str(root)]), 1)


if __name__ == "__main__":
    unittest.main()
