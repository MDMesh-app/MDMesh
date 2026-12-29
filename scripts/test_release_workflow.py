#!/usr/bin/env python3
"""Guard and unit tests for Android verification and keystore isolation in .github/workflows/release.yml.

Verifies:
  1. Every module included in `agent-android/settings.gradle.kts` (classified as Android or
     plain JVM from its `build.gradle.kts`) is covered by the pre-signing test step in
     `.github/workflows/release.yml`.
  2. The pre-signing test step runs `detekt`, `detektDebug`, and all modules' JVM unit tests
     strictly BEFORE `Decode release keystore`, with no `MDM_RELEASE_STORE_*` /
     `MDM_RELEASE_KEY_*` secrets (or `release.jks`) in job-level env, step env, or `run:`.
  3. `Decode release keystore` runs strictly BEFORE `:app:assembleRelease`, and the APK
     signing checksum verification (`release/apk-checksum.sh`) runs strictly AFTER
     `:app:assembleRelease`.
"""

from __future__ import annotations

import re
import shlex
import sys
import tempfile
import unittest
from dataclasses import dataclass
from pathlib import Path
from typing import Any
from unittest import mock

try:
    import yaml
except ModuleNotFoundError:
    yaml = None  # pragma: no cover - stdlib fallback tested explicitly

REPO_ROOT = Path(__file__).resolve().parent.parent

_BLOCK_COMMENT_RE = re.compile(r"/\*.*?\*/", re.DOTALL)
_LINE_COMMENT_RE = re.compile(r"//[^\n]*")
_INCLUDE_CALL_RE = re.compile(r"\binclude\s*\(([^)]*)\)", re.DOTALL)
_QUOTED_STR_RE = re.compile(r"""["']([^"']+)["']""")

_ANDROID_PLUGIN_PATTERNS = (
    re.compile(r"\blibs\.plugins\.android\.(?:application|library)\b"),
    re.compile(r"""["']com\.android\.(?:application|library)["']"""),
)
_JVM_PLUGIN_PATTERNS = (
    re.compile(r"\blibs\.plugins\.kotlin\.jvm\b"),
    re.compile(r"""["']org\.jetbrains\.kotlin\.jvm["']"""),
    re.compile(r"""\bkotlin\s*\(\s*["']jvm["']\s*\)"""),
    re.compile(r"""\bid\s*\(\s*["'](?:java|java-library)["']\s*\)"""),
    re.compile(r"""\bapply\s*\(\s*plugin\s*=\s*["'](?:java|java-library|org\.jetbrains\.kotlin\.jvm)["']\s*\)"""),
    re.compile(r"""(?m)^\s*`?(?:java|java-library)`?\s*$"""),
)

_SIGNING_SECRET_RE = re.compile(r"\bMDM_RELEASE_(?:STORE|KEY)_[A-Z0-9_]+\b")
_KEYSTORE_PATH_RE = re.compile(r"\brelease\.jks\b")
_BLOCK_SCALAR_RE = re.compile(r":\s*[|>][+-]?\d*(?:\s+#.*)?$")

# Gradle CLI options that consume the following token as their value (not a task name).
_GRADLE_OPTS_WITH_ARG = {
    "-b",
    "--build-file",
    "-c",
    "--settings-file",
    "-g",
    "--gradle-user-home",
    "-I",
    "--init-script",
    "-p",
    "--project-dir",
    "--console",
    "--priority",
    "--warning-mode",
    "--configuration-cache-problems",
    "--max-workers",
}
_GRADLE_EXCLUDE_OPTS = {"-x", "--exclude-task"}


@dataclass(frozen=True)
class GradleModule:
    path: str  # e.g. ":app", ":proto"
    kind: str  # "android" or "jvm"
    has_unit_tests_dir: bool


@dataclass(frozen=True)
class GradleInvocation:
    tasks: tuple[str, ...]
    excluded_tasks: tuple[str, ...]
    project_dir: str | None


def _strip_kotlin_comments(text: str) -> str:
    return _LINE_COMMENT_RE.sub("", _BLOCK_COMMENT_RE.sub("", text))


def _strip_yaml_comment(raw: str) -> str:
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


def _unquote_yaml_scalar(value: str) -> str:
    v = value.strip()
    if len(v) >= 2 and v[0] == v[-1] and v[0] in ("'", '"'):
        return v[1:-1]
    return v


