#!/usr/bin/env python3
"""Regression tests for the T1 agent-e2e fail-closed gate in .github/workflows/t1-e2e.yml.

Parses the real workflow YAML, asserts exact job/output/env/if wiring, integrates
with `.github/actions/ci-kit/changed-paths/changed_paths.py`, and executes the
actual `e2e-flag` and `agent-e2e` gate shell steps across all four truth-table
cases plus lifecycle-only Maven selection.
"""

from __future__ import annotations

import importlib.util
import itertools
import json
import os
import re
import shlex
import subprocess
import tempfile
import unittest
from pathlib import Path
from typing import Any

try:
    import yaml  # type: ignore[import-untyped]
except ModuleNotFoundError:
    yaml = None

REPO_ROOT = Path(__file__).resolve().parent.parent.parent
WORKFLOW_PATH = Path(
    os.environ.get("MDMESH_T1_WORKFLOW_PATH", str(REPO_ROOT / ".github" / "workflows" / "t1-e2e.yml"))
)
CHANGED_PATHS_SCRIPT = REPO_ROOT / ".github" / "actions" / "ci-kit" / "changed-paths" / "changed_paths.py"

EXPECTED_PATHS_OUTPUTS = {
    "matched": "${{ steps.cp.outputs.matched }}",
    "all": "${{ steps.cp.outputs.all }}",
    "e2e": "${{ steps.e2e-flag.outputs.e2e }}",
}
EXPECTED_E2E_FLAG_ENV = {
    "ALL": "${{ steps.cp.outputs.all }}",
    "MATCHED": "${{ steps.cp.outputs.matched }}",
}
EXPECTED_GATE_ENV = {
    "PATHS_RESULT": "${{ needs.paths.result }}",
    "E2E_SELECTED": "${{ needs.paths.outputs.e2e }}",
    "MAVEN_RESULT": "${{ needs.maven.result }}",
    "RUN_RESULT": "${{ needs.agent-e2e-run.result }}",
}
EXPECTED_MAVEN_IF = (
    "needs.paths.outputs.all == 'true' "
    "|| fromJSON(needs.paths.outputs.matched).e2e "
    "|| fromJSON(needs.paths.outputs.matched).lifecycle"
)


def _load_changed_paths():
    spec = importlib.util.spec_from_file_location("ci_kit_changed_paths", CHANGED_PATHS_SCRIPT)
    assert spec is not None and spec.loader is not None
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def _load_yaml_file(path: Path) -> Any:
    raw = path.read_text(encoding="utf-8")
    if yaml is not None:
        return yaml.safe_load(raw)
    proc = subprocess.run(
        ["ruby", "-ryaml", "-rjson", "-e", "puts JSON.generate(YAML.safe_load(File.read(ARGV[0])))", str(path)],
        capture_output=True,
        text=True,
        check=True,
    )
    return json.loads(proc.stdout)


def load_workflow(path: Path = WORKFLOW_PATH) -> dict[str, Any]:
    data = _load_yaml_file(path)
    assert isinstance(data, dict) and isinstance(data.get("jobs"), dict)
    return data


def _unwrap_expr(raw: Any) -> str:
    text = str(raw).strip()
    if text.startswith("${{") and text.endswith("}}"):
        return text[3:-2].strip()
    return text


def _normalize_ws(text: str) -> str:
    return " ".join(text.split())


def _needs_set(job: dict[str, Any]) -> set[str]:
    raw = job.get("needs", [])
    return {raw} if isinstance(raw, str) else set(raw)


def _find_step_by_id(job: dict[str, Any], step_id: str) -> dict[str, Any]:
    for step in job.get("steps", []):
        if isinstance(step, dict) and step.get("id") == step_id:
            return step
    raise AssertionError(f"step with id={step_id!r} not found")


def _run_bash_step(script: str, env_overrides: dict[str, str]) -> subprocess.CompletedProcess[str]:
    env = os.environ.copy()
    env.update(env_overrides)
    return subprocess.run(
        ["bash", "--noprofile", "--norc", "-eo", "pipefail", "-c", script],
        env=env,
        capture_output=True,
        text=True,
        check=False,
    )


