# Roadmap

<sub>[← README](README.md) · [Changelog](CHANGELOG.md) · **Roadmap** · [Contributing](CONTRIBUTING.md) · [Testing a release candidate](docs/TESTING-RC.md)</sub>

Where MDMesh is today, what is in release candidate testing, what comes next, and what is further out. Releases run on
a regular cycle ([release cycle](RELEASING.md#release-cycle)); items below are grouped by stage rather than fixed
dates.

## Shipped

Core fleet management already in stable releases:

- **Control plane and console:** self-hosted Java server + PostgreSQL, React admin console, role-based access control,
  and fork extension slots ([web/EXTENDING.md](web/EXTENDING.md)).
- **Device Owner agent:** QR factory-reset enrollment, single-app and multi-app kiosk mode, three-state configuration
  policies, and location tracking.
- **App delivery:** APK uploads, external APK links, F-Droid catalog, SHA-256 verification, and staged canary agent
  rollouts.
- **Self-hosted operations:** minisign-signed one-click updates with pre-update backup and automatic rollback, custom
  reverse-proxy support, native Linux installs, and Arm64 builds.

## In release candidate testing (`0.7.0`)

Live in `v0.7.0-rc.1` and open for feedback in [the v0.7.0 testing thread](https://github.com/MDMesh-app/MDMesh/issues/578)
([how to test an RC](docs/TESTING-RC.md)):

- **Redesigned console:** live per-step configuration sync progress, fleet attention lists, location history ranges
  (`30m` through `3d`), and mobile-friendly layouts.
- **App access and permissions:** required apps, plus per-app `Default` (removes the override), `Grant`, and `Deny`
  runtime permission policies.
- **Enrollment and setup:** extra provisioning QR parameters, hidden setup apps, and setup-wizard-aware kiosk entry.
- **Platform and recovery:** PostgreSQL 18 support, native database backup before every update with documented native
  rollback steps, and `react-intl` console translation groundwork ([how translations work](web/README.md#translatable-text)).

## Up next (`0.7.x`)

Planned for minor follow-up releases after `0.7.0`:

- **Managed Wi-Fi networks:** configure and push Wi-Fi profiles (WPA2/WPA3, hidden networks, proxy) from configurations
  ([#537](https://github.com/MDMesh-app/MDMesh/pull/537)).
- **Device naming and reset continuity:** name devices at enrollment ([#186](https://github.com/MDMesh-app/MDMesh/issues/186))
  and keep one record when a device re-enrolls after a factory reset ([#197](https://github.com/MDMesh-app/MDMesh/issues/197)).
- **Network and OS policies:** Android Private DNS ([#184](https://github.com/MDMesh-app/MDMesh/pull/184)), system
  update policies ([#161](https://github.com/MDMesh-app/MDMesh/pull/161)), and screen timeout / time zone controls.
- **Kiosk app updates and telemetry:** letting a pinned kiosk app self-update cleanly ([#558](https://github.com/MDMesh-app/MDMesh/issues/558))
  and richer device telemetry such as Wi-Fi MAC addresses ([#561](https://github.com/MDMesh-app/MDMesh/issues/561)).
- **Console translations:** expanding translated console coverage, starting with Russian and French
  ([web/README.md](web/README.md#translatable-text)).

## Later

Longer-horizon architecture work:

- **Remote screen control:** live device screen viewing and control over WebRTC using a self-hosted TURN server
  (`coturn`), with signaling over the existing agent WebSocket.
- **OEM management APIs:** device-maker extensions (Samsung Knox, Zebra) wired through the agent's capability layer.
- **Configuration-wide app hiding and suspension:** hide or suspend apps across a whole configuration.

---

Want to shape what comes next? Browse [open issues](https://github.com/MDMesh-app/MDMesh/issues),
[suggest a feature](https://github.com/MDMesh-app/MDMesh/issues/new?template=feature_request.yml), or start a thread in
[GitHub Discussions](https://github.com/MDMesh-app/MDMesh/discussions).
