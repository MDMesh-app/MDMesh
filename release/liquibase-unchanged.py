#!/usr/bin/env python3
"""Released Liquibase changeSets stay byte for byte, and new ones append in order.

Liquibase stores a checksum of every changeSet it has run, and refuses to start when a changeSet it ran has changed
since: an edited released changeSet stops every upgraded server. So every changeSet a release tag had, in every
changelog in a module's src/main/resources/liquibase/, must still be in the working tree, in the same file, with the
same bytes from `<changeSet` to `</changeSet>` and in the same relative order; so must every top-level <property>,
whose value a changeSet's ${name} puts into its checksum, and no new definition of a released property's name may join
it. A changelog's logicalFilePath (part of each changeSet's identity) must not change, and the other files there (SQL
that a changeSet's sqlFile runs) stay whole.

For release tags on the same ancestry line as HEAD (HEAD's first-parent history), every new <changeSet> must also be
appended after the last released <changeSet>: inserting a changeSet before an already-released one makes fresh installs
and upgraded servers run migrations in different orders. Tags on a merged maintenance branch (for example, a v0.6.5
patch merged forward into main) are still checked for byte immutability and relative order without requiring unrelated
release-line changes to appear after them.

  release/liquibase-unchanged.py [TAG...]
      check the working tree against the given tags; by default every ancestor v* tag (releases and release candidates)

It prints `ok`, or one line per changeSet, property or file that changed or was inserted out of order, naming the
earliest tag that had it, and exits 1.
t0-fast's migrations job runs it on every change to a changelog; RELEASING.md step 3 runs it on the release branch.
"""
import hashlib
import os
import subprocess
import sys
import xml.etree.ElementTree as ET
import xml.parsers.expat

# Released changeSets edited before this check existed, by the SHA-256 of the released bytes, each with why it was safe.
# The later tags still hold the edited bytes to the rule.
KNOWN = {
    "08b727fcf37df6178dbb7c170b553a77c0003d0574eea3e50d97aab1d9df9d30":
        "v0.5.0's 26.11.16-users-password-bcrypt: v0.5.1 (#224) edited only its <comment>, "
        "which Liquibase leaves out of the checksum",
}


def repo_root():
    return subprocess.run(["git", "rev-parse", "--show-toplevel"],
                          check=True, capture_output=True, text=True).stdout.strip()


def git(*args, root):
    return subprocess.run(["git", "-C", root, *args], check=True, capture_output=True).stdout


def _local_tag(tag):
    return tag.rsplit("}", 1)[-1]


def changeset_order(data, where):
    """Ordered list of changeSet keys ('changeSet id=... author=...') read with xml.etree.ElementTree.

    Fails closed if the changelog contains any <include> or <includeAll> element, because this guard
    cannot verify changeSet ordering or immutability across included files.
    """
    try:
        root = ET.fromstring(data)
    except ET.ParseError as e:
        sys.exit(f"{where}: not well-formed XML: {e}")
    order, seen = [], set()
    for elem in root.iter():
        local = _local_tag(elem.tag)
        if local in ("include", "includeAll"):
            sys.exit(
                f"{where}: unsupported <{local}> element: liquibase-unchanged.py cannot verify "
                "changeSet order or immutability across included changelogs"
            )
        if local != "changeSet":
            continue
        key = f"changeSet id={elem.attrib.get('id')} author={elem.attrib.get('author')}"
        if key in seen:
            sys.exit(f"{where}: {key} appears twice")
        seen.add(key)
        order.append(key)
    return order


def _end_tag_stop(data, at, local):
    """Byte index right after the matching end tag at `at`, or `at` itself for a self-closing tag."""
    if not data.startswith(b"</", at):
        return at
    end_gt = data.index(b">", at)
    tag = data[at + 2:end_gt].strip().decode("utf-8", "replace")
    if tag.rsplit(":", 1)[-1] == local:
        return end_gt + 1
    return at


