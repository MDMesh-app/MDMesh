# Testing a release candidate

<sub>[← README](../README.md) · [Updating](UPDATING.md) · [Operations](OPERATIONS.md) · [Releasing](../RELEASING.md)</sub>

Before each feature release, a release candidate `vX.Y.0-rc.N` goes out as a GitHub pre-release for testing on real
devices. It is built and signed like the release. Its testing issue, "Testing vX.Y.0", lists the checks for that
release and collects the reports.

> [!WARNING]
> **Use a test server, never production.** Going back means restoring a backup
> ([steps for native](RECOVERY.md#go-back-to-the-previous-release-on-a-native-install)). After a Roll back, devices
> keep the release candidate's agent: the rollout counts them as up to date, and the agent refuses a downgrade. Only a
> factory reset clears it.

## Get the release candidate

Before you update an existing server, follow the steps for the release in the [version
notes](UPGRADING.md#version-notes), under **Unreleased** until the release is out: the release candidate needs them too.

The console's What's new is empty on a release candidate: the notes come with the release.

### Quick start (Docker), existing server

First turn off **Install updates automatically** in Settings → Updates. The updater checks for updates as it starts,
and on beta it would install the release candidate, and each one after it, unattended.

Then set `UPDATE_CHANNEL=beta` in `.env`, run `docker compose up -d supervisor` (`restart` keeps the old setting), and
update from Settings → Updates.

### Quick start (Docker), new server

Run this, then switch to beta as above:

```bash
MDMESH_VERSION=X.Y.0-rc.N bash <(curl -fsSL https://raw.githubusercontent.com/MDMesh-app/MDMesh/refs/tags/vX.Y.0-rc.N/quickstart.sh)
```

### Native

Install `minisign` first (`apt install minisign`). In your clone, put the release candidate's version on the first
line and run the block.

The block checks the release candidate's signed manifest against the release key, checks that its tag is the commit the
manifest names, and checks that commit out. It runs the installer only if git then finds no changed or extra files in
your clone. If a download or check fails, it says so and installs nothing.

Git runs with `sudo` because an earlier `sudo ./setup.sh --update --native` can leave folders in the clone that only
root can change. After the block, use `sudo` for every git command in this clone. If the clone's origin is an SSH
address, root needs an SSH key for it.

```bash
V=X.Y.0-rc.N
(
  R=https://github.com/MDMesh-app/MDMesh/releases/download/v$V
  d=$(mktemp -d) || exit 1; trap 'rm -f -- "$d"/*; rmdir -- "$d"' EXIT
  for f in manifest.json manifest.json.minisig; do
    [ -n "$V" ] && curl -fsSL -o "$d/$f" "$R/$f" || V=
  done
  [ -n "$V" ] && minisign -V -m "$d/manifest.json" -P RWQbf0pIhddaWnDsFknIG4X325wHR05pUxEQJmuuQRdBlQm3zi8/Eqcd &&
    grep -qxF "  \"version\": \"$V\"," "$d/manifest.json" &&
    c=$(sed -n 's/^  "commit": "\([0-9a-f]\{40\}\)",$/\1/p' "$d/manifest.json") && [ -n "$c" ] &&
    sudo git fetch -q origin "refs/tags/v${V}:refs/tags/v$V" && [ "$(sudo git rev-parse "v$V^{commit}")" = "$c" ] &&
    sudo git -c advice.detachedHead=false checkout -q --detach "$c" && s=$(sudo git status --porcelain -unormal) &&
    { [ -z "$s" ] || { printf 'Not the files of v%s:\n%s\n' "$V" "$s" >&2; false; }; } ||
    { echo "Not installing the release candidate: a download or check failed (see above)." >&2; exit 1; }
) && sudo ./setup.sh --native
```

If the block lists files, they are your own or leftovers of an earlier checkout:

1. Move your own new files out of the clone, such as an answers file or a database dump. Otherwise step 3 stores a copy
   of them that other users on the host can read.
2. Copy out any changed file you want to keep.
3. Run `sudo git stash -u`, which resets the clone to its commit.
4. Run the block again.

On a server that already has data, the installer asks what to do with it: answer **Keep** (the default). Erase
deletes every device, user and configuration.

### After the release

On Docker, update as usual. Then, unless you want the next cycle's release candidates, set
`UPDATE_CHANNEL=stable` again and run `docker compose up -d supervisor`: the updater reads the channel only as it
starts. On native, run `sudo ./setup.sh --update --native`.

## What to check

A way out of the kiosk, or any other security problem, doesn't go in the testing issue, which is public: report it
privately, as [SECURITY.md](../SECURITY.md#reporting) says.

1. QR enrollment after a factory reset.
2. An agent rollout from the previous release.
3. A one-app kiosk holds against Home, Recents, Back, the notification shade and the power menu, and comes back after
   a reboot. If Back closes the pinned app, repeating Back 4 times within 60 seconds stays in kiosk on **Automatic
   reopening paused**, and **Open again** resumes the app.
4. Leaving the kiosk.
5. A Library app push.

The testing issue adds the checks for particular devices. Copy this into your report there:

```text
Device: 
OEM UI version: 
Release candidate: vX.Y.0-rc.N
Server: Docker / native
1 QR enrollment: pass / fail / skip
2 Agent rollout: pass / fail / skip
3 Kiosk holds: pass / fail / skip
4 Leave kiosk: pass / fail / skip
5 Library push: pass / fail / skip
```
