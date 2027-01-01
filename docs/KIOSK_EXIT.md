# Leaving kiosk mode

<sub>[← README](../README.md) · [Set up kiosk mode](KIOSK.md) · [Kiosk settings](KIOSK_SETTINGS.md) · **Leaving kiosk mode** · [Kiosk problems](KIOSK_PROBLEMS.md)</sub>

Staff leave a kiosk on the device with the exit PIN. You can also end it from the console, for one device, for many, or
for good.

## On the device, with the exit PIN

**Kiosk exit** sets how staff reach the PIN prompt:

- **Visible button:** an **Exit kiosk** button on the launcher.
- **Hidden gesture:** 7 quick taps (within 3 seconds) in the top-right corner of the launcher.

Both are on the MDMesh kiosk screen, not inside the kiosk's apps. In a one-app kiosk the pinned app covers that
screen, so the exit shows only when the screen does, for example on the **Automatic reopening paused** screen
(**App closed** on earlier agents). Plan to end a one-app kiosk from the console.

The prompt asks for the **Exit PIN**. The right PIN ends kiosk on that device.

Choose a PIN only your staff know: 6 to 12 digits. With agent 0.5.0 or later the device asks for it on a number pad.
The console marks a configuration whose PIN is still the old well-known default with **Default PIN: change it**, and
one without a PIN with **No PIN: set one**.

**PINs from before 0.5.0.** Earlier versions took any text as the PIN. Such a PIN keeps working on devices (they show
the full keyboard for it), and a configuration that has one still saves as long as the PIN stays as it is.

The console marks it **Old PIN: set a new one**, of 6 to 12 digits. A new configuration, a changed PIN and a custom
kiosk's PIN must follow the rule.

**No PIN.** With agent 0.3.6 or later, a kiosk without an exit PIN has no exit on the device at all: only the console
can end it. Older agents let anyone leave a kiosk that has no PIN.

## Wrong PINs lock the exit

With agent 0.5.0 or later, 5 wrong PINs in a row lock the exit for 1 minute. While it is locked, no PIN is checked,
not even the right one. The device stays in kiosk throughout.

| Wrong PINs | Exit locked for |
|---|---|
| 5 in a row | 1 minute |
| 3 more | 5 minutes |
| 3 more | 15 minutes |
| 3 more (14 in all, after 21 minutes of waiting) | 1 hour |
| Each one after that | Another hour |

From then on it's one guess an hour, so a 6-digit PIN would take decades to guess.

The right PIN resets the count, and so does a new PIN (a configuration change or a custom kiosk). Restarting the
device starts the current lockout over, and changing the device's clock doesn't shorten it.

Agents 0.3.6 to 0.4.x lock after 3 wrong PINs, then for longer after each further wrong PIN (30 seconds, 1 minute, 5
minutes, 15 minutes, then 1 hour). A device updated to 0.5.0 during a lockout keeps it, at least as long.

Each lockout shows as **Exit PIN locked** in the device's **Activity**. If the server can send email, administrators
who can edit the device also get an email, at most one per device per hour
([kiosk alerts](SETTINGS.md#server)).

### Clear a lockout

To let staff try again now, select **Clear PIN lockout** on the device page (**Control → Remote actions → Kiosk &
apps**; agent 0.5.0 or later). It ends the lockout and gives back the first 5 tries; the device stays in kiosk.

**Clear PIN lockout** needs permission to edit devices and is recorded in the audit log. Sent while the device is
offline, it runs at the device's next check-in. To let someone out without the PIN, end kiosk from the console.

## From the console

On a device page, open **Control → Remote actions → Kiosk & apps**:

- **Clear PIN lockout** lets staff try the exit PIN again now, after too many wrong PINs
  ([Wrong PINs lock the exit](#wrong-pins-lock-the-exit)).
- **Exit kiosk** ends kiosk on the device and restores its normal home screen. The device must be online to receive
  it. Staff can still go back in with **Return to kiosk** on the device (agent 0.5.0 or later); to prevent that,
  turn kiosk off in the configuration.
- **Return to configured kiosk** puts the device back into the kiosk its configuration defines. The server builds
  that kiosk when the device picks the command up, so a configuration saved in the meantime counts. Every browser
  shows when the device is already in it.
- **Custom kiosk** locks the device to apps you pick now, as a one-time kiosk the configuration doesn't define. Its
  **Exit mode** can also be **Remote only**: no exit on the device. A custom kiosk always allows the home button and
  notifications.

To act on many devices, select them on **Devices** and choose **Run action**: the **Kiosk** group has Return to
configured kiosk and Custom kiosk, and **Exit kiosk** is under **Disruptive**. Return to configured kiosk skips devices
whose configuration has kiosk off.

### End kiosk for good

Turn **Kiosk mode** off in the devices' configuration and save. That ends whatever kiosk is running on devices whose
configuration had kiosk on, a custom kiosk included.

On devices whose configuration never had kiosk on, it changes nothing: end a custom kiosk there with Exit kiosk.

## Going back into kiosk on the device

With agent 0.5.0 or later, after the kiosk ends (with the exit PIN or from the console), the **MDMesh** app on the
device offers **Return to kiosk** while the device's configuration has kiosk on. It works offline. A kiosk with no
exit on the device asks once more before it locks, because only the console can unlock it.

**Next:** [Kiosk problems](KIOSK_PROBLEMS.md)