def changesets(data, where):
    """The changelog's logicalFilePath, and {what: exact bytes} for each changeSet and each top-level <property> name,
    read with a real XML parser. A changeSet's ${name} takes the property's value into its checksum, and Liquibase uses
    the first definition of a name that applies, so a name's bytes are all its definitions, in order."""
    found, open_, root = {}, [], {}
    parser = xml.parsers.expat.ParserCreate(namespace_separator="}")

    def start(name, attrs):
        local = _local_tag(name)
        if not root:
            root["logicalFilePath"] = attrs.get("logicalFilePath")
        what = None
        if local == "changeSet":
            what = f"changeSet id={attrs.get('id')} author={attrs.get('author')}"
        elif local == "property" and len(open_) == 1:
            what = f"property name={attrs.get('name')}"
        open_.append((parser.CurrentByteIndex, what, local))

    def end(name):
        begin, what, local = open_.pop()
        if what is None:
            return
        at = parser.CurrentByteIndex
        # An end tag's index is where `</...` starts; a self-closing <.../> reports where it ends.
        stop = _end_tag_stop(data, at, local)
        if what.startswith("property "):
            found[what] = found.get(what, b"") + b"\0" + data[begin:stop]  # NUL can't occur in XML
        elif what in found:
            sys.exit(f"{where}: {what} appears twice")
        else:
            found[what] = data[begin:stop]

    parser.StartElementHandler, parser.EndElementHandler = start, end
    try:
        parser.Parse(data, True)
    except xml.parsers.expat.ExpatError as e:
        sys.exit(f"{where}: not well-formed XML: {e}")
    return root.get("logicalFilePath"), found


def is_shallow_repo(root):
    return git("rev-parse", "--is-shallow-repository", root=root).decode().strip() == "true"


def has_head(root):
    return subprocess.run(["git", "-C", root, "rev-parse", "--verify", "-q", "HEAD"],
                          capture_output=True).returncode == 0


def first_parent_commits(root):
    if not has_head(root):
        return set()
    return set(git("rev-list", "--first-parent", "HEAD", root=root).decode().split())


def tags(given, root):
    if given:
        return list(given)
    # Oldest first, so each problem is reported once, against the first release that shipped it.
    all_tags = git("tag", "-l", "v[0-9]*", "--sort=v:refname", root=root).decode().split()
    if not all_tags or not has_head(root):
        return []
    if is_shallow_repo(root):
        sys.exit("shallow repository: cannot determine same-line release ancestry "
                 "(fetch full history, e.g. fetch-depth: 0 or git fetch --unshallow)")
    return git("tag", "-l", "v[0-9]*", "--sort=v:refname", "--merged", "HEAD", root=root).decode().split()


def same_line_tags(tag_list, root):
    if not tag_list:
        return set()
    if is_shallow_repo(root):
        sys.exit("shallow repository: cannot determine same-line release ancestry "
                 "(fetch full history, e.g. fetch-depth: 0 or git fetch --unshallow)")
    fp = first_parent_commits(root)
    if not fp:
        return set()
    shas = git("rev-parse", *(f"{tag}^{{commit}}" for tag in tag_list), root=root).decode().splitlines()
    return {tag for tag, sha in zip(tag_list, shas) if sha in fp}


def check_order(path, tag, old_order, new_order, is_same_line, problems):
    new_idx = {key: idx for idx, key in enumerate(new_order)}
    max_idx, max_key = -1, None
    for key in old_order:
        idx = new_idx.get(key)
        if idx is None:
            continue
        if idx < max_idx:
            problems.setdefault(
                (path, ("reorder", key)),
                f"{path}: {key} out of order (position {idx + 1}, before released {max_key} "
                f"at position {max_idx + 1}; released in {tag})",
            )
        else:
            max_idx, max_key = idx, key

    if not is_same_line or not old_order:
        return
    old_set = set(old_order)
    for idx, key in enumerate(new_order):
        if key in old_set:
            continue
        next_released = next(
            (new_order[j] for j in range(idx + 1, len(new_order)) if new_order[j] in old_set),
            None,
        )
        if next_released is not None:
            problems.setdefault(
                (path, ("insert", key)),
                f"{path}: {key} inserted at position {idx + 1} before released {next_released} "
                f"(released in {tag})",
            )