def _parse_release_job_stdlib(text: str) -> dict[str, Any]:
    """Minimal stdlib YAML parser extracting `jobs.release` (`env` and `steps`)."""
    lines = text.splitlines()
    n = len(lines)

    def read_block_scalar(start_idx: int, parent_indent: int) -> tuple[str, int]:
        block_lines: list[str] = []
        block_indent: int | None = None
        j = start_idx
        while j < n:
            raw = lines[j]
            if not raw.strip():
                block_lines.append("")
                j += 1
                continue
            ind = len(raw) - len(raw.lstrip(" "))
            if ind <= parent_indent:
                break
            if block_indent is None:
                block_indent = ind
            block_lines.append(raw[block_indent:] if len(raw) >= block_indent else "")
            j += 1
        return "\n".join(block_lines).rstrip("\n") + ("\n" if block_lines else ""), j

    in_jobs = False
    jobs_indent = -1
    in_release = False
    release_indent = -1
    release_env: dict[str, str] = {}
    steps: list[dict[str, Any]] = []

    i = 0
    while i < n:
        raw = lines[i]
        stripped = raw.strip()
        if not stripped or stripped.startswith("#"):
            i += 1
            continue
        indent = len(raw) - len(raw.lstrip(" "))

        if not in_jobs:
            if indent == 0 and _strip_yaml_comment(stripped) == "jobs:":
                in_jobs = True
                jobs_indent = indent
            i += 1
            continue

        if indent <= jobs_indent:
            break

        if not in_release:
            if indent == jobs_indent + 2 and _strip_yaml_comment(stripped) == "release:":
                in_release = True
                release_indent = indent
            i += 1
            continue

        if indent <= release_indent:
            break

        if indent == release_indent + 2 and _strip_yaml_comment(stripped) == "env:":
            env_indent = indent
            i += 1
            while i < n:
                eraw = lines[i]
                estripped = eraw.strip()
                if not estripped or estripped.startswith("#"):
                    i += 1
                    continue
                eind = len(eraw) - len(eraw.lstrip(" "))
                if eind <= env_indent:
                    break
                eclean = _strip_yaml_comment(estripped)
                if ":" in eclean:
                    k, v = eclean.split(":", 1)
                    if _BLOCK_SCALAR_RE.search(estripped):
                        val, i = read_block_scalar(i + 1, eind)
                        release_env[k.strip()] = val
                        continue
                    release_env[k.strip()] = _unquote_yaml_scalar(v)
                i += 1
            continue

        if indent == release_indent + 2 and _strip_yaml_comment(stripped) == "steps:":
            steps_indent = indent
            i += 1
            current: dict[str, Any] | None = None
            step_item_indent: int | None = None
            while i < n:
                sraw = lines[i]
                sstripped = sraw.strip()
                if not sstripped or sstripped.startswith("#"):
                    i += 1
                    continue
                sind = len(sraw) - len(sraw.lstrip(" "))
                if sind <= steps_indent:
                    break

                if sstripped.startswith("- ") and (step_item_indent is None or sind == step_item_indent):
                    step_item_indent = sind
                    current = {}
                    steps.append(current)
                    rest = sstripped[2:].strip()
                    key_indent = sind + 2
                else:
                    if current is None or step_item_indent is None:
                        i += 1
                        continue
                    if sind != step_item_indent + 2:
                        i += 1
                        continue
                    rest = sstripped
                    key_indent = sind

                clean = _strip_yaml_comment(rest)
                if ":" not in clean:
                    i += 1
                    continue
                k, v = clean.split(":", 1)
                key = k.strip()
                if key == "env" and not v.strip():
                    step_env: dict[str, str] = {}
                    current["env"] = step_env
                    i += 1
                    while i < n:
                        eraw = lines[i]
                        estripped = eraw.strip()
                        if not estripped or estripped.startswith("#"):
                            i += 1
                            continue
                        eind = len(eraw) - len(eraw.lstrip(" "))
                        if eind <= key_indent:
                            break
                        eclean = _strip_yaml_comment(estripped)
                        if ":" in eclean:
                            ek, ev = eclean.split(":", 1)
                            if _BLOCK_SCALAR_RE.search(estripped):
                                val, i = read_block_scalar(i + 1, eind)
                                step_env[ek.strip()] = val
                                continue
                            step_env[ek.strip()] = _unquote_yaml_scalar(ev)
                        i += 1
                    continue
                if _BLOCK_SCALAR_RE.search(rest):
                    val, i = read_block_scalar(i + 1, key_indent)
                    if key in ("name", "id", "uses", "working-directory", "run"):
                        current[key] = val
                    continue
                if key in ("name", "id", "uses", "working-directory", "run"):
                    current[key] = _unquote_yaml_scalar(v)
                i += 1
            continue

        i += 1

    if not in_release:
        return {}
    job: dict[str, Any] = {"steps": steps}
    if release_env:
        job["env"] = release_env
    return job


def load_release_job(workflow_path: Path) -> dict[str, Any]:
    text = workflow_path.read_text(encoding="utf-8")
    if yaml is not None:
        doc = yaml.safe_load(text)
        if not isinstance(doc, dict):
            return {}
        jobs = doc.get("jobs")
        if not isinstance(jobs, dict):
            return {}
        release_job = jobs.get("release")
        return release_job if isinstance(release_job, dict) else {}
    return _parse_release_job_stdlib(text)


