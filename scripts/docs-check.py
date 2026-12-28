#!/usr/bin/env python3
"""Static checks for MDMesh documentation and .coderabbit.yaml globs.

Checks:
  1. Relative file links and #heading anchors in tracked Markdown docs
     (README.md, CONTRIBUTING.md, AGENTS.md, STRUCTURE.md, docs/**/*.md, plus
     other top-level guides and .github/**/*.md).
  2. Inline Markdown task checkboxes (e.g. `- [ ] A; [ ] B` on one line or a
     mid-line `[ ]` outside a task list item).
  3. `mvn -pl server test` (or compile/package/verify) without `-am` / `--also-make`
     in docs and guides.
  4. Every glob (and every `{a,b}` brace branch) in `.coderabbit.yaml`
     (`reviews.path_filters` and `reviews.path_instructions[].path`) matches at
     least one tracked file in the repository.

Usage:
  python3 scripts/docs-check.py [--root PATH]
"""

from __future__ import annotations

import argparse
import html
import os
import re
import subprocess
import sys
from pathlib import Path
from urllib.parse import unquote

try:
    import yaml  # type: ignore[import-untyped]
except ModuleNotFoundError:
    yaml = None  # pragma: no cover - stdlib fallback tested explicitly

# Top-level Markdown docs checked alongside docs/**/*.md and .github/**/*.md.
TOP_LEVEL_DOCS = (
    "README.md",
    "CONTRIBUTING.md",
    "AGENTS.md",
    "STRUCTURE.md",
    "ROADMAP.md",
    "RELEASING.md",
    "SUPPORT.md",
    "SECURITY.md",
    "DEPLOY.md",
    "CODE_OF_CONDUCT.md",
)

EXTERNAL_SCHEMES = (
    "http://",
    "https://",
    "mailto:",
    "tel:",
    "data:",
    "javascript:",
    "//",
)

FENCE_RE = re.compile(r"^ {0,3}(`{3,}|~{3,})")
ATX_HEADING_RE = re.compile(r"^ {0,3}#{1,6}[ \t]+(.+?)(?:[ \t]+#+[ \t]*)?$")
SETEXT_UNDERLINE_RE = re.compile(r"^ {0,3}(=+|-+)[ \t]*$")
HTML_ANCHOR_RE = re.compile(
    r"""<(?:a|h[1-6])\b[^>]*\b(?:id|name)\s*=\s*(?:"([^"]+)"|'([^']+)')""",
    re.IGNORECASE,
)
HTML_TAG_RE = re.compile(r"<[^>]+>")
MD_IMAGE_RE = re.compile(r"!\[([^\]]*)\]\([^)]*\)")
MD_INLINE_LINK_TEXT_RE = re.compile(r"\[([^\]]+)\]\([^)]*\)")
MD_REF_LINK_TEXT_RE = re.compile(r"\[([^\]]+)\]\[[^\]]*\]")

# Inline links: [label](target) or ![alt](target), handling <target> or 1-level nested parens.
INLINE_LINK_RE = re.compile(
    r"!?\[(?:[^\[\]\\]|\\.|\[[^\]]*\])*\]\(\s*"
    r"(?:<([^>\n]+)>|([^\s()]+(?:\([^\s()]*\)[^\s()]*)*))"
    r"(?:\s+(?:\"[^\"]*\"|'[^']*'|\([^)]*\)))?\s*\)"
)
REF_DEF_RE = re.compile(r"^ {0,3}\[[^\]]+\]:[ \t]*<?([^>\s]+)>?")

# Task-list checkbox markers. `[ ]` has a space so it cannot be a normal ref link;
# `[x]`/`[X]` is only treated as a checkbox when not immediately followed by `(`, `[`, or `:`.
CHECKBOX_MARKER_RE = re.compile(r"\[ \]|\[[xX]\](?![(\[:])")
TASK_ITEM_START_RE = re.compile(r"^[ \t]*(?:[-*+]|\d+\.)[ \t]+(\[[ xX]\])(?:[ \t]|$)")

# Maven command targeting `server` with a lifecycle phase, missing `-am`/`--also-make`.
MVN_SEGMENT_SPLIT_RE = re.compile(r"(?:&&|\|\||[;|·`\n])")
MVN_CMD_RE = re.compile(r"\bmvn\b[^\n]*")
MVN_PL_SERVER_RE = re.compile(
    r"(?:^|\s)(?:-pl|--projects)(?:\s+|=)server(?=\s|$)"
)
MVN_PHASE_RE = re.compile(r"(?:^|\s)(?:test|test-compile|compile|package|verify)(?=\s|$)")
MVN_AM_RE = re.compile(r"(?:^|\s)(?:-am|--also-make)(?=\s|$)")


