# Devices

<sub>[← README](../README.md) · [Deploy](../DEPLOY.md) · [Upgrading](UPGRADING.md) · [Operations](OPERATIONS.md) · [Users and roles](USER_MANAGEMENT.md) · **Devices** · [Configurations](CONFIGURATIONS.md) · [Kiosk mode](KIOSK.md)</sub>

Once a device is enrolled ([enrolling devices](../DEPLOY.md#first-login-and-enrolling-devices)), the console shows
what it reports and lets you act on it.

## Find a device

The **Devices** page lists every device with its status. Search, filters and sorting narrow the list.

The **Overview** lists the devices that need attention. A row has a button when the next step is a sync or an agent
update.

## The device page

A device's page has tabs for remote actions, telemetry (hardware, battery, storage, network), apps, activity and
location.

The **Apps** tab lists the device's apps that have a launcher icon, from its latest scan. It has a search and a CSV
export.

## Remote actions

You can send an alert or a lock-screen message, ring, lock, reboot, enter or exit kiosk mode, reset the passcode or
factory-reset a device.

- Passcode reset and factory reset are under **Reset and wipe**, at the end of the card, and ask you to confirm.
- An alert that can't show, because notifications are off on the device, is reported as failed.

For commands to reach a locked device right away, set **Connectivity** to Always-on in its configuration ([Network and
Security](CONFIGURATIONS.md#network-and-security)).

## Location

The configuration sets whether devices report their last known location, a fresh GPS fix or nothing
(**Location reporting**).

The device page shows the location history on a map, for the last hour, 24 hours, 7 days or all of it.

## Update the agent

A server update doesn't update the agents. Roll a new agent version out from **Settings → Agent rollout**.

A new agent version goes to a set of canary devices first. Once the canaries have updated, you promote it to the other
devices ([agent compatibility](UPGRADING.md#agent-compatibility)).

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

## Where to go next

| To | See |
|---|---|
| Change what devices install and enforce | [Configurations](CONFIGURATIONS.md) |
| Lock a device to one app or a grid of apps | [Kiosk mode](KIOSK.md) |
| Limit who can act on which devices | [Users and roles](USER_MANAGEMENT.md) |
| See what each console user did, and from where | [Server logs](OPERATIONS.md#server-logs) |
