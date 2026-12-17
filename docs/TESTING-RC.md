# Testing a release candidate

<sub>[← README](../README.md) · [Upgrading](UPGRADING.md) · [Operations](OPERATIONS.md) · [Releasing](../RELEASING.md)</sub>

Before each feature release, a release candidate `vX.Y.0-rc.N` goes out as a GitHub pre-release for testing on real
devices. It is built and signed like the release. Its testing issue, "Testing vX.Y.0", lists the checks for that
release and collects the reports.

**Use a test server, never production.** Going back means restoring a backup. After a Roll back, devices keep the
release candidate's agent: the rollout counts them as up to date, and the agent refuses a downgrade. Only a factory
reset clears it.

## Get the release candidate

Before you update an existing server, follow the steps for the release in [Upgrading](UPGRADING.md#version-notes),
under **Unreleased** until the release is out: the release candidate needs them too.

- **Quick start (Docker), existing server:** first turn off **Install updates automatically** in Settings → Updates.
  The updater checks for updates as it starts, and on beta it would install the release candidate, and each one after
  it, unattended. Then set `UPDATE_CHANNEL=beta` in `.env`, run `docker compose up -d supervisor` (`restart` keeps the
  old setting), and update from Settings → Updates.
- **Quick start (Docker), new server:**
  `MDMESH_VERSION=X.Y.0-rc.N bash <(curl -fsSL https://raw.githubusercontent.com/MDMesh-app/MDMesh/refs/tags/vX.Y.0-rc.N/quickstart.sh)`,
  then switch to beta as above.
- **Native:** `git fetch --tags origin && git checkout vX.Y.0-rc.N && sudo ./setup.sh --native`. On a server that
  already has data, the installer asks what to do with it: answer **Keep** (the default). Erase deletes every device,
  user and configuration.

The console's What's new is empty on a release candidate: the notes come with the release.

**After the release:** on Docker, update as usual. Then, unless you want the next cycle's release candidates, set
`UPDATE_CHANNEL=stable` again and run `docker compose up -d supervisor`: the updater reads the channel only as it
starts. On native, run `sudo ./setup.sh --update --native`.

## What to check

A way out of the kiosk, or any other security problem, doesn't go in the testing issue, which is public: report it
privately, as [SECURITY.md](../SECURITY.md#reporting) says.

1. QR enrollment after a factory reset.
2. An agent rollout from the previous release.
3. A one-app kiosk holds against Home, Recents, Back, the notification shade and the power menu, and comes back after
   a reboot.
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