def list_tracked_files(root: Path) -> list[str]:
    """Return POSIX-relative tracked files via git ls-files, falling back to a tree walk."""
    try:
        proc = subprocess.run(
            ["git", "-C", str(root), "ls-files"],
            check=True,
            capture_output=True,
            text=True,
        )
        return [line for line in proc.stdout.splitlines() if line]
    except (subprocess.CalledProcessError, FileNotFoundError):
        files: list[str] = []
        for dirpath, dirnames, filenames in os.walk(root):
            dirnames[:] = [d for d in dirnames if d != ".git"]
            for name in filenames:
                rel = (Path(dirpath) / name).relative_to(root).as_posix()
                files.append(rel)
        return sorted(files)


def collect_doc_files(root: Path, tracked_files: list[str]) -> list[Path]:
    """Collect tracked Markdown docs covered by the documentation checks."""
    top_set = set(TOP_LEVEL_DOCS)
    selected: list[Path] = []
    for rel in tracked_files:
        if not rel.endswith(".md"):
            continue
        if (
            rel in top_set
            or rel.startswith("docs/")
            or rel.startswith(".github/")
        ):
            full = root / rel
            if full.is_file():
                selected.append(full)
    return sorted(selected)


def _blank_preserving_newlines(match: re.Match[str]) -> str:
    return "".join("\n" if ch == "\n" else " " for ch in match.group(0))


def strip_html_comments(text: str) -> str:
    """Replace HTML comments with spaces/newlines to keep line numbers intact."""
    return re.sub(r"<!--.*?-->", _blank_preserving_newlines, text, flags=re.DOTALL)


def strip_fenced_code(text: str) -> str:
    """Replace fenced code blocks with empty lines to keep line numbers intact."""
    out: list[str] = []
    fence_char: str | None = None
    fence_len = 0
    for line in text.splitlines():
        m = FENCE_RE.match(line)
        if fence_char is None:
            if m:
                fence_char = m.group(1)[0]
                fence_len = len(m.group(1))
                out.append("")
            else:
                out.append(line)
        else:
            stripped = line.lstrip(" ")
            if (
                len(line) - len(stripped) <= 3
                and stripped.startswith(fence_char * fence_len)
                and stripped.rstrip(" \t") == fence_char * len(stripped.rstrip(" \t"))
            ):
                fence_char = None
                fence_len = 0
            out.append("")
    return "\n".join(out)


def strip_inline_code(line: str) -> str:
    """Replace Markdown inline code spans on a single line with spaces."""
    chars = list(line)
    i = 0
    n = len(chars)
    while i < n:
        if chars[i] != "`":
            i += 1
            continue
        j = i
        while j < n and chars[j] == "`":
            j += 1
        tick_len = j - i
        delim = "`" * tick_len
        end = line.find(delim, j)
        while end != -1:
            # Ensure closing run is exact length (not part of a longer run).
            before_ok = end == j or line[end - 1] != "`"
            after_ok = end + tick_len == n or line[end + tick_len] != "`"
            if before_ok and after_ok:
                break
            end = line.find(delim, end + 1)
        if end != -1:
            for k in range(i, end + tick_len):
                chars[k] = " "
            i = end + tick_len
        else:
            i = j
    return "".join(chars)


def github_slug(heading_text: str) -> str:
    """Compute GitHub's heading anchor slug (matching github-slugger)."""
    s = html.unescape(HTML_TAG_RE.sub("", heading_text))
    s = MD_IMAGE_RE.sub(r"\1", s)
    s = MD_INLINE_LINK_TEXT_RE.sub(r"\1", s)
    s = MD_REF_LINK_TEXT_RE.sub(r"\1", s)
    # Strip backticks and Markdown emphasis markers while keeping identifier underscores.
    s = s.replace("`", "").replace("~~", "")
    s = re.sub(r"\*+", "", s)
    s = re.sub(r"(?<!\w)__(.+?)__(?!\w)", r"\1", s)
    s = re.sub(r"(?<!\w)_(.+?)_(?!\w)", r"\1", s)
    s = s.strip().lower()
    out: list[str] = []
    for ch in s:
        if ch.isalnum() or ch == "_":
            out.append(ch)
        elif ch in (" ", "\t", "\u00a0", "-"):
            out.append("-")
    return "".join(out)


