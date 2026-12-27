<!-- The images in docs/readme/ are generated from the console build: see scripts/readme/README.md. -->
<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/banner-dark.svg">
  <img src="docs/readme/banner-light.svg" alt="MDMesh: self-hosted mobile device management for Android" width="100%">
</picture>

<br>

**Self-hosted mobile device management for Android.**  
A server, a web console, and a Device Owner agent for company-owned phones, tablets, kiosks, and scanners.

<p>
  <a href="https://github.com/MDMesh-app/MDMesh/releases"><img src="https://img.shields.io/github/v/release/MDMesh-app/MDMesh?sort=semver&style=flat-square&label=release&labelColor=161922&color=1aa766" alt="Latest release"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache--2.0-39404e?style=flat-square&labelColor=161922" alt="Apache-2.0 License"></a>
  <a href="docs/INSTALL.md"><img src="https://img.shields.io/badge/Android-7.0%2B-39404e?style=flat-square&labelColor=161922" alt="Android 7.0+"></a>
</p>

<p>
  <a href="#quick-start">Quick start</a> &nbsp;·&nbsp;
  <a href="#capabilities">Capabilities</a> &nbsp;·&nbsp;
  <a href="#fit-and-limits">Fit and limits</a> &nbsp;·&nbsp;
  <a href="#architecture">Architecture</a> &nbsp;·&nbsp;
  <a href="#documentation">Documentation</a>
</p>

<br>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/hero-dark.webp">
  <img src="docs/readme/hero-light.webp" alt="Overview page of the MDMesh console: fleet counts by status, devices that need attention, and sync status per configuration" width="100%">
</picture>

</div>

<a id="is-mdmesh-for-you"></a><a id="why-mdmesh"></a><a id="-why-mdmesh"></a>

MDMesh runs on your own server under the Apache-2.0 license, with every feature included and no paid edition. On quick-start installs, one-click updates verify minisign-signed releases, back up the database first, and roll back automatically if an update fails. Older agents keep working across server updates, so you roll out new agent versions separately on your own schedule.

<a id="enroll-a-device"></a><a id="-quick-start"></a>
## Quick start

On a Linux host with Docker and a domain:

```bash
bash <(curl -fsSL https://github.com/MDMesh-app/MDMesh/releases/latest/download/quickstart.sh)
```

The script asks how your phones will reach the server, starts MDMesh, and prints the console address with a temporary admin password. From there, [enroll your first device](docs/ENROLL.md).

See [Install MDMesh](docs/INSTALL.md) for prerequisites, installing from source, or native installs without Docker.

<a id="features"></a><a id="-features"></a><a id="how-it-works"></a><a id="-how-it-works"></a>
## Capabilities

