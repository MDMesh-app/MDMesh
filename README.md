<!-- The images in docs/readme/ are generated from the console build: see scripts/readme/README.md. -->
<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/banner-dark.svg">
  <img src="docs/readme/banner-light.svg" alt="MDMesh: self-hosted mobile device management for Android" width="100%">
</picture>

**Self-hosted mobile device management (MDM) for Android: a server, a web console and a Device Owner agent.**

[![Release](https://img.shields.io/github/v/release/MDMesh-app/MDMesh?sort=semver)](https://github.com/MDMesh-app/MDMesh/releases)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/hero-dark.webp">
  <img src="docs/readme/hero-light.webp" alt="The Overview page of the MDMesh console: device counts by status, the list of devices that need attention, and sync status per configuration" width="100%">
</picture>

</div>

## <a id="is-mdmesh-for-you"></a><a id="-features"></a><img src="docs/icons/smartphone.svg" width="27" height="20" alt="">Why MDMesh

MDMesh runs on your own server and manages the phones and tablets your organization owns: kiosks, scanners, field
devices. You enroll a device by scanning a QR code during its setup, which makes the MDMesh agent its Device Owner.
From the web console you then install apps on it, lock it into kiosk mode, see its location and send it remote
actions.

It is open source under Apache-2.0, with no paid edition, and it installs with one command. On quick-start installs,
updates come from signed releases and apply with a click: the updater backs up the database first and rolls back by
itself if the new version fails its health check.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/features-dark.webp">
  <img src="docs/readme/features-light.webp" alt="Six parts of the console: devices that need attention, sync per configuration, the enrollment QR code, three-state configuration settings, remote actions, and a staged agent rollout" width="100%">
</picture>

It needs Android 7.0 or later and a factory reset to enroll, so personal phones and work profiles aren't supported.
You supply the apps as APKs: MDMesh doesn't manage Google Play, though the Play Store stays on the devices.

## <a id="-quick-start"></a><a id="enroll-a-device"></a><img src="docs/icons/rocket.svg" width="27" height="20" alt="">Quick start

On a Linux host with Docker and a domain:

```bash
bash <(curl -fsSL https://github.com/MDMesh-app/MDMesh/releases/latest/download/quickstart.sh)
```

[DEPLOY.md](DEPLOY.md#which-install-is-for-me) covers the other installs (from source, or without Docker) and
[enrolling your first device](DEPLOY.md#first-login-and-enrolling-devices).

## <a id="-how-it-works"></a><a id="-architecture"></a><a id="-roadmap"></a><img src="docs/icons/book-open.svg" width="27" height="20" alt="">Documentation

| Run it | Build on it |
|---|---|
| [Install](DEPLOY.md) · [Upgrading](docs/UPGRADING.md) · [Operations](docs/OPERATIONS.md) | [Contributing](CONTRIBUTING.md) · [Structure](STRUCTURE.md) · [Development](docs/DEV.md) |
| [Configurations](docs/CONFIGURATIONS.md) · [Kiosk mode](docs/KIOSK.md) · [Users and roles](docs/USER_MANAGEMENT.md) | [Agent internals](docs/agent-architecture.md) · [Protocol](proto/README.md) · [Extending](web/EXTENDING.md) |
| [Moving from the legacy launcher](docs/LEGACY_LAUNCHER.md) | [Releasing](RELEASING.md) · [Roadmap](ROADMAP.md) |

<div align="center">

[Report a bug](https://github.com/MDMesh-app/MDMesh/issues/new?template=bug_report.yml) ·
[Suggest a feature](https://github.com/MDMesh-app/MDMesh/issues/new?template=feature_request.yml) ·
Security issues: [SECURITY.md](SECURITY.md)

[Apache License 2.0](LICENSE) · [NOTICE](NOTICE) credits the open-source project MDMesh is derived from
([ADR-0008](docs/adr/0008-licensing-and-rebrand.md)) · Trademarks and brand names belong to their owners

</div>
