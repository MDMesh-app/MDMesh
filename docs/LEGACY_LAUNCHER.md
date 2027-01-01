# Moving from the legacy launcher

<sub>[← README](../README.md) · [Install](INSTALL.md) · [Updating](UPDATING.md) · [Operations](OPERATIONS.md) · [Accounts](USER_MANAGEMENT.md) · [Devices](DEVICES.md) · [Configurations](CONFIGURATIONS.md) · [Kiosk mode](KIOSK.md) · **Moving from the legacy launcher**</sub>

This page is for operators whose devices ran the legacy launcher (`com.hmdm.launcher`), the app devices ran before
the MDMesh agent, or whose configurations came from the upstream project's database. It lists what to set again,
what MDMesh applies differently, what isn't there yet, what isn't planned and what is gone. For the settings
themselves, start at [Configurations](CONFIGURATIONS.md).

The MDMesh agent doesn't apply the settings in a configuration's collapsed **Legacy launcher settings** section. They
stay stored, and only devices that still run the legacy launcher read them, on a server with `LEGACY_DEVICE_API=1`
([Configuration reference](SETTINGS.md#configuration-reference)). On such a server, keep those devices in
configurations that no MDMesh agent device or enrollment code uses
([the v0.5.1 notes](UPGRADING_OLDER.md#v051)).

To move a device to the MDMesh agent, factory reset it. Then enroll it with the QR code on the **Enroll** page
([Enroll your first device](ENROLL.md)). Without a QR code, enroll it from a computer
([Enroll over ADB](ENROLL.md#enroll-over-adb)).

## Settings to set again

A value stored for the legacy launcher isn't applied the way it was. Set each of these again in the configuration.
Passcode, screen, time zone, OS update and kiosk title settings need agent 0.7.0 and start as **Not managed**, or as
**Default** for the kiosk title. The stored values stay under **Legacy launcher settings**, for you to reuse.

| Legacy launcher setting | In MDMesh | What to do |
|---|---|---|
| **Content app** (the kiosk app) | The kiosk app is **Main app**. A configuration carried over keeps its kiosk app in **Content app**, and nothing moves it. | Choose the app as **Main app**. MDMesh pins it full-screen only when it is the only kiosk app. |
| Admin password | Devices use a stored password as the **Kiosk exit PIN**, and the editor warns about it. | Set a new PIN of 6 to 12 digits. |
| **Lock volume (legacy)** | **Lock volume buttons (kiosk)** blocks volume changes in kiosk only, and Android mutes the device while it does. It starts off. | Turn on **Lock volume buttons (kiosk)**. |
| **App permissions** (grant all, ask or deny location, ask for everything) | Per-app **Grant** and **Deny** rules, where **Deny** wins. Without a rule, apps MDMesh installs get the permissions they declare without a prompt ([details](KIOSK_SETTINGS.md#app-permissions-outside-kiosk)). | Add rules to the apps that need them ([Apps](CONFIGURATIONS.md#apps)). |
| **Passcode quality** | **Passcode complexity** (Android 12 or later) and **Auto-lock timeout** ([details](CONFIGURATION_SETTINGS.md#passcode-complexity-and-auto-lock)). | Choose a complexity. |
| **Manage screen timeout**, **Time zone** | **Screen timeout** and **Time zone** (Android 9 or later; [details](CONFIGURATION_SETTINGS.md#date-time-and-display)). | Set each again. |
| **Auto brightness**, **Brightness** | **Adaptive brightness** and **Screen brightness** (Android 9 or later). | Set each again. |
| **Keep screen on** | **Keep screen on while plugged in** keeps the screen awake while the device charges, in kiosk or not. | Turn it on. |
| **System updates** | **OS update policy**, with freeze periods ([details](CONFIGURATIONS.md#os-updates)). | Choose a policy. |
| **Launcher header**, **Header template** | **Kiosk title** ([Launcher look](KIOSK_SETTINGS.md#launcher-look)). | Choose **Default**, **Custom** or **Hidden**. |
| Wi-Fi on or off | The stored Wi-Fi value is the **Wi-Fi settings** setting, which locks the Wi-Fi settings screen. A stored "off" locks that screen on devices. | Set **Wi-Fi radio** to turn Wi-Fi on or off. To unlock the screen, set **Wi-Fi settings** to **Allow**. |

## Settings MDMesh applies differently

| Legacy launcher | MDMesh |
|---|---|
| Kiosk mode | MDMesh's own lock-task kiosk ([Kiosk mode](KIOSK.md)). The legacy launcher's lock-task kiosk was part of the upstream project's paid edition. |
| **Allow stock launcher** | MDMesh takes the Home screen only while a device is in kiosk. Outside kiosk, the device keeps its own launcher. |
| Background color, text color, icon size | Applied to the kiosk launcher, while kiosk mode is on. |
| **Background image URL** | **Background image** takes an uploaded file only, not a web address ([Launcher look](KIOSK_SETTINGS.md#launcher-look)). |
| **Bluetooth** on or off | **Bluetooth** has Block and Allow. Allow lifts a block, but doesn't turn Bluetooth on. |
| **GPS / location** | The legacy launcher asked the device user to turn location on or off. **Location services** switches it, on Android 11 or later. |
| **Remove** an app from a configuration | The app leaves the configuration but stays installed on devices. |
| Push options and keep-alive | **Connectivity**: **Battery-saver** holds the live connection while the screen is on or the device charges, and **Always-on** holds it on battery too. |
| Messages to devices | **Send alert** shows a message on the device, with no read status. |
| Plugins | Plugins have no console screens. The audit log is recorded in the server log and the database ([Server logs](OPERATIONS.md#server-logs)). |
| Server address | Give devices an `https://` address. With `http://`, the agent can't reach the server on Android 9 and later ([Security notes](SERVER_SECURITY.md#security-notes)). |

## Not there yet

When a configuration setting in this table comes back, other than managed app configuration, it starts as **Not
managed**. The editor keeps showing the value stored for the legacy launcher under **Legacy launcher settings**, for you
to reuse. That stored value doesn't apply on its own.

| Legacy launcher | Plan |
|---|---|
| Application settings (managed app configuration) | A 0.7.x release ([#221](https://github.com/MDMesh-app/MDMesh/issues/221)). Stored values are kept. |
| **Manage volume**, **Volume (%)** | A 0.7.x release. |
| **Migrate to server URL** (moving devices to a new server address) | A 0.7.x release ([#324](https://github.com/MDMesh-app/MDMesh/issues/324)). |
| A second server address for failover | A 0.7.x release. List the addresses in `AGENT_ADDRESSES` ([Server](SETTINGS.md#server)); devices don't use the list yet. |
| Running an app after a configuration install | A 0.7.x release. To launch an app once after installing it, select **Deploy** on the app in **Apps**, then **Install once** and **Launch the app after install**. |
| Device groups in the console: a group column, filter and page | A 0.7.x release ([#122](https://github.com/MDMesh-app/MDMesh/issues/122)). |
| Keeping a device's record when it enrolls again | A 0.7.x release ([#197](https://github.com/MDMesh-app/MDMesh/issues/197)). A re-enrolled device gets a new record. |
| Editing a device's custom fields | A 0.7.x release. |
| Password recovery from the sign-in page | A 0.7.x release. An account administrator can set another account's password, and only a super-admin can for a super-admin ([Users and roles](USER_MANAGEMENT.md)). A sole administrator has no way back in from the console. |
| Signing users out when idle | A 0.7.x release. A stored idle time isn't applied, and the console has no control for it. |
| Two-factor sign-in | Planned for a later release. |
| Web links and intent shortcuts in a configuration's apps | Planned for a later release. The app library and configurations show installable apps only. |
| Device logs and telemetry history for MDMesh agents | Planned for a later release. A device's page shows its latest telemetry. |
| Device CA certificates | Planned ([#199](https://github.com/MDMesh-app/MDMesh/issues/199)). |
| Hiding or suspending apps for a whole configuration | Planned. |
| **Screen orientation**, **Show Wi-Fi on error**, starting apps at boot, **Schedule app updates**, **Download updates over** | Planned. |
| Global HTTP proxy | Planned. |

## Not planned

These legacy launcher features have no plan to come back. If you need one, ask in an
[issue](https://github.com/MDMesh-app/MDMesh/issues).

| Legacy launcher | In MDMesh | Instead |
|---|---|---|
| **Android restrictions** (free text) | MDMesh applies only the restrictions it has a setting for. | The **Restrictions** settings. More are requested in [#338](https://github.com/MDMesh-app/MDMesh/issues/338). |
| **Permissive mode**, **Allowed app classes** | MDMesh has no allowlist of apps or settings screens outside kiosk. | Kiosk mode allows apps by package. |
| Shell commands, broadcasts and custom push messages | MDMesh has no such device commands. | The device actions on a device's page, such as **Lock**, **Reboot** and **Send alert**. |
| The launcher's own home screen outside kiosk: **Show status bar**, **Keep apps foreground**, **Lock status bar** | MDMesh doesn't take the Home screen outside kiosk. | The kiosk launcher. In kiosk, **Notifications** set to **Block** keeps the notification shade closed. |
| Apps with a Play Store (`market://`) or on-device (`file:///`) link | MDMesh installs apps from `http://` and `https://` links only. It skips the others without a message. | Upload the APK to the app library. |

## Gone

These legacy launcher features won't come back.

| Legacy launcher | Why | Instead |
|---|---|---|
| **Mobile data** | The legacy launcher only asked the device user to turn mobile data on or off. A device owner can't switch it. | **Mobile network settings** allows or blocks changing them on the device (agent 0.7.0). |
| **Enroll over mobile data**, **Require encryption**, **Event receiver**, **QR admin extras** | They were entries of the legacy launcher's QR code. MDMesh's enrollment QR names its own admin app and download, and always skips the encryption step. | For mobile data during setup, add `"android.app.extra.PROVISIONING_USE_MOBILE_DATA": true` to **Extra QR parameters** ([Enrollment](CONFIGURATION_SETTINGS.md#enrollment)). |
| Files sent to device paths | Won't come back ([#143](https://github.com/MDMesh-app/MDMesh/issues/143)). | Managed app configuration, once it is there ([#221](https://github.com/MDMesh-app/MDMesh/issues/221)). |
| **Default launcher design** | MDMesh's kiosk launcher has its own look. | **Kiosk appearance**. |
| **Lock safe settings**, **Block location permission** | The legacy launcher never applied them either. | **Safe Mode** under **Restrictions**, and a **Deny** rule for an app's location permission. |
| Self-signup | Its routes answer 404. | Create accounts in **Settings → Users & roles**. |