Change a configuration in the console and select **Save and apply**. Assigned devices apply the change and report the result of each setting; offline or asleep devices pick it up on their next check-in ([timing and sync flow](docs/ASSIGN_CONFIGURATION.md#how-a-configuration-reaches-devices)).

| Area | What it does | Guide |
|---|---|---|
| **Enrollment** | Factory-reset QR provisioning straight into Device Owner mode. | [Enroll a device](docs/ENROLL.md) |
| **Fleet overview** | Device status, search, filters, sorting, and an attention list for failed applies or offline units. | [Devices](docs/DEVICES.md) |
| **Configurations** | Three-state policies (`Not managed`, `Allow`, `Block`) with per-setting results and unsaved-change tracking. | [Configurations](docs/CONFIGURATIONS.md) |
| **Kiosk mode** | Single-app or multi-app lock task with exit PIN protection and overlay hardening. | [Kiosk mode](docs/KIOSK.md) |
| **Apps and APKs** | APK uploads, external APK links, or the F-Droid catalog; every install is checked against its SHA-256. | [Devices](docs/DEVICES.md) · [Configurations](docs/CONFIGURATIONS.md) |
| **Remote actions** | Lock or reboot devices on demand; passcode reset and factory reset require confirmation. | [Remote actions](docs/REMOTE_ACTIONS.md) |
| **Staged agent rollouts** | Roll a new agent out to canary devices first, then promote to the rest of the fleet. | [Update agent](docs/UPDATE_AGENT.md) |
| **Access control** | Role-based admin accounts and command attribution in device history. | [Accounts](docs/USER_MANAGEMENT.md) · [Roles](docs/ROLES.md) |

## Fit and limits

MDMesh fits fleets of organization-owned Android phones, tablets, kiosks, and scanners running **Android 7.0 or later** that can be factory-reset to enroll.

It does not manage personal phones (BYOD), Android work profiles, or Google Play. You supply apps as APKs through uploads, external links, or F-Droid.

<a id="-architecture"></a>
## Architecture

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/architecture-dark.svg">
  <img src="docs/readme/architecture-light.svg" alt="Architecture diagram: console and agents connect through Caddy or a Cloudflare Tunnel to the Java server and PostgreSQL, while the updater verifies minisign-signed releases from GitHub" width="100%">
</picture>

On a Docker install, Caddy serves the console and terminates TLS (or runs behind a Cloudflare Tunnel). On a native install, Tomcat serves the console behind your own TLS proxy. See [What is MDMesh](docs/WHAT_IS_MDMESH.md), [STRUCTURE.md](STRUCTURE.md), and the [agent architecture](docs/agent-architecture.md) for the internals.

<a id="-roadmap"></a><a id="start-here"></a><a id="-documentation"></a>
## Documentation

| Topic | Pages |
|---|---|
| **Getting started** | [What is MDMesh](docs/WHAT_IS_MDMESH.md) · [Install](docs/INSTALL.md) · [How phones reach it](docs/HOSTING.md) · [First sign-in](docs/FIRST_SIGN_IN.md) · [Enroll a device](docs/ENROLL.md) |
| **Devices and people** | [Devices](docs/DEVICES.md) · [Configurations](docs/CONFIGURATIONS.md) · [Kiosk mode](docs/KIOSK.md) · [Accounts](docs/USER_MANAGEMENT.md) · [Roles](docs/ROLES.md) |
| **Self-hosting** | [Updating](docs/UPDATING.md) · [Backups and recovery](docs/RECOVERY.md) · [Your own proxy](docs/PROXY.md) · [Server security](docs/SERVER_SECURITY.md) · [PostgreSQL 18](docs/POSTGRESQL_18.md) · [Operations](docs/OPERATIONS.md) |
| **Troubleshooting** | [Install problems](docs/INSTALL_PROBLEMS.md) · [Kiosk problems](docs/KIOSK_PROBLEMS.md) · [Moving from the legacy launcher](docs/LEGACY_LAUNCHER.md) |
| **Reference** | [Settings](docs/SETTINGS.md) · [Version notes](docs/UPGRADING.md) · [Extending](web/EXTENDING.md) · [Protocol](proto/README.md) · [Changelog](CHANGELOG.md) · [Roadmap](ROADMAP.md) |
| **Helping out** | [Contributing](CONTRIBUTING.md) · [Development](docs/DEV.md) · [Structure](STRUCTURE.md) · [Releasing](RELEASING.md) · [Testing a release candidate](docs/TESTING-RC.md) |

---

<div align="center">

<a id="-contributing"></a><a id="-license--credits"></a>

[Report a bug](https://github.com/MDMesh-app/MDMesh/issues/new?template=bug_report.yml) &nbsp;·&nbsp;
[Suggest a feature](https://github.com/MDMesh-app/MDMesh/issues/new?template=feature_request.yml) &nbsp;·&nbsp;
[Security policy](SECURITY.md) &nbsp;·&nbsp;
[Contributing](CONTRIBUTING.md)

[Apache License 2.0](LICENSE) · [NOTICE](NOTICE) credits the upstream open-source project MDMesh is derived from ([ADR-0008](docs/adr/0008-licensing-and-rebrand.md)) · Trademarks and brand names belong to their owners

</div>