def discover_android_modules(agent_dir: Path) -> tuple[list[GradleModule], list[str]]:
    """Parse `settings.gradle.kts` and each module's `build.gradle.kts`."""
    settings_path = agent_dir / "settings.gradle.kts"
    if not settings_path.is_file():
        return [], [f"missing {settings_path}"]

    raw_settings = _strip_kotlin_comments(settings_path.read_text(encoding="utf-8"))
    module_paths: list[str] = []
    for match in _INCLUDE_CALL_RE.finditer(raw_settings):
        for quoted in _QUOTED_STR_RE.findall(match.group(1)):
            normalized = quoted if quoted.startswith(":") else f":{quoted}"
            if normalized not in module_paths:
                module_paths.append(normalized)

    if not module_paths:
        return [], [f"no Gradle modules found in {settings_path}"]

    modules: list[GradleModule] = []
    errors: list[str] = []
    for mod_path in module_paths:
        rel_dir = Path(*mod_path.lstrip(":").split(":"))
        mod_dir = agent_dir / rel_dir
        build_file = mod_dir / "build.gradle.kts"
        if not build_file.is_file():
            build_file = mod_dir / "build.gradle"
        if not build_file.is_file():
            errors.append(f"module {mod_path} has no build.gradle.kts under {mod_dir}")
            continue

        build_text = _strip_kotlin_comments(build_file.read_text(encoding="utf-8"))
        is_android = any(p.search(build_text) for p in _ANDROID_PLUGIN_PATTERNS)
        is_jvm = any(p.search(build_text) for p in _JVM_PLUGIN_PATTERNS)

        if is_android:
            kind = "android"
        elif is_jvm:
            kind = "jvm"
        else:
            errors.append(
                f"module {mod_path} ({build_file.name}) does not declare a recognized Android or JVM plugin"
            )
            continue

        has_tests = (mod_dir / "src" / "test").is_dir()
        modules.append(GradleModule(path=mod_path, kind=kind, has_unit_tests_dir=has_tests))

    return modules, errors


def parse_gradle_invocations(run_script: str) -> list[GradleInvocation]:
    """Extract `./gradlew` invocations and their tasks/exclusions from a shell `run:` script."""
    if not run_script:
        return []

    # Join shell line continuations before splitting commands.
    joined = re.sub(r"\\\r?\n", " ", run_script)
    invocations: list[GradleInvocation] = []

    for line in joined.splitlines():
        # Split simple compound commands on &&, ||, ; (outside quotes via shlex below per segment).
        # Strip whole-line comments first.
        stripped = line.strip()
        if not stripped or stripped.startswith("#"):
            continue
        try:
            tokens = shlex.split(stripped, comments=True)
        except ValueError:
            # Fallback if shell quotes span constructs shlex doesn't like.
            tokens = stripped.split()

        # Split tokens into sub-commands on shell control operators.
        segments: list[list[str]] = []
        current: list[str] = []
        for tok in tokens:
            if tok in ("&&", "||", ";", "|"):
                if current:
                    segments.append(current)
                    current = []
            else:
                current.append(tok)
        if current:
            segments.append(current)

        for seg in segments:
            gradlew_idx = next(
                (idx for idx, tok in enumerate(seg) if tok == "gradlew" or tok.endswith("/gradlew")),
                None,
            )
            if gradlew_idx is None:
                continue

            tasks: list[str] = []
            excluded: list[str] = []
            project_dir: str | None = None
            idx = gradlew_idx + 1
            while idx < len(seg):
                tok = seg[idx]
                if tok in _GRADLE_EXCLUDE_OPTS:
                    if idx + 1 < len(seg):
                        excluded.append(seg[idx + 1])
                        idx += 2
                        continue
                elif tok.startswith("--exclude-task="):
                    excluded.append(tok.split("=", 1)[1])
                elif tok in ("-p", "--project-dir"):
                    if idx + 1 < len(seg):
                        project_dir = seg[idx + 1]
                        idx += 2
                        continue
                elif tok.startswith("--project-dir="):
                    project_dir = tok.split("=", 1)[1]
                elif tok in _GRADLE_OPTS_WITH_ARG:
                    idx += 2
                    continue
                elif tok.startswith("-"):
                    pass
                else:
                    tasks.append(tok)
                idx += 1

            invocations.append(
                GradleInvocation(
                    tasks=tuple(tasks),
                    excluded_tasks=tuple(excluded),
                    project_dir=project_dir,
                )
            )

    return invocations


def _step_targets_agent_android(step: dict[str, Any], inv: GradleInvocation) -> bool:
    workdir = str(step.get("working-directory") or "").strip().rstrip("/")
    if workdir == "agent-android":
        return True
    if inv.project_dir and inv.project_dir.strip().rstrip("/") == "agent-android":
        return True
    return False


def _step_has_signing_secret_or_keystore(step: dict[str, Any]) -> list[str]:
    findings: list[str] = []
    env = step.get("env")
    if isinstance(env, dict):
        for k, v in env.items():
            key_s = str(k)
            val_s = str(v)
            if _SIGNING_SECRET_RE.search(key_s) or _SIGNING_SECRET_RE.search(val_s):
                findings.append(f"env.{key_s}")
            if _KEYSTORE_PATH_RE.search(val_s):
                findings.append(f"env.{key_s} (release.jks)")
    run_s = str(step.get("run") or "")
    for m in _SIGNING_SECRET_RE.finditer(run_s):
        findings.append(f"run ({m.group(0)})")
    if _KEYSTORE_PATH_RE.search(run_s):
        findings.append("run (release.jks)")
    return findings


