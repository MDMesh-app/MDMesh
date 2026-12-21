# Protocol versioning

`protocolVersion` is `MAJOR.MINOR` (semver-ish).

- **MINOR bump** = additive, backward-compatible: new optional fields, new capability keys,
  new command types, new enum members in open registries. Old peers ignore what they don't
  know. No coordinated deploy needed.
- **MAJOR bump** = breaking: removing/renaming a required field, changing a field's meaning,
  removing a command type. Requires a migration window where the server supports both majors.

## Compatibility rules (enforced, not aspirational)

1. **Device ignores unknown command `type`** → replies `status: "unsupported"`. Never crashes.
2. **Server ignores unknown fields** in capability matrices and results.
3. **Server gates on capability**: never sends a command whose `requiresCapability` is missing
   from the device's latest matrix. A device that can't do something simply never advertises it.
4. **Both sides tolerate a peer one MAJOR behind** during migration windows.

## Why this shape

This is the concrete form of the "evolvable / easy-to-migrate" requirement. Because Android
forces a permanent version treadmill (each OS release removes/limits an API), the agent's set
of real capabilities changes over time and across the fleet. Encoding capabilities in the
protocol — rather than assuming a fixed feature set — means a 3-year-old agent on Android 9
and a fresh agent on Android 16 talk to the same server without special-casing.

## History

From v0.6.0 on, one row per release. A release's wire changes all go in its row, as additions to its notes, and the
release cut freezes the row: the next release's first wire change adds the next row (and bumps `AgentProtocol.VERSION`
and the agent's `PROTOCOL_VERSION` with it). 1.12 is the v0.6.0 row; every 0.6.0 change appends to it. Before 0.6.0 each
change took its own number, so v0.5.0 has several rows. A patch release built from an older tag speaks that tag's
version; one cut from `main` would take the open row with it, and the next feature release would start the next one.

| version | release | notes |
|---------|---------|-------|
| 1.1 | v0.3.0 | config.apply command + device.configApply capability (additive) |
| 1.2 | v0.3.2 | config.apply `factoryReset` policy key + `factoryReset` policy capability (additive) |
| 1.3 | v0.3.3 | config.apply `safeBoot` policy key + `safeBoot` policy capability (additive; older agents report the key `unsupported`); check-in response `installIntegrity` and `resultsAccepted` (additive; absent `resultsAccepted` = all results taken) |
| 1.4 | v0.3.4 | config.apply / `device.locationMode` mode `off` + `locationOff` device capability (additive; older agents treat `off` as passive, so the server also drops locations reported for a "Do not track" configuration); config.apply `wifiRadio` policy key + `wifiRadio` policy capability (additive; older agents report it `unsupported`; `wifi` keeps meaning "lock Wi-Fi settings"); kiosk `features.lockVolume` (additive; older agents ignore it until their update re-sends config.apply); config.apply result outcome `deferred: <reason>` (non-blocking, like `unsupported`) |
| 1.5 | v0.4.0 | config.apply `connectivity` section (`mode`: `adaptive` or `alwaysOn`), the configuration-level counterpart of `device.powerMode` (additive; absent = not managed, so existing revisions don't move; older agents ignore it) |
| 1.6 | v0.5.0 | config.apply `policies.locationServices` and its advertised capability: Device Owners on Android 11 or later turn the global Location service on/off independently of the existing location telemetry mode. |
| 1.7 | v0.5.0 | config.apply `appPermissions` section (per-app `grant`/`deny` of runtime permissions; absent = not managed, an empty list releases every earlier override) + `app.runtimePermissions` capability (additive; sent only to agents that advertise it, under that document's own revision); result keys `appPermissions.<package>.<permission>` with the new non-blocking outcome `not-requested` |
| 1.9 | v0.5.0 | enroll request `enrollAttempt` (optional; a retried enrollment whose response was lost gets its device back, with the same secret; servers before 1.9 ignore it) and `resumeOnly` (optional; the agent's credential recovery, resumes only); enroll response `resumeSupported`; retryable enroll errors `error.agent.enrollment.failed` (rolled back), `error.agent.enrollment.inProgress` (the enrollment couldn't get its locks in time, or too many enrollments with the token are running) and `error.agent.enrollment.deviceLimit` (the customer is at its device limit); `error.agent.enrollment.notResumable` (final for a resume-only request). 1.8 was reserved for a later release and stays unused. |
| 1.10 | v0.5.0 | config.apply / kiosk.enter `theme.backgroundImage.fit` (`fit`: whole, letterboxed; absent = fill) and `focalX`/`focalY` (0..1 of the image, what a fill crop keeps in view; absent = the centre), sent only when not the default (additive: no agent before 0.5.0 draws a background image, so older agents ignore the image and these with it; existing revisions don't move). |
| 1.11 | v0.5.0 | `kiosk.clearPinLockout` command + `kioskClearPinLockout` device capability (additive; the console's Clear PIN lockout; the server holds it from agents that don't advertise the capability). |
| 1.12 | v0.6.0 | check-in response `eventsAccepted` (additive): how many of the request's `events`, counted from the first, the server consumed (stored, or skipped as invalid); the agent resends the rest. Absent (an older server) means the first 100, the most those store, so an agent sends at most 100 events until a response carries it, then up to 500. The check-in request's `protocolVersion` is always sent (it was left out as a default): a database error that stops the events fails the check-in of an agent that doesn't send 1.12 or later, which drops its whole batch on success. Event type `eventsDropped` (open registry): a full agent buffer dropped older events; its `detail` starts with how many. config.apply result key `kiosk.guard` (the agent's kiosk protection, apart from `kiosk`; only ever `deferred: <reason>`, non-blocking; older consoles show the key as is). |
| 1.13 | v0.7.0 | telemetry `dynamic.kioskWaitsFor` (optional: `"setupWizard"` while a configured kiosk that isn't running waits for the device's setup wizard, absent otherwise; older servers and consoles ignore it). A configured kiosk held for the setup wizard reports `kiosk: applied` (agent 0.6.2 reported `deferred: setup wizard not finished: kiosk enters when it is`): `applied` means the configuration's kiosk is the device's, and whether it runs is `kioskActive`. Not a break: both are valid outcomes, and the console reads `applied` together with `kioskActive`. Event type `appsNotHidden` (open registry): apps an enrollment QR's `com.mdmesh.HIDE_PACKAGES` named that the agent kept, each `<package>: <why>`, joined by `; `. Event type `launchersUnhidden` (open registry): launchers that QR hid, shown again after setup since no other launcher was left, in the same form. Also config.apply `policies.modifyAccounts` and its `modifyAccounts` policy capability (additive; older agents report the key `unsupported`): `false` blocks adding and removing accounts (`DISALLOW_MODIFY_ACCOUNTS`), `true` or the key becoming unmanaged lifts the block. Also config.apply `wifiNetworks` section (`ssid`, `security`: open, wep, wpa or wpa3, `password`, `hidden`): the Wi-Fi networks a configuration saves on its devices; the agent removes the ones it saved for an earlier document that this one doesn't list, never the user's own (unless a document saved one with the same name and security over it). Result keys `wifiNetworks.<ssid>`. + `configWifiNetworks` device capability (additive; the server sends the section only to agents that advertise it, so other devices keep their revision; absent = not managed). |
