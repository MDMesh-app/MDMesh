# Capability & command registries (v1)

Open string registries. Adding a row is an additive (MINOR) change. Keep this file in sync
with the agent's capability advertisement and the server's command catalog.

A command's `requiresCapability` is a flattened **token**, not a bare key: the server turns each
advertised key into `policy.<key>`, `network.<key>`, `app.<key>` or `device.<key>` (plus `remote.<tier>` and `oem.knox`;
see `endpoints.md` and `AgentCapabilityTokens`), and delivers a command only if its token is in the
device's set. A command with no `requiresCapability` is always delivered.

## Capability keys

### policy
Advertised only when the device has a working strategy for it (`CapabilityRegistry` in `agent-android/policy`).

| key | meaning | min SDK | notes |
|-----|---------|---------|-------|
| `wifi` | lock/allow the Wi-Fi settings | 24 | `false` = `DISALLOW_CONFIG_WIFI`. Does **not** switch the radio; see `wifiRadio`. From agent 0.7.0, a `config.apply` that omits the key lifts a block when the last saved or delivered document managed the key; a `policy.apply` block on a key no document manages stays. Older agents keep the block, so send `true` to lift. |
| `wifiRadio` | switch the Wi-Fi radio on/off | 24 | 1.4. `WifiManager.setWifiEnabled` (Device Owner is exempt from the API 29 restriction). Off is deferred (outcome `deferred: <reason>`, does not block the document) while Wi-Fi is the only validated non-VPN network, and only tried again on the next config.apply or boot re-apply (a configuration change, reboot or agent update), so devices whose OEM drops mobile data while Wi-Fi is connected never apply it; on API 33 or later off also adds `DISALLOW_CHANGE_WIFI_STATE`, on lifts it, and so does the key becoming unmanaged (radio left as is). Self-heal: if no check-in reaches the server for 30 minutes after Off turned Wi-Fi off (checked on the agent heartbeat), the agent turns Wi-Fi back on, lifts the restriction and holds Wi-Fi on until a document with a revision other than the last delivered one arrives (Off reports `deferred: no connection to the server ...`). It then reports `appliedConfigRevision` = 64 zeros, which matches no configuration, so the server re-sends config.apply after its normal backoff. Device Owner only. |
| `bluetooth` | toggle/lock Bluetooth | 26 | `false` = `DISALLOW_BLUETOOTH`. From agent 0.7.0, a `config.apply` that omits the key lifts a block when the last saved or delivered document managed the key; a `policy.apply` block on a key no document manages stays. Older agents keep the block, so send `true` to lift. Either value can report `deferred: <reason>`: `true` when another admin or the system still blocks Bluetooth, `false` when Android didn't record the block. BLUETOOTH_SCAN auto-grant fails if target app targetSdk<=30 |
| `usbStorage` | block USB mass storage | 24 | `false` = `DISALLOW_USB_FILE_TRANSFER` + `DISALLOW_MOUNT_PHYSICAL_MEDIA`. From agent 0.7.0, a `config.apply` that omits the key lifts a block when the last saved or delivered document managed the key; a `policy.apply` block on a key no document manages stays. Older agents keep the block, so send `true` to lift. Either value can report `deferred: <reason>`: `true` when another admin or the system still blocks USB storage, `false` when Android didn't record the block. |
| `usbDataSignaling` | disable or enable USB data signaling | 31 | 1.14. Token `policy.usbDataSignaling`. Device Owner only on Android 12 (API 31) or later when `canUsbDataSignalingBeDisabled()` (USB HAL 1.3) is true; unsupported devices omit the capability and report `unsupported`. `false` disables USB data signaling via `setUsbDataSignalingEnabled(false)` (charging continues) with readback; `true` or omitting after managing re-enables it with readback. |
| `usbDebugging` | block or turn on USB debugging | 24 | 1.14. Device Owner only. `false` adds `DISALLOW_DEBUGGING_FEATURES` (which also zeroes `ADB_ENABLED` and `adb_wifi_enabled`) and verifies readback. `true` lifts our `DISALLOW_DEBUGGING_FEATURES` restriction first, then sets `Settings.Global.ADB_ENABLED=1` and verifies readback. A `config.apply` that omits the key after managing it clears `DISALLOW_DEBUGGING_FEATURES`, sets `ADB_ENABLED=0`, and on API 30+ sets `adb_wifi_enabled=0`. |
| `installUnknownSources` | block/allow installing apps from unknown sources | 24 | 1.14. Token `policy.installUnknownSources`. Device Owner only. `false` adds `DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY` on API 29+ (`DISALLOW_INSTALL_UNKNOWN_SOURCES` on API 24–28); MDMesh's own silent installs are unaffected. `true` or omitting after managing lifts the block. While the device is in kiosk, unknown sources stay blocked and `true` (or omission) reports `deferred: <reason>` until kiosk ends. |
| `uninstallApps` | block/allow user app uninstalls | 24 | 1.14. Token `policy.uninstallApps`. Device Owner only. `false` adds `DISALLOW_UNINSTALL_APPS`; `true` or omitting after managing lifts the block. MDMesh-initiated `app.uninstall` holds the restriction lifted for the duration of the uninstall (restored afterward, and healed on restart if interrupted); a `false` applied mid-uninstall reports `deferred: <reason>`. |
| `keyguard` | disable or enable the device lock screen | 24 | 1.14. Token `policy.keyguard`. Device Owner only. `false` calls `setKeyguardDisabled(true)` to remove an unsecured swipe lock screen; returns `deferred: <reason>` (never `failed`) when `KeyguardManager.isDeviceSecure` is true. `true` or omitting after managing calls `setKeyguardDisabled(false)` to re-enable the lock screen. |
| `camera` | allow/block all camera access | 24 | `false` disables every camera for the managed user; `true` restores access. From agent 0.5.0, omitting the key after a block also restores access; older agents keep a prior block, so send `true` (Allow) to lift it. Device Owner only. |
| `locationServices` | turn Android Location services on/off | 30 | Device Owner only. While managed, MDMesh also blocks the user from changing the global Location setting; when it becomes unmanaged it restores that Settings control but leaves the current on/off state. This is separate from the `location` telemetry section. |
| `screenshots` | disable screenshots | 24 | `false` = `DevicePolicyManager.setScreenCaptureDisabled(true)`. From agent 0.7.0, a `config.apply` that omits the key lifts a block when the last saved or delivered document managed the key; a `policy.apply` block on a key no document manages stays. Older agents keep the block, so send `true` to lift. |
| `factoryReset` | block/restore the user-initiated factory reset | 24 | `UserManager.DISALLOW_FACTORY_RESET`; Device Owner only; does **not** cover a wipe from recovery mode or fastboot. `device.wipe` lifts it first, since some vendor recoveries enforce it (#222). Not to be confused with `factoryResetProtection` below. From agent 0.7.0, a `config.apply` that omits the key lifts a block when the last saved or delivered document managed the key; a `policy.apply` block on a key no document manages stays. Older agents keep the block, so send `true` to lift. In kiosk the lift waits until kiosk ends, like `true`. |
| `safeBoot` | block/restore rebooting into Safe Mode | 24 | `UserManager.DISALLOW_SAFE_BOOT` (API 23); Device Owner only. Closes the Safe-Mode escape from a kiosk. From agent 0.3.7 the kiosk also blocks Safe Mode itself while in kiosk unless the configuration sends `true`, and every `config.apply` re-checks it last, so a block nothing asks for is lifted (a `policy.apply` block lasts until the next `config.apply`, which includes the re-apply at boot). |
| `modifyAccounts` | block/allow adding and removing accounts | 24 | 1.13. `false` = `DISALLOW_MODIFY_ACCOUNTS`; Device Owner only. Accounts already on the device stay, and an installed authenticator can still add accounts itself. A `config.apply` that omits the key lifts a block when the last saved or delivered document managed the key; a `policy.apply` block on a key no document manages stays. Either value can report `deferred: <reason>`: `true` when another admin or the system still blocks account changes, `false` when Android didn't record the block. |
| `mobileNetworks` | lock/allow mobile network settings | 24 | 1.14. Token `policy.mobileNetworks`. `false` = `DISALLOW_CONFIG_MOBILE_NETWORKS`; Device Owner only. Omitting the key in `config.apply` lifts a block when the last saved or delivered document managed it; readback mismatches report `deferred: <reason>`. |
| `dataRoaming` | block/allow cellular data roaming | 24 | 1.14. Token `policy.dataRoaming`. `false` = `DISALLOW_DATA_ROAMING`; Device Owner only. Omitting the key in `config.apply` lifts a block when the last saved or delivered document managed it; readback mismatches report `deferred: <reason>`. |
| `airplaneMode` | block/allow airplane mode | 28 | 1.14. Token `policy.airplaneMode`. `false` = `DISALLOW_AIRPLANE_MODE`; Device Owner only on Android 9 (API 28) or later (older devices report `unsupported`). Omitting the key in `config.apply` lifts a block when the last saved or delivered document managed it; readback mismatches report `deferred: <reason>`. |
| `tethering` | block/allow portable hotspots and tethering | 24 | 1.14. Token `policy.tethering`. `false` = `DISALLOW_CONFIG_TETHERING`; Device Owner only. Omitting the key in `config.apply` lifts a block when the last saved or delivered document managed it; readback mismatches report `deferred: <reason>`. |
| `outgoingCalls` | block/allow outgoing phone calls | 24 | 1.14. Token `policy.outgoingCalls`. `false` = `DISALLOW_OUTGOING_CALLS`; Device Owner only (emergency calls stay allowed). Omitting the key in `config.apply` lifts a block when the last saved or delivered document managed it; readback mismatches report `deferred: <reason>`. |
| `sms` | block/allow sending and receiving SMS | 24 | 1.14. Token `policy.sms`. `false` = `DISALLOW_SMS`; Device Owner only. Omitting the key in `config.apply` lifts a block when the last saved or delivered document managed it; readback mismatches report `deferred: <reason>`. |
| `networkReset` | block/allow resetting network settings | 24 | 1.14. Token `policy.networkReset`. `false` = `DISALLOW_NETWORK_RESET`; Device Owner only. Omitting the key in `config.apply` lifts a block when the last saved or delivered document managed it; readback mismatches report `deferred: <reason>`. |
| `bluetoothSharing` | block/allow Bluetooth file sharing | 26 | 1.14. Token `policy.bluetoothSharing`. `false` = `DISALLOW_BLUETOOTH_SHARING`; Device Owner only on Android 8.0 (API 26) or later (older devices report `unsupported`). Omitting the key in `config.apply` lifts a block when the last saved or delivered document managed it; readback mismatches report `deferred: <reason>`. |
| `dateTime` | block/allow changing date and time | 28 | 1.14. Token `policy.dateTime`. `false` = `DISALLOW_CONFIG_DATE_TIME`; Device Owner only on Android 9 (API 28) or later (older devices report `unsupported`). Omitting the key in `config.apply` lifts a block when the last saved or delivered document managed it; readback mismatches report `deferred: <reason>`. |
| `systemSettings` | manage system and display settings | 24 | 1.14 (agent 0.7.0). Token `policy.systemSettings`. Device Owner only. Gates the `config.apply.system` section (`screenTimeout`, `timeZone`, `autoTime`, `autoBrightness`, `brightness`, `keepScreenOn`). `autoTime` (API 30+ `setAutoTimeEnabled`, API 24–29 `AUTO_TIME`) and `keepScreenOn` (`STAY_ON_WHILE_PLUGGED_IN`) work on API 24+; `screenTimeout`, `timeZone`, `autoBrightness`, and `brightness` require API 28+ (older devices report `unsupported` per sub-key). Omitting `keepScreenOn` after managing resets `STAY_ON_WHILE_PLUGGED_IN` to `0`; omitting the other sub-keys stops managing them without clobbering user/OS values. |
| `gps` | legacy location toggle | 24 | Not planned: the legacy launcher only asked the user to turn location on or off. Use `locationServices`, which switches Android Location services. |
| `mobileData` | mobile data toggle | 24 | Not planned: the legacy launcher only asked the user to turn mobile data on or off, and a device owner can't switch it. |
| `kioskLockTask` | COSU lock-task kiosk | 24 | Planned: not advertised; kiosk commands are ungated (see below). |
| `password` | screen-lock password complexity and maximum time to lock | 24 | 1.14 (agent 0.7.0). Token `policy.password`. Device Owner only. Gates the `config.apply.passwordPolicy` section (`complexity`: `none`/`low`/`medium`/`high` on API 31+ via `setRequiredPasswordComplexity`, older devices report `unsupported`; `maxTimeToLockSec`: 15..86400s on API 24+ via `setMaximumTimeToLock`, 0 = no limit). Omitting the section after managing it resets complexity to `none` (API 31+) and maximum time to lock to `0`. Compliance telemetry adds `security.passwordCompliant` (`isActivePasswordSufficient()`, API 24+). |
| `passwordComplexity` | legacy alias | 31 | Superseded by `password` above (never advertised). |
| `systemUpdatePolicy` | OS system update policy and freeze periods | 24 | 1.14 (agent 0.7.0). Device Owner only. Gates the `config.apply.systemUpdate` section (`automatic`, `windowed`, `postpone`) and optional `freezePeriods` (API 28+; API 24–27 reports `unsupported` rather than silently dropping freeze periods). Omitting the section after managing it clears the OS update policy (`setSystemUpdatePolicy(null)`). Pending update telemetry adds `security.pendingSystemUpdateAt` (epoch ms, API 26+) and `security.pendingSystemUpdateSecurityPatch` (boolean, API 26+). |
| `factoryResetProtection` | FRP policy | 30 | setFactoryResetProtectionPolicy; does not *prevent* a wipe, it decides whether a wiped device demands a Google account. Not implemented. |

A config.apply document can also carry a server plugin's keys, `x.<pluginId>.<key>` (`policies.x.netaccess.vpn`,
from a `DesiredConfigContributor`, web/EXTENDING.md). They are not capability keys: an agent without a toggle
for one reports it `unsupported` and applies the rest, as for any key it doesn't know. A fork that enforces one adds
the toggle to its agent.

