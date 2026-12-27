#!/usr/bin/env python3
"""Unit tests for scripts/docs-check.py."""

from __future__ import annotations

import contextlib
import importlib.util
import io
import tempfile
import unittest
from pathlib import Path
from unittest import mock

SCRIPT_PATH = Path(__file__).resolve().parent / "docs-check.py"


def load_module():
    spec = importlib.util.spec_from_file_location("docs_check", SCRIPT_PATH)
    assert spec is not None and spec.loader is not None
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


dc = load_module()


class DocsCheckUnitTests(unittest.TestCase):
    def test_github_slug_rules(self) -> None:
        self.assertEqual(dc.github_slug("Build and test"), "build-and-test")
        self.assertEqual(dc.github_slug("Build & verify"), "build--verify")
        self.assertEqual(
            dc.github_slug("The agent ↔ server contract is additive-only"),
            "the-agent--server-contract-is-additive-only",
        )
        self.assertEqual(dc.github_slug("Keep `foo_bar` intact"), "keep-foo_bar-intact")
        self.assertEqual(
            dc.github_slug('<a id="custom-id"></a>Architecture patterns'),
            "architecture-patterns",
        )
        self.assertEqual(dc.github_slug("What's new &amp; changed"), "whats-new--changed")

    def test_extract_anchors_duplicates_and_html_ids(self) -> None:
        md = (
            "# Title\n\n"
            "## <a id=\"legacy-id\"></a>Section One\n\n"
            "```markdown\n"
            "## Not a heading\n"
            "```\n\n"
            "## Setup\n\n"
            "## Setup\n"
        )
        anchors = dc.extract_anchors(md)
        self.assertIn("title", anchors)
        self.assertIn("legacy-id", anchors)
        self.assertIn("section-one", anchors)
        self.assertIn("setup", anchors)
        self.assertIn("setup-1", anchors)
        self.assertNotIn("not-a-heading", anchors)

    def test_doc_links_valid_and_broken(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "docs").mkdir()
            (root / "docs" / "GUIDE.md").write_text(
                "# Guide\n\n## <a id=\"custom\"></a>Run book\n", encoding="utf-8"
            )
            (root / "README.md").write_text(
                "# Home\n\n"
                "[Guide](docs/GUIDE.md#run-book)\n"
                "[Custom](docs/GUIDE.md#custom)\n"
                "[Self](#home)\n"
                "[Dir](docs/)\n"
                "[External](https://example.com/missing)\n"
                "[Placeholder](…)\n"
                "`[Ignored](missing.md#nope)`\n"
                "<!-- [Commented](missing.md) -->\n",
                encoding="utf-8",
            )
            docs = [root / "README.md", root / "docs" / "GUIDE.md"]
            self.assertEqual(dc.check_doc_links(root, docs), [])

            (root / "README.md").write_text(
                "# Home\n\n"
                "[Missing file](docs/NOPE.md)\n"
                "[Missing anchor](docs/GUIDE.md#does-not-exist)\n"
                "[Missing self](#ghost)\n"
                "[Escape](../outside.md)\n",
                encoding="utf-8",
            )
            errors = dc.check_doc_links(root, docs)
            self.assertEqual(len(errors), 4)
            self.assertTrue(any("docs/NOPE.md" in e for e in errors))
            self.assertTrue(any("#does-not-exist" in e for e in errors))
            self.assertTrue(any("#ghost" in e for e in errors))
            self.assertTrue(any("escapes repo root" in e for e in errors))

    def test_inline_checkboxes(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            pr_tpl = root / ".github" / "pull_request_template.md"
            pr_tpl.parent.mkdir(parents=True)
            pr_tpl.write_text(
                "- [ ] Bug fix\n"
                "- [ ] Feature\n"
                "- [x] Done\n"
                "Inline code `- [ ] A; [ ] B` is fine.\n"
                "```md\n- [ ] A; [ ] B\n```\n",
                encoding="utf-8",
            )
            self.assertEqual(dc.check_inline_checkboxes(root, [pr_tpl]), [])

            pr_tpl.write_text(
                "- [ ] Bug fix; [ ] Feature; [ ] Docs\n"
                "Status: [ ] pending\n",
                encoding="utf-8",
            )
            errors = dc.check_inline_checkboxes(root, [pr_tpl])
            self.assertEqual(len(errors), 2)
            self.assertTrue(any("pull_request_template.md:1:" in e for e in errors))
            self.assertTrue(any("pull_request_template.md:2:" in e for e in errors))

    def test_mvn_server_without_am(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            contrib = root / "CONTRIBUTING.md"
            contrib.write_text(
                "| Server | `mvn -pl common test` · `mvn -pl server -am test` |\n"
                "```bash\n"
                "mvn -B -pl server --also-make test\n"
                "mvn -pl server -am package -DskipTests\n"
                "```\n",
                encoding="utf-8",
            )
            self.assertEqual(dc.check_mvn_server_without_am(root, [contrib]), [])

            contrib.write_text(
                "| Server | `mvn -pl common test` · `mvn -pl server test` |\n"
                "```bash\n"
                "mvn -B -pl server package\n"
                "mvn --projects=server test\n"
                "```\n",
                encoding="utf-8",
            )
            errors = dc.check_mvn_server_without_am(root, [contrib])
            self.assertEqual(len(errors), 3)
            self.assertTrue(any("CONTRIBUTING.md:1:" in e for e in errors))
            self.assertTrue(any("CONTRIBUTING.md:3:" in e for e in errors))
            self.assertTrue(any("CONTRIBUTING.md:4:" in e for e in errors))

    def test_coderabbit_globs_and_brace_branches(self) -> None:
        tracked = [
            "common/src/main/java/A.java",
            "server/src/main/java/B.java",
            "plugins/audit/src/main/java/C.java",
            "plugins/devicelog/core/src/main/java/D.java",
            "docs/readme/hero.svg",
            "foo",
        ]
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            cfg = root / ".coderabbit.yaml"
            cfg.write_text(
                "reviews:\n"
                "  path_filters:\n"
                "    - '!docs/readme/**'\n"
                "  path_instructions:\n"
                "    - path: '{common,server,plugins/**}/src/main/java/**'\n"
                "      instructions: keep checks in filters\n",
                encoding="utf-8",
            )
            self.assertEqual(dc.check_coderabbit_globs(root, tracked, cfg), [])

            # Broken `plugins` branch inside brace group (like #580) + dead filter + `foo/**` vs file `foo`.
            cfg.write_text(
                "reviews:\n"
                "  path_filters:\n"
                "    - '!web/src/i18n/pseudo/**'\n"
                "    - '!foo/**'\n"
                "  path_instructions:\n"
                "    - path: '{common,server,plugins}/src/main/java/**'\n"
                "      instructions: broken plugins branch\n",
                encoding="utf-8",
            )
            errors = dc.check_coderabbit_globs(root, tracked, cfg)
            self.assertEqual(len(errors), 3)
            self.assertTrue(any("web/src/i18n/pseudo/**" in e for e in errors))
            self.assertTrue(any("foo/**" in e for e in errors))
            self.assertTrue(any("plugins/src/main/java/**" in e for e in errors))

            # Invalid YAML reports cleanly instead of raising.
            cfg.write_text("reviews:\n  path_filters: [unterminated\n", encoding="utf-8")
            yaml_errors = dc.check_coderabbit_globs(root, tracked, cfg)
            self.assertEqual(len(yaml_errors), 1)
            self.assertIn("invalid YAML", yaml_errors[0])

    def test_coderabbit_globs_stdlib_fallback_without_pyyaml(self) -> None:
        tracked = [
            "common/src/main/java/A.java",
            "server/src/main/java/B.java",
            "plugins/audit/src/main/java/C.java",
            "docs/readme/hero.svg",
        ]
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            cfg = root / ".coderabbit.yaml"
            cfg.write_text(
                "reviews:\n"
                "  path_filters:\n"
                "    - '!docs/readme/**' # ignore generated svgs\n"
                "  path_instructions:\n"
                "    - path: '{common,server,plugins/**}/src/main/java/**'\n"
                "      instructions: >-\n"
                "        path: 'not/a/real/glob/**'\n"
                "        keep checks in filters\n",
                encoding="utf-8",
            )
            with mock.patch.object(dc, "yaml", None):
                self.assertEqual(dc.check_coderabbit_globs(root, tracked, cfg), [])

                cfg.write_text(
                    "reviews:\n"
                    "  path_filters:\n"
                    "    - '!missing/**'\n"
                    "  path_instructions:\n"
                    "    - path: '{common,plugins}/src/main/java/**'\n"
                    "      instructions: broken\n",
                    encoding="utf-8",
                )
                errors = dc.check_coderabbit_globs(root, tracked, cfg)
                self.assertEqual(len(errors), 2)
                self.assertTrue(any("missing/**" in e for e in errors))
                self.assertTrue(any("plugins/src/main/java/**" in e for e in errors))

                cfg.write_text("reviews:\n  path_filters: [unterminated\n", encoding="utf-8")
                yaml_errors = dc.check_coderabbit_globs(root, tracked, cfg)
                self.assertEqual(len(yaml_errors), 1)
                self.assertIn("invalid YAML", yaml_errors[0])

                # `- instructions: >-` preceding `path:` must not swallow sibling `path:`.
                cfg.write_text(
                    "reviews:\n"
                    "  path_instructions:\n"
                    "    - instructions: >-\n"
                    "        path: 'ignored/inside/block/**'\n"
                    "        keep checks in filters\n"
                    "      path: 'broken/glob/**'\n",
                    encoding="utf-8",
                )
                reordered_errors = dc.check_coderabbit_globs(root, tracked, cfg)
                self.assertEqual(len(reordered_errors), 1)
                self.assertIn("broken/glob/**", reordered_errors[0])

                # Non-empty inline flow path_instructions fails closed instead of silently skipping;
                # empty `[]` passes cleanly.
                cfg.write_text(
                    "reviews:\n  path_instructions: [{path: 'broken/**'}]\n",
                    encoding="utf-8",
                )
                flow_errors = dc.check_coderabbit_globs(root, tracked, cfg)
                self.assertEqual(len(flow_errors), 1)
                self.assertIn("invalid YAML", flow_errors[0])

                cfg.write_text("reviews:\n  path_instructions: []\n", encoding="utf-8")
                self.assertEqual(dc.check_coderabbit_globs(root, tracked, cfg), [])

        # Fallback parses the real repo .coderabbit.yaml identically to PyYAML.
        repo_root = Path(__file__).resolve().parent.parent
        repo_cfg = repo_root / ".coderabbit.yaml"
        if repo_cfg.is_file():
            raw_cfg = repo_cfg.read_text(encoding="utf-8")
            with mock.patch.object(dc, "yaml", None):
                self.assertEqual(dc.check_coderabbit_globs(repo_root, dc.list_tracked_files(repo_root)), [])
            if dc.yaml is not None:
                parsed = dc.yaml.safe_load(raw_cfg)
                reviews = parsed["reviews"]
                expected = [("reviews.path_filters", p.strip()) for p in reviews.get("path_filters") or []]
                expected.extend(
                    ("reviews.path_instructions", e["path"].strip())
                    for e in reviews.get("path_instructions") or []
                )
                self.assertEqual(dc._parse_coderabbit_patterns_stdlib(raw_cfg), expected)

    def test_main_exit_codes(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "README.md").write_text("# Hello\n\nSee [Hello](#hello).\n", encoding="utf-8")
            (root / ".coderabbit.yaml").write_text(
                "reviews:\n"
                "  path_instructions:\n"
                "    - path: 'README.md'\n"
                "      instructions: ok\n",
                encoding="utf-8",
            )
            with contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(dc.main(["--root", str(root)]), 0)

            (root / "README.md").write_text("# Hello\n\nSee [Missing](#nope).\n", encoding="utf-8")
            with contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(dc.main(["--root", str(root)]), 1)


if __name__ == "__main__":
    unittest.main()
