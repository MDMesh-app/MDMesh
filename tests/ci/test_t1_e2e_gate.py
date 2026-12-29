#!/usr/bin/env python3
"""Regression tests for the T1 agent-e2e fail-closed gate in .github/workflows/t1-e2e.yml.

Parses the real workflow YAML, evaluates GitHub Actions job-level `if:` rules,
and executes the actual shell/Python steps for `paths` (`e2e-flag`) and the
`agent-e2e` required status gate across all truth-table cases and lifecycle-only
Maven selection.
"""

from __future__ import annotations

import importlib.util
import json
import os
import re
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

STATUS_FN_RE = re.compile(r"\b(?:always|success|failure|cancelled)\s*\(\s*\)")
TOKEN_RE = re.compile(
    r"""
    \s*(?:
        (?P<OP>&&|\|\||==|!=|[!().])
      | (?P<STR>'(?:''|[^'])*')
      | (?P<IDENT>[A-Za-z_][A-Za-z0-9_-]*)
    )
    """,
    re.VERBOSE,
)


def _load_changed_paths():
    spec = importlib.util.spec_from_file_location("ci_kit_changed_paths", CHANGED_PATHS_SCRIPT)
    assert spec is not None and spec.loader is not None
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def _gha_truthy(val: Any) -> bool:
    if val is None or val is False or val == 0 or val == "":
        return False
    return True


def _gha_stringify(val: Any) -> str:
    if val is None:
        return ""
    if isinstance(val, bool):
        return "true" if val else "false"
    return str(val)


def _tokenize(expr: str) -> list[tuple[str, str]]:
    tokens: list[tuple[str, str]] = []
    pos = 0
    while pos < len(expr):
        m = TOKEN_RE.match(expr, pos)
        if not m:
            raise ValueError(f"Unsupported token in GitHub Actions expression at {pos}: {expr[pos:]!r}")
        if m.end() == pos:
            break
        kind = m.lastgroup
        assert kind is not None
        tokens.append((kind, m.group(kind)))
        pos = m.end()
    return tokens


class _GhaExprParser:
    """Minimal recursive-descent evaluator for GitHub Actions job `if:` and `env:` expressions."""

    def __init__(
        self,
        tokens: list[tuple[str, str]],
        *,
        needs: dict[str, dict[str, Any]],
        direct_needs: list[str],
        workflow_cancelled: bool = False,
    ) -> None:
        self.tokens = tokens
        self.pos = 0
        self.needs = needs
        self.direct_needs = direct_needs
        self.workflow_cancelled = workflow_cancelled

    def peek(self) -> tuple[str, str] | None:
        return self.tokens[self.pos] if self.pos < len(self.tokens) else None

    def consume(self, expected: str | None = None) -> tuple[str, str]:
        tok = self.peek()
        if tok is None:
            raise ValueError(f"Unexpected end of expression (expected {expected!r})")
        if expected is not None and tok[1] != expected:
            raise ValueError(f"Expected {expected!r}, got {tok!r}")
        self.pos += 1
        return tok

    def parse(self) -> Any:
        val = self.parse_or()
        if self.peek() is not None:
            raise ValueError(f"Trailing tokens in expression: {self.tokens[self.pos:]!r}")
        return val

    def parse_or(self) -> Any:
        left = self.parse_and()
        while self.peek() == ("OP", "||"):
            self.consume("||")
            if _gha_truthy(left):
                self._skip_or_eval_and(evaluate=False)
            else:
                left = self.parse_and()
        return left

    def _skip_or_eval_and(self, *, evaluate: bool) -> Any:
        # Short-circuit: parse RHS syntax without evaluating side effects like fromJSON().
        saved = self._short_circuit
        self._short_circuit = not evaluate
        try:
            return self.parse_and()
        finally:
            self._short_circuit = saved

    _short_circuit: bool = False

    def parse_and(self) -> Any:
        left = self.parse_eq()
        while self.peek() == ("OP", "&&"):
            self.consume("&&")
            if self._short_circuit or not _gha_truthy(left):
                saved = self._short_circuit
                self._short_circuit = True
                try:
                    self.parse_eq()
                finally:
                    self._short_circuit = saved
            else:
                left = self.parse_eq()
        return left

    def parse_eq(self) -> Any:
        left = self.parse_unary()
        while self.peek() in (("OP", "=="), ("OP", "!=")):
            _, op = self.consume()
            right = self.parse_unary()
            if self._short_circuit:
                left = False
            else:
                eq = left == right
                left = eq if op == "==" else not eq
        return left

    def parse_unary(self) -> Any:
        if self.peek() == ("OP", "!"):
            self.consume("!")
            val = self.parse_unary()
            return False if self._short_circuit else (not _gha_truthy(val))
        return self.parse_postfix()

    def parse_postfix(self) -> Any:
        val = self.parse_primary()
        while self.peek() == ("OP", "."):
            self.consume(".")
            _, attr = self.consume()
            if self._short_circuit:
                val = None
            elif isinstance(val, dict):
                val = val.get(attr)
            else:
                val = None
        return val

    def parse_primary(self) -> Any:
        tok = self.peek()
        if tok is None:
            raise ValueError("Unexpected end of expression")
        kind, text = tok
        if kind == "OP" and text == "(":
            self.consume("(")
            val = self.parse_or()
            self.consume(")")
            return val
        if kind == "STR":
            self.consume()
            return text[1:-1].replace("''", "'")
        if kind == "IDENT":
            self.consume()
            if self.peek() == ("OP", "("):
                self.consume("(")
                args: list[Any] = []
                if self.peek() != ("OP", ")"):
                    args.append(self.parse_or())
                    while self.peek() == ("OP", ","):
                        self.consume(",")
                        args.append(self.parse_or())
                self.consume(")")
                if self._short_circuit:
                    return None
                return self._call_fn(text, args)
            if self._short_circuit:
                return None
            if text == "true":
                return True
            if text == "false":
                return False
            if text == "null":
                return None
            if text == "needs":
                return self.needs
            raise ValueError(f"Unsupported identifier in expression: {text!r}")
        raise ValueError(f"Unexpected token in primary: {tok!r}")

    def _call_fn(self, name: str, args: list[Any]) -> Any:
        if name == "always":
            return True
        if name == "success":
            if self.workflow_cancelled:
                return False
            return all(
                self.needs.get(dep, {}).get("result") == "success"
                for dep in self.direct_needs
            )
        if name == "failure":
            return any(
                self.needs.get(dep, {}).get("result") == "failure"
                for dep in self.direct_needs
            )
        if name == "cancelled":
            return self.workflow_cancelled
        if name == "fromJSON":
            if len(args) != 1:
                raise ValueError("fromJSON expects 1 argument")
            return json.loads(_gha_stringify(args[0]))
        raise ValueError(f"Unsupported function in expression: {name!r}")


