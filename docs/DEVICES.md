# Devices

<sub>[← README](../README.md) · [Deploy](../DEPLOY.md) · [Upgrading](UPGRADING.md) · [Operations](OPERATIONS.md) · [Users and roles](USER_MANAGEMENT.md) · **Devices** · [Configurations](CONFIGURATIONS.md) · [Kiosk mode](KIOSK.md)</sub>

Once a device is enrolled ([enrolling devices](../DEPLOY.md#first-login-and-enrolling-devices)), the console shows
what it reports and lets you act on it. This page is a short tour.

## Find a device

The **Devices** page lists every device with its status. Search, filters and sorting narrow it down.

The **Overview** lists the devices that need attention. Each row has a button for the next step.

## The device page

A device's page has tabs for remote actions, telemetry (hardware, battery, storage, network), apps, activity and
location.

The **Apps** tab lists the device's apps that have a launcher icon, from its latest scan. It has a search and a CSV
export.

## Remote actions

You can send an alert or a lock-screen message, ring, lock, reboot, enter or exit kiosk mode, reset the passcode or
factory-reset a device.

- Passcode reset and factory reset ask you to confirm.
- An alert that can't show, because notifications are off on the device, is reported as failed.

> [!TIP]
> By default the agent keeps its live connection only while the screen is on or the device is charging. Set
> **Connectivity** to Always-on in the configuration so commands reach a locked device right away
> ([Network and Security](CONFIGURATIONS.md#network-and-security)).

## Location

The configuration sets whether devices report their last known location, a fresh GPS fix or nothing
(**Location reporting**).

The device page shows the location history on a map, for the last hour, 24 hours, 7 days or all of it.

## Update the agent

A server update doesn't update the agents. Roll a new agent version out from **Settings → Agent rollout**.

It goes to a set of canary devices first. Once the canaries have updated, you promote it to the other devices
([agent compatibility](UPGRADING.md#agent-compatibility)).

## Where to go next

| To | See |
|---|---|
| Change what devices install and enforce | [Configurations](CONFIGURATIONS.md) |
| Lock a device to one app or a grid of apps | [Kiosk mode](KIOSK.md) |
| Limit who can act on which devices | [Users and roles](USER_MANAGEMENT.md) |
| See what each console user did, and from where | [Audit events](OPERATIONS.md#audit-events) |
