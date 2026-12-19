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

[Quick start](#-quick-start) · [What you get](#what-you-get) · [How it works](#-how-it-works) · [Documentation](#documentation)

<br>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/hero-dark.webp">
  <img src="docs/readme/hero-light.webp" alt="The Overview page of the MDMesh console: device counts by status, the list of devices that need attention, and sync status per configuration" width="100%">
</picture>

</div>

## <a id="is-mdmesh-for-you"></a><img src="docs/icons/smartphone.svg" width="27" height="20" alt="">Why MDMesh

MDMesh manages the phones and tablets your organization owns: kiosks, scanners, field devices. It runs on your own
server, and a device enrolls by scanning a QR code.

<table>
<tr>
<td width="33%" valign="top">

**All of it is open source**<br>
Apache-2.0, with no paid edition. Kiosk mode, app installs, location and the installers are all in it.

</td>
<td width="33%" valign="top">

**Updates you can trust**<br>
Releases are signed. On quick-start installs, an update is one click: it backs up the database first and rolls back
by itself if it fails.

</td>
<td width="33%" valign="top">

**Older agents keep working**<br> The agent protocol only ever adds fields, and a test in CI checks it, so devices on
an older agent keep working after a server update.

</td>
</tr>
</table>

**It fits when** the devices belong to your organization, run Android 7.0 or later, and can be factory-reset to
enroll. You supply the apps as APKs: the Play Store stays on the devices, but to push a Play Store app, you add its
APK. Personal phones, work profiles and Google Play management aren't supported.

## <a id="-features"></a><img src="docs/icons/layout-grid.svg" width="27" height="20" alt="">What you get

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/features-dark.webp">
  <img src="docs/readme/features-light.webp" alt="Six parts of the console: devices that need attention, sync per configuration, the enrollment QR code, three-state configuration settings, remote actions, and a staged agent rollout" width="100%">
</picture>

<table>
<tr>
<td width="50%" valign="top">
<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/screen-devices-dark.webp">
  <img src="docs/readme/screen-devices-light.webp" alt="The Devices page: every device with its status, configuration and last check-in" width="100%">
</picture>
<p align="center"><b>Devices</b> · the whole fleet at a glance</p>
</td>
<td width="50%" valign="top">
<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/screen-device-dark.webp">
  <img src="docs/readme/screen-device-light.webp" alt="One device's page: its status, details and remote actions" width="100%">
</picture>
<p align="center"><b>A device</b> · its status, location and remote actions</p>
</td>
</tr>
<tr>
<td width="50%" valign="top">
<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/screen-configuration-dark.webp">
  <img src="docs/readme/screen-configuration-light.webp" alt="A configuration: the apps and settings it applies to its devices" width="100%">
</picture>
<p align="center"><b>Configurations</b> · apps, kiosk mode and settings</p>
</td>
<td width="50%" valign="top">
<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/screen-apps-dark.webp">
  <img src="docs/readme/screen-apps-light.webp" alt="The Apps page: the app library, from uploads, links and F-Droid" width="100%">
</picture>
<p align="center"><b>Apps</b> · uploads, links and the F-Droid catalog</p>
</td>
</tr>
</table>

## <a id="-how-it-works"></a><a id="-architecture"></a><img src="docs/icons/workflow.svg" width="27" height="20" alt="">How it works

<p align="center">
<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/how-it-works-dark.svg">
  <img src="docs/readme/how-it-works-light.svg" alt="Animation: a configuration change goes from the console's Save and apply button to an Android device, which applies it and shows Applied" width="85%">
</picture>
</p>

<p align="center">You save a configuration, the server wakes its devices, and each one reports what it applied.</p>

<br>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/architecture-dark.svg">
  <img src="docs/readme/architecture-light.svg" alt="Architecture diagram: the console and the agents reach the server through Caddy or a Cloudflare Tunnel; the server keeps its data in PostgreSQL; the updater verifies minisign-signed releases from GitHub and applies them" width="100%">
</picture>

The server is a Java (Jersey) REST API with a PostgreSQL database. On Docker, Caddy serves the React console, passes
API requests to the server and gets the TLS certificate, unless a Cloudflare Tunnel or your own proxy handles TLS; a
native install serves the console from Tomcat, behind your own TLS proxy. Agents check in over REST and keep a
WebSocket open, so the server can wake them.

<p align="center"><a href="STRUCTURE.md">STRUCTURE.md</a> maps the code, and <a href="docs/agent-architecture.md">the agent's internals</a> cover the device side.</p>

## <a id="-quick-start"></a><a id="enroll-a-device"></a><img src="docs/icons/rocket.svg" width="27" height="20" alt="">Quick start

On a Linux host with Docker and a domain:

```bash
bash <(curl -fsSL https://github.com/MDMesh-app/MDMesh/releases/latest/download/quickstart.sh)
```

It asks how your phones will reach the server: a Cloudflare Tunnel, your own domain, or behind a proxy you already
run. Then it starts everything and prints the console's address and a temporary admin password.

Sign in, open **Enroll**, and scan its QR code from a factory-reset phone. [DEPLOY.md](DEPLOY.md#which-install-is-for-me)
covers the other installs and [enrolling devices](DEPLOY.md#first-login-and-enrolling-devices) step by step.

## <a id="-roadmap"></a><a id="start-here"></a><img src="docs/icons/book-open.svg" width="27" height="20" alt="">Documentation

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