def _unwrap_expr(raw: Any) -> str:
    text = str(raw).strip()
    if text.startswith("${{") and text.endswith("}}"):
        return text[3:-2].strip()
    return text


def eval_job_if(
    job: dict[str, Any],
    needs_ctx: dict[str, dict[str, Any]],
    *,
    workflow_cancelled: bool = False,
) -> bool:
    """Evaluate whether GitHub Actions runs `job` given upstream `needs_ctx`."""
    raw_needs = job.get("needs", [])
    direct_needs = [raw_needs] if isinstance(raw_needs, str) else list(raw_needs)
    raw_if = job.get("if")
    if raw_if is None:
        expr = "success()"
    else:
        expr = _unwrap_expr(raw_if)
        if not STATUS_FN_RE.search(expr):
            expr = f"success() && ({expr})"
    parser = _GhaExprParser(
        _tokenize(expr),
        needs=needs_ctx,
        direct_needs=direct_needs,
        workflow_cancelled=workflow_cancelled,
    )
    return _gha_truthy(parser.parse())


def eval_env_value(raw: Any, needs_ctx: dict[str, dict[str, Any]]) -> str:
    """Resolve `${{ ... }}` expressions inside a step's `env:` mapping."""
    text = str(raw)

    def _replace(match: re.Match[str]) -> str:
        inner = match.group(1).strip()
        parser = _GhaExprParser(_tokenize(inner), needs=needs_ctx, direct_needs=list(needs_ctx))
        return _gha_stringify(parser.parse())

    return re.sub(r"\$\{\{(.*?)\}\}", _replace, text)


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


def _find_step_by_id(job: dict[str, Any], step_id: str) -> dict[str, Any]:
    for step in job.get("steps", []):
        if isinstance(step, dict) and step.get("id") == step_id:
            return step
    raise AssertionError(f"step with id={step_id!r} not found")