def _is_excluded(task_names: set[str], excluded: set[str]) -> bool:
    return any(t in excluded for t in task_names)


def _module_unit_tests_covered(
    mod: GradleModule,
    tasks: set[str],
    excluded: set[str],
) -> bool:
    if mod.kind == "android":
        if "testDebugUnitTest" in tasks and not _is_excluded(
            {"testDebugUnitTest", f"{mod.path}:testDebugUnitTest"}, excluded
        ):
            return True
        if f"{mod.path}:testDebugUnitTest" in tasks and not _is_excluded(
            {"testDebugUnitTest", f"{mod.path}:testDebugUnitTest"}, excluded
        ):
            return True
        if "test" in tasks and not _is_excluded(
            {"test", f"{mod.path}:test", "testDebugUnitTest", f"{mod.path}:testDebugUnitTest"},
            excluded,
        ):
            return True
        if f"{mod.path}:test" in tasks and not _is_excluded(
            {"test", f"{mod.path}:test", "testDebugUnitTest", f"{mod.path}:testDebugUnitTest"},
            excluded,
        ):
            return True
        return False

    # Plain JVM module: unqualified `testDebugUnitTest` does NOT run its tests.
    if "test" in tasks and not _is_excluded({"test", f"{mod.path}:test"}, excluded):
        return True
    if f"{mod.path}:test" in tasks and not _is_excluded({"test", f"{mod.path}:test"}, excluded):
        return True
    return False


def _detekt_debug_covered(
    android_modules: list[GradleModule],
    tasks: set[str],
    excluded: set[str],
) -> list[str]:
    missing: list[str] = []
    for mod in android_modules:
        covered = (
            "detektDebug" in tasks
            and not _is_excluded({"detektDebug", f"{mod.path}:detektDebug"}, excluded)
        ) or (
            f"{mod.path}:detektDebug" in tasks
            and not _is_excluded({"detektDebug", f"{mod.path}:detektDebug"}, excluded)
        )
        if not covered:
            missing.append(mod.path)
    return missing


def _check_verification_coverage(
    modules: list[GradleModule],
    tasks: set[str],
    excluded: set[str],
    subject: str,
) -> list[str]:
    errors: list[str] = []
    if not (("detekt" in tasks or ":detekt" in tasks) and not _is_excluded({"detekt", ":detekt"}, excluded)):
        errors.append(f"{subject} must run `detekt`")

    android_modules = [m for m in modules if m.kind == "android"]
    missing_detekt_debug = _detekt_debug_covered(android_modules, tasks, excluded)
    if missing_detekt_debug:
        errors.append(
            f"{subject} must run `detektDebug` for all Android modules "
            f"(uncovered: {', '.join(missing_detekt_debug)})"
        )

    uncovered_modules = [m for m in modules if not _module_unit_tests_covered(m, tasks, excluded)]
    if uncovered_modules:
        details = ", ".join(
            f"{m.path} ({m.kind}{', has src/test' if m.has_unit_tests_dir else ''})"
            for m in uncovered_modules
        )
        errors.append(f"{subject} does not cover all Gradle modules' JVM unit tests: {details}")

    return errors


