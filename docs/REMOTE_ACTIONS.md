# Remote actions

<sub>[← README](../README.md) · [Find a device](DEVICES.md) · **Remote actions** · [Location](LOCATION.md) · [Update the agent](UPDATE_AGENT.md)</sub>

You can send an alert or a lock-screen message, ring, lock, reboot, enter or exit kiosk mode, reset the passcode or
factory-reset a device. Open the device from **Devices**: **Lock** is at the top of its page, and the other actions
are on its **Control** tab.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="readme/page-remote-actions-dark.webp">
  <img src="readme/page-remote-actions-light.webp" alt="The Remote actions card: messages, kiosk and apps, reboot, power use, and Reset and wipe closed at the end">
</picture>

- Passcode reset and factory reset are under **Reset and wipe**, at the end of the card, and ask you to confirm.
- An alert that can't show, because notifications are off on the device, is reported as failed.
- The kiosk actions are explained in [Leaving kiosk mode](KIOSK_EXIT.md#from-the-console).

To act on many devices, select them on **Devices** and choose **Run action**.

## Reach a locked device right away

For commands to reach a locked device right away, set **Connectivity** to Always-on in its configuration
([Location reporting and Connectivity](CONFIGURATION_SETTINGS.md#location-reporting-and-connectivity)).

## Scheduled quiet hours

When a device has a [Connectivity schedule](CONFIGURATION_SETTINGS.md#connectivity-schedule) and is outside its active
window, the agent pauses its live wake connection and routine check-ins.

- Standard actions (**Lock**, **Factory reset**, configuration updates, and app installs) stay queued for up to 7 days.
  They run when the active window opens or at the device's next safety check-in.
- Time-sensitive actions (**Reboot**, **Ring**, **Stop ringing**, and **Alert**) expire after 60 minutes. If the window
  opens more than 60 minutes later, the dialog warns that the command will expire unless the device checks in early.
- Right after the active window opens, before the device checks in, the console shows **Waiting for check-in** instead
  of a past opening time.

**Next:** [Location](LOCATION.md)
