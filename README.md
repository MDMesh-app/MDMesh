<!-- The images in docs/readme/ are generated from the console build: see scripts/readme/README.md. -->
<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/banner-dark.svg">
  <img src="docs/readme/banner-light.svg" alt="MDMesh: self-hosted mobile device management for Android" width="100%">
</picture>

**Self-hosted mobile device management (MDM) for Android: a server, a web console and a Device Owner agent.**

[![Release](https://img.shields.io/github/v/release/MDMesh-app/MDMesh?sort=semver)](https://github.com/MDMesh-app/MDMesh/releases)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)
[![PRs welcome](https://img.shields.io/badge/PRs-welcome-brightgreen.svg)](CONTRIBUTING.md)

[Quick start](#-quick-start) · [Features](#-features) · [How it works](#-how-it-works) · [Architecture](#-architecture) · [Documentation](#-documentation)

<br>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/hero-dark.webp">
  <img src="docs/readme/hero-light.webp" alt="The Overview page of the MDMesh console: device counts by status, the list of devices that need attention, and sync status per configuration" width="100%">
</picture>

</div>

## <a id="is-mdmesh-for-you"></a><a id="why-mdmesh"></a>■ Why MDMesh

MDMesh manages the phones and tablets your organization owns: kiosks, scanners, field devices. MDMesh runs on your own
server, and a device enrolls by scanning a QR code.

**MDMesh fits if** the devices belong to your organization, run Android 7.0 or later, and can be factory-reset to
enroll. MDMesh doesn't support personal phones, work profiles or Google Play management.

<table>
<tr>
<td width="33%" align="center" valign="top">
<img src="docs/icons/shield-check.svg" width="43" height="32" alt=""><br>
<b>Signed updates, with rollback</b><br>
On quick-start installs, you update with one click. It backs up the database first, and rolls back by itself if the update fails.
</td>
<td width="33%" align="center" valign="top">
<img src="docs/icons/history.svg" width="43" height="32" alt=""><br>
<b>Older agents keep working</b><br>
Devices keep working after a server update. You roll out the new agent separately.
</td>
<td width="33%" align="center" valign="top">
<img src="docs/icons/code.svg" width="43" height="32" alt=""><br>
<b>Open source, no paid edition</b><br>
Every feature is included, under Apache-2.0.
</td>
</tr>
</table>

## <a id="enroll-a-device"></a>■ Quick start

On a Linux host with Docker and a domain:

```bash
bash <(curl -fsSL https://github.com/MDMesh-app/MDMesh/releases/latest/download/quickstart.sh)
```

The script asks how your phones will reach the server, starts MDMesh, and prints the console's address and a temporary
admin password. Then [enroll your first device](docs/ENROLL.md).

[Install MDMesh](docs/INSTALL.md) lists what you need, and covers installing from source or without Docker.

## ■ Features

<p align="center">
<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/feature-devices-dark.webp">
  <img src="docs/readme/feature-devices-light.webp" alt="Device list: each device with its status, configuration and last check-in, with search, filters and sorting" width="49%">
</picture>
<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/feature-enroll-dark.webp">
  <img src="docs/readme/feature-enroll-light.webp" alt="Enrollment QR code: factory-reset a device, tap its welcome screen six times, then scan this code" width="49%">
</picture>
<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/feature-configurations-dark.webp">
  <img src="docs/readme/feature-configurations-light.webp" alt="Three-state configuration settings: each setting is Not managed, Allow or Block, and changed settings are marked until you save and apply them" width="49%">
</picture>
<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/feature-remote-dark.webp">
  <img src="docs/readme/feature-remote-light.webp" alt="Remote actions: lock or reboot a device; passcode reset and factory reset ask you to confirm" width="49%">
</picture>
<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/feature-apps-dark.webp">
  <img src="docs/readme/feature-apps-light.webp" alt="App library: your own APK uploads, links to an APK and the F-Droid catalog; every install is checked against the app's SHA-256" width="49%">
</picture>
<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/feature-rollout-dark.webp">
  <img src="docs/readme/feature-rollout-light.webp" alt="Staged agent rollout: a new agent version goes to canary devices first, then to all other devices when you promote it" width="49%">
</picture>
</p>

You supply the apps as APKs. The guides to [devices](docs/DEVICES.md), [configurations](docs/CONFIGURATIONS.md) and
[kiosk mode](docs/KIOSK.md) cover each feature in full.

## ■ How it works

Change a configuration in the console and select **Save and apply**. Each device that uses it applies the change and
reports the result of each setting. A device that is offline or asleep gets the change at its next check-in.

<p align="center">
<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/how-it-works-dark.svg">
  <img src="docs/readme/how-it-works-light.svg" alt="Animation: a configuration change goes from the console's Save and apply button to an Android device, which applies it and shows Applied" width="85%">
</picture>
</p>

<p align="center"><a href="docs/WHAT_IS_MDMESH.md">What is MDMesh</a> explains the parts, and <a href="docs/ASSIGN_CONFIGURATION.md#how-a-configuration-reaches-devices">How a configuration reaches devices</a> has the timing.</p>

## ■ Architecture

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/architecture-dark.svg">
  <img src="docs/readme/architecture-light.svg" alt="Architecture diagram: the console and the agents reach the server through Caddy or a Cloudflare Tunnel; the server keeps its data in PostgreSQL; the updater verifies minisign-signed releases from GitHub and applies them" width="100%">
</picture>

On a Docker install, Caddy serves the console. On a native install, Tomcat serves it, behind your own TLS proxy.

<p align="center"><a href="STRUCTURE.md">STRUCTURE.md</a> maps the code, and the <a href="docs/agent-architecture.md">agent architecture</a> page describes the agent on the device.</p>

## <a id="-roadmap"></a><a id="start-here"></a><a id="documentation"></a>■ Documentation

| Topic | Pages |
|---|---|
| **Getting started** | [What is MDMesh](docs/WHAT_IS_MDMESH.md) · [Install](docs/INSTALL.md) · [How phones reach it](docs/HOSTING.md) · [First sign-in](docs/FIRST_SIGN_IN.md) · [Enroll a device](docs/ENROLL.md) |
| **Devices and people** | [Devices](docs/DEVICES.md) · [Configurations](docs/CONFIGURATIONS.md) · [Kiosk mode](docs/KIOSK.md) · [Accounts](docs/USER_MANAGEMENT.md) · [Roles](docs/ROLES.md) |
| **Self-hosting** | [Updating](docs/UPDATING.md) · [Backups and recovery](docs/RECOVERY.md) · [Your own proxy](docs/PROXY.md) · [Server security](docs/SERVER_SECURITY.md) · [PostgreSQL 18](docs/POSTGRESQL_18.md) · [Operations](docs/OPERATIONS.md) |
| **Troubleshooting** | [Install problems](docs/INSTALL_PROBLEMS.md) · [Kiosk problems](docs/KIOSK_PROBLEMS.md) · [Moving from the legacy launcher](docs/LEGACY_LAUNCHER.md) |
| **Reference** | [Settings](docs/SETTINGS.md) · [Version notes](docs/UPGRADING.md) · [Extending](web/EXTENDING.md) · [Protocol](proto/README.md) · [Changelog](CHANGELOG.md) · [Roadmap](ROADMAP.md) |
| **Helping out** | [Contributing](CONTRIBUTING.md) · [Development](docs/DEV.md) · [Structure](STRUCTURE.md) · [Releasing](RELEASING.md) · [Testing a release candidate](docs/TESTING-RC.md) |

<br>

<div align="center">

<a id="-contributing"></a><a id="-license--credits"></a>

[Report a bug](https://github.com/MDMesh-app/MDMesh/issues/new?template=bug_report.yml) ·
[Suggest a feature](https://github.com/MDMesh-app/MDMesh/issues/new?template=feature_request.yml) ·
Security issues: [SECURITY.md](SECURITY.md)

[Apache License 2.0](LICENSE) · [NOTICE](NOTICE) credits the open-source project MDMesh is derived from
([ADR-0008](docs/adr/0008-licensing-and-rebrand.md)) · Trademarks and brand names belong to their owners

</div>