def validate_release_workflow(root: Path) -> list[str]:
    """Validate Android verification, static checks, and keystore isolation in release.yml."""
    errors: list[str] = []
    workflow_path = root / ".github" / "workflows" / "release.yml"
    agent_dir = root / "agent-android"

    if not workflow_path.is_file():
        return [f"missing {workflow_path}"]

    modules, mod_errors = discover_android_modules(agent_dir)
    errors.extend(mod_errors)
    if not modules:
        return errors

    release_job = load_release_job(workflow_path)
    if not release_job:
        return errors + ["jobs.release not found in .github/workflows/release.yml"]

    # Job-level env must never expose signing secrets to pre-signing steps.
    job_env = release_job.get("env")
    if isinstance(job_env, dict):
        for k, v in job_env.items():
            if _SIGNING_SECRET_RE.search(str(k)) or _SIGNING_SECRET_RE.search(str(v)):
                errors.append(
                    f"jobs.release.env exposes signing secret via {k}; scope signing secrets to signing steps only"
                )

    steps = release_job.get("steps")
    if not isinstance(steps, list) or not steps:
        return errors + ["jobs.release has no steps"]

    # Locate key steps.
    decode_indices: list[int] = []
    assemble_indices: list[int] = []
    checksum_indices: list[int] = []
    robolectric_indices: list[int] = []
    gradle_test_candidates: list[tuple[int, dict[str, Any], list[GradleInvocation]]] = []

    for idx, step in enumerate(steps):
        if not isinstance(step, dict):
            continue
        name = str(step.get("name") or "")
        run_s = str(step.get("run") or "")
        uses_s = str(step.get("uses") or "")
        env = step.get("env") if isinstance(step.get("env"), dict) else {}

        if "robolectric-cache" in uses_s:
            robolectric_indices.append(idx)

        if (
            name == "Decode release keystore"
            or "MDM_RELEASE_STORE_B64" in run_s
            or any("MDM_RELEASE_STORE_B64" in str(v) for v in env.values())
        ):
            decode_indices.append(idx)

        invs = [inv for inv in parse_gradle_invocations(run_s) if _step_targets_agent_android(step, inv)]
        if invs:
            all_tasks = {t for inv in invs for t in inv.tasks}
            if any(t in (":app:assembleRelease", "assembleRelease") for t in all_tasks):
                assemble_indices.append(idx)
            if any(
                t in ("detekt", ":detekt", "detektDebug", "testDebugUnitTest", "test")
                or t.endswith(":test")
                or t.endswith(":testDebugUnitTest")
                or t.endswith(":detektDebug")
                for t in all_tasks
            ):
                gradle_test_candidates.append((idx, step, invs))

        if "release/apk-checksum.sh" in run_s:
            checksum_indices.append(idx)

    if len(decode_indices) != 1:
        errors.append(
            f"expected exactly 1 'Decode release keystore' step in jobs.release, found {len(decode_indices)}"
        )
    if len(assemble_indices) != 1:
        errors.append(
            f"expected exactly 1 ':app:assembleRelease' step in jobs.release, found {len(assemble_indices)}"
        )
    if not checksum_indices:
        errors.append("missing APK signing checksum verification step (release/apk-checksum.sh) in jobs.release")

    decode_idx = decode_indices[0] if decode_indices else None
    assemble_idx = assemble_indices[0] if assemble_indices else None
    checksum_idx = checksum_indices[0] if checksum_indices else None

    if decode_idx is not None and assemble_idx is not None and not (decode_idx < assemble_idx):
        errors.append(
            f"'Decode release keystore' (step {decode_idx}) must run strictly before ':app:assembleRelease' (step {assemble_idx})"
        )
    if assemble_idx is not None and checksum_idx is not None and not (assemble_idx < checksum_idx):
        errors.append(
            f"APK checksum verification (step {checksum_idx}) must run strictly after ':app:assembleRelease' (step {assemble_idx})"
        )

    # Identify pre-signing Gradle test steps strictly before Decode release keystore,
    # and reject any unit-test tasks running at or after Decode release keystore.
    pre_signing_test_steps = [
        item
        for item in gradle_test_candidates
        if decode_idx is None or item[0] < decode_idx
    ]
    post_decode_test_steps = [
        item
        for item in gradle_test_candidates
        if decode_idx is not None and item[0] >= decode_idx
    ]

    for idx, step, invs in post_decode_test_steps:
        post_unit_tasks = sorted(
            {
                t
                for inv in invs
                for t in inv.tasks
                if t in ("test", "testDebugUnitTest", "testReleaseUnitTest")
                or t.endswith(":test")
                or t.endswith(":testDebugUnitTest")
                or t.endswith(":testReleaseUnitTest")
            }
        )
        if post_unit_tasks:
            step_label = str(step.get("name") or f"step {idx}")
            errors.append(
                f"step '{step_label}' runs unit-test task(s) ({', '.join(post_unit_tasks)}) "
                f"at/after 'Decode release keystore' (step {decode_idx}); "
                "all Android unit tests must run strictly before decoding the release keystore"
            )

    if not pre_signing_test_steps:
        errors.append(
            "missing pre-signing Android unit-test + detekt step in jobs.release before 'Decode release keystore'"
        )
        # Still evaluate coverage against whatever post-decode Gradle test tasks exist so the
        # failure names missing detekt/detektDebug and uncovered modules too.
        fallback_tasks = {t for _, _, invs in post_decode_test_steps for inv in invs for t in inv.tasks}
        fallback_excluded = {t for _, _, invs in post_decode_test_steps for inv in invs for t in inv.excluded_tasks}
        errors.extend(
            _check_verification_coverage(
                modules, fallback_tasks, fallback_excluded, "release Android verification"
            )
        )
        return errors

    # Aggregate tasks across pre-signing test steps, checking each step's secret isolation.
    pre_tasks: set[str] = set()
    pre_excluded: set[str] = set()
    first_pre_idx = pre_signing_test_steps[0][0]

    for idx, step, invs in pre_signing_test_steps:
        step_label = str(step.get("name") or f"step {idx}")
        secret_hits = _step_has_signing_secret_or_keystore(step)
        if secret_hits:
            errors.append(
                f"pre-signing test step '{step_label}' must not reference signing secrets or release.jks "
                f"(found: {', '.join(secret_hits)})"
            )
        for inv in invs:
            pre_tasks.update(inv.tasks)
            pre_excluded.update(inv.excluded_tasks)

    # Also verify NO step before Decode release keystore touches signing secrets or release.jks.
    if decode_idx is not None:
        for idx in range(decode_idx):
            step = steps[idx]
            if not isinstance(step, dict):
                continue
            secret_hits = _step_has_signing_secret_or_keystore(step)
            if secret_hits and idx not in {i for i, _, _ in pre_signing_test_steps}:
                step_label = str(step.get("name") or f"step {idx}")
                errors.append(
                    f"step '{step_label}' before 'Decode release keystore' must not reference signing secrets "
                    f"or release.jks (found: {', '.join(secret_hits)})"
                )

    if robolectric_indices and not (robolectric_indices[0] < first_pre_idx):
        errors.append(
            f"'Restore Robolectric SDK jars' (step {robolectric_indices[0]}) must run before pre-signing tests (step {first_pre_idx})"
        )

    errors.extend(
        _check_verification_coverage(
            modules, pre_tasks, pre_excluded, "pre-signing Android test step"
        )
    )

    return errors