def _run_e2e_flag_step(
    workflow: dict[str, Any],
    *,
    all_flag: str,
    matched_json: str,
) -> tuple[int, dict[str, str], str]:
    """Execute the `paths` job's `e2e-flag` step with a real GITHUB_OUTPUT file."""
    step = _find_step_by_id(workflow["jobs"]["paths"], "e2e-flag")
    with tempfile.NamedTemporaryFile(mode="w+", encoding="utf-8", delete=False) as out_fh:
        out_path = Path(out_fh.name)
    try:
        proc = _run_bash_step(
            step["run"],
            {"ALL": all_flag, "MATCHED": matched_json, "GITHUB_OUTPUT": str(out_path)},
        )
        outputs: dict[str, str] = {}
        for line in out_path.read_text(encoding="utf-8").splitlines():
            if "=" in line:
                k, _, v = line.partition("=")
                outputs[k] = v
        return proc.returncode, outputs, proc.stdout + proc.stderr
    finally:
        out_path.unlink(missing_ok=True)


def _run_gate_step(
    workflow: dict[str, Any],
    *,
    paths_result: str,
    e2e_selected: str,
    maven_result: str,
    run_result: str,
) -> tuple[int, str]:
    """Execute the `agent-e2e` gate job's shell step directly."""
    gate_job = workflow["jobs"]["agent-e2e"]
    steps = gate_job.get("steps", [])
    assert len(steps) == 1 and "run" in steps[0], "agent-e2e gate must have a single shell step"
    proc = _run_bash_step(
        steps[0]["run"],
        {
            "PATHS_RESULT": paths_result,
            "E2E_SELECTED": e2e_selected,
            "MAVEN_RESULT": maven_result,
            "RUN_RESULT": run_result,
        },
    )
    return proc.returncode, proc.stdout + proc.stderr


