# Changelog fragments

Each PR's line for the release notes is a file here, not an edit to [CHANGELOG.md](../CHANGELOG.md). Separate files
don't conflict, so PRs no longer clash on the changelog. The release PR renders them all into the new version's section
and deletes them ([RELEASING.md](../RELEASING.md), step 2).

Name the file `<name>.<type>.md`:

- `<name>` is anything unique: the PR number once you have one, or a short slug such as `kiosk-reboot`. It isn't
  printed. Lines are ordered by it within their heading, and the release PR can reorder them.
- `<type>` is the heading the line goes under:

  | Type | Heading |
  |------|---------|
  | `upgrading` | Upgrading |
  | `heads-up` | Heads-up |
  | `security` | Security |
  | `new` | New |
  | `fixes` | Fixes |
  | `under-the-hood` | Under the hood |

The file holds the line's text, without the leading `- `, written for the people running MDMesh
([Writing the notes](../RELEASING.md#writing-the-notes)). Wrap long lines at 120 characters, without indentation; the
render indents them. For example, `changes/kiosk-reboot.fixes.md`:

```markdown
Kiosk: a restart or agent update while setup is unfinished no longer locks the kiosk over the setup wizard.
```

Check how a release would read: `uv run towncrier build --draft --version 0.0.0` ([uv](https://docs.astral.sh/uv/)).
A file whose name doesn't follow the pattern fails that command and the PR's `changelog` check.

## Highlights in What's new

A release can also show a few highlights above its notes in the console's What's new, each with an optional picture.
They are separate from the fragments, and optional. Add them in the release PR, once the version is known, as
`web/whatsnew/<version>/highlights.json` (the version as in CHANGELOG.md, without the `v`), with the pictures beside
it:

```json
[
  { "title": "Kiosk mode", "text": "Lock a device to one app.", "icon": "sparkles", "image": "kiosk.png" }
]
```

- `title` and `text` are plain text.
- `icon` is optional: `sparkles`, `wrench`, `shield-alert`, `triangle-alert` or `circle-arrow-up`.
- `image` is optional: the name of a `.png`, `.jpg`, `.webp` or `.avif` file in the same folder, at most 300 KB. It
  shows at 16:9, and another shape fits inside. It has no alt text, so the title and text must say what it shows.

The console build checks the file. If anything in it is wrong, the build warns and What's new shows that release
without highlights; the build doesn't fail.