def extract_anchors(markdown_text: str) -> set[str]:
    """Extract all valid #anchor targets from a Markdown document."""
    cleaned = strip_fenced_code(strip_html_comments(markdown_text))
    anchors: set[str] = set()
    slug_counts: dict[str, int] = {}

    def register_heading(raw_heading: str) -> None:
        base = github_slug(raw_heading)
        if not base:
            return
        count = slug_counts.get(base, 0)
        slug_counts[base] = count + 1
        anchors.add(base if count == 0 else f"{base}-{count}")

    lines = cleaned.splitlines()
    for idx, line in enumerate(lines):
        for m in HTML_ANCHOR_RE.finditer(line):
            aid = (m.group(1) or m.group(2) or "").strip()
            if aid:
                anchors.add(aid.lower())
        atx = ATX_HEADING_RE.match(line)
        if atx:
            register_heading(atx.group(1))
            continue
        if (
            idx > 0
            and SETEXT_UNDERLINE_RE.match(line)
            and lines[idx - 1].strip()
            and not ATX_HEADING_RE.match(lines[idx - 1])
            and not lines[idx - 1].lstrip().startswith(("-", "*", "+", ">", "|"))
        ):
            register_heading(lines[idx - 1])
    return anchors


def extract_links(markdown_text: str) -> list[tuple[int, str]]:
    """Extract (1-based line_number, raw_target) for relative Markdown links."""
    cleaned = strip_fenced_code(strip_html_comments(markdown_text))
    results: list[tuple[int, str]] = []
    for lineno, raw_line in enumerate(cleaned.splitlines(), 1):
        line = strip_inline_code(raw_line)
        ref = REF_DEF_RE.match(line)
        if ref:
            target = ref.group(1).strip()
            if target and not target.lower().startswith(EXTERNAL_SCHEMES):
                results.append((lineno, target))
            continue
        for m in INLINE_LINK_RE.finditer(line):
            target = (m.group(1) or m.group(2) or "").strip()
            if not target or target in ("…", "...") or target.lower().startswith(EXTERNAL_SCHEMES):
                continue
            results.append((lineno, target))
    return results


def check_doc_links(root: Path, doc_paths: list[Path]) -> list[str]:
    """Verify relative file links and #heading anchors in doc_paths."""
    errors: list[str] = []
    anchor_cache: dict[Path, set[str]] = {}
    resolved_root = root.resolve()

    def get_anchors(md_path: Path) -> set[str]:
        if md_path not in anchor_cache:
            anchor_cache[md_path] = extract_anchors(
                md_path.read_text(encoding="utf-8", errors="replace")
            )
        return anchor_cache[md_path]

    for doc in doc_paths:
        rel_doc = doc.relative_to(root).as_posix()
        text = doc.read_text(encoding="utf-8", errors="replace")
        for lineno, raw_target in extract_links(text):
            path_part, sep, frag = raw_target.partition("#")
            path_part = unquote(path_part.split("?", 1)[0])
            frag = unquote(frag)

            if not path_part:
                target_path = doc
            else:
                if path_part.startswith("/"):
                    candidate = (root / path_part.lstrip("/")).resolve()
                else:
                    candidate = (doc.parent / path_part).resolve()
                try:
                    candidate.relative_to(resolved_root)
                except ValueError:
                    errors.append(
                        f"{rel_doc}:{lineno}: relative link escapes repo root: {raw_target}"
                    )
                    continue
                if not candidate.exists():
                    errors.append(
                        f"{rel_doc}:{lineno}: broken relative link: {raw_target}"
                    )
                    continue
                target_path = candidate

            if sep and frag:
                anchor_file: Path | None = None
                if target_path.is_dir():
                    readme = target_path / "README.md"
                    if readme.is_file():
                        anchor_file = readme
                elif target_path.suffix.lower() == ".md":
                    anchor_file = target_path

                if anchor_file is not None:
                    valid_anchors = get_anchors(anchor_file)
                    if frag.lower() not in valid_anchors:
                        rel_target = anchor_file.relative_to(resolved_root).as_posix()
                        errors.append(
                            f"{rel_doc}:{lineno}: broken heading anchor #{frag} in {rel_target}"
                        )
    return errors


