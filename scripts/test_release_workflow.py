#!/usr/bin/env python3
"""Guard and unit tests for Android verification and keystore isolation in .github/workflows/release.yml.

Verifies:
  1. Every module included in `agent-android/settings.gradle.kts` (classified as Android or
     plain JVM from its `build.gradle.kts`) is covered by the pre-signing test step in
     `.github/workflows/release.yml`.
  2. The pre-signing test step runs `detekt`, `detektDebug`, and all modules' JVM unit tests
     unconditionally (no `if:` or truthy `continue-on-error`) strictly BEFORE `Decode release
     keystore`, with no `MDM_RELEASE_STORE_*` / `MDM_RELEASE_KEY_*` secrets (or `release.jks`)
     in workflow-level `env:`, job-level `env:`, or any pre-decode step's `env:` / `run:`.
  3. No Gradle unit-test task (`test`, `*:test`, `*UnitTest`, `check`) runs at or after
     `Decode release keystore`.
  4. `Decode release keystore` runs strictly BEFORE `:app:assembleRelease`, and the APK
     signing checksum verification (`release/apk-checksum.sh`) runs strictly AFTER
     `:app:assembleRelease`.
"""

from __future__ import annotations

import json
import posixpath
import re
import shlex
import shutil
import subprocess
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
    yaml = None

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
    re.compile(
        r"""\bapply\s*\(\s*plugin\s*=\s*["'](?:java|java-library|org\.jetbrains\.kotlin\.jvm)["']\s*\)"""
    ),
    re.compile(r"""(?m)^\s*`?(?:java|java-library)`?\s*$"""),
)

_SIGNING_SECRET_RE = re.compile(r"\bMDM_RELEASE_(?:STORE|KEY)_[A-Z0-9_]+\b")
_KEYSTORE_PATH_RE = re.compile(r"\brelease\.jks\b")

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


_ENV_ASSIGN_RE = re.compile(r"^[A-Za-z_][A-Za-z0-9_]*=")
_CONDITION_START_WORDS = {"if", "elif", "while", "until"}
_CONDITION_END_WORDS = {"then", "do"}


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
    dry_run_flags: tuple[str, ...] = ()
    swallows_failure: bool = False
    swallow_reason: str | None = None


def _strip_kotlin_comments(text: str) -> str:
    return _LINE_COMMENT_RE.sub("", _BLOCK_COMMENT_RE.sub("", text))


def load_workflow_doc(workflow_path: Path) -> dict[str, Any]:
    """Parse a GitHub Actions YAML workflow with PyYAML, falling back to ruby or yq."""
    text = workflow_path.read_text(encoding="utf-8")
    if yaml is not None:
        doc = yaml.safe_load(text)
    elif shutil.which("ruby"):
        proc = subprocess.run(
            [
                "ruby",
                "-ryaml",
                "-rjson",
                "-e",
                "puts JSON.generate(YAML.safe_load($stdin.read))",
            ],
            input=text,
            capture_output=True,
            text=True,
            check=True,
        )
        doc = json.loads(proc.stdout)
    elif shutil.which("yq"):
        proc = subprocess.run(
            ["yq", "-o=json", "."],
            input=text,
            capture_output=True,
            text=True,
            check=True,
        )
        doc = json.loads(proc.stdout)
    else:
        raise RuntimeError(
            "Unable to parse YAML: install PyYAML (python3-yaml), ruby, or yq."
        )
    return doc if isinstance(doc, dict) else {}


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


def _update_shell_flags(seg: list[str], errexit_disabled: bool) -> bool:
    """Track `set +e` / `set -e` across shell commands."""
    if not seg or seg[0] != "set":
        return errexit_disabled
    i = 1
    while i < len(seg):
        tok = seg[i]
        if tok == "+o" and i + 1 < len(seg):
            if seg[i + 1] == "errexit":
                errexit_disabled = True
            i += 2
            continue
        if tok == "-o" and i + 1 < len(seg):
            if seg[i + 1] == "errexit":
                errexit_disabled = False
            i += 2
            continue
        if tok.startswith("+") and not tok.startswith("++") and "e" in tok[1:]:
            errexit_disabled = True
        elif tok.startswith("-") and not tok.startswith("--") and "e" in tok[1:]:
            errexit_disabled = False
        i += 1
    return errexit_disabled


