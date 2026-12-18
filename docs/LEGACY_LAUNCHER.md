# Moving from the legacy launcher

<sub>[← README](../README.md) · [Deploy](../DEPLOY.md) · [Upgrading](UPGRADING.md) · [Operations](OPERATIONS.md) · [Configurations](CONFIGURATIONS.md) · [Kiosk mode](KIOSK.md) · **Moving from the legacy launcher**</sub>

This page is for operators whose devices ran the legacy launcher, the Headwind MDM launcher app
(`com.hmdm.launcher`), or whose configurations came from the upstream project's database. It lists what to set
again, what MDMesh applies differently, what isn't there yet and what is gone. For the settings themselves, start at
[Configurations](CONFIGURATIONS.md).

The MDMesh agent applies only the settings in a configuration's main sections. The settings that only the legacy
launcher read stay stored in the collapsed **Legacy launcher settings** section, and no device applies them
([Legacy launcher settings](CONFIGURATIONS.md#legacy-launcher-settings)).

## Settings to set again

A value stored for the legacy launcher doesn't carry over to these settings. Set each one again in the configuration.

| Legacy launcher setting | In MDMesh | What to do |
|---|---|---|
| **Content app** (the kiosk app) | The kiosk app is **Main app**. A configuration carried over keeps its kiosk app in **Content app**, and nothing moves it. | Choose the app as **Main app**. MDMesh pins it full-screen only when it is the only kiosk app. |
| **Lock volume (legacy)** | **Lock volume buttons (kiosk)** blocks volume changes in kiosk only. It starts off. | Turn on **Lock volume buttons (kiosk)**. |
| **App permissions** (grant all, ask or deny location, ask for everything) | Per-app **Grant** and **Deny** rules under each app. In kiosk, apps get what they ask for unless a rule says **Deny**. | Add permission rules to the apps that need them ([Apps](CONFIGURATIONS.md#apps)). |
| Wi-Fi on or off | The old Wi-Fi setting, now **Wi-Fi settings**, locks the Wi-Fi settings screen. A stored "off" now means "locked". | Set **Wi-Fi radio** to turn Wi-Fi on or off. |
| Run the app after install | Configuration installs don't launch the app. | To launch an app once after installing it, select **Deploy** on the app in **Apps**, then **Push to devices** and **Launch the app after install**. |

## Settings MDMesh applies differently

| Legacy launcher | MDMesh |
|---|---|
| Kiosk mode | MDMesh's own lock-task kiosk, with an exit PIN of 6 to 12 digits ([Kiosk mode](KIOSK.md)). The legacy launcher's lock-task kiosk was part of the upstream project's paid edition. |
| Home screen | MDMesh takes the Home screen only while a device is in kiosk. Outside kiosk, the device keeps its own launcher. |
| Background color, text color, icon size | Applied to the kiosk launcher, while kiosk mode is on. |
| Background image URL | **Background image** takes an uploaded file only, not a web address ([Launcher look](KIOSK.md#launcher-look)). |
| Bluetooth on or off | **Bluetooth** has Block and Allow. Allow lifts a block, but doesn't turn Bluetooth on. |
| GPS / location | The legacy launcher only asked the device user to turn location on. **Location services** turns it on or off itself, on Android 11 or later. |
| **Remove** an app from a configuration | The app leaves the configuration but stays installed on devices ([#147](https://github.com/MDMesh-app/MDMesh/issues/147)). |
| Push options and keep-alive | Agents keep a live connection to the server. **Connectivity** sets how quickly commands reach a locked phone on battery. |
| Messages to devices | **Send alert** shows a message on the device. The console keeps no message history and no read status. |
| Plugins | Plugins have no console screens. The audit log is still recorded in the server log and the database ([Server logs](OPERATIONS.md#server-logs)). |
| Server address | Give devices an `https://` address. With `http://`, the agent can't reach the server on Android 9 and later ([Security notes](OPERATIONS.md#security-notes)). |

## Not there yet

When one of these settings comes back, it starts as not managed. The editor then shows the value stored for the
legacy launcher beside it, for you to reuse. A stored value doesn't apply on its own.

| Legacy launcher | Plan |
|---|---|
| Application settings (managed app configuration) | A 0.7.x release ([#221](https://github.com/MDMesh-app/MDMesh/issues/221)). Stored values are kept, but not sent to devices. |
| **Passcode quality** | A 0.7.x release ([#153](https://github.com/MDMesh-app/MDMesh/issues/153)). |
| Brightness, screen timeout, volume level, time zone | A 0.7.x release ([#468](https://github.com/MDMesh-app/MDMesh/issues/468)). |
| **System updates** | A 0.7.x release ([#160](https://github.com/MDMesh-app/MDMesh/issues/160)). |
| **Migrate to server URL** (moving devices to a new server address) | A 0.7.x release ([#324](https://github.com/MDMesh-app/MDMesh/issues/324)). |
| Enrolling a device without a QR code | A 0.7.x release ([#196](https://github.com/MDMesh-app/MDMesh/issues/196)). |
| Device groups in the console: a group column, filter and page | A 0.7.x release ([#122](https://github.com/MDMesh-app/MDMesh/issues/122)). |
| Keeping a device's record when it enrolls again | A 0.7.x release ([#197](https://github.com/MDMesh-app/MDMesh/issues/197)). Today a re-enrolled device gets a new record. |
| Kiosk header line | A 0.7.x release ([#253](https://github.com/MDMesh-app/MDMesh/issues/253)). |
| Password recovery from the sign-in page | A 0.7.x release. Until then, an account administrator sets a new password in **Settings → Users & roles** ([Users and roles](USER_MANAGEMENT.md)). |
| Signing users out when idle | A 0.7.x release. A stored idle time isn't applied, and the console has no control for it. |
| Running an app after a configuration install | A 0.7.x release. |
| Two-factor sign-in | Planned for a later release. |
| Editing a device's custom fields | A 0.7.x release. |
| Device CA certificates | Planned ([#199](https://github.com/MDMesh-app/MDMesh/issues/199)). |
| Hiding or suspending apps for a whole configuration | Planned. |
| **Keep screen on**, **Screen orientation**, **Show Wi-Fi on error**, starting apps at boot, app-update windows, Wi-Fi-only downloads | Planned. |
| Global HTTP proxy | Planned. |

## Gone

| Legacy launcher | Why | Instead |
|---|---|---|
| **Mobile data** | The legacy launcher only asked the device user to turn mobile data on. A device owner can't switch it. | None. |
| **Enroll over mobile data**, **Require encryption**, **Event receiver**, **QR admin extras** | They were entries of the legacy launcher's QR code. MDMesh's enrollment QR names its own admin app and download, and always skips the encryption step. | For mobile data during setup, add `"android.app.extra.PROVISIONING_USE_MOBILE_DATA": true` to **Extra QR parameters** ([Enrollment](CONFIGURATIONS.md#enrollment)). |
| **Android restrictions** (free text) | MDMesh applies only the restrictions it has a setting for. | The **Restrictions** settings. Ask for others in [#338](https://github.com/MDMesh-app/MDMesh/issues/338). |
| **Permissive mode**, **Allowed app classes** | Neither is applied. | Kiosk mode allows apps by package. |
| Files sent to device paths | Not planned ([#143](https://github.com/MDMesh-app/MDMesh/issues/143)). | Managed app configuration carries settings to apps. |
| Shell commands, broadcasts and custom push messages | MDMesh has no such device commands. | The device actions on a device's page, such as Lock, Reboot and **Send alert**. |
| The launcher's own home screen outside kiosk: **Launcher header**, **Show status bar**, **Keep apps foreground**, **Lock status bar** | MDMesh doesn't take the Home screen outside kiosk. | The kiosk launcher and **Kiosk appearance**. In kiosk, **System info** shows the status bar. |
| **Lock safe settings**, **Block location permission** | The legacy launcher never applied them either. | **Safe Mode** under **Restrictions**. |
| Apps with a Play Store (`market://`) or on-device (`file:///`) link | MDMesh installs apps from `http://` and `https://` links only. Other apps are skipped without a message. | Upload the APK to the app library. |
