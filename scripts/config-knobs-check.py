#!/usr/bin/env python3
"""Verify MDMesh config knobs stay propagated across Docker, context.xml, and native installs.

Checks:
  1. Compose parity: every service environment key in `docker-compose.yml` is also
     declared in `docker-compose.release.yml` (and vice versa), unless allowlisted.
  2. Server env propagation: every `server.environment` knob in `docker-compose.yml`
     (unless allowlisted) is consumed by `docker/entrypoint.sh` and declared as its
     corresponding Tomcat `<Parameter>` in `docker/entrypoint.sh`,
     `server/conf/context.xml`, and `install/install-native.sh`.
  3. Context parameter propagation: every active `<Parameter>` in
     `server/conf/context.xml` (unless allowlisted as upstream/dev-only) is declared
     in `docker/entrypoint.sh` and `install/install-native.sh`, and every
     deploy-configurable parameter has its matching env var in `docker-compose.yml`
     and `docker-compose.release.yml`.

Usage:
  python3 scripts/config-knobs-check.py [--root PATH]
"""

from __future__ import annotations

import argparse
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

try:
    import yaml  # type: ignore[import-untyped]
except ModuleNotFoundError:
    yaml = None  # pragma: no cover - stdlib fallback tested explicitly

# Non-default env-var -> Tomcat <Parameter name="..."> mappings.
# All other server env vars map by convention: ENV_NAME -> env.name (e.g. SWAGGER_ENABLED -> swagger.enabled).
ENV_TO_PARAM: dict[str, str] = {
    "DB_HOST": "JDBC.url",
    "DB_PORT": "JDBC.url",
    "DB_NAME": "JDBC.url",
    "DB_USER": "JDBC.username",
    "DB_PASSWORD": "JDBC.password",
    "JWT_SECRET": "jwt.secretkey",
}

# Intentional (service, env_key) differences between docker-compose.yml and docker-compose.release.yml.
COMPOSE_PARITY_ALLOWLIST: dict[tuple[str, str], str] = {}

# docker-compose.yml `server.environment` keys that do not map to Tomcat <Parameter> entries.
SERVER_ENV_ALLOWLIST: dict[str, str] = {
    "JAVA_OPTS": "Container JVM flags passed to catalina.sh; native installs configure JVM flags in install/tomcat-setenv.sh.",
}

# Server Tomcat <Parameter> names intentionally omitted from server/conf/context.xml (Maven dev template).
CONTEXT_XML_OMIT_ALLOWLIST: dict[str, str] = {
    "jwt.secretkey": "Commented out in server/conf/context.xml; dev builds use an ephemeral key unless uncommented.",
    "agent.addresses": "Optional multi-address override; omitted in standalone dev server/conf/context.xml (defaults to base.url).",
}

# Server Tomcat <Parameter> names intentionally omitted from install/install-native.sh.
NATIVE_INSTALL_OMIT_ALLOWLIST: dict[str, str] = {}

# Active <Parameter> names in server/conf/context.xml that are upstream/dev-only and not used in Docker or native deploys.
CONTEXT_PARAM_DEPLOY_ALLOWLIST: dict[str, str] = {
    "plugin.photo.enable.places": "Upstream Headwind photo plugin parameter; unused in MDMesh deployments.",
    "mqtt.external": "Upstream legacy external MQTT parameter; MDMesh wakes agents over WebSocket.",
    "mqtt.client.tag": "Upstream legacy MQTT multi-node tag; MDMesh wakes agents over WebSocket.",
    "mqtt.message.delay": "Upstream legacy MQTT delay; MDMesh wakes agents over WebSocket.",
    "plugin.audit.display.forwarded.ip": "Upstream audit plugin parameter; client IP forwarding uses proxy.private.networks / proxy.addresses.",
    "sql.init.script.path": "Standalone dev auto-init SQL path; Docker and native installers apply seed SQL explicitly.",
}