def check_repo(given_tags=(), root=None):
    root = root or repo_root()
    tag_list = tags(given_tags, root=root)
    same_line = same_line_tags(tag_list, root=root)
    problems, checked = {}, 0
    seen_byte_blobs, seen_order_blobs = set(), set()
    worktree_bytes, worktree_xml = {}, {}

    for tag in tag_list:
        is_same = tag in same_line
        for line in git("ls-tree", "-r", tag, root=root).decode().splitlines():
            meta, path = line.split("\t", 1)
            blob = meta.split()[2]
            if "/src/main/resources/liquibase/" not in "/" + path:
                continue
            need_bytes = (path, blob) not in seen_byte_blobs
            need_order = path.endswith(".xml") and is_same and (path, blob) not in seen_order_blobs
            if not need_bytes and not need_order:
                continue
            if path not in worktree_bytes:
                try:
                    with open(os.path.join(root, path), "rb") as f:
                        worktree_bytes[path] = f.read()
                except FileNotFoundError:
                    worktree_bytes[path] = None
            new = worktree_bytes[path]
            if new is None:
                if need_bytes:
                    seen_byte_blobs.add((path, blob))
                    problems.setdefault((path, None), f"{path}: removed (released in {tag})")
                if need_order:
                    seen_order_blobs.add((path, blob))
                continue
            old = git("cat-file", "blob", blob, root=root)
            if not path.endswith(".xml"):
                seen_byte_blobs.add((path, blob))
                if new != old:
                    problems.setdefault((path, None), f"{path}: changed (released in {tag})")
                continue
            if path not in worktree_xml:
                worktree_xml[path] = (changesets(new, path), changeset_order(new, path))
            (new_path, new_sets), new_order = worktree_xml[path]
            old_order = changeset_order(old, f"{tag}:{path}")
            if need_bytes:
                seen_byte_blobs.add((path, blob))
                old_path, old_sets = changesets(old, f"{tag}:{path}")
                checked += len(old_sets)
                if new_path != old_path:
                    problems.setdefault(
                        (path, "logicalFilePath"),
                        f"{path}: logicalFilePath {old_path!r} became {new_path!r} (released in {tag})",
                    )
                for key, body in old_sets.items():
                    if key not in new_sets:
                        what = "removed"
                    elif new_sets[key] != body and hashlib.sha256(body).hexdigest() not in KNOWN:
                        what = "changed"
                    else:
                        continue
                    problems.setdefault((path, key), f"{path}: {key} {what} (released in {tag})")
            if need_order:
                seen_order_blobs.add((path, blob))
            check_order(path, tag, old_order, new_order, is_same, problems)

    # Also validate working-tree changelogs not yet present in any release tag so unsupported
    # <include>/<includeAll>, malformed XML, or duplicate changeSet IDs are caught before release.
    wt_paths = git("ls-files", "-z", "--cached", "--others", "--exclude-standard", root=root)
    for raw_path in wt_paths.split(b"\0"):
        if not raw_path:
            continue
        path = raw_path.decode("utf-8", "surrogateescape")
        if "/src/main/resources/liquibase/" not in "/" + path or not path.endswith(".xml"):
            continue
        if path in worktree_xml:
            continue
        full_path = os.path.join(root, path)
        if not os.path.isfile(full_path):
            continue
        with open(full_path, "rb") as f:
            new = f.read()
        worktree_xml[path] = (changesets(new, path), changeset_order(new, path))
    return problems, checked


def main(argv=None, root=None):
    args = sys.argv[1:] if argv is None else list(argv)
    problems, checked = check_repo(args, root=root)
    if problems:
        print("\n".join(problems.values()))
        print("Released changeSets and changelog properties must stay byte for byte, a released property's name "
              "can't be defined again, and new changeSets on the same release line must be appended after the last "
              "released changeSet: undo the edit or move the new changeSet to the end of the changelog.")
        return 1
    if not checked:
        sys.exit("no released changeSets found: are the tags fetched?")
    print("ok")
    return 0


if __name__ == "__main__":
    sys.exit(main())