def _run_e2e_flag_step(
    workflow: dict[str, Any],
    *,
    all_flag: str,
    matched_json: str,
) -> tuple[int, dict[str, str], str]:
    """Execute the `paths` job's `e2e-flag` step with real GITHUB_OUTPUT."""
    paths_job = workflow["jobs"]["paths"]
    step = _find_step_by_id(paths_job, "e2e-flag")
    script = step["run"]
    with tempfile.NamedTemporaryFile(mode="w+", encoding="utf-8", delete=False) as out_fh:
        out_path = Path(out_fh.name)
    try:
        env = os.environ.copy()
        env["ALL"] = all_flag
        env["MATCHED"] = matched_json
        env["GITHUB_OUTPUT"] = str(out_path)
        proc = subprocess.run(
            ["bash", "--noprofile", "--norc", "-eo", "pipefail", "-c", script],
            env=env,
            capture_output=True,
            text=True,
            check=False,
        )
        outputs: dict[str, str] = {}
        for line in out_path.read_text(encoding="utf-8").splitlines():
            if "=" in line:
                k, _, v = line.partition("=")
                outputs[k] = v
        return proc.returncode, outputs, proc.stdout + proc.stderr
    finally:
        out_path.unlink(missing_ok=True)


def _evaluate_gate(
    workflow: dict[str, Any],
    needs_ctx: dict[str, dict[str, Any]],
    *,
    workflow_cancelled: bool = False,
) -> tuple[str, str]:
    """Evaluate the required `agent-e2e` job: returns (conclusion, combined_output).

    Matches GitHub branch protection semantics: if `agent-e2e` is skipped,
    conclusion is `'skipped'` (which branch protection treats as passed!).
    """
    gate_job = workflow["jobs"]["agent-e2e"]
    if not eval_job_if(gate_job, needs_ctx, workflow_cancelled=workflow_cancelled):
        return "skipped", ""

    steps = gate_job.get("steps", [])
    assert steps, "agent-e2e gate job must have at least one step"
    combined_logs: list[str] = []
    for step in steps:
        if "run" not in step:
            return "failure", f"unexpected non-run step in lightweight gate: {step!r}"
        env = os.environ.copy()
        for k, v in (step.get("env") or {}).items():
            env[k] = eval_env_value(v, needs_ctx)
        proc = subprocess.run(
            ["bash", "--noprofile", "--norc", "-eo", "pipefail", "-c", step["run"]],
            env=env,
            capture_output=True,
            text=True,
            check=False,
        )
        combined_logs.append(proc.stdout + proc.stderr)
        if proc.returncode != 0:
            return "failure", "".join(combined_logs)
    return "success", "".join(combined_logs)