Their values are booleans only, as every other policy: `policies` is a map of booleans on the wire, and the agent
decodes the document strictly, so one value of another type would fail the whole document, not just the key (the
server refuses such a value as the plugin's failure, and sends nothing). Plugin settings that aren't booleans (a
hostname, a VPN profile) are planned as a new top-level section of the document, for example
`"x": {"<pluginId>": {…}}`, filled by a new default method on `DesiredConfigContributor`, so existing plugins keep
working. Old agents ignore an unknown section silently instead of reporting it `unsupported`, so that section comes
with a protocol bump, a capability token and a per-section outcome, in the release that ships it.

### network
Advertised only when the device has a working strategy for it (`CapabilityRegistry.supportedNetworkKeys` in `agent-android/policy`). Flattened server-side to `network.<key>`.

| key | meaning | min SDK | notes |
|-----|---------|---------|-------|
| `privateDns` | global Private DNS (DNS-over-TLS) mode and optional user lock | 29 | 1.14 (agent 0.7.0). Token `network.privateDns`. Device Owner on Android 10 (API 29) or later. Gates the `config.apply.privateDns` section (`mode`: `opportunistic` or `hostname`, `host` canonical ASCII FQDN required iff `hostname`, `lock` boolean holding `DISALLOW_CONFIG_PRIVATE_DNS`; shared vectors in `proto/vectors/private-dns.json`). When `setGlobalPrivateDnsModeSpecifiedHost` returns `PRIVATE_DNS_SET_ERROR_HOST_NOT_SERVING`, reports `deferred: host_not_serving` and periodic 30-minute self-heal retries. Omitting the section after managing it releases `DISALLOW_CONFIG_PRIVATE_DNS` and resets to opportunistic. |

### appManagement
| key | meaning | notes |
|-----|---------|-------|
| `silentInstall` | PackageInstaller silent install/upgrade, single or split APK | Advertised only while the agent is Device Owner. |
| `silentUninstall` | silent uninstall | Planned: not advertised yet. |
| `splitApk` | split/.xapk install | Planned key: not advertised; `app.install` already takes split `parts`. |
| `fdroidCatalog` | can pull from an F-Droid repo | Planned: not advertised yet. |
| `runtimePermissions` | per-app runtime permission grant, denial, and release | 1.7. Device Owner and API 23 or later. The optional `config.apply.appPermissions` section is sent only to agents advertising `app.runtimePermissions`; omission is legacy/no management and an empty array releases MDMesh overrides. |

### remoteControl
Advertised as an object (`tier`, `screenCapture`, `inputInjection`, `transport`). See README. The agent
advertises `tier: "none"` until the `:remote` module is implemented, so no `remote.*` token is emitted yet.

### oem
`vendor`, `knox` (parked tier; `knox` is always `false` for now).

### device
Device actions (`DeviceAction.ADVERTISED_KEYS`). For each, the command type and the token are the same
string, except `configApply` and `kioskClearPinLockout`.

| key | token | command |
|-----|-------|---------|
| `lock` | `device.lock` | `device.lock` |
| `reboot` | `device.reboot` | `device.reboot` |
| `lockscreenMessage` | `device.lockscreenMessage` | `device.lockscreenMessage` |
| `alert` | `device.alert` | `device.alert` |
| `ring` | `device.ring` | `device.ring` |
| `ringStop` | `device.ringStop` | `device.ringStop` |
| `passcodeReset` | `device.passcodeReset` | `device.passcodeReset` |
| `wipe` | `device.wipe` | `device.wipe` |
| `powerMode` | `device.powerMode` | `device.powerMode` |
| `locationMode` | `device.locationMode` | `device.locationMode` |
| `configApply` | `device.configApply` | `config.apply` |
| `locationOff` | `device.locationOff` | `device.locationMode` with `mode: "off"` (1.4: the agent honours `off`; older agents read it as passive) |
| `kioskClearPinLockout` | `device.kioskClearPinLockout` | `kiosk.clearPinLockout` (1.11, agent 0.5.0) |
| `organization` | `device.organization` | gates the `config.apply.organization` section (1.14, agent 0.7.0, Device Owner: `name` requires API 26+, lock-screen text and short/long support messages API 24+); advertised dynamically when Device Owner |
| `connectivitySchedule` | `device.connectivitySchedule` | gates the `config.apply.checkInSchedule` section (1.15, agent 0.7.1): local-time connectivity schedule window and relative `state.quietInSec` / `state.quietForSec` reporting |

## Command types

`requiresCapability` is what the console or server sets when it queues the command.

Order: the server delivers a device's pending commands in the order it queued them, and the agent runs a batch in
delivery order, one at a time. Enrollment queues nothing. Each check-in queues `config.apply` (when the device's
configuration changed or it has none applied) before the `app.install` commands its configuration's apps need, so on
the first check-in the configuration, and with it the kiosk, usually comes before the downloads. This is best effort,
not a guarantee: when building or queueing `config.apply` fails, when a concurrent check-in queued it first (and so
delivers it in its own response), or when a command is held back at delivery and sent on a later check-in, the apps
can arrive first or alone. Agents must not rely on the order: each command stands on its own.

| type | requiresCapability | payload (sketch) |
|------|--------------------|------------------|
| `config.sync` | — | none (triggers a full reconcile); no console or server sender yet |
| `config.apply` | `device.configApply` | desired-state document, see `payloads/config-apply.schema.json`; result detail is `payloads/config-apply-result.schema.json`; the `connectivity` section (1.5) sets the same modes as `device.powerMode` for a whole configuration |
| `policy.apply` | `policy.<key>` (e.g. `policy.wifi`) | `{ policy: "wifi", value: false }` |
| `app.install` | `app.silentInstall` | `{ url, packageName, versionCode, sha256, runAfterInstall }`, or `parts: [{ url, sha256 }]` instead of `url`/`sha256` for a split APK; `sha256` (hex) is required while the check-in says `installIntegrity: "required"` (1.3) |
| `app.uninstall` | — | `{ packageName }`; no console or server sender yet |
| `apps.scan` | — | none; result detail is `{ apps: [...] }` |
| `apps.icons` | — | `{ packages: [...] }`; result detail is `{ icons: [{ pkg, pngBase64 }] }` |
| `kiosk.enter` | — | `{ mode, allowedPackages, pinPackage, features, exitMode, password, theme }` (`KioskApplyPayload`); `features.lockButtons` blocks the power menu, `features.lockVolume` (1.4) blocks volume changes and mutes while in kiosk; `theme.title` (1.14, agent 0.7.0, max 80 chars) controls launcher header text (absent = agent default, `""` = hide header, non-empty = custom title); `theme.backgroundImage` `{ url, sha256 }` (agent 0.5.0) is an image the agent downloads only over HTTPS (an `http://` URL, which the server queues as-is on an HTTP-only install, is refused and the agent keeps `theme.backgroundColor`), checks by SHA-256 (at most 10 MB and 16 megapixels) and draws behind the launcher, keeping `theme.backgroundColor` on any failure; 1.10 adds optional `fit` (`fit`) and `focalX`/`focalY` (0..1), sent only when not the default (fill, centre); the server refuses a `password` that isn't 6 to 12 digits (or empty), and replaces `"configuredPin": true` (an admin request, never sent to the agent) with the target device's own configuration PIN; `{ "configured": true }` (admin API only, never on the wire) is Return to configured kiosk: the server sends the device's configuration kiosk, the same block `config.apply` carries, built when the device picks the command up |
| `kiosk.exit` | — | none |
| `kiosk.clearPinLockout` | `device.kioskClearPinLockout` | none (1.11): clears the exit PIN's wrong-PIN count and any lockout; the device stays in kiosk. Result `done` with a detail saying what it cleared (also when there was nothing), `failed` when the cleared count couldn't be saved |
| `device.lock` | `device.lock` | none |
| `device.reboot` | `device.reboot` | none (DO). The agent saves `done: rebooting` before the reboot and sends it on the first check-in after boot; a refusal (such as during a phone call) is `failed` with a plain detail |
| `device.lockscreenMessage` | `device.lockscreenMessage` | `{ message }` (empty clears it). Ad-hoc one-shot write; when a configuration sets `organization.lockScreenInfo`, the next `config.apply` reconcile restores the configured text. |
| `device.alert` | `device.alert` | `{ title?, body }` |
| `device.ring` | `device.ring` | `{ durationMs? }` |
| `device.ringStop` | `device.ringStop` | none |
| `device.passcodeReset` | `device.passcodeReset` | `{ newPassword }` (empty clears it) |
| `device.wipe` | `device.wipe` | none |
| `device.powerMode` | `device.powerMode` | `{ mode: "adaptive" \| "alwaysOn" }` |
| `device.locationMode` | `device.locationMode` (`device.locationOff` for `off`) | `{ mode: "passive" \| "active" \| "off" }`; `off` (1.4) reads no location at all |
| `app.launch` | — | `{ packageName, activity? }`. Planned: no agent handler yet (a device replies `unsupported`). |
| `remote.startSession` | `remote.view` or `remote.control` | `{ sessionId, signaling: {...}, mode: "view"\|"control" }`. Planned: no agent handler yet. |
| `remote.stopSession` | — | `{ sessionId }`. Planned: no agent handler yet. |

Per-type payload JSON Schemas go in `proto/payloads/` as the registry grows.

## Provisioning admin-extras keys

Read by the agent from the QR's (or NFC's) `PROVISIONING_ADMIN_EXTRAS_BUNDLE`, or from the
`com.mdmesh.agent.action.ADB_ENROLL` broadcast to
`com.mdmesh.agent.provisioning.AdbEnrollReceiver` (gated by `android.permission.DUMP`), before it
first reaches the server. The same rules as the rest of the contract: a key is never renamed,
removed or repurposed, new keys are optional, and an agent ignores a key it doesn't know. Values
are strings; a list is comma-separated.