# Fixed runtime <Parameter> entries declared in context.xml, Docker entrypoint, and native ROOT.xml
# whose values are fixed by the deployment layout rather than exposed as compose env knobs.
FIXED_RUNTIME_PARAMS: dict[str, str] = {
    "JDBC.driver": "Always org.postgresql.Driver in all deployments.",
    "base.directory": "Fixed install data directory (/opt/mdmesh in Docker; $BASE_DIR in native).",
    "files.directory": "Fixed subdirectory under base.directory.",
    "plugins.files.directory": "Fixed subdirectory under base.directory.",
    "usage.scenario": "Fixed to private in MDMesh Docker and native installs.",
    "role.orgadmin.id": "Fixed ORG_ADMIN role ID (2).",
    "initialization.completion.signal.file": "Fixed startup health signal path under base.directory.",
    "plugin.devicelog.persistence.config.class": "Fixed PostgreSQL persistence class for device logs.",
    "aapt.command": "Fixed to aapt binary on PATH.",
    "mqtt.server.uri": "Intentionally empty in Docker and native installs (WebSocket wake).",
    "mqtt.auth": "Intentionally disabled (0) in Docker and native installs (WebSocket wake).",
    "device.fast.search.chars": "Fixed fast-search suffix length (5).",
}

_XML_COMMENT_RE = re.compile(r"<!--.*?-->", re.DOTALL)
_CONTEXT_BLOCK_RE = re.compile(r"<Context\b[^>]*>.*?</Context>", re.DOTALL)
_PARAM_NAME_RE = re.compile(r"""<Parameter\b[^>]*\bname\s*=\s*(?:"([^"]+)"|'([^']+)')""")
_BLOCK_SCALAR_RE = re.compile(r"(?:^-\s+|:\s*)[|>][+-]?\d*(?:\s+#.*)?$")


def _strip_yaml_comment(raw: str) -> str:
    """Strip an unquoted YAML `# ...` comment from a single line fragment."""
    quote: str | None = None
    i = 0
    while i < len(raw):
        ch = raw[i]
        if quote is None:
            if ch in ("'", '"'):
                quote = ch
            elif ch == "#" and (i == 0 or raw[i - 1].isspace()):
                return raw[:i].rstrip()
        elif quote == '"':
            if ch == "\\" and i + 1 < len(raw):
                i += 1
            elif ch == '"':
                quote = None
        else:
            if ch == "'" and i + 1 < len(raw) and raw[i + 1] == "'":
                i += 1
            elif ch == "'":
                quote = None
        i += 1
    return raw.rstrip()


def _block_scalar_indent(indent: int, stripped: str) -> int:
    """Return the parent indentation threshold for a block scalar header line."""
    if re.match(r"^-\s+[^|>\s]", stripped):
        return indent + len(stripped) - len(stripped.lstrip("- "))
    return indent


def env_to_param(env_key: str) -> str:
    """Return the Tomcat <Parameter> name corresponding to a server compose env var."""
    return ENV_TO_PARAM.get(env_key, env_key.lower().replace("_", "."))


def param_to_envs(param_name: str) -> list[str]:
    """Return the compose `server.environment` key(s) corresponding to a Tomcat <Parameter>."""
    mapped = [env for env, param in ENV_TO_PARAM.items() if param == param_name]
    if mapped:
        return mapped
    return [param_name.upper().replace(".", "_")]


def _parse_compose_envs_stdlib(text: str) -> dict[str, set[str]]:
    """Stdlib fallback extracting `services.<name>.environment` keys from a Compose YAML file."""
    result: dict[str, set[str]] = {}
    in_services = False
    current_service: str | None = None
    service_indent = 0
    in_env = False
    env_indent = 0
    block_indent: int | None = None

    for raw_line in text.splitlines():
        if not raw_line.strip() or raw_line.lstrip().startswith("#"):
            continue
        indent = len(raw_line) - len(raw_line.lstrip(" "))
        stripped = raw_line[indent:]

        if block_indent is not None:
            if indent > block_indent:
                continue
            block_indent = None

        if not in_services:
            if indent == 0 and re.match(r"^services\s*:(?:\s+#.*|\s*)$", stripped):
                in_services = True
            continue

        if indent == 0:
            in_services = False
            current_service = None
            in_env = False
            continue

        if current_service is None or indent <= service_indent:
            in_env = False
            m_svc = re.match(r"^([A-Za-z0-9_.-]+)\s*:(?:\s+#.*|\s*)$", stripped)
            if m_svc:
                current_service = m_svc.group(1)
                service_indent = indent
                result.setdefault(current_service, set())
            else:
                current_service = None
            continue

        if in_env and indent <= env_indent and not stripped.startswith("-"):
            in_env = False

        if not in_env:
            if re.match(r"^environment\s*:(?:\s+#.*|\s*)$", stripped):
                in_env = True
                env_indent = indent
            elif _BLOCK_SCALAR_RE.search(stripped):
                block_indent = _block_scalar_indent(indent, stripped)
            continue

        if stripped.startswith("-"):
            item_body = _strip_yaml_comment(stripped[1:]).strip()
            m_list = re.match(r"""^(['"]?)([A-Za-z_][A-Za-z0-9_]*)(?:=.*|\1)$""", item_body)
            if m_list:
                result[current_service].add(m_list.group(2))
            elif _BLOCK_SCALAR_RE.search(stripped):
                block_indent = _block_scalar_indent(indent, stripped)
            continue
        m_map = re.match(r"^([A-Za-z_][A-Za-z0-9_]*)\s*:", stripped)
        if m_map:
            result[current_service].add(m_map.group(1))
            if _BLOCK_SCALAR_RE.search(stripped):
                block_indent = indent

    return result