def check_inline_checkboxes(root: Path, doc_paths: list[Path]) -> list[str]:
    """Reject inline Markdown task checkboxes (e.g. `- [ ] A; [ ] B` on one line)."""
    errors: list[str] = []
    for doc in doc_paths:
        rel_doc = doc.relative_to(root).as_posix()
        text = doc.read_text(encoding="utf-8", errors="replace")
        cleaned = strip_fenced_code(strip_html_comments(text))
        for lineno, raw_line in enumerate(cleaned.splitlines(), 1):
            line = strip_inline_code(raw_line)
            matches = list(CHECKBOX_MARKER_RE.finditer(line))
            if not matches:
                continue
            if len(matches) > 1:
                errors.append(
                    f"{rel_doc}:{lineno}: inline Markdown task checkboxes on one line "
                    "(put each `- [ ]` item on its own line)"
                )
                continue
            # Single checkbox marker: `[ ]` must be at the start of a Markdown list item.
            if matches[0].group(0) == "[ ]" and not TASK_ITEM_START_RE.match(line):
                errors.append(
                    f"{rel_doc}:{lineno}: inline `[ ]` checkbox outside a task-list item "
                    "(use `- [ ] ...` at the start of a line)"
                )
    return errors


def check_mvn_server_without_am(root: Path, doc_paths: list[Path]) -> list[str]:
    """Flag `mvn -pl server test` (or compile/package/verify) without `-am` in docs."""
    errors: list[str] = []
    for doc in doc_paths:
        rel_doc = doc.relative_to(root).as_posix()
        text = strip_html_comments(doc.read_text(encoding="utf-8", errors="replace"))
        for lineno, line in enumerate(text.splitlines(), 1):
            if "mvn" not in line:
                continue
            for segment in MVN_SEGMENT_SPLIT_RE.split(line):
                cmd_match = MVN_CMD_RE.search(segment)
                if not cmd_match:
                    continue
                cmd = cmd_match.group(0)
                if (
                    MVN_PL_SERVER_RE.search(cmd)
                    and MVN_PHASE_RE.search(cmd)
                    and not MVN_AM_RE.search(cmd)
                ):
                    errors.append(
                        f"{rel_doc}:{lineno}: `{cmd.strip()}` targets `server` without `-am` "
                        "(fails on a fresh clone; add `-am`)"
                    )
    return errors


def expand_braces(pattern: str) -> list[str]:
    """Expand bash/minimatch `{a,b,c}` brace groups into individual glob patterns."""
    # Find the first top-level `{...}` group.
    depth = 0
    start = -1
    parts: list[str] = []
    part_start = -1
    for i, ch in enumerate(pattern):
        if ch == "{":
            if depth == 0:
                start = i
                part_start = i + 1
            depth += 1
        elif ch == ",":
            if depth == 1:
                parts.append(pattern[part_start:i])
                part_start = i + 1
        elif ch == "}":
            if depth > 0:
                depth -= 1
                if depth == 0:
                    parts.append(pattern[part_start:i])
                    prefix = pattern[:start]
                    suffix = pattern[i + 1 :]
                    expanded: list[str] = []
                    for part in parts:
                        expanded.extend(expand_braces(prefix + part + suffix))
                    return expanded
    return [pattern]


def glob_to_regex(glob: str) -> re.Pattern[str]:
    """Translate a POSIX/minimatch glob (without braces) into a fullmatch regex."""
    out: list[str] = []
    i = 0
    n = len(glob)
    while i < n:
        if glob.startswith("**/", i):
            out.append("(?:.*/)?")
            i += 3
            continue
        if glob.startswith("/**", i) and i + 3 == n:
            out.append("/.*")
            i += 3
            continue
        if glob.startswith("**", i):
            out.append(".*")
            i += 2
            continue
        ch = glob[i]
        if ch == "*":
            out.append("[^/]*")
        elif ch == "?":
            out.append("[^/]")
        elif ch == "[":
            end = glob.find("]", i + 1)
            if end == -1:
                out.append(re.escape(ch))
            else:
                body = glob[i + 1 : end]
                if body.startswith("!"):
                    body = "^" + body[1:]
                out.append(f"[{body}]")
                i = end + 1
                continue
        else:
            out.append(re.escape(ch))
        i += 1
    return re.compile("^" + "".join(out) + "$")