GOOD_RELEASE_YML = """\
name: release
on:
  push:
    tags: ["v*"]
jobs:
  release:
    runs-on: ubuntu-24.04
    env:
      PLATFORMS: linux/amd64,linux/arm64
    steps:
      - uses: actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1
      - name: Restore Robolectric SDK jars
        uses: ./.github/actions/robolectric-cache
        with:
          save: "false"
      - name: Detekt + unit tests (all Android modules)
        working-directory: agent-android
        run: ./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test
      - name: Decode release keystore
        env:
          STORE_B64: ${{ secrets.MDM_RELEASE_STORE_B64 }}
        run: printf '%s' "$STORE_B64" | base64 -d > "$RUNNER_TEMP/release.jks"
      - name: Assemble signed release
        working-directory: agent-android
        env:
          MDM_RELEASE_STORE_FILE: ${{ runner.temp }}/release.jks
          MDM_RELEASE_STORE_PASSWORD: ${{ secrets.MDM_RELEASE_STORE_PASSWORD }}
          MDM_RELEASE_KEY_ALIAS: ${{ secrets.MDM_RELEASE_KEY_ALIAS }}
          MDM_RELEASE_KEY_PASSWORD: ${{ secrets.MDM_RELEASE_KEY_PASSWORD }}
        run: |
          ./gradlew --no-daemon :app:assembleRelease \\
            -PmdmBaseUrl=https://mdm.example.com/ \\
            -PversionName="$VERSION" -PversionCode="$CODE"
      - name: Stage APK + check its signing checksum against the recorded one
        run: |
          cp agent-android/app/build/outputs/apk/release/app-release.apk mdmesh-agent.apk
          CK=$(release/apk-checksum.sh mdmesh-agent.apk)
"""

DEFAULT_MODULES: dict[str, tuple[str, bool]] = {
    ":app": ("android-app", True),
    ":core": ("android-lib", True),
    ":policy": ("android-lib", True),
    ":kiosk": ("android-lib", True),
    ":devicepolicy": ("android-lib", True),
    ":remote": ("android-lib", False),
    ":oem": ("android-lib", False),
    ":proto": ("jvm", True),
}


def write_fixture(
    root: Path,
    *,
    release_yml: str = GOOD_RELEASE_YML,
    modules: dict[str, tuple[str, bool]] | None = None,
) -> None:
    wf = root / ".github" / "workflows" / "release.yml"
    wf.parent.mkdir(parents=True, exist_ok=True)
    wf.write_text(release_yml, encoding="utf-8")

    mod_map = DEFAULT_MODULES if modules is None else modules
    agent_dir = root / "agent-android"
    agent_dir.mkdir(parents=True, exist_ok=True)
    settings_lines = ['rootProject.name = "mdm-agent"', ""]
    for mod_path, (kind, has_tests) in mod_map.items():
        settings_lines.append(f'include("{mod_path}")')
        mod_dir = agent_dir / Path(*mod_path.lstrip(":").split(":"))
        mod_dir.mkdir(parents=True, exist_ok=True)
        if kind == "android-app":
            plugin_line = "    alias(libs.plugins.android.application)"
        elif kind == "android-lib":
            plugin_line = "    alias(libs.plugins.android.library)"
        elif kind == "jvm":
            plugin_line = "    alias(libs.plugins.kotlin.jvm)"
        else:
            plugin_line = f'    id("{kind}")'
        (mod_dir / "build.gradle.kts").write_text(
            f"plugins {{\n{plugin_line}\n}}\n",
            encoding="utf-8",
        )
        if has_tests:
            (mod_dir / "src" / "test").mkdir(parents=True, exist_ok=True)
    (agent_dir / "settings.gradle.kts").write_text("\n".join(settings_lines) + "\n", encoding="utf-8")