def _tokenize_shell_line(line: str) -> list[str]:
    lex = shlex.shlex(line, posix=True, punctuation_chars=";|&")
    lex.whitespace_split = True
    lex.commenters = "#"
    try:
        return list(lex)
    except ValueError:
        return line.split()


def _is_explicit_nonzero_exit_handler(seg: list[str]) -> bool:
    """Return True when a `||` fallback segment is an explicit nonzero `exit N` (1 <= N <= 255)."""
    return len(seg) == 2 and seg[0] == "exit" and seg[1].isdigit() and 1 <= int(seg[1]) <= 255


def parse_gradle_invocations(run_script: str) -> list[GradleInvocation]:
    """Extract executable `./gradlew` invocations and their tasks/exclusions from a shell `run:` script.

    Requires `gradlew` (or `.../gradlew`) to be the command executable (optionally preceded by
    `VAR=val` env assignments), ignoring non-executable occurrences such as `echo ./gradlew ...`.
    Records whether shell constructs (`||`, `set +e`, `if`/`while`/`until`/`!`, `&`, or pipelines
    attached to Gradle or its `||` handler) discard the invocation's non-zero exit status.
    """
    if not run_script:
        return []

    joined = re.sub(r"\\\r?\n", " ", run_script)
    invocations: list[GradleInvocation] = []
    errexit_disabled = False
    in_condition_kw: str | None = None

    for line in joined.splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("#"):
            continue
        tokens = _tokenize_shell_line(stripped)

        # Split tokens into sequential statements delimited by `;` or `&`.
        statements: list[tuple[list[str], str | None]] = []
        cur_stmt: list[str] = []
        for tok in tokens:
            if tok in (";", "&"):
                if cur_stmt:
                    statements.append((cur_stmt, tok))
                    cur_stmt = []
            else:
                cur_stmt.append(tok)
        if cur_stmt:
            statements.append((cur_stmt, None))

        for stmt_tokens, stmt_term in statements:
            # Split each statement into pipeline/list segments delimited by `&&`, `||`, `|`, `|&`.
            segments: list[list[str]] = []
            ops: list[str] = []
            cur_seg: list[str] = []
            for tok in stmt_tokens:
                if tok in ("&&", "||", "|", "|&"):
                    if cur_seg:
                        segments.append(cur_seg)
                        ops.append(tok)
                        cur_seg = []
                else:
                    cur_seg.append(tok)
            if cur_seg:
                segments.append(cur_seg)

            for seg_idx, seg in enumerate(segments):
                if not seg:
                    continue
                pos = 0
                seg_condition_kw = in_condition_kw
                negated = False

                while pos < len(seg):
                    word = seg[pos]
                    if word in _CONDITION_END_WORDS:
                        in_condition_kw = None
                        seg_condition_kw = None
                        pos += 1
                    elif word in _CONDITION_START_WORDS:
                        in_condition_kw = word
                        seg_condition_kw = word
                        pos += 1
                    elif word == "!":
                        negated = True
                        pos += 1
                    else:
                        break

                if pos >= len(seg):
                    continue

                errexit_disabled = _update_shell_flags(seg[pos:], errexit_disabled)

                # Skip leading shell env assignments (`VAR=val`) before the executable.
                cmd_idx = pos
                while cmd_idx < len(seg) and _ENV_ASSIGN_RE.match(seg[cmd_idx]):
                    cmd_idx += 1
                if cmd_idx >= len(seg):
                    continue

                cmd = seg[cmd_idx]
                if not (cmd == "gradlew" or cmd.endswith("/gradlew")):
                    continue

                tasks: list[str] = []
                excluded: list[str] = []
                dry_run_flags: list[str] = []
                project_dir: str | None = None
                idx = cmd_idx + 1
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
                    elif tok in ("-m", "--dry-run"):
                        dry_run_flags.append(tok)
                    elif tok in _GRADLE_OPTS_WITH_ARG:
                        idx += 2
                        continue
                    elif tok.startswith("-"):
                        pass
                    else:
                        tasks.append(tok)
                    idx += 1

                trailing_ops = ops[seg_idx:]
                gradle_piped = seg_idx < len(ops) and ops[seg_idx] in ("|", "|&")
                or_masks_failure = False
                if "||" in trailing_ops:
                    or_rel_idx = trailing_ops.index("||")
                    handler_idx = seg_idx + 1 + or_rel_idx
                    handler_seg = segments[handler_idx] if handler_idx < len(segments) else []
                    handler_piped = handler_idx < len(ops) and ops[handler_idx] in ("|", "|&")
                    or_masks_failure = handler_piped or not _is_explicit_nonzero_exit_handler(handler_seg)

                swallow_reason: str | None = None
                if seg_condition_kw is not None:
                    swallow_reason = f"runs inside shell `{seg_condition_kw}` condition"
                elif negated:
                    swallow_reason = "negated with `!`"
                elif gradle_piped:
                    swallow_reason = "piped with `|`"
                elif or_masks_failure:
                    swallow_reason = "followed by `||`"
                elif stmt_term == "&":
                    swallow_reason = "backgrounded with `&`"
                elif errexit_disabled:
                    swallow_reason = "runs with errexit disabled (`set +e`)"

                invocations.append(
                    GradleInvocation(
                        tasks=tuple(tasks),
                        excluded_tasks=tuple(excluded),
                        project_dir=project_dir,
                        dry_run_flags=tuple(dry_run_flags),
                        swallows_failure=swallow_reason is not None,
                        swallow_reason=swallow_reason,
                    )
                )

    return invocations


