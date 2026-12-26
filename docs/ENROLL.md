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

## What's next

You have a server and a managed device. From here:

- [Configurations](CONFIGURATIONS.md): choose the apps and settings your devices get.
- [Set up kiosk mode](KIOSK.md): lock a device to one app, or a few.
- [Devices](DEVICES.md): see what a device reports, and ring, lock or reset it.
- [Backups and recovery](RECOVERY.md): be ready before you depend on it.

For agent development, a debug build can also become Device Owner over adb with `adb shell dpm set-device-owner` ([the
agent's adb steps](../agent-android/README.md#adb-device-owner-dev-enrollment-loop)).
