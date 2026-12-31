# Find a device

<sub>[← README](../README.md) · **Find a device** · [Remote actions](REMOTE_ACTIONS.md) · [Location](LOCATION.md) · [Update the agent](UPDATE_AGENT.md)</sub>

<a id="devices"></a>Once a device is enrolled ([enrolling devices](ENROLL.md)), the console shows what it reports and lets you act on it.
The **Devices** page lists every device with its status. Search, filters and sorting narrow the list.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="readme/page-devices-dark.webp">
  <img src="readme/page-devices-light.webp" alt="The Devices page: search and filters above a list of devices, each with its status, configuration, Android version and when it was last seen">
</picture>

The **Overview** lists the devices that need attention. A row has a button when the next step is a sync or an agent
update.

## Device status

Each device shows one presence status across **Overview**, **Devices**, and its device page:

| Status | Meaning |
|---|---|
| **Online** | Checked in within 30 minutes with no configuration problem. |
| **Needs attention** | Online, with a failed, out-of-sync, or deferred configuration, or an older agent. |
| **Outside schedule** | Inside quiet hours, or waiting for check-in within 30 minutes after window opening ([Connectivity schedule](CONFIGURATION_SETTINGS.md#connectivity-schedule)). |
| **Offline** | No check-in for over 30 minutes outside quiet hours, or already offline before window close. |
| **Wiped** | The server delivered a factory reset, so the device no longer reports. |

Only devices seen within 30 minutes of window close, or during quiet hours, show **Outside schedule**. A device that
went offline earlier in the day stays **Offline** overnight. If a quiet device does not check in within 30 minutes
after its window opens, its status changes to **Offline**.

## The device page

Select a device to open its page. It has tabs for remote actions, telemetry (hardware, battery, storage, and network
details including Wi-Fi MAC, randomized MAC, IP, gateway, DNS and signal diagnostics), apps, activity and location.

The **Apps** tab lists the device's apps that have a launcher icon, from its latest scan. It has a search and a CSV
export.

To limit who can act on which devices, see [Accounts](USER_MANAGEMENT.md). The
[audit log](OPERATIONS.md#server-logs) holds what each console user did, and from where.

## Reported devices

These are devices people named in an issue. The list isn't a compatibility test: a device that isn't here may work
just as well.

| Model | Android | Reported | Issue | Status |
|---|---|---|---|---|
| iiyama TW1025LASC | 16 | RustDesk doesn't start after a reboot with kiosk mode on | [#336](https://github.com/MDMesh-app/MDMesh/issues/336) | Open |
| Samsung Galaxy S21 Ultra | 14 | Fresh-fix location kept sending a day-old position indoors | [#335](https://github.com/MDMesh-app/MDMesh/issues/335) | Open |
| Lenovo Tab TB311XU | 16 | In a one-app kiosk, Android's app handle shows and Back leaves the app | [#300](https://github.com/MDMesh-app/MDMesh/issues/300) | Open |
| Samsung Galaxy A17 | 16 | No phone calls, Quick Settings or hidden apps in a multi-app kiosk | [#278](https://github.com/MDMesh-app/MDMesh/issues/278) | Open |
| Xiaomi Redmi Pad 2 Pro | 16 | A factory reset got stuck in recovery | [#222](https://github.com/MDMesh-app/MDMesh/issues/222) | Fixed in 0.5.1 |
| Acer A8-11 | 14 | Healthy devices showed as offline between check-ins | [#185](https://github.com/MDMesh-app/MDMesh/issues/185) | Fixed in 0.6.1 |
| Lenovo TB305FU | 15 | Healthy devices showed as offline between check-ins | [#185](https://github.com/MDMesh-app/MDMesh/issues/185) | Fixed in 0.6.1 |
| Samsung, One UI | 16 | Alerts didn't show on devices enrolled by QR code | [#128](https://github.com/MDMesh-app/MDMesh/issues/128) | Fixed in 0.4.0 |
| Samsung Galaxy Tab A11+ | Not given | Enrollment stopped at "Getting ready for work setup" | [#26](https://github.com/MDMesh-app/MDMesh/issues/26) | Solved by the reporter |
| Multilaser M8 | 13 | Apps weren't installed after enrolling by QR code | [#5](https://github.com/MDMesh-app/MDMesh/issues/5) | Fixed in 0.2.5 |

**Fixed in** names the release with the fix. **Open** means no release has it yet.

**Next:** [Remote actions](REMOTE_ACTIONS.md)

## On other pages

These sections moved. Old links to them land here.

<a id="where-to-go-next"></a><a id="remote-actions"></a>[Remote actions](REMOTE_ACTIONS.md) ·
<a id="location"></a>[Location](LOCATION.md) ·
<a id="update-the-agent"></a>[Update the agent](UPDATE_AGENT.md)