def _effective_project_dir(step: dict[str, Any], inv: GradleInvocation) -> str:
    workdir = str(step.get("working-directory") or ".").strip() or "."
    if inv.project_dir is not None and inv.project_dir.strip():
        pdir = inv.project_dir.strip()
        if pdir.startswith("/"):
            return posixpath.normpath(pdir)
        return posixpath.normpath(posixpath.join(workdir, pdir))
    return posixpath.normpath(workdir)


def _step_targets_agent_android_root(step: dict[str, Any], inv: GradleInvocation) -> bool:
    return _effective_project_dir(step, inv) == "agent-android"


def _step_targets_agent_android_any(step: dict[str, Any], inv: GradleInvocation) -> bool:
    eff = _effective_project_dir(step, inv)
    return eff == "agent-android" or eff.startswith("agent-android/")


def _is_unit_test_task(task: str) -> bool:
    """Return True for any Gradle task that executes JVM unit tests."""
    base = task.rsplit(":", 1)[-1]
    return base in ("test", "check") or base.endswith("UnitTest")


def _is_verification_task(task: str) -> bool:
    base = task.rsplit(":", 1)[-1]
    return _is_unit_test_task(task) or base in ("detekt", "detektDebug")


def _find_signing_leaks_in_mapping(mapping: Any, scope: str) -> list[str]:
    findings: list[str] = []
    if not isinstance(mapping, dict):
        return findings
    for k, v in mapping.items():
        key_s = str(k)
        val_s = str(v)
        if _SIGNING_SECRET_RE.search(key_s) or _SIGNING_SECRET_RE.search(val_s):
            findings.append(f"{scope}.{key_s}")
        if _KEYSTORE_PATH_RE.search(val_s):
            findings.append(f"{scope}.{key_s} (release.jks)")
    return findings


