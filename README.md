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

## <a id="is-mdmesh-for-you"></a><a id="why-mdmesh"></a>■ Why MDMesh<img src="docs/icons/smartphone.svg" width="27" height="20" hspace="6" alt="">

MDMesh manages the phones and tablets your organization owns: kiosks, scanners, field devices. It runs on your own
server, and a device enrolls by scanning a QR code.

<table>
<tr>
<td width="33%" align="center" valign="top">
<img src="docs/icons/code.svg" width="43" height="32" alt=""><br>
<b>Open source, no paid edition</b><br>
Under Apache-2.0. Kiosk mode, app installs, location and the installers are all in it.
</td>
<td width="33%" align="center" valign="top">
<img src="docs/icons/shield-check.svg" width="43" height="32" alt=""><br>
<b>Signed updates, with rollback</b><br>
Releases are signed. On quick-start installs, an update is one click: it backs up the database first and rolls back by itself if it fails.
</td>
<td width="33%" align="center" valign="top">
<img src="docs/icons/history.svg" width="43" height="32" alt=""><br>
<b>Older agents keep working</b><br>
The agent protocol only ever adds fields, and a test in CI checks it, so devices on an older agent keep working after a server update.
</td>
</tr>
</table>

**It fits when** the devices belong to your organization, run Android 7.0 or later, and can be factory-reset to
enroll. Personal phones, work profiles and Google Play management aren't supported.

## ■ Features<img src="docs/icons/layout-grid.svg" width="27" height="20" hspace="6" alt="">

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

You supply the apps as APKs. The Play Store stays on the devices, but to push a Play Store app, you add its APK.
The guides to [devices](docs/DEVICES.md), [configurations](docs/CONFIGURATIONS.md) and [kiosk mode](docs/KIOSK.md) cover
each feature in full.

## ■ How it works<img src="docs/icons/workflow.svg" width="27" height="20" hspace="6" alt="">

<p align="center">
<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/how-it-works-dark.svg">
  <img src="docs/readme/how-it-works-light.svg" alt="Animation: a configuration change goes from the console's Save and apply button to an Android device, which applies it and shows Applied" width="85%">
</picture>
</p>

<p align="center">You save a configuration, the server wakes its devices, and each one reports what it applied.</p>

## ■ Architecture<img src="docs/icons/network.svg" width="27" height="20" hspace="6" alt="">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/architecture-dark.svg">
  <img src="docs/readme/architecture-light.svg" alt="Architecture diagram: the console and the agents reach the server through Caddy or a Cloudflare Tunnel; the server keeps its data in PostgreSQL; the updater verifies minisign-signed releases from GitHub and applies them" width="100%">
</picture>

The server is a Java (Jersey) REST API with a PostgreSQL database. On Docker, Caddy serves the React console, passes
API requests to the server and gets the TLS certificate, unless a Cloudflare Tunnel or your own proxy handles TLS; a
native install serves the console from Tomcat, behind your own TLS proxy. Agents check in over REST and keep a
WebSocket open, so the server can wake them.

<p align="center"><a href="STRUCTURE.md">STRUCTURE.md</a> maps the code, and <a href="docs/agent-architecture.md">the agent's internals</a> cover the device side.</p>

## <a id="enroll-a-device"></a>■ Quick start<img src="docs/icons/rocket.svg" width="27" height="20" hspace="6" alt="">

On a Linux host with Docker and a domain:

```bash
bash <(curl -fsSL https://github.com/MDMesh-app/MDMesh/releases/latest/download/quickstart.sh)
```

It asks how your phones will reach the server: a Cloudflare Tunnel, your own domain, or behind a proxy you already
run. Then it starts everything and prints the console's address and a temporary admin password.

Sign in, open **Enroll**, and scan its QR code from a factory-reset phone. [DEPLOY.md](DEPLOY.md#which-install-is-for-me)
covers the other installs and [enrolling devices](DEPLOY.md#first-login-and-enrolling-devices) step by step.

## <a id="-roadmap"></a><a id="start-here"></a><a id="documentation"></a>■ Documentation<img src="docs/icons/book-open.svg" width="27" height="20" hspace="6" alt="">

| Run it | Use it | Build on it |
|---|---|---|
| [Install](DEPLOY.md) | [Devices](docs/DEVICES.md) | [Contributing](CONTRIBUTING.md) |
| [Upgrading](docs/UPGRADING.md) | [Configurations](docs/CONFIGURATIONS.md) | [Development](docs/DEV.md) |
| [Operations](docs/OPERATIONS.md) | [Kiosk mode](docs/KIOSK.md) | [Structure](STRUCTURE.md) · [Protocol](proto/README.md) |
| [Moving from the legacy launcher](docs/LEGACY_LAUNCHER.md) | [Users and roles](docs/USER_MANAGEMENT.md) | [Extending](web/EXTENDING.md) · [Releasing](RELEASING.md) |
| [Testing a release candidate](docs/TESTING-RC.md) | | |

What comes next is on the [roadmap](ROADMAP.md).

<br>

<div align="center">

<a id="-contributing"></a><a id="-license--credits"></a>

[Report a bug](https://github.com/MDMesh-app/MDMesh/issues/new?template=bug_report.yml) ·
[Suggest a feature](https://github.com/MDMesh-app/MDMesh/issues/new?template=feature_request.yml) ·
Security issues: [SECURITY.md](SECURITY.md)

[Apache License 2.0](LICENSE) · [NOTICE](NOTICE) credits the open-source project MDMesh is derived from
([ADR-0008](docs/adr/0008-licensing-and-rebrand.md)) · Trademarks and brand names belong to their owners

</div>