def parse_compose_envs(path: Path) -> dict[str, set[str]]:
    """Parse `services.<name>.environment` variable names from a Docker Compose file."""
    text = path.read_text(encoding="utf-8")
    if yaml is None:
        return _parse_compose_envs_stdlib(text)
    data = yaml.safe_load(text)
    if not isinstance(data, dict):
        return {}
    services = data.get("services")
    if not isinstance(services, dict):
        return {}
    out: dict[str, set[str]] = {}
    for svc_name, svc_cfg in services.items():
        if not isinstance(svc_name, str) or not isinstance(svc_cfg, dict):
            continue
        env_keys: set[str] = set()
        env_raw = svc_cfg.get("environment")
        if isinstance(env_raw, dict):
            for k in env_raw:
                if isinstance(k, str):
                    env_keys.add(k)
        elif isinstance(env_raw, list):
            for item in env_raw:
                if isinstance(item, str):
                    key = item.split("=", 1)[0].strip()
                    if key:
                        env_keys.add(key)
        out[svc_name] = env_keys
    return out


def parse_context_xml_params(path: Path) -> set[str]:
    """Parse active `<Parameter name="..."/>` names from Tomcat context.xml."""
    root = ET.fromstring(path.read_text(encoding="utf-8"))
    params: set[str] = set()
    for elem in root.iter("Parameter"):
        name = elem.attrib.get("name")
        if name:
            params.add(name)
    return params


def parse_shell_xml_params(path: Path) -> set[str]:
    """Extract active `<Parameter name="..."/>` names inside `<Context>...</Context>` blocks."""
    # Drop shell `#` comment lines first so commented-out `<Context>` or `<Parameter>` lines never match.
    active_lines = [
        line for line in path.read_text(encoding="utf-8").splitlines()
        if not line.lstrip().startswith("#")
    ]
    text = "\n".join(active_lines)
    params: set[str] = set()
    for block_match in _CONTEXT_BLOCK_RE.finditer(text):
        block = _XML_COMMENT_RE.sub("", block_match.group(0))
        for m in _PARAM_NAME_RE.finditer(block):
            name = m.group(1) or m.group(2)
            if name:
                params.add(name)
    return params


def shell_references_env(text: str, env_key: str) -> bool:
    """Return True if a shell script references `env_key` as `$KEY` or `${KEY...}`."""
    return bool(re.search(rf"\$\{{?{re.escape(env_key)}(?:[^A-Za-z0-9_]|$)", text))


