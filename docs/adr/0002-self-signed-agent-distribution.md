# ADR 0002 — Self-signed agent + key custody

**Status:** Accepted (2026-06-21)

## Context

A Device-Owner app's signing key is a one-way door: a DO app signed with the wrong key
**cannot be updated** over an existing install — the device must be factory-reset. hmdm hit
exactly this (`#25`, `#26`). Distribution choice also drives Play Protect posture (Google now
flags sideloaded DPCs).

## Decision

**Self-sign** the agent; enroll owned devices via QR / ADB / zero-touch (non-Play
distribution). The signing key is a long-lived secret with documented custody:
- One release keystore, backed up out-of-band, access-controlled.
- The QR provisioning payload pins `PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM` to this key.
- CI signs release builds from a secret-managed keystore; debug builds use a throwaway debug key.

## Consequences

- (+) Full control; no Play review loop; fits self-hosted owned-fleet model.
- (+) Sidesteps Play Protect by not depending on Play distribution.
- (−) Losing the keystore = no upgrade path for deployed devices (factory reset). Custody is
  therefore a first-class operational concern, not an afterthought.
- (−) Sideloaded installs may still trip Play Protect heuristics → see ADR 0005.
- Revisit if we ever target broad managed-Google-Play distribution.

## Amendment: ADB enrollment broadcast (`AdbEnrollReceiver`)

Devices without a camera or setup-wizard QR scanner (dev emulators, AOSP boards, signage players)
can be enrolled over ADB after binding Device Owner, via an exported broadcast receiver
(`com.mdmesh.agent.provisioning.AdbEnrollReceiver`, action `com.mdmesh.agent.action.ADB_ENROLL`)
passing `com.mdmesh.SERVER_URL` and `com.mdmesh.ENROLL_TOKEN` as string extras:

- **Permission boundary:** The receiver requires `android.permission.DUMP`, which the ADB `shell`
  user holds and ordinary installed third-party apps cannot obtain. It further checks
  `DevicePolicyManager.isDeviceOwnerApp` before touching any state.
- **No re-pointing enrolled devices:** Once server-issued device credentials exist, the receiver
  refuses (`already_enrolled`) without altering the server URL or token.
- **Replacing an unconsumed pending token:** While the device has not yet completed enrollment
  (for example, after a mistyped URL or expired code), a repeat broadcast may replace the pending
  server URL and token under `EnrollmentLock` so the operator can recover without a factory reset.
- **Post-enrollment hygiene:** Turn USB debugging off after enrolling until a configuration's
  `usbDebugging` policy disables ADB on managed devices.
