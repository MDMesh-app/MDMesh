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

You enroll an Android device by scanning a QR code during its setup, which makes the MDMesh agent its Device Owner.
From the web console you then install apps on it, lock it into kiosk mode, see its location and send it remote
actions. On quick-start installs, the server updates from signed releases; agents update from the signed release's
APK.

### Start here

1. [Is MDMesh for you?](#is-mdmesh-for-you)
2. [Choose and run an install](DEPLOY.md#which-install-is-for-me)
3. [Enroll your first device](#enroll-a-device)
4. [Give devices apps and a kiosk](docs/CONFIGURATIONS.md)
5. [Update](docs/UPGRADING.md) and [back up](docs/OPERATIONS.md#backups-and-restore)

### Is MDMesh for you?

MDMesh fits when all of these hold:

- The phones and tablets belong to your organization. A device enrolls from a factory reset, which wipes it, and the
  agent becomes its Device Owner. Personal phones and work profiles aren't supported. Devices need Android 7.0 or
  later.
- You supply the apps: your own APK uploads, the F-Droid catalog or a link to an APK. MDMesh doesn't manage Google
  Play. The Play Store stays on the devices, but to push a Play Store app, you add its APK.
- Your phones can reach one HTTPS address that you keep. Enrolled phones keep the address they enrolled with until
  they are factory-reset or re-provisioned ([moving to a new address](docs/OPERATIONS.md#moving-to-a-new-base_url)).
- You run the server on a Linux host, with Docker or natively ([which install fits](DEPLOY.md#which-install-is-for-me)).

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
- **One command installs the server.** It runs on Docker Compose with automatic HTTPS (Caddy), a Cloudflare Tunnel or
  behind the reverse proxy you already run, or natively on Debian 12/13 and Ubuntu 24.04, on x86_64 or Arm64.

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
- **Configurations:** a configuration sets up to 26 device settings, from kiosk options to Wi-Fi, camera, factory
  reset and Safe Mode, and can grant or deny each app's permissions. Devices apply it at their next check-in, and the
  device page shows the result for each setting. Apps added to a configuration install on its devices at their next
  check-in. A configuration can also list Wi-Fi networks for its devices to save.
- **Kiosk mode:** locks a device to one app or to a grid of chosen apps, in the colours the configuration sets. Safe
  Mode is blocked in kiosk unless the configuration allows it. If a one-app kiosk's app closes, the launcher opens it
  again; if it closes more than 3 times within a minute, the device stays in kiosk and shows an "Open again" button.
  An exit PIN can end kiosk on the device; too many wrong PINs lock the exit for a while and, when email is set up,
  email the administrators.
- **Apps:** add apps from your own APK uploads, from the F-Droid catalog or by a link to the APK. Every install is
  checked against the app's SHA-256: uploads and F-Droid apps have one already, and for a link you add it. The agent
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

On a Linux host (x86_64, or Arm64 from 0.6.0) with Docker, Docker Compose v2, `curl`, `openssl` 3.0+ (or an older
`openssl` and `minisign`), and a domain. It asks how your phones will reach MDMesh: through a Cloudflare Tunnel (no
ports to open), on your own domain (ports 80 and 443 reach the host), or behind the nginx, Apache, Caddy or Traefik you
already run ([which one is for me?](DEPLOY.md#which-install-is-for-me)):

```bash
bash <(curl -fsSL https://github.com/MDMesh-app/MDMesh/releases/latest/download/quickstart.sh)
```

To check `quickstart.sh` against the signed release before it runs, use the
[checked install](DEPLOY.md#option-a--quick-start-no-clone-published-images) in DEPLOY.md instead.

The quick start pulls the released images and sets up updates from the console. To build the images from source instead
(`./setup.sh --update` needs `git`, `curl`, and `openssl` 3.0+, or an older `openssl` and `minisign`; `python3` is
optional, to verify the release for the enrollment QR):

```bash
git clone https://github.com/MDMesh-app/MDMesh.git && cd MDMesh
./setup.sh --update      # checks out the newest signed release, then sets it up
```

Without Docker, run `sudo ./setup.sh --update --native` from the clone on Debian 12/13 or Ubuntu 24.04 (x86_64 or
Arm64; CI tests the native install on x86_64 only). It only needs `git` and brings the rest
([native install](DEPLOY.md#option-c--native-no-docker)). Each installer prints the console URL and a temporary admin
password.

### Enroll a device

1. Sign in and set your own password.
2. Open **Enroll** and choose a configuration. The page shows its QR code.
3. Factory-reset an Android device (Android 7.0 or later) and tap the welcome screen six times to open the QR
   scanner.
4. Scan the code. The device enrolls as Device Owner and checks in.

For agent development, a debug build can also become Device Owner over adb with `adb shell dpm set-device-owner`
([the agent's adb steps](agent-android/README.md#adb-device-owner-dev-enrollment-loop)).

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
updater, a separate service, checks GitHub Releases and verifies each release's minisign signature. On quick-start
installs it also applies the update, with a database backup and an automatic rollback. [STRUCTURE.md](STRUCTURE.md)
describes the code layout.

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
is derived from and says where the third-party licences are listed
([why and how: ADR-0008](docs/adr/0008-licensing-and-rebrand.md)).
Trademarks and brand names belong to their owners.

<div align="center"><sub><b>Run it:</b> <a href="DEPLOY.md">Install</a> · <a href="docs/UPGRADING.md">Upgrading</a> · <a href="docs/OPERATIONS.md">Operations</a> · <a href="docs/USER_MANAGEMENT.md">Users and roles</a> · <a href="docs/CONFIGURATIONS.md">Configurations</a> · <a href="docs/KIOSK.md">Kiosk mode</a> · <a href="docs/LEGACY_LAUNCHER.md">Moving from the legacy launcher</a></sub></div>
<div align="center"><sub><b>Build it:</b> <a href="STRUCTURE.md">Structure</a> · <a href="docs/DEV.md">Development</a> · <a href="docs/agent-architecture.md">Agent internals</a> · <a href="RELEASING.md">Releasing</a></sub></div>
