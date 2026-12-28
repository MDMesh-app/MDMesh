# Enroll your first device

<sub>[← README](../README.md) · [What is MDMesh](WHAT_IS_MDMESH.md) · [Install](INSTALL.md) · [How phones reach it](HOSTING.md) · [First sign-in](FIRST_SIGN_IN.md) · **Enroll a device**</sub>

You enroll a device by scanning a QR code during its setup. You need an Android device (Android 7.0 or later) that you
can factory-reset, and the console open at the address your phones will use.

> [!WARNING]
> A factory reset erases everything on the device.

1. In the console, open **Enroll** and choose a configuration. The page shows its QR code.
2. Factory-reset the device, or start with one fresh from the box.
3. On the first welcome screen, tap the same spot six times to open the QR scanner.
4. Scan the code, and connect to Wi-Fi if the device asks.
5. Wait a few minutes while the agent installs. The device then appears on the **Enroll** page and under **Devices**.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="readme/page-enroll-dark.webp">
  <img src="readme/page-enroll-light.webp" alt="The Enroll page: choose the configuration, the number of devices and how long the code is valid on the left, scan the QR code on the right">
</picture>

The device enrolls as Device Owner, so MDMesh manages the whole device.

## Enroll many devices with one code

An enrollment code is single-use and valid for 24 hours by default. To set up a batch, one code can enroll up to 100
devices and stay valid for 30 days (the API allows up to 1000 devices).

Anyone who has a batch code can enroll a device with it. **Stop all codes** on the same page ends every code that still
works.

To have devices join your Wi-Fi during setup, the page can put the network in the code
([Enrollment settings](CONFIGURATION_SETTINGS.md#enrollment)).

## If the page shows a warning

The QR code holds the address the console is open at, and a device keeps it until a factory reset. The page warns when
that address is localhost, `http://`, a local address or not your `BASE_URL`. Open the console at your `BASE_URL`, then
use the code it shows.

If the page says no agent is served, the phone has nothing to install:
[The agent the server hands out](SERVER_SECURITY.md#the-agent-the-server-hands-out).

## Enroll over ADB

On a device without a QR scanner (an AOSP board, signage player, or emulator), open **Enroll**, choose a
configuration, and switch to the **ADB** tab to copy ready-to-run commands filled with your server address, a
minted enrollment code, and the configuration's `usbDebugging` policy outcome.

On a fresh device with no accounts, install the agent APK, bind it as Device Owner, and hand it the server address
and enrollment code:

```bash
adb install -r mdmesh-agent.apk
adb shell dpm set-device-owner com.mdmesh.agent/com.mdmesh.agent.admin.AdminReceiver
adb shell am broadcast --include-stopped-packages \
  -a com.mdmesh.agent.action.ADB_ENROLL \
  -n com.mdmesh.agent/com.mdmesh.agent.provisioning.AdbEnrollReceiver \
  --es com.mdmesh.SERVER_URL https://mdm.example.com \
  --es com.mdmesh.ENROLL_TOKEN <token>
```

Pass `--include-stopped-packages` so Android delivers the broadcast to a freshly installed agent
that has never been opened, and always write the full component class names. Expect
`result=-1, data="enrolling"` (a `result=0` with no `data=` means the receiver did not run;
non-zero error codes report `not_device_owner`, missing/invalid arguments, `already_enrolled`, or
`busy`). If a mistyped address or expired code stalls before enrollment completes, run the
broadcast again with a fresh code to replace the unconsumed pending token.

Turn **USB debugging** off after enrolling until your configuration's `usbDebugging` policy keeps
ADB disabled.

## What's next

You have a server and a managed device. From here:

- [Configurations](CONFIGURATIONS.md): choose the apps and settings your devices get.
- [Set up kiosk mode](KIOSK.md): lock a device to one app, or a few.
- [Devices](DEVICES.md): see what a device reports, and ring, lock or reset it.
- [Backups and recovery](RECOVERY.md): be ready before you depend on it.

For debug-build ADB steps (using the `.debug` application ID), see [the agent's adb
steps](../agent-android/README.md#adb-device-owner-dev-enrollment-loop).
