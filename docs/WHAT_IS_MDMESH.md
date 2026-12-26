# What is MDMesh

<sub>[← README](../README.md) · **What is MDMesh** · [Install](INSTALL.md) · [How phones reach it](HOSTING.md) · [First sign-in](FIRST_SIGN_IN.md) · [Enroll a device](ENROLL.md)</sub>

MDMesh manages the Android phones and tablets your organization owns, from a server you run yourself. You set a device
up by scanning a QR code, and from then on you control its settings, apps and kiosk mode from a web console.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="readme/hero-dark.webp">
  <img src="readme/hero-light.webp" alt="The Overview page of the console: device counts by status, the devices that need attention, and sync status per configuration">
</picture>

## Who it's for

MDMesh fits kiosks, scanners, field devices and other Android devices that:

- belong to your organization;
- run Android 7.0 or later;
- can be factory-reset, because that is how a device enrolls.

MDMesh is open source under Apache-2.0, with no paid edition. You need a Linux server and an address your devices can
reach over HTTPS.

## The three parts

| Part | Where it runs | What it does |
|---|---|---|
| **Server** | Your machine, with Docker or without | Keeps the devices, configurations and app list in a PostgreSQL database, and the APKs you upload on its disk |
| **Console** | Your browser | Where you enroll devices, change their settings and see what each one reports |
| **Agent** | Each device | Applies the settings, installs the apps and reports back. It is the device's **Device Owner**, the Android role that lets it do this |

## How they talk

1. You change a **configuration**, the set of apps and rules a group of devices follows, and select **Save and apply**.
2. The server wakes the devices that use it, over a connection their agents keep open to the server. A device that is
   offline or asleep gets the change at its next check-in.
3. Each device applies the settings and reports each one as applied, failed, deferred or not supported.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="readme/how-it-works-dark.svg">
  <img src="readme/how-it-works-light.svg" alt="A configuration change goes from the console's Save and apply button to an Android device, which applies it and shows Applied">
</picture>

The agent opens every connection itself, so your server needs an address the devices can reach, but the devices don't
need one. [How a configuration reaches devices](ASSIGN_CONFIGURATION.md#how-a-configuration-reaches-devices) has the
timing.

## What it doesn't do

- **Personal phones and work profiles.** MDMesh manages the whole device, never a part of it.
- **Google Play management.** The Play Store stays on the device, but to install an app from MDMesh you supply its APK.
- **Devices already in use, as they are.** A device has to be factory-reset to enroll.

**Next:** [Install MDMesh](INSTALL.md)