def _step_has_signing_secret_or_keystore(step: dict[str, Any]) -> list[str]:
    findings = _find_signing_leaks_in_mapping(step.get("env"), "env")
    findings.extend(_find_signing_leaks_in_mapping(step.get("with"), "with"))
    run_s = str(step.get("run") or "")
    for m in _SIGNING_SECRET_RE.finditer(run_s):
        findings.append(f"run ({m.group(0)})")
    if _KEYSTORE_PATH_RE.search(run_s):
        findings.append("run (release.jks)")
    return findings


def _is_truthy_continue_on_error(value: Any) -> bool:
    if value is None or value is False:
        return False
    if isinstance(value, str) and value.strip().lower() in ("", "false"):
        return False
    return True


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
    invocations: list[GradleInvocation],
) -> list[str]:
    missing: list[str] = []
    for mod in android_modules:
        covered = any(
            (
                "detektDebug" in inv.tasks
                and not _is_excluded({"detektDebug", f"{mod.path}:detektDebug"}, set(inv.excluded_tasks))
            )
            or (
                f"{mod.path}:detektDebug" in inv.tasks
                and not _is_excluded({"detektDebug", f"{mod.path}:detektDebug"}, set(inv.excluded_tasks))
            )
            for inv in invocations
        )
        if not covered:
            missing.append(mod.path)
    return missing


