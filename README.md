<!-- The images in docs/readme/ are generated from the console build: see scripts/readme/README.md. -->
<div align="center">

<br>
<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/brand/logo-dark.svg">
  <img src="docs/brand/logo-light.svg" alt="MDMesh" width="300">
</picture>

**Self-hosted mobile device management (MDM) for Android: a server, a web console and a Device Owner agent.**

Install apps, lock devices into kiosk mode and act on them remotely, from your own server.<br>
Open source under Apache-2.0, with no paid edition.

[![Release](https://img.shields.io/github/v/release/MDMesh-app/MDMesh?sort=semver)](https://github.com/MDMesh-app/MDMesh/releases)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)
[![PRs welcome](https://img.shields.io/badge/PRs-welcome-brightgreen.svg)](CONTRIBUTING.md)
![Deploy](https://img.shields.io/badge/deploy-Docker%20%7C%20native-2496ed)

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/hero-dark.webp">
  <img src="docs/readme/hero-light.webp" alt="The Overview page of the MDMesh console: device counts by status, the list of devices that need attention, and sync status per configuration" width="100%">
</picture>

[Quick start](#quick-start) · [Features](#features) · [How it works](#how-it-works) · [Documentation](#documentation)

</div>

<a id="is-mdmesh-for-you"></a>MDMesh manages phones and tablets that your organization owns, on Android 7.0 or later. A device enrolls from a
factory reset, which wipes it, and the agent becomes its Device Owner, so personal phones and work profiles aren't
supported. You supply the apps as APKs: MDMesh doesn't manage Google Play, though the Play Store stays on the devices.
Your phones reach the server at one HTTPS address that you keep
([moving to a new address](docs/OPERATIONS.md#moving-to-a-new-base_url)).

## <a id="-quick-start"></a><img src="docs/icons/rocket.svg" width="27" height="20" alt="">Quick start

On a Linux host with Docker and a domain, run the installer. It asks how your phones will reach MDMesh: through a
Cloudflare Tunnel, on your own domain, or behind the nginx, Apache, Caddy or Traefik you already run.

```bash
bash <(curl -fsSL https://github.com/MDMesh-app/MDMesh/releases/latest/download/quickstart.sh)
```

<a id="enroll-a-device"></a>The installer prints the console URL and a temporary admin password. Sign in, open **Enroll** and choose a
configuration. Then factory-reset an Android device, tap its welcome screen six times and scan the QR code. The device
enrolls as Device Owner and checks in.

[Which install is for me?](DEPLOY.md#which-install-is-for-me) lists what each install needs, and the
[checked install](DEPLOY.md#option-a--quick-start-no-clone-published-images) verifies `quickstart.sh` against the
signed release before it runs. To build the images from source, or to install without Docker on Debian 12/13 or
Ubuntu 24.04 ([native install](DEPLOY.md#option-c--native-no-docker)):

```bash
git clone https://github.com/MDMesh-app/MDMesh.git && cd MDMesh
./setup.sh --update      # checks out the newest signed release, then sets it up
sudo ./setup.sh --update --native      # or this, for the native install
```

## <a id="-features"></a><img src="docs/icons/layout-grid.svg" width="27" height="20" alt="">Features

<table>
<tr>
<td width="50%" valign="top"><img src="docs/icons/smartphone.svg" width="27" height="20" alt=""><b>Devices</b><br>The Overview lists the devices that need attention, each with a button for the next step. A device page has remote actions, telemetry, apps, activity and location.</td>
<td width="50%" valign="top"><img src="docs/icons/sliders-horizontal.svg" width="27" height="20" alt=""><b>Configurations</b><br>Up to 26 device settings, from Wi-Fi and camera to factory reset and Safe Mode, and each app's permissions. The device page shows the result of each setting.</td>
</tr>
<tr>
<td valign="top"><img src="docs/icons/lock-keyhole.svg" width="27" height="20" alt=""><b>Kiosk mode</b><br>Lock a device to one app or to a grid of apps, in your colours. An exit PIN ends kiosk on the device (<a href="docs/KIOSK.md">kiosk guide</a>).</td>
<td valign="top"><img src="docs/icons/package.svg" width="27" height="20" alt=""><b>Apps</b><br>Your own APKs, the F-Droid catalog or a link to an APK, installed without asking the device's user. Every install is checked against the app's SHA-256.</td>
</tr>
<tr>
<td valign="top"><img src="docs/icons/zap.svg" width="27" height="20" alt=""><b>Remote actions</b><br>Alert, lock-screen message, ring, lock, reboot, kiosk on and off, passcode reset and factory reset. With Always-on, commands reach a locked device right away.</td>
<td valign="top"><img src="docs/icons/map-pin.svg" width="27" height="20" alt=""><b>Location</b><br>Each configuration chooses the last known location, a fresh GPS fix or nothing. The device page shows the history on a map.</td>
</tr>
<tr>
<td valign="top"><img src="docs/icons/git-branch.svg" width="27" height="20" alt=""><b>Staged agent rollouts</b><br>A new agent version goes to canary devices first. You promote it to the other devices once the canaries have updated.</td>
<td valign="top"><img src="docs/icons/users.svg" width="27" height="20" alt=""><b>Users and audit</b><br>Roles, access limited to chosen device groups and configurations, and an audit log of who did what, from where (<a href="docs/USER_MANAGEMENT.md">users and roles</a>).</td>
</tr>
</table>

Forks add console pages and server plugins in `web/src/extensions/` and `plugins/fork/`, without editing core files
([EXTENDING](web/EXTENDING.md)). <a id="-roadmap"></a>What comes next is on the [roadmap](ROADMAP.md).

## <a id="-how-it-works"></a><a id="-architecture"></a><img src="docs/icons/workflow.svg" width="27" height="20" alt="">How it works

<p align="center">
<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/architecture-dark.svg">
  <img src="docs/readme/architecture-light.svg" alt="Architecture diagram: the console and the agents reach the server through Caddy or a Cloudflare Tunnel; the server keeps its data in PostgreSQL; the updater verifies minisign-signed releases from GitHub and applies them" width="100%">
</picture>
</p>

When you select **Save and apply** on a configuration, the server wakes its devices over their WebSocket. Each agent
gets a `config.apply` command, applies it and reports the result of every setting. The server only sends an agent
commands it reports it supports, and the agent protocol (`/agent/v1`) only ever adds fields, so older agents keep
working after a server update.

The updater offers only releases whose minisign signature verifies. On quick-start installs you apply one with a
click: the updater backs up the database first and rolls back by itself if the new version fails its health check.

## <img src="docs/icons/book-open.svg" width="27" height="20" alt="">Documentation

| Run it | Build it |
|---|---|
| [Install](DEPLOY.md) · [Upgrading](docs/UPGRADING.md) · [Operations](docs/OPERATIONS.md) | [Contributing](CONTRIBUTING.md) · [Structure](STRUCTURE.md) · [Development](docs/DEV.md) |
| [Configurations](docs/CONFIGURATIONS.md) · [Kiosk mode](docs/KIOSK.md) · [Users and roles](docs/USER_MANAGEMENT.md) | [Agent internals](docs/agent-architecture.md) · [Extending](web/EXTENDING.md) · [Releasing](RELEASING.md) |
| [Backups](docs/OPERATIONS.md#backups-and-restore) · [Moving from the legacy launcher](docs/LEGACY_LAUNCHER.md) | [Device Owner over adb](agent-android/README.md#adb-device-owner-dev-enrollment-loop) · [Roadmap](ROADMAP.md) |

For agent development, a debug build can also become Device Owner over adb with `adb shell dpm set-device-owner`.

<br>

<div align="center"><sub>

[Report a bug](https://github.com/MDMesh-app/MDMesh/issues/new?template=bug_report.yml) ·
[Suggest a feature](https://github.com/MDMesh-app/MDMesh/issues/new?template=feature_request.yml) ·
[PR template](.github/pull_request_template.md) · Security issues: [SECURITY.md](SECURITY.md)<br>
[Apache License 2.0](LICENSE) · [NOTICE](NOTICE) credits the open-source project MDMesh is derived from
([ADR-0008](docs/adr/0008-licensing-and-rebrand.md)) · Trademarks and brand names belong to their owners

</sub></div>
