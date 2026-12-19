#!/usr/bin/env python3
"""Released Liquibase changeSets stay byte for byte.

Liquibase stores a checksum of every changeSet it has run, and refuses to start when a changeSet it ran has changed
since: an edited released changeSet stops every upgraded server. So every changeSet a release tag had, in every
changelog in a module's src/main/resources/liquibase/, must still be in the working tree, in the same file, with the
same bytes from `<changeSet` to `</changeSet>`. A changelog's logicalFilePath (part of each changeSet's identity) must
not change, and the other files there (SQL that a changeSet's sqlFile runs) stay whole. New changeSets and files are
fine.

  release/liquibase-unchanged.py [TAG...]
      check the working tree against the given tags; by default every v* tag (releases and release candidates)

It prints `ok`, or one line per changeSet or file that changed, naming the earliest tag that had it, and exits 1.
t0-fast's migrations job runs it on every change to a changelog; RELEASING.md step 3 runs it on the release branch.
"""
import hashlib
import os
import subprocess
import sys
import xml.parsers.expat

# Released changeSets edited before this check existed, by the SHA-256 of the released bytes, each with why it was safe.
# The later tags still hold the edited bytes to the rule.
KNOWN = {
    "08b727fcf37df6178dbb7c170b553a77c0003d0574eea3e50d97aab1d9df9d30":
        "v0.5.0's 26.11.16-users-password-bcrypt: v0.5.1 (#224) edited only its <comment>, "
        "which Liquibase leaves out of the checksum",
}

ROOT = subprocess.run(["git", "rev-parse", "--show-toplevel"],
                      check=True, capture_output=True, text=True).stdout.strip()


def git(*args):
    return subprocess.run(["git", "-C", ROOT, *args], check=True, capture_output=True).stdout


def changesets(data, where):
    """The changelog's logicalFilePath, and {(id, author): the changeSet's exact bytes}, read with a real XML parser."""
    found, starts, root = {}, [], {}
    parser = xml.parsers.expat.ParserCreate()

    def start(name, attrs):
        if not root:
            root["logicalFilePath"] = attrs.get("logicalFilePath")
        if name == "changeSet":
            starts.append((parser.CurrentByteIndex, attrs.get("id"), attrs.get("author")))

    def end(name):
        if name != "changeSet":
            return
        begin, cs_id, author = starts.pop()
        at = parser.CurrentByteIndex
        # An end tag's index is where `</changeSet` starts; a self-closing <changeSet .../> reports where it ends.
        stop = data.index(b">", at) + 1 if data.startswith(b"</", at) else at
        if (cs_id, author) in found:
            sys.exit(f"{where}: changeSet id={cs_id} author={author} appears twice")
        found[(cs_id, author)] = data[begin:stop]

    parser.StartElementHandler, parser.EndElementHandler = start, end
    try:
        parser.Parse(data, True)
    except xml.parsers.expat.ExpatError as e:
        sys.exit(f"{where}: not well-formed XML: {e}")
    return root.get("logicalFilePath"), found


def tags(given):
    if given:
        return given
    # Oldest first, so each problem is reported once, against the first release that shipped it.
    return git("tag", "-l", "v[0-9]*", "--sort=v:refname").decode().split()


def main():
    problems, checked, seen_blobs = {}, 0, set()
    for tag in tags(sys.argv[1:]):
        for line in git("ls-tree", "-r", tag).decode().splitlines():
            meta, path = line.split("\t", 1)
            blob = meta.split()[2]
            if "/src/main/resources/liquibase/" not in "/" + path or (path, blob) in seen_blobs:
                continue
            seen_blobs.add((path, blob))
            old = git("cat-file", "blob", blob)
            try:
                with open(os.path.join(ROOT, path), "rb") as f:
                    new = f.read()
            except FileNotFoundError:
                problems.setdefault((path, None), f"{path}: removed (released in {tag})")
                continue
            if not path.endswith(".xml"):
                if new != old:
                    problems.setdefault((path, None), f"{path}: changed (released in {tag})")
                continue
            old_path, old_sets = changesets(old, f"{tag}:{path}")
            new_path, new_sets = changesets(new, path)
            checked += len(old_sets)
            if new_path != old_path:
                problems.setdefault((path, "logicalFilePath"),
                                    f"{path}: logicalFilePath {old_path!r} became {new_path!r} (released in {tag})")
            for key, body in old_sets.items():
                if key not in new_sets:
                    what = "removed"
                elif new_sets[key] != body and hashlib.sha256(body).hexdigest() not in KNOWN:
                    what = "changed"
                else:
                    continue
                problems.setdefault((path, key), f"{path}: changeSet id={key[0]} author={key[1]} {what} "
                                                 f"(released in {tag})")
    if problems:
        print("\n".join(problems.values()))
        print("A released changeSet must stay byte for byte: undo the edit, and put the change in a new changeSet at "
              "the end of the changelog.", file=sys.stderr)
        return 1
    if not checked:
        sys.exit("no released changeSets found: are the tags fetched?")
    print("ok")
    return 0


if __name__ == "__main__":
    sys.exit(main())
