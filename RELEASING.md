# Releasing MDMesh

<sub>[← README](README.md) · [Install](docs/INSTALL.md) · [Updating](docs/UPDATING.md) · [Operations](docs/OPERATIONS.md) · [Structure](STRUCTURE.md) · [Contributing](CONTRIBUTING.md) · **Releasing**</sub>

**On this page:** [Release cycle](#release-cycle) · [What the release workflow does](#what-the-release-workflow-does)
· [One-time setup](#one-time-setup-you-own-the-keys--do-this-offline) · [How a deployment trusts a
release](#how-a-deployment-trusts-a-release) · [Verifying a published release](#verifying-a-published-release)

## Release cycle

- **Feature releases (0.x.0) every three weeks.** Everything merged to `main` since the last one ships together.
- **Patch releases (0.x.y) only for a security fix or something broken in the field.** The notes say why it
  couldn't wait. See [Patch releases](#patch-releases).
- **A feature release starts with a release candidate, the freeze.** Once `vX.Y.0-rc.1` is out
  ([Release candidates](#release-candidates)), only fixes merge to `main` until the release, 5 or more days later.
- **[CHANGELOG.md](CHANGELOG.md) is the release notes.** Each PR adds its line as a file in
  [changes/](changes/README.md), and the release PR renders them into CHANGELOG.md (step 2). Keep it short enough to
  read ([Writing the notes](#writing-the-notes)).

  A version's section is its tag annotation and its GitHub release notes, word for word; the workflow refuses a tag
  whose annotation differs. A PR may not change a released section (t0-fast's `changelog` job,
  `release/changelog-section.sh --unchanged`); only a release PR may fix earlier notes.
- **A release that fixes a security issue has a Security section in its notes**, however the fix arrived: a public PR,
  a private advisory fork or a hardening follow-up. Its fix lines go under that heading, never under Fixes, and a
  release without a security fix has no such section.

  The heading is the one record the tools read: it puts the "Security fixes" label on the release in Settings, and it
  makes the release part of the signed manifest's `securityReleases`, which warns an admin whose update skips it
  ([Security fixes](#security-fixes)).
- **A new `setup.sh` flag goes in the notes as a run of its own, after `./setup.sh --update`.** The previous release's
  setup.sh is the one that runs `--update`, and it stops on a flag it doesn't know (exit 2) before it moves the clone.
  So `./setup.sh --update --newflag` fails on every older clone; write `./setup.sh --update`, then `./setup.sh
  --newflag`.

1. **Freeze and release PR.** Branch `release/vX.Y.Z` from the release's branch (`main` or `maint/vX.Y`) and open a
   PR into it. Rebase it onto any fix that lands during the freeze.
2. **Render the fragments** in `changes/` into `## vX.Y.Z — YYYY-MM-DD` with
   [towncrier](https://towncrier.readthedocs.io) (the version locked in `uv.lock`; needs
   [uv](https://docs.astral.sh/uv/)). It writes the section under the empty `## Unreleased`, each line under its type's
   heading, and deletes the fragments:

   ```bash
   uv run towncrier build --draft --version X.Y.Z     # preview
   uv run towncrier build --version X.Y.Z --date YYYY-MM-DD --yes
   ```

   The release workflow refuses a tag whose commit still has fragments in `changes/`.

   - **A late fragment.** One that lands after the render (a fix during the freeze, or a security fix merged once the
     release is ready) can't be rendered again: towncrier refuses a version it already wrote. Move its line into the
     section by hand, under its heading, and delete the fragment.
   - **An old maint branch.** A `maint/vX.Y` cut before `changes/` existed (`maint/v0.6`) has no towncrier: edit
     CHANGELOG.md there by hand.
   - **Trim it.** Sum up the Dependabot bumps in Under the hood. Then trim it to [Writing the
     notes](#writing-the-notes): merge the lines of one feature, drop fixes to things new in this release, and move
     reference detail to the docs. Preview it with `release/changelog-section.sh X.Y.Z`, which warns past 120 lines and
     refuses a released section with an HTML comment in it.
   - **UPGRADING.** In [docs/UPGRADING.md](docs/UPGRADING.md), rename `### Unreleased` to `### vX.Y.Z` and remove the
     `<details>`, `<summary>` and `</details>` lines around its notes. The next release's first note adds a new
     `### Unreleased`, folded the same way.
   - **Older upgrade notes.** When vX.Y.0 ships, UPGRADING keeps its notes and those of the minor release line before
     it. Move the notes of older lines, as they are, to the top of
     [docs/UPGRADING_OLDER.md](docs/UPGRADING_OLDER.md), and update the version in that page's title and opening. In
     UPGRADING, update "Older releases", and add each moved heading's anchor to "On other pages". In the moved notes,
     point each link to a section that stays behind (such as `#quick-start-installs` or `#native-installs`) at
     `UPGRADING.md#…`.

   Check the Security section against the repository's advisories, published and draft. Every advisory patched in
   this version needs its line under Security:

   ```bash
   release/check-advisories.sh X.Y.Z     # fails on a patched version with no Security section; flags drafts with none set
   # the same list by hand:
   gh api --paginate 'repos/MDMesh-app/MDMesh/security-advisories?per_page=100' \
     --jq '.[] | [.ghsa_id, .state, ([.vulnerabilities[]?.patched_versions // empty] | join(","))] | @tsv'
   ```

   It needs `gh` signed in as a maintainer who can read the repository's advisories. CI doesn't run it: the
   workflow's token usually can't read them, drafts least of all.

   Clear any agent protocol hold: in `server/src/test/java/com/hmdm/rest/json/agent/AgentProtocolVersionTest.java`
   empty `AWAITING_BUMP` and `BUMP_HELD`, and set `AgentProtocol.VERSION` to the highest row of
   `proto/VERSIONING.md`.

   A release never ships with a protocol bump held: once the fragments are rendered, the server test
   `AgentProtocolVersionTest.aHeldBumpIsStillUnreleased` fails on the release PR until the hold is cleared, since no
   fragment announces the held version any more (t0-fast's server job runs on any change to CHANGELOG.md or
   proto/VERSIONING.md, so it runs on a changelog-only release PR).
3. **Review and CI.** The PR's code review, green CI, and the native install matrix on the release branch, every
   matrix job (T2; see "T2 native rig" in [docs/DEV.md](docs/DEV.md)). Pull requests run T2 only when the installers or
   a `pom.xml` change, so this is what catches a server change that breaks a native upgrade:
   `gh workflow run t2-native.yml --ref release/vX.Y.Z`

   Check that the native installer's `TOMCAT_VER` is the newest 9.0.x on tomcat.apache.org; if not, merge the Tomcat
   bump first, or bump it by hand when Dependabot hasn't yet.

   After a release candidate, only these may follow rc.1: whole new changeSets at the end of a changelog, new files, or
   a changelog `<property>` with a new name. Every changeSet, property and file rc.1 had stays byte for byte, and a
   property name it had gets no new definition ([Release candidates](#release-candidates)).

   t0-fast's `migrations` job checks those of every ancestor `v*` tag, release candidates included, on each PR and push
   to `main` that touches a changelog, and verifies that new changeSets are appended after the last released changeSet
   on the same release line.

   Run the check on the release branch too. It prints `ok`, and anything else names a changeSet, property or file to
   put back first:

   ```bash
   git fetch origin --tags && release/liquibase-unchanged.py
   ```
4. **Release candidate sign-off and emulator checks:** each device family's outcome on the testing issue
   ([Release candidates](#release-candidates)), the emulator checks of the release branch, and the owner's go.
5. **Squash-merge** the release PR as `vX.Y.Z (#N)`.
6. **Tag the merge commit from its changelog section and push the tag.** Tag that commit explicitly, not whatever
   `main` is by now. First, if the `maven` job of `main`'s latest T1 run didn't pass (a push outside T1's paths skips
   it, a newer push cancels it), run `gh workflow run t1-e2e.yml --ref main` and wait for it to
   pass, so the tag's build finds the Maven repository CI saved on `main` instead of downloading it:

   ```bash
   git fetch origin
   sha=$(gh pr view N -R MDMesh-app/MDMesh --json mergeCommit -q .mergeCommit.oid)
   git switch --detach "$sha" && git log -1 --format=%s     # must print: vX.Y.Z (#N)
   n=$(release/changelog-section.sh X.Y.Z) && git tag -a vX.Y.Z --cleanup=whitespace -m "$n" "$sha"
   release/changelog-section.sh --check vX.Y.Z "$sha" && git push origin vX.Y.Z
   ```

   `n=$(…) &&` stops if the script fails (`git tag -F <(…)` would make an empty tag instead), and
   `--cleanup=whitespace` keeps lines that start with `#`. Then approve the `release` environment's deployment
   (setup step 4); the `release` job asks for it once the `gate` job and the image builds are green.
   The server images build offline from the Maven repository CI saved on `main` for these poms; the `maven` job's
   summary says whether it found one. Without one it downloads them, once; if that download fails, nothing is
   published: run `gh workflow run t1-e2e.yml --ref vX.Y.Z`, whose `maven` job saves one for the tag's own poms (a
   patch tagged from `maint/vX.Y` may differ from `main`), then, once that job is green, re-run the release's failed
   jobs.
7. **Verify the published release** ([below](#verifying-a-published-release)): asset SHA-256 against the
   manifest, the minisign signature, the APK's signing certificate, its versionCode, `quickstart.sh`, and the GHCR
   images.
8. **Review and merge the README images PR** ("README images for vX.Y.Z"), which the workflow's `readme-pr` job
   opens when the images changed ([scripts/readme](scripts/readme/README.md#automatic-updates)). Close and reopen it
   to run CI. The `readme-*` jobs run after the Release is out, so their failure doesn't touch the release: "Re-run
   failed jobs" re-runs only them.

### Writing the notes

The notes are for the person running MDMesh. They read them to decide when to update and what to do.

Aim for about 100 lines; `release/changelog-section.sh` warns past 120. A big release can go over, but on purpose, not
by piling up.

- **A line goes in if an admin will notice it or has to act on it.** Leave out a fix to something new in the same
  release, and refactors, tests and CI.
- **One line per feature, not one per PR.** A feature built over several PRs gets one line, written when the
  release PR is cut.
- **About two lines each**: what changed, and who has to do what. The how and why belong in the PR and the docs.
- **Reference detail goes in the docs, with one line that links to it.** Database columns and indexes go in
  [UPGRADING](docs/UPGRADING.md); agent protocol changes in [proto/VERSIONING.md](proto/VERSIONING.md); console
  extension props, tokens and deprecations in [web/EXTENDING.md](web/EXTENDING.md); new API endpoints in the
  docs for that feature. Write links as full `https://github.com/MDMesh-app/MDMesh/blob/main/…` URLs: the GitHub
  release page doesn't resolve relative ones.
- **"Under the hood" is a few lines of links**, for example "Agent protocol 1.11 ([VERSIONING](…))" and one Dependencies
  line naming the notable bumps.
- **Upgrading and Security are never trimmed to fit.** Every step an admin must take stays, in full.

### Release candidates

Volunteers test each feature release on their own devices first, as a release candidate `vX.Y.0-rc.N` built like the
release and signed with its keys. It is a GitHub pre-release: only `UPDATE_CHANNEL=beta` updaters are offered it,
`setup.sh --update` takes only `vX.Y.Z`, and `:latest` stays on the last release. The quick start installs one when
`MDMESH_VERSION` names it, and [TESTING-RC](docs/TESTING-RC.md#get-the-release-candidate) has the checked native steps.

1. **Cut it from `main`.** rc.1 starts the freeze. The annotation is one line linking the testing issue; the notes are
   that line under a "not for production" banner. The gate takes only a `.0` on `main` with N from 1 to 9, and only
   before `vX.Y.0` exists. Its versionCode is 10 − N below the release's (0.7.0-rc.1 is 691, 0.7.0 is 700), so the
   release reaches testers' devices through a normal rollout. Check `main`'s T1 `maven` job first, as in release step 6.

   ```bash
   git fetch origin && git switch --detach origin/main
   git tag -a vX.Y.0-rc.N -m "Testing: https://github.com/MDMesh-app/MDMesh/issues/<number>" && git push origin vX.Y.0-rc.N
   ```

2. **Approve** the `release` deployment as for a release, then check that the latest release and `:latest` haven't moved:

   ```bash
   gh api repos/MDMesh-app/MDMesh/releases/latest -q .tag_name     # the last release, not the RC
   V=1.2.3; for img in mdmesh-server mdmesh-web mdmesh-supervisor; do for t in "$V" latest; do docker buildx imagetools inspect --format "$img:$t {{.Manifest.Digest}}{{println}}" "ghcr.io/mdmesh-app/$img:$t"; done; done   # pairs match
   ```

3. **Open the testing issue** "Testing vX.Y.0" with this release's per-device checks. Every rc.N reports there.

The release is tagged on day 5 or later. Release step 4 records each device family's outcome: a pass; a regression
(it worked on the last release), which blocks until it is fixed or reverted, with rc.N+1 and 2 more days for that
family when the fix touches `agent-android/`, the installers or a migration; a known issue, which gets its own issue;
or silence, which ships on the emulator checks with "untested on <family>" noted in the testing issue.

**From rc.1 on, a fix to a migration is a new changeSet, never an edit.** Testers' servers ran rc.1's changeSets, and
Liquibase refuses to start on a changed one, so their update to the release would fail. Release step 3 checks it.

**If a run fails:** the release stays a draft nobody sees until the last step.

| What failed | What to do |
|---|---|
| An upload or readback | Cut rc.N+1. |
| The publish | `gh release edit vX.Y.0-rc.N --draft=false --prerelease --latest=false -R MDMesh-app/MDMesh` publishes the draft. |
| A published RC is missing assets | It can't be fixed (releases are immutable): cut rc.N+1. |
| The tripwire fires | Run the `gh release edit` from the publish row at once, then `gh release edit vX.Y.Z --latest` for the last release. |

### Patch releases

Patches are tagged from `main`, like every release, unless an urgent fix has to skip unreleased work on it.

- A patch from `main` ships all of `main`, so its section is every fragment in `changes/` and it goes through the full
  checklist, without a release candidate or the freeze.
- If `main` already holds new features, the release is 0.(x+1).0 instead of a patch. An early 0.(x+1).0 restarts
  the three-week clock.
- **An urgent fix that skips `main`'s unreleased work is tagged from `maint/vX.Y`**, cut from the last tag `vX.Y.Z`
  and named for the tag's own version. The fix and its notes are cherry-picked there (never a merge of `main`)
  through PRs with CI, and the release PR goes into that branch.

  After the tag, merge the tagged commit itself (not a later commit of the branch) into `main` with one merge commit:
  until then clones of `main` don't count the patch as theirs, and the next patch is checked against what `main` and
  the branch share.

  Main's next release can't be tagged before that merge: the `gate` job runs
  `release/changelog-section.sh --history vX.Y.Z`, which fails unless every earlier tag has its one CHANGELOG.md
  section.

  Once `maint/vX.Y` exists, every later vX.Y patch is tagged from it, never from `main`: a patch tagged from `main`
  isn't on the branch's first-parent history, so the branch could never release again.

The `gate` job accepts a tag on `maint/vX.Y` only for a patch (never `.0`), on the branch's first-parent history,
descending from the previous patch on that same history, holding nothing from `main` after that patch (what `main`
merged from the branch is fine), and while rulesets protect the branch. Those are guards against mistakes, not the
boundary: the gate runs from the tagged commit, so a commit can carry a workflow without one. **The boundary is the
`v*` tag ruleset and the `release` environment's reviewer** (setup step 4), so before approving a patch from
`maint/vX.Y` the reviewer also checks that:

- the tag is the one expected, its commit is the release PR's merge commit, and `.github/workflows/` there is `main`'s
  reviewed code or the last tag's plus reviewed changes;
- `git diff <previous tag> <tag>` is the fix and its notes, and nothing of `main`'s unreleased work;
- the branch's ruleset is active, and T0 and T1 were green on the release PR. On a `maint/vX.Y` PR, T1's
  `rollback-e2e` compares against `main`, not the previous patch, so it isn't meaningful there: read T0 and T1's other
  jobs.

**The `maint/*` ruleset** (Settings → Rules → Rulesets → New branch ruleset), made before the first push to such a
branch; without it the gate refuses the tag:

- **Target branches → Include by pattern:** `maint/*`; **Enforcement status:** *Active*; **Bypass list:** the release
  maintainers only.
- Tick **Restrict creations**, **Restrict deletions**, **Block force pushes**, **Require a pull request before merging**
  and **Require status checks to pass**: T0's and T1's `agent`, `agent-e2e`, `server`, `web` and `edge`.
- **Required approvals:** 0 with one maintainer, since GitHub doesn't let an author approve their own PR; at least 1
  once there are two. With 0, the PR still carries the code review and has to pass the CI.

### Security fixes

A fix for a vulnerability that isn't public yet is developed in a GitHub private security advisory (Security →
Advisories → New draft advisory → Start a temporary private fork), not in a public PR. Its changelog line goes under
the release's **Security** heading, never under Fixes.

While the advisory is still private, that is one plain line saying what operators see or should do ("Kiosk: Safe Mode
is blocked whenever a device is in kiosk."), with no description of the vulnerability. The details belong in the
advisory once it is published.

Set the advisory's patched version to this release, so `release/check-advisories.sh` checks it.

The fix is public from the moment it merges, so keep that window short:

- Merge it from the private fork only when the release is otherwise ready (reviewed, notes final). Its line is a
  `changes/<name>.security.md` fragment.
- Then rebase the release PR onto it, run T2 and step 4's emulator checks, and tag the same day.
- An advisory merge may skip `main`'s required checks, and whether CI runs in the temporary private fork depends on
  GitHub (check GitHub's docs). Treat CI on the release PR as the only CI the fix gets.
- Publish the advisory once the release is out. See [SECURITY.md](SECURITY.md) for reporting.

**A release with a security fix must have a Security section** in its CHANGELOG.md section (a `Security` line of its
own, as v0.3.8's), whether the fix came through an advisory or not, and a release without a security fix must not have
one. That heading is the one record of which releases fixed security issues: the release notes in Settings label the
release "Security fixes", and the signed manifest's `securityReleases` lists every such version, which the console
uses to warn an admin whose update skips one (`release/security-releases.py` derives it; the release workflow fails if
the manifest's list and CHANGELOG.md differ).

<details>
<summary>Why it is checked against the advisories</summary>

0.3.7 (GHSA-pm7x-f5vm-mqr6) and 0.4.0 (GHSA-32jc-rxqg-hgf5) shipped their security fixes under Fixes, because the line
followed "say what operators see" and nothing asked for a Security heading. Their notes carried no "Security fixes"
label, and the first manifest with `securityReleases` would have said they fixed nothing.

0.5.0's CHANGELOG.md corrects both sections (their tags keep the notes they shipped with). The release workflow can't
catch this, since it can only check the manifest against the changelog it is given; `release/check-advisories.sh`
checks the changelog against the advisories.

</details>

## What the release workflow does

### The jobs, in order

1. **`gate`.** The tag must point at a commit on `main` or its `maint/vX.Y` (first-parent history;
   [Patch releases](#patch-releases); a release candidate only `main`), be newer than every earlier release, and carry
   the tagged commit's CHANGELOG.md section as its annotation (`release/changelog-section.sh --check vX.Y.Z`, which
   you can also run locally). That CHANGELOG.md must have a section for every earlier tag (`--history vX.Y.Z`).
2. **`images`.** Builds the **server**, **web**, and **supervisor** images for `linux/amd64` and `linux/arm64`, each on
   its own GitHub runner (`ubuntu-24.04` and `ubuntu-24.04-arm`, no emulation), and pushes them by digest, untagged
   (nothing pulls them). It checks the pushed builds on both: the supervisor's smoke test, and the server's JVM
   (`scripts/server-jvm-check.sh`). It needs no secrets; the web image's enrollment QR gets the APK signing checksum
   recorded in `release/agent-signature-checksum`.
3. **`packages`.** Read-only (package read token, no secrets): pulls each pushed build by its digest and lists what it
   holds (`scripts/licenses/image-packages.sh`: every OS package with its version and source package, and the
   runtimes). The release waits for it.
4. **`release`.** The only job with the signing secrets. It starts once the `images` builds pass and waits for a
   reviewer's approval in the `release` environment (setup step 4). It runs the changelog check again when it starts
   and just before it publishes, and fails if the tag no longer points at the commit it checked out.

### What the `release` job does

- Runs the agent unit tests + builds the **signed** release APK, and stops unless its signing checksum is the recorded
  one (see [step 1](#1-apk-release-keystore--never-rotate)).
- Joins each image's two builds into one multi-platform index tagged `:VERSION`, reads back each index's digest and
  checks it holds exactly one image per platform (`release/image-digest.sh`).
- Builds a **minisign-signed manifest**, and uploads a draft **GitHub Release** with `mdmesh-agent.apk`,
  `manifest.json`, `manifest.json.minisig`, `quickstart.sh` (the tagged commit's copy, which the README's install
  command downloads from the latest release) and the six package lists `mdmesh-<image>-linux-<arch>.packages.tsv`,
  which NOTICE's source pointers and written offer rely on ([docs/licenses/images.md](docs/licenses/images.md)). It
  stops unless all six are there.
- Before the upload it checks that `quickstart.sh` is the file the signed manifest hashes, and after it reads the
  asset back from the draft and checks it again.
- Only then does one step publish the draft: as latest, or a release candidate (the tag has a `-`) as a pre-release.

The fleet auto-updater consumes that signed manifest to apply/roll-out updates.

### The manifest

The manifest (`release/build-manifest.sh`) keeps `components.serverImage`/`webImage` (the `:VERSION` tags, which
supervisors before 0.5.0 read) and `components.apk`, and from 0.5.0 adds:

- `components.images`: the server, web and supervisor images as `repo@sha256:…` (keys `server`, `web`,
  `supervisor`);
- `components.platforms`: the platforms each of those images holds, comma-separated (`linux/amd64,linux/arm64`; from
  0.6.0). The quick start and a 0.6.0+ supervisor stop on a host whose platform isn't listed; a manifest without it
  is `linux/amd64` only;
- `files`: the SHA-256 of each file the quick start downloads from the tag, and of `quickstart.sh` itself (the
  release asset);
- `commit`: the tagged commit.
- `securityReleases`: every version up to this one whose CHANGELOG.md section has a Security heading, oldest first
  (`release/security-releases.py`; [Security fixes](#security-fixes)). A 0.5.0+ supervisor reports the ones an update
  skips over as `missedSecurity` in `/update/status` (signed in, or with the recovery token), from a verified manifest
  only.

### Who reads what

- A 0.5.0+ **supervisor** runs exactly those digests, and refuses a manifest without them or with them under another
  owner than its `IMAGE_OWNER`; a 0.6.0+ one also refuses a release without images for its platform
  (`components.platforms`). Older supervisors ignore that field: docker pulls their host's image from each index.
- The **quick start** does the same and checks each downloaded file against `files`. For a release before 0.5.0 it
  stops and names that release's own `quickstart.sh`.
- **`./setup.sh --update`** (and `--update --native`) reads the signature, `version` and `commit`, and moves the
  clone only to a tag whose signed manifest names that tag's commit, so it never moves to a release before 0.5.0. It
  builds from that checkout and reads neither `images` nor `files`.
- **setup.sh and the native installer** check the latest release's APK against `components.apk.sha256` before the
  QR uses it (`install/lib/release.sh`), and the **supervisor** checks it before serving its APK mirror.

So a fork that publishes its own releases must use this workflow (or write the same fields).
`scripts/release-manifest-check.sh` (T0) checks the manifest against what its readers expect.

### When :latest moves

`:latest` moves **last**: only after the anonymous-pull check, the manifest signing and the GitHub Release
have all succeeded does the final step retag each image's `:latest` to the release's `:VERSION` (same
digest, registry-side, no rebuild), then verify all three digests. It first checks that each `:VERSION` is still the
digest the signed manifest pins. A failure anywhere earlier leaves
`:latest` — and so every quick-start install — on the previous release.

### If a changelog check fails

Re-tag. What the failed run left depends on where it stopped:

| Where | What was left |
|---|---|
| The `gate` job | Nothing was built. |
| The start of the `release` job | Only untagged image builds were pushed, which nothing pulls. |
| Just before publishing (the tag changed during the run) | The `:VERSION` images are tagged but there is no Release, and the new tag's run tags them again. |

Delete the tag and tag again from the changelog (deleting a `v*` tag needs the tag ruleset's bypass). Take the commit
from the release PR's merge commit, not from the tag, which may be the stale or the moved one.

If the section itself is wrong, fix it in a PR to the release's branch (`main` or `maint/vX.Y`) first and tag that
PR's merge commit instead.

```bash
git fetch origin
sha=$(gh pr view N -R MDMesh-app/MDMesh --json mergeCommit -q .mergeCommit.oid)   # the release PR, as in step 6
git switch --detach "$sha" && git log -1 --format=%s     # must print: vX.Y.Z (#N)
n=$(release/changelog-section.sh X.Y.Z) && git tag -f -a vX.Y.Z --cleanup=whitespace -m "$n" "$sha"
release/changelog-section.sh --check vX.Y.Z "$sha" && git push origin :refs/tags/vX.Y.Z && git push origin vX.Y.Z
```

### If a publish step fails

**If "Draft's quickstart.sh matches the signed manifest" fails**, the uploaded `quickstart.sh` asset was changed
during the run, and the release is still a draft. Upload the tag's own copy over it
(`gh release upload vX.Y.Z quickstart.sh --clobber -R MDMesh-app/MDMesh` from the tagged commit, then check its
SHA-256 against the manifest) and find out who changed it; then publish it
(`gh release edit vX.Y.Z --draft=false --latest -R MDMesh-app/MDMesh`) and move `:latest` by hand as below. If
"Publish the release" fails, run that same `gh release edit`, then move `:latest`.

**If the `release` job goes red after the publish step** ("Move :latest to this release"): the Release and its
`:VERSION` images are published and fine, but `:latest` may point at the previous release for some or all of the three
images.

Don't re-run it, neither "Re-run failed jobs" (it would re-tag `:VERSION` and try to recreate the Release) nor "Re-run
all jobs" (that also rebuilds and re-pushes every image, so `:VERSION` would point at new digests the signed manifest
doesn't pin).

A re-run on an older release's tag, once a newer one exists, stops before tagging anything. Fix `:latest` by hand,
logged in to GHCR with `write:packages`:

```bash
V=1.2.3                   # edit: the release version, no leading v
O=owner-lowercase-here    # edit: the GitHub owner, lowercased
for img in mdmesh-server mdmesh-web mdmesh-supervisor; do
  docker buildx imagetools create --prefer-index=false --tag "ghcr.io/$O/$img:latest" "ghcr.io/$O/$img:$V"
done
# verify: each pair must print the same digest
for img in mdmesh-server mdmesh-web mdmesh-supervisor; do
  for t in "$V" latest; do docker buildx imagetools inspect --format "$img:$t {{.Manifest.Digest}}{{println}}" "ghcr.io/$O/$img:$t"; done
done
```

`--prefer-index=false` matters: without it buildx wraps the image in a new index and `:latest` gets a
different digest from `:VERSION`.

### Tags and version codes

Tags must be strict `vMAJOR.MINOR.PATCH`, or `vMAJOR.MINOR.0-rc.N`; the workflow rejects anything else. versionCode
is `major*10000 + minor*100 + patch` (monotonic), with the patch at most 89, and a release candidate's is 10 − N
below its release's (`release/version.sh`).

## One-time setup (you own the keys — do this offline)

These two key sets are **custody-critical**. Generate them on a secure machine, store backups in a
password manager / HSM, and add them as **environment secrets of the `release` environment** (Settings →
Environments → `release` → Environment secrets; see step 4), not as repository secrets.

### 1. APK release keystore — NEVER ROTATE
Android ties the **Device-Owner** relationship to the APK's signing certificate. If the signing key
changes, OTA updates are rejected *and* every enrolled device must be factory-reset. So this key is
generated **once** and used **forever**.

```bash
keytool -genkeypair -v -keystore mdmesh-release.jks -alias mdmesh \
  -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 mdmesh-release.jks   # value for the MDM_RELEASE_STORE_B64 secret
```

Secrets: `MDM_RELEASE_STORE_B64` (the base64), `MDM_RELEASE_STORE_PASSWORD`, `MDM_RELEASE_KEY_ALIAS`
(`mdmesh`), `MDM_RELEASE_KEY_PASSWORD`.

The certificate's checksum is recorded in `release/agent-signature-checksum` (`release/apk-checksum.sh` prints it for a
signed APK). The web image's enrollment QR carries that value, and the release workflow refuses a release whose
signed APK has another one, so a swapped key or secret fails the release instead of shipping.

If the key ever has to change anyway (a compromise; every enrolled device then needs a factory reset): change
`release/agent-signature-checksum` to the new certificate's checksum in a reviewed PR to `main` first, then update the
secrets, then tag. A fork with its own key records its own checksum there.

### 2. Manifest signing key (minisign)
Establishes release trust: deployments verify the manifest against the committed public key and
reject anything unsigned/tampered.

```bash
minisign -G -p release/minisign.pub -s mdmesh-release.key   # set a password
```

- **Commit** the generated `release/minisign.pub` (replace the placeholder in the repo).
- Secrets: `MINISIGN_SECRET_KEY` = the full contents of `mdmesh-release.key`; `MINISIGN_PASSWORD` =
  its password.
- No `minisign` binary? Generate it in a container:
  `docker run --rm -it -v "$PWD:/keys" -w /keys alpine sh -c 'apk add --no-cache minisign && minisign -G -p minisign.pub -s minisign.key'`

### 3. Make the GHCR packages public (one-time, after the first release)
Images pushed by Actions to an org are **private by default**. For the no-clone `docker compose pull`
to work anonymously, set each package to public: **org → Packages → `mdmesh-server` / `mdmesh-web` /
`mdmesh-supervisor` → Package settings → Change visibility → Public.** (Otherwise deployers must
`docker login ghcr.io` with a PAT.) The release workflow verifies this: after pushing, it fetches each image
manifest **anonymously** and fails the release with instructions if any package is still private.

### 4. Release environment and tag protection
The `release` job runs in the `release` environment, so the repo settings decide who can publish. (The
`images` job builds Arm64 on `ubuntu-24.04-arm`, a GitHub-hosted runner that is free for public repositories; a
private fork needs a paid Arm runner there.)

- **Settings → Environments → New environment `release`:**
  - **Required reviewers:** at least one maintainer; tick **Prevent self-review**. Before approving, the reviewer
    opens the run and confirms the `gate` job ran and passed (tag on `main`'s or its `maint/vX.Y`'s first-parent
    history, version newer than every earlier release, annotation matches CHANGELOG.md), that the six `images` builds
    passed, and that the tag is the one they expect ([more for `maint/vX.Y`](#patch-releases)).
  - **Deployment branches and tags:** *Selected branches and tags* → add a **tag** rule `v*`.
  - **Environment secrets:** the six secrets above (`MDM_RELEASE_STORE_B64`, `MDM_RELEASE_STORE_PASSWORD`,
    `MDM_RELEASE_KEY_ALIAS`, `MDM_RELEASE_KEY_PASSWORD`, `MINISIGN_SECRET_KEY`, `MINISIGN_PASSWORD`). Then delete any
    repository-level copies (Settings → Secrets and variables → Actions → Repository secrets).
- **Settings → Rules → Rulesets → New ruleset → New tag ruleset.** It is what keeps a release tag, and so what the
  quick start's unchecked shortcut runs, from being moved. Exactly:
  - **Ruleset name:** any, e.g. `v* ruleset`; **Enforcement status:** *Active*.
  - **Bypass list:** add the release maintainers only (or a team of them), mode *Always allow*. Not *Repository admin*
    as a role unless every admin is a release maintainer, and no apps or deploy keys.
  - **Target tags → Add target → Include by pattern:** `v*`.
  - **Rules:** tick **Restrict creations**, **Restrict updates**, **Restrict deletions** and **Block force pushes**;
    leave the others off.
  - Save, then check it: `gh api repos/MDMesh-app/MDMesh/rulesets` lists it with `"enforcement": "active"` and
    `"target": "tag"`. Re-tagging after a failed changelog check (above) needs a bypass actor.
- **Settings → Rules → Rulesets** (or branch protection) for `main`: require pull requests and the CI checks, and
  block force pushes, so "on `main`" means reviewed.

## How a deployment trusts a release
The updater fetches the GitHub Release, verifies `manifest.json` against the baked
`release/minisign.pub`, then checks each artifact's SHA-256 against the manifest. A 0.5.0+ supervisor pulls the server
and web images by the digests it pins, and pins its own image the same way for its next start (an older supervisor
pulls the `:VERSION` tags). A release published without the private minisign key fails verification and is
refused, so a hijacked repo/account or a moved image tag alone can't push code to the fleet.

### What runs `quickstart.sh`, and what protects it

Anyone with write access to the repository can replace a release asset, without a PR or review.

| Path | What it trusts |
|---|---|
| The README's one-line command | Runs the latest release's asset as it is, so it trusts everyone with write access. |
| docs/INSTALL.md's checked install | Checks the asset before running it: the manifest's minisign signature against the release key, that the manifest is the latest release's, and the script's SHA-256 in its `files`. Only the private minisign key can make a script pass that. |
| docs/INSTALL.md's unchecked block | Takes the latest release's tag from GitHub's `/releases/latest` redirect, accepts it only if it is `/releases/tag/vX.Y.Z` (and stops otherwise), and runs `quickstart.sh` from `refs/tags/vX.Y.Z` on raw.githubusercontent.com: the full ref, so a branch with the same name can't stand in for the tag. |

What the unchecked block runs is therefore the commit that tag points at. The `v*` tag ruleset
([setup step 4](#4-release-environment-and-tag-protection)) is what stops anyone outside its bypass list from creating,
moving or deleting a `v*` tag.

The ruleset does not protect against a bypass actor. Without the ruleset, anyone with write access could repoint a tag.

No path stops a writer who marks an older release as latest: that release is genuine and signed, so every install path
accepts it.

### Where the key lives

The quick start verifies the same signature with `openssl` against a copy of the key line in `quickstart.sh`, then
the image digests and the downloaded files' SHA-256. docs/INSTALL.md carries the same key in its checked block (`-P`).
T0 (`scripts/release-manifest-check.sh`) fails if either differs from `release/minisign.pub`.

**If you ever rotate the minisign key, update both copies (quickstart.sh, docs/INSTALL.md) in the same PR.**

## Verifying a published release

Needs `gh`, `minisign`, the Android build-tools (`apksigner`, `aapt2`) and `docker buildx`:

```bash
V=1.2.3; d=$(mktemp -d); gh release download "v$V" -R MDMesh-app/MDMesh -D "$d"
release/verify-manifest.sh "$d/manifest.json"     # minisign: signed by the release key
python3 -c 'import json,sys; a=json.load(open(sys.argv[1]))["components"]["apk"]; print(a["sha256"], a["versionCode"], a["signatureChecksum"])' "$d/manifest.json"
sha256sum "$d/mdmesh-agent.apk"                   # = the manifest's sha256
release/apk-checksum.sh "$d/mdmesh-agent.apk"     # = its signatureChecksum, and release/apk-checksum.sh --recorded
release/version.sh "$V"                           # = its versionCode, and the APK's:
aapt2 dump badging "$d/mdmesh-agent.apk" | grep -o "versionCode='[0-9]*'"
for img in mdmesh-server mdmesh-web mdmesh-supervisor; do   # :V and :latest print the same digest
  for t in "$V" latest; do docker buildx imagetools inspect --format "$img:$t {{.Manifest.Digest}}{{println}}" "ghcr.io/mdmesh-app/$img:$t"; done
  release/image-digest.sh "ghcr.io/mdmesh-app/$img:$V" linux/amd64 linux/arm64 >/dev/null && echo "$img:$V: amd64 + arm64"   # 0.6.0+
done
python3 -c 'import json,sys; print(*json.load(open(sys.argv[1]))["components"]["images"].values(), sep="\n")' "$d/manifest.json"   # = those digests
python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["files"]["quickstart.sh"])' "$d/manifest.json"
sha256sum "$d/quickstart.sh"                      # = that, and the same as quickstart.sh at the tag
```

`components.images`, `files`, `commit` and the `quickstart.sh` asset exist from 0.5.0 on; a manifest from an earlier
release (v0.4.0's, say) has only `version`, `channel`, `components.serverImage`/`webImage` (the `:VERSION` tags),
`components.apk` and `compat`.
