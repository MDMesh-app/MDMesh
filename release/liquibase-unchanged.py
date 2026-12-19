#!/usr/bin/env python3
"""Released Liquibase changeSets stay byte for byte.

Liquibase stores a checksum of every changeSet it has run, and refuses to start when a changeSet it ran has changed
since: an edited released changeSet stops every upgraded server. So every changeSet a release tag had, in every
changelog in a module's src/main/resources/liquibase/, must still be in the working tree, in the same file, with the
same bytes from `<changeSet` to `</changeSet>`; so must every top-level <property>, whose value a changeSet's ${name}
puts into its checksum, and no new definition of a released property's name may join it. A changelog's logicalFilePath
(part of each changeSet's identity) must not change, and the other files there (SQL that a changeSet's sqlFile runs)
stay whole. New changeSets, properties with new names, and files are fine.

  release/liquibase-unchanged.py [TAG...]
      check the working tree against the given tags; by default every v* tag (releases and release candidates)

It prints `ok`, or one line per changeSet, property or file that changed, naming the earliest tag that had it, and
exits 1.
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
    """The changelog's logicalFilePath, and {what: exact bytes} for each changeSet and each top-level <property> name,
    read with a real XML parser. A changeSet's ${name} takes the property's value into its checksum, and Liquibase uses
    the first definition of a name that applies, so a name's bytes are all its definitions, in order."""
    found, open_, root = {}, [], {}
    parser = xml.parsers.expat.ParserCreate()

    def start(name, attrs):
        if not root:
            root["logicalFilePath"] = attrs.get("logicalFilePath")
        what = None
        if name == "changeSet":
            what = f"changeSet id={attrs.get('id')} author={attrs.get('author')}"
        elif name == "property" and len(open_) == 1:
            what = f"property name={attrs.get('name')}"
        open_.append((parser.CurrentByteIndex, what))

    def end(name):
        begin, what = open_.pop()
        if what is None:
            return
        at = parser.CurrentByteIndex
        # An end tag's index is where `</changeSet` starts; a self-closing <changeSet .../> reports where it ends.
        stop = data.index(b">", at) + 1 if data.startswith(b"</", at) else at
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
                problems.setdefault((path, key), f"{path}: {key} {what} (released in {tag})")
    if problems:
        print("\n".join(problems.values()))
        print("Released changeSets and changelog properties must stay byte for byte, and a released property's name "
              "can't be defined again: undo the edit, and put the change in a new changeSet, or a property with a new "
              "name.")
        return 1
    if not checked:
        sys.exit("no released changeSets found: are the tags fetched?")
    print("ok")
    return 0


if __name__ == "__main__":
    sys.exit(main())
