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