class ReleaseWorkflowGuardTests(unittest.TestCase):
    def test_real_repo_release_workflow_passes_with_and_without_pyyaml(self) -> None:
        self.assertEqual(validate_release_workflow(REPO_ROOT), [])
        with mock.patch.object(sys.modules[__name__], "yaml", None):
            self.assertEqual(validate_release_workflow(REPO_ROOT), [])

        if yaml is not None:
            wf = REPO_ROOT / ".github" / "workflows" / "release.yml"
            raw = wf.read_text(encoding="utf-8")
            with_yaml = load_release_job(wf)
            stdlib = _parse_release_job_stdlib(raw)
            self.assertEqual(stdlib.get("env"), with_yaml.get("env"))
            yaml_steps = [
                {k: s[k] for k in ("name", "id", "uses", "working-directory", "env", "run") if k in s}
                for s in with_yaml["steps"]
            ]
            self.assertEqual(stdlib["steps"], yaml_steps)

    def test_discovers_all_repo_android_and_jvm_modules(self) -> None:
        modules, errors = discover_android_modules(REPO_ROOT / "agent-android")
        self.assertEqual(errors, [])
        by_path = {m.path: m for m in modules}
        self.assertEqual(
            set(by_path),
            {":app", ":core", ":policy", ":kiosk", ":devicepolicy", ":remote", ":oem", ":proto"},
        )
        self.assertEqual(by_path[":proto"].kind, "jvm")
        for android_mod in (":app", ":core", ":policy", ":kiosk", ":devicepolicy", ":remote", ":oem"):
            self.assertEqual(by_path[android_mod].kind, "android")

    def test_rejects_pre_fix_workflow_tests_after_keystore_and_missing_modules(self) -> None:
        broken_yml = """\
name: release
on:
  push:
    tags: ["v*"]
jobs:
  release:
    runs-on: ubuntu-24.04
    steps:
      - name: Restore Robolectric SDK jars
        uses: ./.github/actions/robolectric-cache
        with:
          save: "false"
      - name: Decode release keystore
        env:
          STORE_B64: ${{ secrets.MDM_RELEASE_STORE_B64 }}
        run: printf '%s' "$STORE_B64" | base64 -d > "$RUNNER_TEMP/release.jks"
      - name: Test + assemble signed release
        working-directory: agent-android
        env:
          MDM_RELEASE_STORE_FILE: ${{ runner.temp }}/release.jks
          MDM_RELEASE_STORE_PASSWORD: ${{ secrets.MDM_RELEASE_STORE_PASSWORD }}
          MDM_RELEASE_KEY_ALIAS: ${{ secrets.MDM_RELEASE_KEY_ALIAS }}
          MDM_RELEASE_KEY_PASSWORD: ${{ secrets.MDM_RELEASE_KEY_PASSWORD }}
        run: |
          ./gradlew --no-daemon :proto:test :core:test :app:assembleRelease \\
            -PmdmBaseUrl=https://mdm.example.com/
      - name: Stage APK + check its signing checksum against the recorded one
        run: CK=$(release/apk-checksum.sh mdmesh-agent.apk)
"""
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            write_fixture(root, release_yml=broken_yml)
            errors = validate_release_workflow(root)
            self.assertTrue(errors)
            self.assertTrue(any("Decode release keystore" in e for e in errors), errors)
            self.assertTrue(any("`detekt`" in e for e in errors), errors)
            self.assertTrue(any("`detektDebug`" in e for e in errors), errors)
            for missed in (":app", ":policy", ":kiosk", ":devicepolicy"):
                self.assertTrue(any(missed in e for e in errors), (missed, errors))

    def test_fails_when_unit_tests_also_run_in_post_decode_assemble_step(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            dup_test_yml = GOOD_RELEASE_YML.replace(
                "./gradlew --no-daemon :app:assembleRelease",
                "./gradlew --no-daemon :core:test :app:assembleRelease",
            )
            write_fixture(root, release_yml=dup_test_yml)
            errors = validate_release_workflow(root)
            self.assertTrue(
                any("at/after 'Decode release keystore'" in e and ":core:test" in e for e in errors),
                errors,
            )

    def test_fails_when_android_module_dropped_or_excluded(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            # Explicit tasks missing :kiosk and :app.
            partial_yml = GOOD_RELEASE_YML.replace(
                "detekt detektDebug testDebugUnitTest :proto:test",
                "detekt detektDebug :core:testDebugUnitTest :policy:testDebugUnitTest "
                ":devicepolicy:testDebugUnitTest :remote:testDebugUnitTest :oem:testDebugUnitTest :proto:test",
            )
            write_fixture(root, release_yml=partial_yml)
            errors = validate_release_workflow(root)
            self.assertTrue(any(":app" in e and ":kiosk" in e for e in errors), errors)

            # Unqualified testDebugUnitTest with -x excluding :policy.
            excluded_yml = GOOD_RELEASE_YML.replace(
                "detekt detektDebug testDebugUnitTest :proto:test",
                "detekt detektDebug testDebugUnitTest -x :policy:testDebugUnitTest :proto:test",
            )
            write_fixture(root, release_yml=excluded_yml)
            errors = validate_release_workflow(root)
            self.assertTrue(any(":policy" in e for e in errors), errors)

    def test_fails_when_new_plain_jvm_module_is_not_tested(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            mods = dict(DEFAULT_MODULES)
            mods[":shared"] = ("jvm", True)
            write_fixture(root, modules=mods)
            errors = validate_release_workflow(root)
            self.assertEqual(len(errors), 1, errors)
            self.assertIn(":shared", errors[0])

    def test_fails_when_pre_signing_step_has_signing_secrets_or_keystore(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            leaky_env_yml = GOOD_RELEASE_YML.replace(
                "      - name: Detekt + unit tests (all Android modules)\n"
                "        working-directory: agent-android\n",
                "      - name: Detekt + unit tests (all Android modules)\n"
                "        working-directory: agent-android\n"
                "        env:\n"
                "          MDM_RELEASE_KEY_PASSWORD: ${{ secrets.MDM_RELEASE_KEY_PASSWORD }}\n",
            )
            write_fixture(root, release_yml=leaky_env_yml)
            errors = validate_release_workflow(root)
            self.assertTrue(any("MDM_RELEASE_KEY_PASSWORD" in e for e in errors), errors)

            leaky_run_yml = GOOD_RELEASE_YML.replace(
                "run: ./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test",
                'run: test -f "$RUNNER_TEMP/release.jks"; ./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test',
            )
            write_fixture(root, release_yml=leaky_run_yml)
            errors = validate_release_workflow(root)
            self.assertTrue(any("release.jks" in e for e in errors), errors)

            leaky_job_env_yml = GOOD_RELEASE_YML.replace(
                "      PLATFORMS: linux/amd64,linux/arm64\n",
                "      PLATFORMS: linux/amd64,linux/arm64\n"
                "      MDM_RELEASE_STORE_PASSWORD: ${{ secrets.MDM_RELEASE_STORE_PASSWORD }}\n",
            )
            write_fixture(root, release_yml=leaky_job_env_yml)
            errors = validate_release_workflow(root)
            self.assertTrue(any("jobs.release.env" in e for e in errors), errors)

    def test_fails_when_detekt_or_detekt_debug_missing(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            no_detekt = GOOD_RELEASE_YML.replace(
                "detekt detektDebug testDebugUnitTest :proto:test",
                "detektDebug testDebugUnitTest :proto:test",
            )
            write_fixture(root, release_yml=no_detekt)
            errors = validate_release_workflow(root)
            self.assertTrue(any("`detekt`" in e for e in errors), errors)

            no_detekt_debug = GOOD_RELEASE_YML.replace(
                "detekt detektDebug testDebugUnitTest :proto:test",
                "detekt testDebugUnitTest :proto:test",
            )
            write_fixture(root, release_yml=no_detekt_debug)
            errors = validate_release_workflow(root)
            self.assertTrue(any("`detektDebug`" in e for e in errors), errors)

    def test_fails_when_keystore_decode_or_checksum_ordering_is_wrong(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            decode_after_assemble = """\
name: release
on:
  push:
    tags: ["v*"]
jobs:
  release:
    runs-on: ubuntu-24.04
    steps:
      - name: Restore Robolectric SDK jars
        uses: ./.github/actions/robolectric-cache
      - name: Detekt + unit tests (all Android modules)
        working-directory: agent-android
        run: ./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test
      - name: Assemble signed release
        working-directory: agent-android
        run: ./gradlew --no-daemon :app:assembleRelease
      - name: Decode release keystore
        env:
          STORE_B64: ${{ secrets.MDM_RELEASE_STORE_B64 }}
        run: printf '%s' "$STORE_B64" | base64 -d > "$RUNNER_TEMP/release.jks"
      - name: Stage APK + check its signing checksum against the recorded one
        run: CK=$(release/apk-checksum.sh mdmesh-agent.apk)
"""
            write_fixture(root, release_yml=decode_after_assemble)
            errors = validate_release_workflow(root)
            self.assertTrue(any("strictly before ':app:assembleRelease'" in e for e in errors), errors)

            checksum_before_assemble = """\
name: release
on:
  push:
    tags: ["v*"]
jobs:
  release:
    runs-on: ubuntu-24.04
    steps:
      - name: Restore Robolectric SDK jars
        uses: ./.github/actions/robolectric-cache
      - name: Detekt + unit tests (all Android modules)
        working-directory: agent-android
        run: ./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test
      - name: Decode release keystore
        env:
          STORE_B64: ${{ secrets.MDM_RELEASE_STORE_B64 }}
        run: printf '%s' "$STORE_B64" | base64 -d > "$RUNNER_TEMP/release.jks"
      - name: Stage APK + check its signing checksum against the recorded one
        run: CK=$(release/apk-checksum.sh mdmesh-agent.apk)
      - name: Assemble signed release
        working-directory: agent-android
        run: ./gradlew --no-daemon :app:assembleRelease
"""
            write_fixture(root, release_yml=checksum_before_assemble)
            errors = validate_release_workflow(root)
            self.assertTrue(any("strictly after ':app:assembleRelease'" in e for e in errors), errors)

    def test_fails_closed_on_unrecognized_module_plugin(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            mods = dict(DEFAULT_MODULES)
            mods[":mystery"] = ("com.example.unknown", True)
            write_fixture(root, modules=mods)
            errors = validate_release_workflow(root)
            self.assertTrue(any(":mystery" in e and "recognized Android or JVM plugin" in e for e in errors), errors)


if __name__ == "__main__":
    unittest.main()