| key | meaning | first agent | min SDK |
|-----|---------|-------------|---------|
| `com.mdmesh.ENROLL_TOKEN` | the enrollment code | 0.1.0 | 24 |
| `com.mdmesh.SERVER_URL` | the server the agent enrolls with | 0.1.0 | 24 |
| `com.mdmesh.HIDE_PACKAGES` | system apps to hide during setup (`EnrollmentHiddenApps`); absent ones and those setup needs are left out | 0.7.0 | 31 |

### ADB enrollment broadcast (`com.mdmesh.agent.action.ADB_ENROLL`)

Requires `com.mdmesh.SERVER_URL` and `com.mdmesh.ENROLL_TOKEN` string extras on an unenrolled
Device-Owner agent. Returns a non-zero broadcast result code and short `data=` string so callers
can distinguish every outcome from `result=0` (receiver did not run):

| result code | `data=` | meaning |
|-------------|---------|---------|
| `-1` (`RESULT_ENROLLING`) | `enrolling` | server URL and token saved, baseline applied, check-in scheduled |
| `2` (`RESULT_NOT_DEVICE_OWNER`) | `not_device_owner: run dpm set-device-owner first` | agent is not Device Owner |
| `3` (`RESULT_INVALID_ARGS`) | `missing_server_url` / `invalid_server_url` / `missing_enroll_token` / `invalid_action` | missing or invalid broadcast extras |
| `4` (`RESULT_ALREADY_ENROLLED`) | `already_enrolled` | device already holds server-issued credentials |
| `5` (`RESULT_BUSY`) | `busy: enrollment already in progress, run again` | `EnrollmentLock` remained held past the wait timeout |
| `6` (`RESULT_ERROR`) | `error: failed to persist enrollment` | storage error while persisting enrollment state |