def check_config_knobs(root: Path) -> list[str]:
    """Run all config-knob propagation checks rooted at `root`."""
    compose_path = root / "docker-compose.yml"
    release_compose_path = root / "docker-compose.release.yml"
    context_xml_path = root / "server" / "conf" / "context.xml"
    entrypoint_path = root / "docker" / "entrypoint.sh"
    native_path = root / "install" / "install-native.sh"

    errors: list[str] = []
    for req in (compose_path, release_compose_path, context_xml_path, entrypoint_path, native_path):
        if not req.is_file():
            errors.append(f"missing required file: {req.relative_to(root).as_posix()}")
    if errors:
        return errors

    try:
        compose_envs = parse_compose_envs(compose_path)
    except Exception as exc:
        return [f"docker-compose.yml: failed to parse YAML: {exc}"]
    try:
        release_envs = parse_compose_envs(release_compose_path)
    except Exception as exc:
        return [f"docker-compose.release.yml: failed to parse YAML: {exc}"]
    try:
        context_params = parse_context_xml_params(context_xml_path)
    except ET.ParseError as exc:
        return [f"server/conf/context.xml: invalid XML: {exc}"]
    entrypoint_text = entrypoint_path.read_text(encoding="utf-8")
    entrypoint_params = parse_shell_xml_params(entrypoint_path)
    native_params = parse_shell_xml_params(native_path)

    # 1. Compose parity across all services (docker-compose.yml <-> docker-compose.release.yml).
    all_services = sorted(set(compose_envs) | set(release_envs))
    for svc in all_services:
        dev_keys = compose_envs.get(svc, set())
        rel_keys = release_envs.get(svc, set())
        for key in sorted(dev_keys - rel_keys):
            if (svc, key) not in COMPOSE_PARITY_ALLOWLIST:
                errors.append(
                    f"docker-compose.release.yml: service `{svc}` is missing environment knob `{key}` "
                    "declared in docker-compose.yml"
                )
        for key in sorted(rel_keys - dev_keys):
            if (svc, key) not in COMPOSE_PARITY_ALLOWLIST:
                errors.append(
                    f"docker-compose.yml: service `{svc}` is missing environment knob `{key}` "
                    "declared in docker-compose.release.yml"
                )

    # 2. Server compose environment knobs -> entrypoint.sh, context.xml, install-native.sh.
    server_envs = compose_envs.get("server", set())
    for env_key in sorted(server_envs):
        if env_key in SERVER_ENV_ALLOWLIST:
            continue
        param = env_to_param(env_key)
        if not shell_references_env(entrypoint_text, env_key):
            errors.append(
                f"docker/entrypoint.sh: does not reference server env knob `{env_key}` "
                "from docker-compose.yml"
            )
        if param not in entrypoint_params:
            errors.append(
                f"docker/entrypoint.sh: missing <Parameter name=\"{param}\"/> for server env `{env_key}`"
            )
        if param not in context_params and param not in CONTEXT_XML_OMIT_ALLOWLIST:
            errors.append(
                f"server/conf/context.xml: missing <Parameter name=\"{param}\"/> for server env `{env_key}`"
            )
        if param not in native_params and param not in NATIVE_INSTALL_OMIT_ALLOWLIST:
            errors.append(
                f"install/install-native.sh: missing <Parameter name=\"{param}\"/> for server env `{env_key}`"
            )

    # 3. Active server/conf/context.xml parameters -> entrypoint.sh, install-native.sh, compose files.
    rel_server_envs = release_envs.get("server", set())
    for param in sorted(context_params):
        if param in CONTEXT_PARAM_DEPLOY_ALLOWLIST:
            continue
        if param not in entrypoint_params:
            errors.append(
                f"docker/entrypoint.sh: missing <Parameter name=\"{param}\"/> declared in server/conf/context.xml"
            )
        if param not in native_params and param not in NATIVE_INSTALL_OMIT_ALLOWLIST:
            errors.append(
                f"install/install-native.sh: missing <Parameter name=\"{param}\"/> declared in server/conf/context.xml"
            )
        if param in FIXED_RUNTIME_PARAMS:
            continue
        expected_envs = param_to_envs(param)
        if not any(e in server_envs for e in expected_envs):
            errors.append(
                f"docker-compose.yml: service `server` is missing environment knob "
                f"`{'/'.join(expected_envs)}` for context.xml parameter `{param}`"
            )
        if not any(e in rel_server_envs for e in expected_envs):
            errors.append(
                f"docker-compose.release.yml: service `server` is missing environment knob "
                f"`{'/'.join(expected_envs)}` for context.xml parameter `{param}`"
            )

    return errors


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Verify MDMesh config knobs propagate across compose, context.xml, and native installs."
    )
    parser.add_argument(
        "--root",
        type=Path,
        default=Path(__file__).resolve().parent.parent,
        help="Repository root directory (default: parent of scripts/).",
    )
    args = parser.parse_args(argv)
    errors = check_config_knobs(args.root.resolve())
    if errors:
        for err in errors:
            print(f"::error::{err}")
        print(f"config-knobs-check: {len(errors)} problem(s) found.")
        return 1
    print("config-knobs-check: ok (compose, context.xml, entrypoint, and native installer match).")
    return 0


if __name__ == "__main__":
    sys.exit(main())