_BLOCK_SCALAR_RE = re.compile(r"(?:^-\s+|:\s*)[|>][+-]?\d*(?:\s+#.*)?$")


def _block_scalar_indent(indent: int, stripped: str) -> int:
    """Return the parent indentation threshold for a block scalar header line.

    For a sequence-item mapping key like `- instructions: >-`, sibling keys sit at the
    mapping key column (`indent + len(stripped) - len(stripped.lstrip("- "))`), so content
    must be indented strictly past that column. For bare `- |` or `key: |`, use `indent`.
    """
    if re.match(r"^-\s+[^|>\s]", stripped):
        return indent + len(stripped) - len(stripped.lstrip("- "))
    return indent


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
        else:  # single-quoted; '' escapes a literal single quote
            if ch == "'" and i + 1 < len(raw) and raw[i + 1] == "'":
                i += 1
            elif ch == "'":
                quote = None
        i += 1
    return raw.rstrip()


def _unquote_yaml_scalar(raw: str) -> str:
    """Unquote a single-line YAML scalar (plain, single-quoted, or double-quoted)."""
    val = _strip_yaml_comment(raw).strip()
    if not val:
        return ""
    if len(val) >= 2 and val[0] == "'" and val[-1] == "'":
        return val[1:-1].replace("''", "'")
    if len(val) >= 2 and val[0] == '"' and val[-1] == '"':
        inner = val[1:-1]
        return re.sub(r'\\(["\\])', r"\1", inner)
    if val[0] in ("'", '"'):
        raise ValueError(f"unterminated quoted scalar: {val}")
    return val


def _parse_yaml_flow_list(raw: str) -> list[str]:
    """Parse a single-line YAML flow list like `['a', 'b']`."""
    cleaned = _strip_yaml_comment(raw).strip()
    if not cleaned.endswith("]"):
        raise ValueError(f"unterminated flow sequence: {cleaned}")
    inner = cleaned[1:-1].strip()
    if not inner:
        return []
    items: list[str] = []
    buf: list[str] = []
    quote: str | None = None
    i = 0
    while i < len(inner):
        ch = inner[i]
        if quote is None:
            if ch in ("'", '"'):
                quote = ch
                buf.append(ch)
            elif ch == ",":
                item = _unquote_yaml_scalar("".join(buf))
                if item:
                    items.append(item)
                buf = []
            else:
                buf.append(ch)
        else:
            buf.append(ch)
            if quote == '"' and ch == "\\" and i + 1 < len(inner):
                i += 1
                buf.append(inner[i])
            elif ch == quote:
                if quote == "'" and i + 1 < len(inner) and inner[i + 1] == "'":
                    i += 1
                    buf.append(inner[i])
                else:
                    quote = None
        i += 1
    if quote is not None:
        raise ValueError(f"unterminated quote in flow sequence: {cleaned}")
    last = _unquote_yaml_scalar("".join(buf))
    if last:
        items.append(last)
    return items


def _parse_coderabbit_patterns_stdlib(text: str) -> list[tuple[str, str]]:
    """Stdlib fallback extracting reviews.path_filters and reviews.path_instructions[].path."""
    patterns: list[tuple[str, str]] = []
    in_reviews = False
    reviews_indent = 0
    section: str | None = None
    section_indent = 0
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

        if not in_reviews:
            if indent == 0 and re.match(r"^reviews\s*:(?:\s+#.*|\s*)$", stripped):
                in_reviews = True
                reviews_indent = indent
            continue

        if indent <= reviews_indent:
            in_reviews = False
            section = None
            continue

        if section is not None and indent <= section_indent and not stripped.startswith("-"):
            section = None

        if section is None:
            m = re.match(r"^(path_filters|path_instructions)\s*:(.*)$", stripped)
            if m:
                sec_name = m.group(1)
                rest = _strip_yaml_comment(m.group(2)).strip()
                if rest.startswith("["):
                    items = _parse_yaml_flow_list(rest)
                    if sec_name == "path_filters":
                        for item in items:
                            patterns.append(("reviews.path_filters", item))
                    elif items:
                        raise ValueError(
                            "inline flow path_instructions is not supported by the stdlib fallback; "
                            "install PyYAML or use block sequence syntax"
                        )
                elif rest:
                    # Non-empty unexpected inline scalar/mapping under a list section
                    pass
                else:
                    section = sec_name
                    section_indent = indent
            elif _BLOCK_SCALAR_RE.search(stripped):
                block_indent = _block_scalar_indent(indent, stripped)
            continue

        if section == "path_filters":
            m_item = re.match(r"^-\s+(.*)$", stripped)
            if m_item:
                val = _unquote_yaml_scalar(m_item.group(1))
                if val:
                    patterns.append(("reviews.path_filters", val))
        elif section == "path_instructions":
            m_path = re.match(r"^(?:-\s+)?path\s*:\s*(.*)$", stripped)
            if m_path:
                val = _unquote_yaml_scalar(m_path.group(1))
                if val:
                    patterns.append(("reviews.path_instructions", val))
            elif _BLOCK_SCALAR_RE.search(stripped):
                block_indent = _block_scalar_indent(indent, stripped)

    return patterns