class T1AgentE2eGateTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.workflow = load_workflow()
        cls.changed_paths = _load_changed_paths()

    def test_workflow_structure_and_exact_bindings(self) -> None:
        jobs = self.workflow["jobs"]
        check_names = [
            job.get("name", job_id)
            for job_id, job in jobs.items()
            if isinstance(job, dict)
        ]
        self.assertEqual(
            check_names.count("agent-e2e"),
            1,
            f"expected exactly one job reporting status check 'agent-e2e', got {check_names}",
        )
        self.assertIn("agent-e2e", jobs)
        self.assertIn("agent-e2e-run", jobs)

        # paths job: exact outputs and e2e-flag env bindings (prevents wiring all/hardcoded values).
        paths_job = jobs["paths"]
        self.assertEqual(paths_job.get("outputs"), EXPECTED_PATHS_OUTPUTS)
        e2e_flag_step = _find_step_by_id(paths_job, "e2e-flag")
        self.assertEqual(e2e_flag_step.get("env"), EXPECTED_E2E_FLAG_ENV)

        # maven job: depends on paths (implicit success()) and preserves lifecycle-only selection.
        maven_job = jobs["maven"]
        self.assertEqual(_needs_set(maven_job), {"paths"})
        self.assertEqual(_normalize_ws(_unwrap_expr(maven_job.get("if", ""))), EXPECTED_MAVEN_IF)

        # Heavy worker job: distinct name, runs only when paths + maven succeeded and e2e == 'true'.
        worker_job = jobs["agent-e2e-run"]
        self.assertEqual(worker_job.get("name", "agent-e2e-run"), "agent-e2e-run")
        self.assertEqual(_needs_set(worker_job), {"paths", "maven"})
        self.assertEqual(_unwrap_expr(worker_job.get("if", "")), "needs.paths.outputs.e2e == 'true'")

        # Required gate job: exact check name, always() (never skipped!), lightweight, exact env bindings.
        gate_job = jobs["agent-e2e"]
        self.assertEqual(gate_job.get("name", "agent-e2e"), "agent-e2e")
        self.assertEqual(_needs_set(gate_job), {"paths", "maven", "agent-e2e-run"})
        self.assertEqual(_unwrap_expr(gate_job.get("if", "")), "always()")
        self.assertIn("timeout-minutes", gate_job)
        gate_steps = gate_job.get("steps", [])
        self.assertEqual(len(gate_steps), 1, "lightweight agent-e2e gate should have one verification step")
        self.assertNotIn("uses", gate_steps[0], "lightweight agent-e2e gate must not run actions/checkout")
        self.assertEqual(gate_steps[0].get("env"), EXPECTED_GATE_ENV)

        # Main failure reporter still tracks agent-e2e.
        self.assertIn("agent-e2e", _needs_set(jobs["report"]))

    def test_paths_e2e_flag_step_valid_and_malformed_inputs(self) -> None:
        valid_cases = [
            ("true", '{"e2e": true, "lifecycle": true, "pgupgrade": true}', "true"),
            ("true", "{}", "true"),
            ("false", '{"e2e": true, "lifecycle": false, "pgupgrade": false}', "true"),
            ("false", '{"e2e": false, "lifecycle": false, "pgupgrade": false}', "false"),
            ("false", '{"e2e": false, "lifecycle": true, "pgupgrade": false}', "false"),
        ]
        for all_flag, matched_json, expected in valid_cases:
            with self.subTest(all_flag=all_flag, matched_json=matched_json):
                rc, outputs, log = _run_e2e_flag_step(
                    self.workflow, all_flag=all_flag, matched_json=matched_json
                )
                self.assertEqual(rc, 0, f"expected rc=0, got {rc}: {log}")
                self.assertEqual(outputs.get("e2e"), expected)

        malformed_cases = [
            ("", '{"e2e": false}'),
            ("maybe", '{"e2e": false}'),
            ("false", ""),
            ("false", "not-json"),
            ("false", "{}"),
            ("false", "[]"),
            ("false", '{"e2e": "false"}'),
            ("false", '{"e2e": null}'),
            ("false", '{"e2e": 0}'),
        ]
        for all_flag, matched_json in malformed_cases:
            with self.subTest(malformed_all=all_flag, malformed_matched=matched_json):
                rc, outputs, _ = _run_e2e_flag_step(
                    self.workflow, all_flag=all_flag, matched_json=matched_json
                )
                self.assertNotEqual(rc, 0, "malformed paths output must fail the e2e-flag step")
                self.assertNotIn("e2e", outputs)

    def test_case1_paths_unsuccessful_or_malformed_fails_gate(self) -> None:
        # 1a: paths not 'success' MUST fail even when E2E_SELECTED is empty OR valid ('false'/'true').
        unsuccessful_combos = [
            ("", "skipped", "skipped"),
            ("false", "skipped", "skipped"),
            ("true", "success", "success"),
        ]
        for paths_result in ("failure", "cancelled", "skipped"):
            for e2e_selected, maven_result, run_result in unsuccessful_combos:
                with self.subTest(
                    paths_result=paths_result,
                    e2e_selected=e2e_selected,
                    maven_result=maven_result,
                    run_result=run_result,
                ):
                    rc, log = _run_gate_step(
                        self.workflow,
                        paths_result=paths_result,
                        e2e_selected=e2e_selected,
                        maven_result=maven_result,
                        run_result=run_result,
                    )
                    self.assertNotEqual(
                        rc,
                        0,
                        f"paths={paths_result} with e2e={e2e_selected!r} must fail gate: {log}",
                    )

        # 1b: paths succeeded, but E2E_SELECTED is missing or malformed -> gate MUST FAIL.
        for bad_e2e in ("", "null", "True", "False", "1", "yes", "invalid"):
            with self.subTest(bad_e2e=bad_e2e):
                rc, log = _run_gate_step(
                    self.workflow,
                    paths_result="success",
                    e2e_selected=bad_e2e,
                    maven_result="skipped",
                    run_result="skipped",
                )
                self.assertNotEqual(rc, 0, f"malformed e2e={bad_e2e!r} must fail gate: {log}")

    def test_case2_e2e_false_unrelated_and_lifecycle_only_passes_only_when_worker_skipped(self) -> None:
        # Unrelated diff (maven=skipped) and lifecycle-only diff (maven ran): worker skipped -> PASS.
        for maven_result in ("skipped", "success", "failure", "cancelled"):
            with self.subTest(maven_result=maven_result):
                rc, log = _run_gate_step(
                    self.workflow,
                    paths_result="success",
                    e2e_selected="false",
                    maven_result=maven_result,
                    run_result="skipped",
                )
                self.assertEqual(rc, 0, f"e2e=false with worker=skipped must pass gate: {log}")

        # Unexpected worker outcome when e2e=false -> FAIL.
        for bad_worker in ("failure", "cancelled", "success"):
            with self.subTest(unexpected_worker=bad_worker):
                rc, log = _run_gate_step(
                    self.workflow,
                    paths_result="success",
                    e2e_selected="false",
                    maven_result="skipped",
                    run_result=bad_worker,
                )
                self.assertNotEqual(rc, 0, f"e2e=false with worker={bad_worker} must fail gate: {log}")

    def test_case3_e2e_true_with_maven_and_worker_success_passes_gate(self) -> None:
        rc, log = _run_gate_step(
            self.workflow,
            paths_result="success",
            e2e_selected="true",
            maven_result="success",
            run_result="success",
        )
        self.assertEqual(rc, 0, f"e2e=true with maven=success and worker=success must pass: {log}")

    def test_case4_e2e_true_with_any_non_success_maven_or_worker_fails_gate(self) -> None:
        outcomes = ("success", "failure", "cancelled", "skipped")
        for maven_result, run_result in itertools.product(outcomes, outcomes):
            if maven_result == "success" and run_result == "success":
                continue
            with self.subTest(maven_result=maven_result, run_result=run_result):
                rc, log = _run_gate_step(
                    self.workflow,
                    paths_result="success",
                    e2e_selected="true",
                    maven_result=maven_result,
                    run_result=run_result,
                )
                self.assertNotEqual(
                    rc,
                    0,
                    f"e2e=true with maven={maven_result}, worker={run_result} must fail: {log}",
                )

    def test_end_to_end_with_changed_paths_classifier(self) -> None:
        cp_step = _find_step_by_id(self.workflow["jobs"]["paths"], "cp")
        filters = self.changed_paths.parse_filters(cp_step["with"]["filters"])
        action_yml = _load_yaml_file(
            REPO_ROOT / ".github" / "actions" / "ci-kit" / "changed-paths" / "action.yml"
        )
        fail_closed = [
            line.strip()
            for line in action_yml["inputs"]["fail-closed"]["default"].splitlines()
            if line.strip()
        ]

        cases = [
            ("unrelated_doc", ["docs/DEV.md"], "false", False, False),
            ("lifecycle_only", ["tests/proxy-e2e/run.sh"], "false", True, False),
            ("server_change", ["server/src/main/java/Example.java"], "true", True, True),
            ("plugin_changelog", ["plugins/audit/src/main/resources/liquibase/audit.changelog.xml"], "true", True, True),
            ("notification_changelog", ["notification/src/main/resources/liquibase/notification.changelog.xml"], "true", True, True),
            ("plugin_schema_script", ["scripts/plugin-schema-check.sh"], "true", True, True),
            ("workflow_fail_closed", [".github/workflows/t1-e2e.yml"], "true", True, True),
            ("unknown_base_fail_closed", None, "true", True, True),
        ]
        for label, files, want_e2e, want_maven, want_worker in cases:
            with self.subTest(case=label):
                res = self.changed_paths.evaluate(files, filters, fail_closed)
                all_str = "true" if res["all"] else "false"
                matched_str = json.dumps(res["matched"])

                # Exact maven selection predicate asserted in test_workflow_structure_and_exact_bindings.
                maven_selected = res["all"] or bool(res["matched"].get("e2e")) or bool(res["matched"].get("lifecycle"))
                self.assertEqual(maven_selected, want_maven)

                rc, flag_out, log = _run_e2e_flag_step(
                    self.workflow, all_flag=all_str, matched_json=matched_str
                )
                self.assertEqual(rc, 0, log)
                self.assertEqual(flag_out["e2e"], want_e2e)

                worker_selected = flag_out["e2e"] == "true"
                self.assertEqual(worker_selected, want_worker)

                gate_rc, gate_log = _run_gate_step(
                    self.workflow,
                    paths_result="success",
                    e2e_selected=flag_out["e2e"],
                    maven_result="success" if maven_selected else "skipped",
                    run_result="success" if worker_selected else "skipped",
                )
                self.assertEqual(gate_rc, 0, gate_log)

    def test_agent_e2e_runs_plugin_schema_check(self) -> None:
        steps = [s for s in self.workflow["jobs"]["agent-e2e-run"].get("steps", []) if isinstance(s, dict)]

        env_assign_re = re.compile(r"^[A-Za-z_][A-Za-z0-9_]*=.*")

        def invokes_command(step: dict[str, Any], target: str) -> bool:
            run_body = str(step.get("run", ""))
            for raw_line in run_body.splitlines():
                line = raw_line.strip()
                if not line or line.startswith("#"):
                    continue
                for segment in re.split(r"&&|\|\||;", line):
                    try:
                        tokens = shlex.split(segment, comments=True)
                    except ValueError:
                        continue
                    idx = 0
                    while idx < len(tokens) and env_assign_re.match(tokens[idx]):
                        idx += 1
                    if idx < len(tokens) and tokens[idx] in (target, f"./{target}"):
                        return True
            return False

        ready_indices = [i for i, s in enumerate(steps) if invokes_command(s, "server_ready")]
        schema_indices = [i for i, s in enumerate(steps) if invokes_command(s, "scripts/plugin-schema-check.sh")]
        seed_indices = [i for i, s in enumerate(steps) if invokes_command(s, "scripts/dev-seed.sh")]

        self.assertTrue(ready_indices, "agent-e2e-run must wait for server_ready")
        self.assertEqual(
            len(schema_indices),
            1,
            f"agent-e2e-run must invoke scripts/plugin-schema-check.sh directly once, found at {schema_indices}",
        )
        self.assertTrue(seed_indices, "agent-e2e-run must invoke scripts/dev-seed.sh")

        schema_idx = schema_indices[0]
        schema_step = steps[schema_idx]
        self.assertNotIn("if", schema_step, "plugin schema check step must not be conditionally skipped")
        self.assertFalse(schema_step.get("continue-on-error", False), "plugin schema check must fail the job")
        self.assertGreater(
            schema_idx,
            ready_indices[0],
            "scripts/plugin-schema-check.sh must run after server_ready",
        )
        self.assertLess(
            schema_idx,
            seed_indices[0],
            "scripts/plugin-schema-check.sh must run before scripts/dev-seed.sh",
        )