def _check_verification_coverage(
    modules: list[GradleModule],
    invocations: list[GradleInvocation],
    subject: str,
) -> list[str]:
    errors: list[str] = []
    detekt_ok = any(
        ("detekt" in inv.tasks or ":detekt" in inv.tasks)
        and not _is_excluded({"detekt", ":detekt"}, set(inv.excluded_tasks))
        for inv in invocations
    )
    if not detekt_ok:
        errors.append(f"{subject} must run `detekt`")

    android_modules = [m for m in modules if m.kind == "android"]
    missing_detekt_debug = _detekt_debug_covered(android_modules, invocations)
    if missing_detekt_debug:
        errors.append(
            f"{subject} must run `detektDebug` for all Android modules "
            f"(uncovered: {', '.join(missing_detekt_debug)})"
        )

    uncovered_modules = [
        m
        for m in modules
        if not any(
            _module_unit_tests_covered(m, set(inv.tasks), set(inv.excluded_tasks))
            for inv in invocations
        )
    ]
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

    doc = load_workflow_doc(workflow_path)
    jobs = doc.get("jobs")
    release_job = jobs.get("release") if isinstance(jobs, dict) else None
    if not isinstance(release_job, dict):
        return errors + ["jobs.release not found in .github/workflows/release.yml"]

    # Workflow-level and job-level env must never expose signing secrets or release.jks to pre-signing steps.
    for leak in _find_signing_leaks_in_mapping(doc.get("env"), "workflow.env"):
        errors.append(
            f"top-level workflow env exposes signing secret or keystore via {leak}; "
            "scope signing secrets to signing steps only"
        )
    for leak in _find_signing_leaks_in_mapping(release_job.get("env"), "jobs.release.env"):
        errors.append(
            f"jobs.release.env exposes signing secret or keystore via {leak}; "
            "scope signing secrets to signing steps only"
        )

    steps = release_job.get("steps")
    if not isinstance(steps, list) or not steps:
        return errors + ["jobs.release has no steps"]

    decode_indices: list[int] = []
    assemble_indices: list[int] = []
    checksum_indices: list[int] = []
    robolectric_indices: list[int] = []
    agent_gradle_steps: list[tuple[int, dict[str, Any], list[GradleInvocation]]] = []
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

        parsed_invs = parse_gradle_invocations(run_s)
        any_agent_invs = [inv for inv in parsed_invs if _step_targets_agent_android_any(step, inv)]
        root_agent_invs = [inv for inv in parsed_invs if _step_targets_agent_android_root(step, inv)]
        if any_agent_invs:
            agent_gradle_steps.append((idx, step, any_agent_invs))
            all_tasks = {t for inv in any_agent_invs for t in inv.tasks}
            if any(t in (":app:assembleRelease", "assembleRelease") for t in all_tasks):
                assemble_indices.append(idx)
        if root_agent_invs:
            root_tasks = {t for inv in root_agent_invs for t in inv.tasks}
            if any(_is_verification_task(t) for t in root_tasks):
                gradle_test_candidates.append((idx, step, root_agent_invs))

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

    # Reject ANY Gradle unit-test task (including testReleaseUnitTest / *UnitTest / *:test / check)
    # running at or after Decode release keystore.
    if decode_idx is not None:
        for idx, step, invs in agent_gradle_steps:
            if idx < decode_idx:
                continue
            post_unit_tasks = sorted({t for inv in invs for t in inv.tasks if _is_unit_test_task(t)})
            if post_unit_tasks:
                step_label = str(step.get("name") or f"step {idx}")
                errors.append(
                    f"step '{step_label}' runs unit-test task(s) ({', '.join(post_unit_tasks)}) "
                    f"at/after 'Decode release keystore' (step {decode_idx}); "
                    "all Android unit tests must run strictly before decoding the release keystore"
                )

    pre_signing_test_steps = [
        item for item in gradle_test_candidates if decode_idx is None or item[0] < decode_idx
    ]
    post_decode_test_steps = [
        item for item in gradle_test_candidates if decode_idx is not None and item[0] >= decode_idx
    ]

    if not pre_signing_test_steps:
        errors.append(
            "missing pre-signing Android unit-test + detekt step in jobs.release before 'Decode release keystore'"
        )
        fallback_invs = [inv for _, _, invs in post_decode_test_steps for inv in invs]
        errors.extend(
            _check_verification_coverage(modules, fallback_invs, "release Android verification")
        )
        return errors

    valid_pre_invocations: list[GradleInvocation] = []
    first_pre_idx = pre_signing_test_steps[0][0]

    for idx, step, invs in pre_signing_test_steps:
        step_label = str(step.get("name") or f"step {idx}")
        if _is_truthy_continue_on_error(step.get("continue-on-error")):
            errors.append(
                f"pre-signing test step '{step_label}' must not set continue-on-error "
                f"(got {step.get('continue-on-error')!r})"
            )
        if step.get("if") is not None and str(step.get("if")).strip() != "":
            errors.append(
                f"pre-signing test step '{step_label}' must run unconditionally without an `if:` "
                f"(got {step.get('if')!r})"
            )
        secret_hits = _step_has_signing_secret_or_keystore(step)
        if secret_hits:
            errors.append(
                f"pre-signing test step '{step_label}' must not reference signing secrets or release.jks "
                f"(found: {', '.join(secret_hits)})"
            )
        for inv in invs:
            bad_inv = False
            if inv.dry_run_flags:
                errors.append(
                    f"pre-signing test step '{step_label}' must not pass Gradle dry-run flag(s) "
                    f"({', '.join(inv.dry_run_flags)})"
                )
                bad_inv = True
            if inv.swallows_failure:
                errors.append(
                    f"pre-signing test step '{step_label}' must not discard `./gradlew` failures "
                    f"({inv.swallow_reason})"
                )
                bad_inv = True
            if not bad_inv:
                valid_pre_invocations.append(inv)

    # Also verify NO step before Decode release keystore touches signing secrets or release.jks.
    if decode_idx is not None:
        pre_step_indices = {i for i, _, _ in pre_signing_test_steps}
        for idx in range(decode_idx):
            step = steps[idx]
            if not isinstance(step, dict) or idx in pre_step_indices:
                continue
            secret_hits = _step_has_signing_secret_or_keystore(step)
            if secret_hits:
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
            modules, valid_pre_invocations, "pre-signing Android test step"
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
    def test_real_repo_release_workflow_passes(self) -> None:
        self.assertEqual(validate_release_workflow(REPO_ROOT), [])

    def test_yaml_loader_falls_back_to_ruby_or_yq_and_fails_clearly_if_none(self) -> None:
        wf = REPO_ROOT / ".github" / "workflows" / "release.yml"
        fake_json = json.dumps({"jobs": {"release": {"steps": []}}})
        fake_proc = subprocess.CompletedProcess(args=[], returncode=0, stdout=fake_json, stderr="")

        with (
            mock.patch.object(sys.modules[__name__], "yaml", None),
            mock.patch.object(shutil, "which", side_effect=lambda name: "/usr/bin/ruby" if name == "ruby" else None),
            mock.patch.object(subprocess, "run", return_value=fake_proc) as run_mock,
        ):
            self.assertEqual(load_workflow_doc(wf), {"jobs": {"release": {"steps": []}}})
            self.assertEqual(run_mock.call_args.args[0][0], "ruby")

        with (
            mock.patch.object(sys.modules[__name__], "yaml", None),
            mock.patch.object(shutil, "which", side_effect=lambda name: "/usr/bin/yq" if name == "yq" else None),
            mock.patch.object(subprocess, "run", return_value=fake_proc) as run_mock,
        ):
            self.assertEqual(load_workflow_doc(wf), {"jobs": {"release": {"steps": []}}})
            self.assertEqual(run_mock.call_args.args[0][0], "yq")

        with (
            mock.patch.object(sys.modules[__name__], "yaml", None),
            mock.patch.object(shutil, "which", return_value=None),
        ):
            with self.assertRaises(RuntimeError) as ctx:
                load_workflow_doc(wf)
            self.assertIn("PyYAML", str(ctx.exception))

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

    def test_fails_when_unit_tests_run_in_post_decode_assemble_step(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for leaked_task in (":core:test", ":app:testReleaseUnitTest", "testReleaseUnitTest", ":app:check"):
                dup_test_yml = GOOD_RELEASE_YML.replace(
                    "./gradlew --no-daemon :app:assembleRelease",
                    f"./gradlew --no-daemon {leaked_task} :app:assembleRelease",
                )
                write_fixture(root, release_yml=dup_test_yml)
                errors = validate_release_workflow(root)
                self.assertTrue(
                    any("at/after 'Decode release keystore'" in e and leaked_task in e for e in errors),
                    (leaked_task, errors),
                )

    def test_fails_when_android_module_dropped_or_excluded(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            partial_yml = GOOD_RELEASE_YML.replace(
                "detekt detektDebug testDebugUnitTest :proto:test",
                "detekt detektDebug :core:testDebugUnitTest :policy:testDebugUnitTest "
                ":devicepolicy:testDebugUnitTest :remote:testDebugUnitTest :oem:testDebugUnitTest :proto:test",
            )
            write_fixture(root, release_yml=partial_yml)
            errors = validate_release_workflow(root)
            self.assertTrue(any(":app" in e and ":kiosk" in e for e in errors), errors)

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

    def test_fails_when_signing_secrets_or_keystore_leak_via_step_job_or_workflow_env(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            # Inline flow-style step env map (real YAML parser handles it).
            leaky_inline_env_yml = GOOD_RELEASE_YML.replace(
                "      - name: Detekt + unit tests (all Android modules)\n"
                "        working-directory: agent-android\n",
                "      - name: Detekt + unit tests (all Android modules)\n"
                "        working-directory: agent-android\n"
                "        env: { MDM_RELEASE_KEY_PASSWORD: '${{ secrets.MDM_RELEASE_KEY_PASSWORD }}' }\n",
            )
            write_fixture(root, release_yml=leaky_inline_env_yml)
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

            leaky_job_jks_yml = GOOD_RELEASE_YML.replace(
                "      PLATFORMS: linux/amd64,linux/arm64\n",
                "      PLATFORMS: linux/amd64,linux/arm64\n"
                "      KEYSTORE: ${{ runner.temp }}/release.jks\n",
            )
            write_fixture(root, release_yml=leaky_job_jks_yml)
            errors = validate_release_workflow(root)
            self.assertTrue(any("jobs.release.env" in e and "release.jks" in e for e in errors), errors)

            leaky_workflow_env_yml = GOOD_RELEASE_YML.replace(
                "jobs:\n",
                "env:\n"
                "  MDM_RELEASE_KEY_ALIAS: ${{ secrets.MDM_RELEASE_KEY_ALIAS }}\n"
                "jobs:\n",
            )
            write_fixture(root, release_yml=leaky_workflow_env_yml)
            errors = validate_release_workflow(root)
            self.assertTrue(any("workflow.env" in e and "MDM_RELEASE_KEY_ALIAS" in e for e in errors), errors)

    def test_fails_when_pre_signing_step_has_continue_on_error_or_if(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for coe_val in ("true", "${{ true }}"):
                coe_yml = GOOD_RELEASE_YML.replace(
                    "      - name: Detekt + unit tests (all Android modules)\n",
                    "      - name: Detekt + unit tests (all Android modules)\n"
                    f"        continue-on-error: {coe_val}\n",
                )
                write_fixture(root, release_yml=coe_yml)
                errors = validate_release_workflow(root)
                self.assertTrue(any("continue-on-error" in e for e in errors), (coe_val, errors))

            # Explicit continue-on-error: false is harmless.
            coe_false_yml = GOOD_RELEASE_YML.replace(
                "      - name: Detekt + unit tests (all Android modules)\n",
                "      - name: Detekt + unit tests (all Android modules)\n"
                "        continue-on-error: false\n",
            )
            write_fixture(root, release_yml=coe_false_yml)
            self.assertEqual(validate_release_workflow(root), [])

            conditional_yml = GOOD_RELEASE_YML.replace(
                "      - name: Detekt + unit tests (all Android modules)\n",
                "      - name: Detekt + unit tests (all Android modules)\n"
                "        if: github.event_name == 'workflow_dispatch'\n",
            )
            write_fixture(root, release_yml=conditional_yml)
            errors = validate_release_workflow(root)
            self.assertTrue(any("unconditionally without an `if:`" in e for e in errors), errors)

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

    def test_requires_gradlew_to_be_executable_command_not_argument(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            echo_yml = GOOD_RELEASE_YML.replace(
                "run: ./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test",
                "run: echo ./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test",
            )
            write_fixture(root, release_yml=echo_yml)
            errors = validate_release_workflow(root)
            self.assertTrue(any("missing pre-signing Android unit-test + detekt step" in e for e in errors), errors)

            env_prefix_yml = GOOD_RELEASE_YML.replace(
                "run: ./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test",
                "run: JAVA_OPTS=-Xmx2g ./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test",
            )
            write_fixture(root, release_yml=env_prefix_yml)
            self.assertEqual(validate_release_workflow(root), [])

    def test_fails_when_pre_signing_gradlew_discards_shell_failure(self) -> None:
        cases = [
            ("./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test || true", "||"),
            ("./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test || exit 0", "||"),
            ("./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test || exit 256", "||"),
            ("./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test || exit 1 | cat", "||"),
            ("./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test | tee /dev/null || exit 1", "`|`"),
            ("./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test | tee gradle.log", "`|`"),
            ("./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test && echo ok || true", "||"),
            ("set +e\n          ./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test; true", "set +e"),
            ("if ./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test; then echo ok; fi", "`if`"),
            ("! ./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test", "`!`"),
            ("./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test &", "`&`"),
            ("./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test || exit 1 &", "`&`"),
        ]
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for cmd, expected_hint in cases:
                mutated = GOOD_RELEASE_YML.replace(
                    "run: ./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test",
                    f"run: |\n          {cmd}",
                )
                write_fixture(root, release_yml=mutated)
                errors = validate_release_workflow(root)
                self.assertTrue(
                    any("must not discard `./gradlew` failures" in e and expected_hint in e for e in errors),
                    (cmd, errors),
                )

            # Explicit nonzero exit handlers (1..255) still propagate failure and are allowed.
            for ok_cmd in (
                "./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test || exit 1",
                "./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test || exit 255",
            ):
                allowed = GOOD_RELEASE_YML.replace(
                    "run: ./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test",
                    f"run: {ok_cmd}",
                )
                write_fixture(root, release_yml=allowed)
                self.assertEqual(validate_release_workflow(root), [], ok_cmd)

    def test_rejects_project_dir_override_away_from_agent_android_root(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for flag in ("-p core", "--project-dir=core", "--project-dir core"):
                subproj_yml = GOOD_RELEASE_YML.replace(
                    "run: ./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test",
                    f"run: ./gradlew --no-daemon {flag} detekt detektDebug testDebugUnitTest :proto:test",
                )
                write_fixture(root, release_yml=subproj_yml)
                errors = validate_release_workflow(root)
                self.assertTrue(
                    any("missing pre-signing Android unit-test + detekt step" in e for e in errors),
                    (flag, errors),
                )

            # `-p .` inside `working-directory: agent-android` still resolves to `agent-android`.
            dot_yml = GOOD_RELEASE_YML.replace(
                "run: ./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test",
                "run: ./gradlew --no-daemon -p . detekt detektDebug testDebugUnitTest :proto:test",
            )
            write_fixture(root, release_yml=dot_yml)
            self.assertEqual(validate_release_workflow(root), [])

            # Post-decode `-p core testDebugUnitTest` is still caught by keystore isolation.
            post_subproj_yml = GOOD_RELEASE_YML.replace(
                "./gradlew --no-daemon :app:assembleRelease",
                "./gradlew --no-daemon -p core testDebugUnitTest && ./gradlew --no-daemon :app:assembleRelease",
            )
            write_fixture(root, release_yml=post_subproj_yml)
            errors = validate_release_workflow(root)
            self.assertTrue(
                any("at/after 'Decode release keystore'" in e and "testDebugUnitTest" in e for e in errors),
                errors,
            )

    def test_rejects_gradle_dry_run_flags_on_verification_step(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for flag in ("-m", "--dry-run"):
                dry_yml = GOOD_RELEASE_YML.replace(
                    "run: ./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test",
                    f"run: ./gradlew --no-daemon {flag} detekt detektDebug testDebugUnitTest :proto:test",
                )
                write_fixture(root, release_yml=dry_yml)
                errors = validate_release_workflow(root)
                self.assertTrue(
                    any("dry-run flag(s)" in e and flag in e for e in errors),
                    (flag, errors),
                )
                self.assertTrue(any("must run `detekt`" in e for e in errors), (flag, errors))

    def test_scopes_exclude_task_flags_to_their_own_gradlew_invocation(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            valid_split_yml = GOOD_RELEASE_YML.replace(
                "run: ./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test",
                "run: |\n"
                "          ./gradlew --no-daemon detekt detektDebug -x test\n"
                "          ./gradlew --no-daemon testDebugUnitTest :proto:test",
            )
            write_fixture(root, release_yml=valid_split_yml)
            self.assertEqual(validate_release_workflow(root), [])

            invalid_split_yml = GOOD_RELEASE_YML.replace(
                "run: ./gradlew --no-daemon detekt detektDebug testDebugUnitTest :proto:test",
                "run: |\n"
                "          ./gradlew --no-daemon detekt detektDebug\n"
                "          ./gradlew --no-daemon testDebugUnitTest :proto:test -x :proto:test",
            )
            write_fixture(root, release_yml=invalid_split_yml)
            errors = validate_release_workflow(root)
            self.assertTrue(any(":proto" in e for e in errors), errors)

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
