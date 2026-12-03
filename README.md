<!-- The images in docs/readme/ are generated from the console build: see scripts/readme/README.md. -->
<div align="center">

<p align="center">
<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/banner-dark.svg">
  <img src="docs/readme/banner-light.svg" alt="MDMesh: self-hosted mobile device management for Android" width="100%">
</picture>
</p>

**Self-hosted mobile device management (MDM) for Android: a server, a web console and a Device Owner agent.**

[![Release](https://img.shields.io/github/v/release/MDMesh-app/MDMesh?sort=semver)](https://github.com/MDMesh-app/MDMesh/releases)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)
[![PRs welcome](https://img.shields.io/badge/PRs-welcome-brightgreen.svg)](CONTRIBUTING.md)
![Deploy](https://img.shields.io/badge/deploy-Docker%20%7C%20native-2496ed)

[Quick start](#-quick-start) · [Features](#-features) · [How it works](#-how-it-works) · [Install guide](DEPLOY.md) · [Architecture](#-architecture) · [Roadmap](#-roadmap)

<p align="center">
<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/hero-dark.webp">
  <img src="docs/readme/hero-light.webp" alt="The Overview page of the MDMesh console: device counts by status, the list of devices that need attention, and sync status per configuration" width="100%">
</picture>
</p>

</div>

MDMesh manages Android devices from a server you host. You enroll a device by scanning a QR code during its setup,
which makes the MDMesh agent its Device Owner. From the web console, you then install apps on the device, lock it into
kiosk mode, see its location and send it remote actions. On quick-start installs, the server updates from signed
releases. Agents update from the signed release's APK.

This page says what MDMesh does and how to try it. To install it for real, start with [Quick start](#-quick-start),
then read the install guide, [DEPLOY.md](DEPLOY.md).

### Why MDMesh

- **There is no paid edition.** Kiosk mode, app installs, location and the installers are all open source under
  Apache-2.0.
- **Updates are signed, and on quick-start installs a failed update rolls back.** The updater only offers releases
  whose signature verifies. You apply an update with one click. The updater backs up the database first and rolls
  back by itself if the new version fails its health check. From source, `./setup.sh --update` backs up the database
  before it moves a release checkout to a new release.
- **Older agents keep working after a server update.** The agent is a Device Owner app written in Kotlin. The server
  only sends it commands it reports it supports, and the agent protocol (`/agent/v1`) only ever adds fields. A test
  in CI checks this.
- **One command installs the server.** It runs on Docker Compose with automatic HTTPS (Caddy), with a Cloudflare
  Tunnel, or behind the reverse proxy you already run. It also runs natively on Debian 12/13 and Ubuntu 24.04. Both
  run on x86_64 or Arm64.

## ■ Features

<p align="center">
<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/features-dark.webp">
  <img src="docs/readme/features-light.webp" alt="Six parts of the console: devices that need attention, sync per configuration, the enrollment QR code, three-state configuration settings, remote actions, and a staged agent rollout" width="100%">
</picture>
</p>

- **Devices:** the device list shows each device's status, with search, filters and sorting. The Overview lists the
  devices that need attention, each with a button for the next step.
- **Device page:** tabs for remote actions, telemetry (hardware, battery, storage, network), apps, activity and
  location. The Apps tab lists the device's apps that have a launcher icon, from its latest scan, with search and a
  CSV export.
- **Configurations:** a configuration sets up to 25 device settings, from kiosk options to Wi-Fi, camera, factory
  reset and Safe Mode. It can also grant or deny each app's permissions. Devices apply it at their next check-in, and
  the device page shows the result for each setting. Apps added to a configuration install on its devices at their
  next check-in.
- **Kiosk mode:** locks a device to one app or to a grid of chosen apps, in the colors the configuration sets. Safe
  Mode is blocked in kiosk unless the configuration allows it. If a one-app kiosk's app closes, the launcher opens it
  again. If the app closes more than 3 times within a minute, the device stays in kiosk and shows an "Open again"
  button. An exit PIN can end kiosk on the device. Too many wrong PINs lock the exit for a while. When email is set
  up, they also email the administrators.
- **Apps:** add apps from your own APK uploads, from the F-Droid catalog or by a link to the APK. Every install is
  checked against the app's SHA-256. Uploads and F-Droid apps have one already, and for a link you add it. The agent
  installs apps without asking the device's user.
- **Remote actions:** send an alert or a lock-screen message, ring, lock, reboot, enter or exit kiosk mode, reset the
  passcode or factory-reset a device. Passcode reset and factory reset ask you to confirm. An alert that can't show,
  because notifications are off on the device, is reported as failed.
- **Connectivity:** by default the agent keeps its live connection only while the screen is on or the device is
  charging. A configuration can set it to Always-on, so commands reach a locked device right away.
- **Location:** a configuration sets whether devices report their last known location, a fresh GPS fix or nothing.
  The device page shows the location history on a map, for the last hour, 24 hours, 7 days or all of it.
- **Staged agent rollouts:** a new agent version goes to a set of canary devices first. You promote it to the other
  devices once the canaries have updated.
- **Users and audit:** roles set what each console user can do, and per-account access limits them to chosen device
  groups and configurations. Failed sign-ins are limited per address and per account. The audit log records sign-ins,
  changes and the commands sent to devices, with who did it and from where.
- **Extending:** forks add console pages, tabs and sections in `web/src/extensions/` and server plugins in
  `plugins/fork/`, without editing core files ([EXTENDING](web/EXTENDING.md)).

## ■ Quick start

The quick start installs MDMesh with Docker from the published images, and sets up updates from the console. Before
you start, you need:

- a Linux host on x86_64, or on Arm64 from 0.6.0;
- Docker with Compose v2, `curl`, and `openssl` 3.0+ (or an older `openssl` and `minisign`);
- a domain.

The one-line command below runs `quickstart.sh` without checking it first. To check `quickstart.sh` against the signed
release before it runs, use the [checked install](DEPLOY.md#run-the-checked-install) in DEPLOY.md instead. Otherwise,
run this command on the host:

```bash
bash <(curl -fsSL https://github.com/MDMesh-app/MDMesh/releases/latest/download/quickstart.sh)
```

The quick start asks how your phones will reach MDMesh. There are three answers:

- through a Cloudflare Tunnel, with no ports to open;
- on your own domain, with ports 80 and 443 reaching the host;
- behind the nginx, Apache, Caddy or Traefik you already run.

To choose, see [which one is for me?](DEPLOY.md#which-install-is-for-me) in DEPLOY.md.

### Other ways to install

To build the images from source instead, clone the repository and run `./setup.sh --update`:

```bash
git clone https://github.com/MDMesh-app/MDMesh.git && cd MDMesh
./setup.sh --update      # checks out the newest signed release, then sets it up
```

`./setup.sh --update` needs `git`, `curl`, and `openssl` 3.0+, or an older `openssl` and `minisign`. `python3` is
optional. setup.sh uses it to verify the release for the enrollment QR.

To install without Docker, run `sudo ./setup.sh --update --native` from the clone. The native install runs on Debian
12/13 or Ubuntu 24.04, on x86_64 or Arm64. CI tests the native install on x86_64 only. The native install only needs
`git` and brings the rest itself ([native install](DEPLOY.md#install-natively-without-docker)).

### Enroll a device

Each installer prints the console URL and a temporary admin password. To enroll your first device:

1. Sign in and set your own password.
2. Open **Enroll** and choose a configuration. The page shows its QR code.
3. Factory-reset an Android device. The device needs Android 7.0 or later.
4. Tap the welcome screen six times to open the QR scanner.
5. Scan the code. The device enrolls as Device Owner and checks in.

On a test device, you can also use `adb shell dpm set-device-owner` ([docs/DEV.md](docs/DEV.md)).

**[DEPLOY.md](DEPLOY.md)** covers the hosting modes and the native install, and
**[docs/UPGRADING.md](docs/UPGRADING.md)** covers updates.

## ■ How it works

<p align="center">
<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/how-it-works-dark.svg">
  <img src="docs/readme/how-it-works-light.svg" alt="Animation: a configuration change goes from the console's Save and apply button to an Android device, which applies it and shows Applied" width="85%">
</picture>
</p>

1. **You edit a configuration in the console.** Each changed setting is marked "Changed" until you select **Save and
   apply**.
2. **The server wakes the devices that use the configuration** over their WebSocket connection. Each agent checks in
   and gets a `config.apply` command. A device without an open connection gets it at its next regular check-in.
3. **The agent applies each setting and reports the result for each one.** The device page shows which settings were
   applied, which failed and which the device doesn't support.

## ■ Architecture

<p align="center">
<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/architecture-dark.svg">
  <img src="docs/readme/architecture-light.svg" alt="Architecture diagram: the console and the agents reach the server through Caddy or a Cloudflare Tunnel; the server keeps its data in PostgreSQL; the updater verifies minisign-signed releases from GitHub and applies them" width="100%">
</picture>
</p>

The server is a Java (Jersey) REST API with a PostgreSQL database. In the Docker install, Caddy serves the React console
and passes API requests to the server. Caddy gets the TLS certificate. With a Cloudflare Tunnel, Cloudflare handles TLS
instead, and behind your own proxy, your proxy does. A native install serves the console from Tomcat, behind your own
TLS proxy. Agents check in over REST and keep a WebSocket open, so the server can wake them when there's a command. The
updater (the `supervisor` service) is a separate service. It checks GitHub Releases and verifies each release's
minisign signature. On quick-start installs, the updater also applies the update, with a database backup and an
automatic rollback. [STRUCTURE.md](STRUCTURE.md) describes the code layout.

## ■ Roadmap

- Done: the web console, the Device Owner agent, kiosk mode, app installs and permissions, location, signed updates
  with backup and rollback, staged agent rollouts, users and roles, extensions for forks, and installs behind your own
  proxy or on Arm64.
- In progress:
  - Translations: the console's text is moving to translatable messages, with Russian and French first
    ([how it works](web/README.md#translatable-text)).
  - Sync status per setting: which settings each device applied, and which need a newer agent.
  - App access: required, hidden and suspended apps, and an Ask, Grant or Deny policy for app permissions.
  - Private DNS ([#184](https://github.com/MDMesh-app/MDMesh/pull/184)) and system update policies
    ([#161](https://github.com/MDMesh-app/MDMesh/pull/161)).
  - Device names: marketing names next to model codes ([#154](https://github.com/MDMesh-app/MDMesh/issues/154)),
    naming at enrollment ([#186](https://github.com/MDMesh-app/MDMesh/issues/186)), and one record for a phone
    that re-enrolls after a reset ([#197](https://github.com/MDMesh-app/MDMesh/issues/197)).
  - Recovery: a command to reset the admin password, and a console that stays reachable during an update.
- Later: remote control of a device's screen over WebRTC with a self-hosted TURN server, and device makers'
  management APIs (Samsung Knox, Zebra) through the agent's capability layer.

Requests and plans are in the [open issues](https://github.com/MDMesh-app/MDMesh/issues).

## ■ Contributing

Code, docs, bug reports and ideas are all welcome. Start with **[CONTRIBUTING.md](CONTRIBUTING.md)**, then
[report a bug](https://github.com/MDMesh-app/MDMesh/issues/new?template=bug_report.yml) or
[suggest a feature](https://github.com/MDMesh-app/MDMesh/issues/new?template=feature_request.yml). For a PR, follow
the [PR template](.github/pull_request_template.md); small, focused PRs merge fastest. Report security issues
privately, as [SECURITY.md](SECURITY.md) describes.

## ■ License & credits

MDMesh is licensed under the **[Apache License 2.0](LICENSE)**. [NOTICE](NOTICE) credits the open-source project it
is derived from and says where the third-party licenses are listed
([why and how: ADR-0008](docs/adr/0008-licensing-and-rebrand.md)).
Trademarks and brand names belong to their owners.

<div align="center"><sub><a href="DEPLOY.md">Install</a> · <a href="docs/UPGRADING.md">Upgrading</a> · <a href="docs/OPERATIONS.md">Operations</a> · <a href="docs/USER_MANAGEMENT.md">Users and roles</a> · <a href="docs/CONFIGURATIONS.md">Configurations</a> · <a href="docs/KIOSK.md">Kiosk mode</a> · <a href="STRUCTURE.md">Structure</a> · <a href="docs/DEV.md">Development</a> · <a href="docs/agent-architecture.md">Agent internals</a> · <a href="RELEASING.md">Releasing</a></sub></div>