class T1AgentE2eGateTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.workflow = load_workflow()
        cls.changed_paths = _load_changed_paths()

    def test_required_check_name_is_unique_and_lightweight_gate(self) -> None:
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

        gate = jobs["agent-e2e"]
        worker = jobs["agent-e2e-run"]
        self.assertEqual(gate.get("name", "agent-e2e"), "agent-e2e")
        self.assertEqual(worker.get("name", "agent-e2e-run"), "agent-e2e-run")
        self.assertEqual(_unwrap_expr(gate.get("if", "")), "always()")
        self.assertEqual(set(gate["needs"]), {"paths", "maven", "agent-e2e-run"})
        self.assertIn("timeout-minutes", gate)
        self.assertFalse(
            any("uses" in s and "actions/checkout" in str(s["uses"]) for s in gate.get("steps", [])),
            "lightweight agent-e2e gate must not run actions/checkout",
        )
        self.assertEqual(set(worker["needs"]), {"paths", "maven"})
        self.assertNotIn("always()", str(worker.get("if", "")))
        self.assertIn("e2e", jobs["paths"].get("outputs", {}))
        self.assertIn("agent-e2e", jobs["report"]["needs"])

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

    def test_case1_paths_failed_cancelled_or_malformed_fails_gate(self) -> None:
        # 1a: paths failed -> maven and worker skipped -> gate MUST run and FAIL (never skipped!).
        for paths_result in ("failure", "cancelled"):
            with self.subTest(paths_result=paths_result):
                paths_ctx = {"result": paths_result, "outputs": {"all": "", "matched": "", "e2e": ""}}
                maven_runs = eval_job_if(self.workflow["jobs"]["maven"], {"paths": paths_ctx})
                self.assertFalse(maven_runs)
                maven_ctx = {"result": "skipped", "outputs": {}}
                if "agent-e2e-run" in self.workflow["jobs"]:
                    worker_runs = eval_job_if(
                        self.workflow["jobs"]["agent-e2e-run"],
                        {"paths": paths_ctx, "maven": maven_ctx},
                    )
                    self.assertFalse(worker_runs)
                conclusion, log = _evaluate_gate(
                    self.workflow,
                    {
                        "paths": paths_ctx,
                        "maven": maven_ctx,
                        "agent-e2e-run": {"result": "skipped", "outputs": {}},
                    },
                    workflow_cancelled=(paths_result == "cancelled"),
                )
                self.assertEqual(conclusion, "failure", f"expected failure, got {conclusion}: {log}")

        # 1b: paths succeeded, but outputs.e2e is missing or malformed -> gate MUST FAIL.
        for bad_e2e in ("", "null", "True", "False", "1", "yes", "invalid"):
            with self.subTest(bad_e2e=bad_e2e):
                paths_ctx = {
                    "result": "success",
                    "outputs": {"all": "false", "matched": "{}", "e2e": bad_e2e},
                }
                maven_ctx = {"result": "skipped", "outputs": {}}
                if "agent-e2e-run" in self.workflow["jobs"]:
                    worker_runs = eval_job_if(
                        self.workflow["jobs"]["agent-e2e-run"],
                        {"paths": paths_ctx, "maven": maven_ctx},
                    )
                    self.assertFalse(worker_runs)
                conclusion, log = _evaluate_gate(
                    self.workflow,
                    {
                        "paths": paths_ctx,
                        "maven": maven_ctx,
                        "agent-e2e-run": {"result": "skipped", "outputs": {}},
                    },
                )
                self.assertEqual(conclusion, "failure", f"expected failure for e2e={bad_e2e!r}, got {conclusion}: {log}")

    def test_case2_unrelated_diff_and_lifecycle_only_skip_worker_and_pass_gate(self) -> None:
        # 2a: completely unrelated diff (e.g. docs/DEV.md): maven skipped, worker skipped, gate passes.
        paths_unrelated = {
            "result": "success",
            "outputs": {
                "all": "false",
                "matched": '{"e2e": false, "lifecycle": false, "pgupgrade": false}',
                "e2e": "false",
            },
        }
        self.assertFalse(eval_job_if(self.workflow["jobs"]["maven"], {"paths": paths_unrelated}))
        maven_skipped = {"result": "skipped", "outputs": {}}
        self.assertFalse(
            eval_job_if(
                self.workflow["jobs"]["agent-e2e-run"],
                {"paths": paths_unrelated, "maven": maven_skipped},
            )
        )
        conclusion, log = _evaluate_gate(
            self.workflow,
            {
                "paths": paths_unrelated,
                "maven": maven_skipped,
                "agent-e2e-run": {"result": "skipped", "outputs": {}},
            },
        )
        self.assertEqual(conclusion, "success", f"unrelated skip must pass gate: {log}")

        # 2b: lifecycle-only diff: maven MUST STILL BE SELECTED, worker skipped, gate passes!
        paths_lifecycle = {
            "result": "success",
            "outputs": {
                "all": "false",
                "matched": '{"e2e": false, "lifecycle": true, "pgupgrade": false}',
                "e2e": "false",
            },
        }
        self.assertTrue(
            eval_job_if(self.workflow["jobs"]["maven"], {"paths": paths_lifecycle}),
            "lifecycle-only diff must still select maven",
        )
        for maven_result in ("success", "failure", "cancelled"):
            with self.subTest(lifecycle_maven_result=maven_result):
                maven_ctx = {"result": maven_result, "outputs": {}}
                self.assertFalse(
                    eval_job_if(
                        self.workflow["jobs"]["agent-e2e-run"],
                        {"paths": paths_lifecycle, "maven": maven_ctx},
                    )
                )
                conclusion, log = _evaluate_gate(
                    self.workflow,
                    {
                        "paths": paths_lifecycle,
                        "maven": maven_ctx,
                        "agent-e2e-run": {"result": "skipped", "outputs": {}},
                    },
                )
                self.assertEqual(conclusion, "success", f"lifecycle-only e2e=false must pass gate: {log}")

        # 2c: e2e=false but worker unexpectedly ran/failed/cancelled -> gate fails closed.
        for bad_worker in ("failure", "cancelled", "success"):
            with self.subTest(unexpected_worker_result=bad_worker):
                conclusion, log = _evaluate_gate(
                    self.workflow,
                    {
                        "paths": paths_unrelated,
                        "maven": maven_skipped,
                        "agent-e2e-run": {"result": bad_worker, "outputs": {}},
                    },
                )
                self.assertEqual(conclusion, "failure", f"unexpected worker={bad_worker} must fail: {log}")

    def test_case3_e2e_selected_and_maven_plus_worker_succeeded_passes_gate(self) -> None:
        scenarios = [
            ("matched_e2e", "false", '{"e2e": true, "lifecycle": false, "pgupgrade": false}'),
            ("fail_closed_all", "true", '{"e2e": true, "lifecycle": true, "pgupgrade": true}'),
        ]
        for label, all_flag, matched_json in scenarios:
            with self.subTest(scenario=label):
                paths_ctx = {
                    "result": "success",
                    "outputs": {"all": all_flag, "matched": matched_json, "e2e": "true"},
                }
                self.assertTrue(eval_job_if(self.workflow["jobs"]["maven"], {"paths": paths_ctx}))
                maven_ok = {"result": "success", "outputs": {"key": "m2-key"}}
                self.assertTrue(
                    eval_job_if(
                        self.workflow["jobs"]["agent-e2e-run"],
                        {"paths": paths_ctx, "maven": maven_ok},
                    )
                )
                conclusion, log = _evaluate_gate(
                    self.workflow,
                    {
                        "paths": paths_ctx,
                        "maven": maven_ok,
                        "agent-e2e-run": {"result": "success", "outputs": {}},
                    },
                )
                self.assertEqual(conclusion, "success", f"{label} green path must pass gate: {log}")

    def test_case4_e2e_selected_and_maven_or_worker_not_success_fails_gate(self) -> None:
        paths_ctx = {
            "result": "success",
            "outputs": {
                "all": "false",
                "matched": '{"e2e": true, "lifecycle": false, "pgupgrade": false}',
                "e2e": "true",
            },
        }
        # 4a: maven failed / cancelled / skipped -> worker skipped -> gate MUST FAIL.
        for maven_result in ("failure", "cancelled", "skipped"):
            with self.subTest(maven_result=maven_result):
                maven_ctx = {"result": maven_result, "outputs": {}}
                worker_runs = eval_job_if(
                    self.workflow["jobs"]["agent-e2e-run"],
                    {"paths": paths_ctx, "maven": maven_ctx},
                )
                self.assertFalse(worker_runs)
                conclusion, log = _evaluate_gate(
                    self.workflow,
                    {
                        "paths": paths_ctx,
                        "maven": maven_ctx,
                        "agent-e2e-run": {"result": "skipped", "outputs": {}},
                    },
                )
                self.assertEqual(conclusion, "failure", f"maven={maven_result} must fail gate: {log}")

        # 4b: maven succeeded, worker failed / cancelled / skipped unexpectedly -> gate MUST FAIL.
        maven_ok = {"result": "success", "outputs": {"key": "m2-key"}}
        for worker_result in ("failure", "cancelled", "skipped"):
            with self.subTest(worker_result=worker_result):
                conclusion, log = _evaluate_gate(
                    self.workflow,
                    {
                        "paths": paths_ctx,
                        "maven": maven_ok,
                        "agent-e2e-run": {"result": worker_result, "outputs": {}},
                    },
                )
                self.assertEqual(conclusion, "failure", f"worker={worker_result} must fail gate: {log}")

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
            ("workflow_fail_closed", [".github/workflows/t1-e2e.yml"], "true", True, True),
            ("unknown_base_fail_closed", None, "true", True, True),
        ]
        for label, files, want_e2e, want_maven, want_worker in cases:
            with self.subTest(case=label):
                res = self.changed_paths.evaluate(files, filters, fail_closed)
                all_str = "true" if res["all"] else "false"
                matched_str = json.dumps(res["matched"])
                rc, flag_out, log = _run_e2e_flag_step(
                    self.workflow, all_flag=all_str, matched_json=matched_str
                )
                self.assertEqual(rc, 0, log)
                self.assertEqual(flag_out["e2e"], want_e2e)

                paths_ctx = {
                    "result": "success",
                    "outputs": {"all": all_str, "matched": matched_str, "e2e": flag_out["e2e"]},
                }
                maven_runs = eval_job_if(self.workflow["jobs"]["maven"], {"paths": paths_ctx})
                self.assertEqual(maven_runs, want_maven)
                maven_ctx = {"result": "success" if maven_runs else "skipped", "outputs": {}}
                worker_runs = eval_job_if(
                    self.workflow["jobs"]["agent-e2e-run"],
                    {"paths": paths_ctx, "maven": maven_ctx},
                )
                self.assertEqual(worker_runs, want_worker)
                worker_ctx = {"result": "success" if worker_runs else "skipped", "outputs": {}}
                conclusion, gate_log = _evaluate_gate(
                    self.workflow,
                    {"paths": paths_ctx, "maven": maven_ctx, "agent-e2e-run": worker_ctx},
                )
                self.assertEqual(conclusion, "success", gate_log)


if __name__ == "__main__":
    unittest.main()