class PluginSchemaCheckScriptTests(unittest.TestCase):
    SCRIPT = REPO_ROOT / "scripts" / "plugin-schema-check.sh"

    ALL_TABLES = (
        "pushmessages",
        "pendingpushes",
        "plugins",
        "pluginsdisabled",
        "plugin_audit_log",
        "plugin_audit_scrub",
        "plugin_deviceinfo_settings",
        "plugin_deviceinfo_deviceparams",
        "plugin_devicelog_log",
        "plugin_devicelog_settings",
        "plugin_messaging_messages",
        "plugin_push_messages",
        "plugin_push_schedule",
    )
    ALL_PLUGINS = ("audit", "deviceinfo", "devicelog", "messaging", "push", "xtra")

    def _run_with_stub_psql(
        self,
        tables: tuple[str, ...],
        plugins: tuple[str, ...],
        *,
        fail_tables: bool = False,
        fail_plugins: bool = False,
    ) -> subprocess.CompletedProcess[str]:
        stub_body = """#!/usr/bin/env bash
set -euo pipefail
sql=""
while [ "$#" -gt 0 ]; do
  if [ "$1" = "-c" ]; then
    sql="$2"
    shift 2
  else
    shift
  fi
done
case "$sql" in
  *information_schema.tables*)
    [ "${STUB_FAIL_TABLES:-0}" = "0" ] || exit 1
    printf '%s' "${STUB_TABLES:-}"
    ;;
  *"FROM plugins"*)
    [ "${STUB_FAIL_PLUGINS:-0}" = "0" ] || exit 1
    printf '%s' "${STUB_PLUGINS:-}"
    ;;
  *)
    echo "unexpected query: $sql" >&2
    exit 2
    ;;
esac
"""
        with tempfile.TemporaryDirectory() as tmp:
            stub = Path(tmp) / "fake-psql"
            stub.write_text(stub_body, encoding="utf-8")
            stub.chmod(0o755)
            env = os.environ.copy()
            env["STUB_TABLES"] = "\n".join(tables) + ("\n" if tables else "")
            env["STUB_PLUGINS"] = "\n".join(plugins) + ("\n" if plugins else "")
            env["STUB_FAIL_TABLES"] = "1" if fail_tables else "0"
            env["STUB_FAIL_PLUGINS"] = "1" if fail_plugins else "0"
            return subprocess.run(
                [str(self.SCRIPT), str(stub)],
                env=env,
                capture_output=True,
                text=True,
                check=False,
            )

    def test_passes_when_all_tables_and_plugins_exist(self) -> None:
        proc = self._run_with_stub_psql(self.ALL_TABLES, self.ALL_PLUGINS)
        self.assertEqual(proc.returncode, 0, proc.stdout + proc.stderr)
        self.assertIn("ok: 13 plugin/notification tables and 6 bundled plugins present", proc.stdout)

    def test_fails_when_expected_table_is_missing(self) -> None:
        missing = tuple(t for t in self.ALL_TABLES if t != "plugin_audit_log")
        proc = self._run_with_stub_psql(missing, self.ALL_PLUGINS)
        self.assertNotEqual(proc.returncode, 0)
        self.assertIn("plugin_audit_log", proc.stderr)

    def test_fails_when_expected_plugin_row_is_missing(self) -> None:
        missing = tuple(p for p in self.ALL_PLUGINS if p != "xtra")
        proc = self._run_with_stub_psql(self.ALL_TABLES, missing)
        self.assertNotEqual(proc.returncode, 0)
        self.assertIn("xtra", proc.stderr)

    def test_fails_when_psql_errors(self) -> None:
        proc = self._run_with_stub_psql(self.ALL_TABLES, self.ALL_PLUGINS, fail_tables=True)
        self.assertNotEqual(proc.returncode, 0)
        proc2 = self._run_with_stub_psql(self.ALL_TABLES, self.ALL_PLUGINS, fail_plugins=True)
        self.assertNotEqual(proc2.returncode, 0)


if __name__ == "__main__":
    unittest.main()