def check_coderabbit_globs(
    root: Path,
    tracked_files: list[str],
    config_path: Path | None = None,
) -> list[str]:
    """Validate `.coderabbit.yaml` globs against tracked repository files."""
    cfg_file = config_path or (root / ".coderabbit.yaml")
    if not cfg_file.is_file():
        return []
    rel_cfg = (
        cfg_file.relative_to(root).as_posix()
        if cfg_file.is_relative_to(root)
        else str(cfg_file)
    )
    raw_text = cfg_file.read_text(encoding="utf-8")
    patterns: list[tuple[str, str]] = []
    if yaml is not None:
        try:
            data = yaml.safe_load(raw_text)
        except yaml.YAMLError as exc:
            return [f"{rel_cfg}: invalid YAML: {exc}"]
        if not isinstance(data, dict):
            return []

        reviews = data.get("reviews")
        if not isinstance(reviews, dict):
            return []

        path_filters = reviews.get("path_filters") or []
        if isinstance(path_filters, list):
            for raw in path_filters:
                if isinstance(raw, str) and raw.strip():
                    patterns.append(("reviews.path_filters", raw.strip()))

        path_instructions = reviews.get("path_instructions") or []
        if isinstance(path_instructions, list):
            for entry in path_instructions:
                if isinstance(entry, dict):
                    raw = entry.get("path")
                    if isinstance(raw, str) and raw.strip():
                        patterns.append(("reviews.path_instructions", raw.strip()))
    else:
        try:
            patterns = _parse_coderabbit_patterns_stdlib(raw_text)
        except ValueError as exc:
            return [f"{rel_cfg}: invalid YAML: {exc}"]

    errors: list[str] = []
    for section, raw_glob in patterns:
        glob_body = raw_glob[1:] if raw_glob.startswith("!") else raw_glob
        branches = expand_braces(glob_body)
        for branch in branches:
            regex = glob_to_regex(branch)
            if not any(regex.fullmatch(path) for path in tracked_files):
                if branch == glob_body:
                    errors.append(
                        f"{rel_cfg}: {section} glob `{raw_glob}` matches 0 tracked files"
                    )
                else:
                    errors.append(
                        f"{rel_cfg}: {section} glob `{raw_glob}` (branch `{branch}`) matches 0 tracked files"
                    )
    return errors


def run_checks(root: Path) -> tuple[list[str], int]:
    """Run all documentation and config checks rooted at `root`."""
    tracked_files = list_tracked_files(root)
    doc_paths = collect_doc_files(root, tracked_files)
    errors: list[str] = []
    errors.extend(check_doc_links(root, doc_paths))
    errors.extend(check_inline_checkboxes(root, doc_paths))
    errors.extend(check_mvn_server_without_am(root, doc_paths))
    errors.extend(check_coderabbit_globs(root, tracked_files))
    return errors, len(doc_paths)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Check MDMesh docs and .coderabbit.yaml globs.")
    parser.add_argument(
        "--root",
        type=Path,
        default=Path(__file__).resolve().parent.parent,
        help="Repository root directory (default: parent of scripts/).",
    )
    args = parser.parse_args(argv)
    errors, doc_count = run_checks(args.root.resolve())
    if errors:
        for err in errors:
            print(f"::error::{err}")
        print(f"docs-check: {len(errors)} problem(s) found across {doc_count} docs.")
        return 1
    print(f"docs-check: ok ({doc_count} docs and .coderabbit.yaml globs checked).")
    return 0


if __name__ == "__main__":
    sys.exit(main())
