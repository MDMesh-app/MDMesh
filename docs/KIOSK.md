# Set up kiosk mode

<sub>[← README](../README.md) · **Set up kiosk mode** · [Kiosk settings](KIOSK_SETTINGS.md) · [Leaving kiosk mode](KIOSK_EXIT.md) · [Kiosk problems](KIOSK_PROBLEMS.md)</sub>

<a id="kiosk-mode"></a>Kiosk mode locks a device to the apps you choose. People on the device can't open other apps, and the device comes
back to the kiosk after a restart. You turn it on in a [configuration](CONFIGURATIONS.md), so every device that uses
the configuration gets the same kiosk.

## Before you start

- The device must be enrolled as **Device Owner** (the QR enrollment does this: see
  [enrolling devices](ENROLL.md)). Without Device Owner the device reports kiosk
  as not supported.
- Any Android version MDMesh supports (7.0 or later) can run a kiosk. The [Buttons and system
  screens](KIOSK_SETTINGS.md#buttons-and-system-screens) settings are applied on Android 9 and later only, except
  **Lock volume buttons (kiosk)**, which works on every version.
- Some settings need a newer agent. The console names the version next to each one. Roll out a new agent from
  **Settings → Agent rollout** ([Update the agent](UPDATE_AGENT.md#agent-compatibility)).

## Set up a kiosk

1. Open **Configurations** and choose a configuration, or create one with **New configuration**. A built-in
   template is view only: use **Duplicate to edit** first.
2. In **Kiosk**, turn on **Kiosk mode**.
3. In **Apps**, set each app the kiosk should show to **Install**, and tick **Show in kiosk**. Only apps set to
   Install can be shown.
4. Optionally pick a **Main app**. It is pinned full screen when it is the only app shown in kiosk, and comes first in
   a grid.
5. Set **Kiosk exit PIN** and **Kiosk exit** (see [Leaving kiosk mode](KIOSK_EXIT.md)).
6. Select **Save and apply** (**Create configuration** for a new one). If devices already use the configuration,
   the console asks you to confirm the kiosk change: select **Save and apply** again.

Devices apply the change at their next check-in, usually within seconds
([how configurations are applied](ASSIGN_CONFIGURATION.md#how-a-configuration-reaches-devices)).

## One app or a grid of apps

You don't choose the kind of kiosk directly. It follows from the apps:

- **One app.** When a main app is set and it is the only app shown in kiosk, the device pins that app full screen.
- **Launcher grid.** Otherwise the device shows the **MDMesh Kiosk** launcher: a grid of the apps shown in kiosk,
  with the main app first.

If the pinned app is still downloading (a new device installs it right after the kiosk starts), the device shows the
kiosk's loading screen and opens the app once it is installed (agent 0.7.0 or later).

If the app isn't installed and no install of it is on its way (none was sent, or the last one sent failed), the device
shows the grid with a notice and opens the app as soon as it is installed. Apps in the grid that aren't installed are
left out.

## What the device user sees

- **One-app kiosk:** the pinned app, full screen. If the app closes, the kiosk launcher opens it again. After 4 returns
  within 60 seconds, the device stays in kiosk on **Automatic reopening paused**
  ([When the pinned app closes repeatedly](#when-the-pinned-app-closes-repeatedly)).
- **Launcher grid:** the **MDMesh Kiosk** grid. Closing an app returns to the grid.
- **Exit:** a visible **Exit kiosk** button at the bottom, or nothing visible ([Leaving kiosk mode](KIOSK_EXIT.md)).

### When the pinned app closes repeatedly

In a one-app kiosk, the pinned app covers the kiosk launcher. Whenever the pinned app closes, Android returns to the
kiosk launcher, whether the app crashed or someone pressed Back or Home. Android doesn't give the launcher a reliable
way to tell an intentional Back exit from a crash, so every return counts the same way.

For the first 3 returns within 60 seconds, the launcher reopens the pinned app. On the 4th return within 60 seconds of
the first, the launcher stops reopening the app and enters hold.

In hold, the device stays in kiosk mode and shows **Automatic reopening paused** with an **Open again** button (earlier
agents show **App closed**). The device's **Activity** in the console shows **Kiosk paused automatic reopening**
(`kioskCrashLoop`; earlier consoles show **Kiosk app keeps closing**). Repeated Back or Home taps can never leave kiosk
mode. Only the admin exit PIN or an admin action from the console ends kiosk
([Leaving kiosk mode](KIOSK_EXIT.md)).

Holding prevents a crashing app from looping. The launcher stays on **Automatic reopening paused** for the rest of that
boot instead of reopening the app on its own.

To resume from **Automatic reopening paused**:

- Tap **Open again** on the device. That resets the return count and reopens the pinned app.
- Apply a different kiosk configuration from the console, such as changing the kiosk's apps, mode, or exit settings.
  Changing only the launcher's look keeps the hold. If the launcher restarted before receiving the change, the hold may
  remain; tap **Open again** to resume.
- Restart the device after more than 60 seconds have passed since the first return. On most devices, the launcher
  reopens the app when it reapplies kiosk after boot. The hold can survive a restart if the device restarts within 60
  seconds, or on devices that don't report a boot count. If **Automatic reopening paused** remains after a restart, tap
  **Open again**.

## A new device waits for setup to finish

A device enrolled with a QR code enrolls while Android's setup wizard is still on its last pages. Its configuration's
kiosk waits for the wizard to finish, then starts by itself (agent 0.6.2 or later). A wizard covered by the kiosk
would never record setup as finished and would come back at every restart.

If setup never reports finished, the kiosk starts anyway after 30 to about 45 minutes of waiting (later on some phones
that hold back background work) or at the device's third restart.

**Enter kiosk** from the console enters at once. But if the device restarts or its agent is updated while setup is
still unfinished, the wait applies again. On an Android 8 phone that doesn't report how many times it has started, a
kiosk entered this way over an unfinished setup also leaves if Android stops the agent's process.

While it waits, the configuration panel shows the kiosk as **Applied**, and the device's **Kiosk** row says **Waiting
for setup to finish** (agent 0.7.0 or later; an agent 0.6.2 reports the kiosk as **deferred: setup wizard not
finished**, which the console shows the same way). **Return to configured kiosk** and **Custom kiosk** stay on offer,
with a note that entering now covers the setup wizard.

## Offline devices

A kiosk keeps running without a network. The exit PIN, the lockout and [Return to
kiosk](KIOSK_EXIT.md#going-back-into-kiosk-on-the-device) work offline, and events are reported at the next check-in. A
kiosk without an on-device exit stays locked until the device is back online and an admin ends it from the console.

**Next:** [Kiosk settings](KIOSK_SETTINGS.md)

## On other pages

These sections moved. Old links to them land here.

<a id="kiosk-settings"></a>[Kiosk settings](KIOSK_SETTINGS.md) ·
<a id="buttons-and-system-screens"></a>[Buttons and system screens](KIOSK_SETTINGS.md#buttons-and-system-screens) ·
<a id="edge-swipes"></a>[Edge swipes](KIOSK_SETTINGS.md#edge-swipes) ·
<a id="emergency-calls"></a>[Emergency calls](KIOSK_SETTINGS.md#emergency-calls) ·
<a id="launcher-look"></a>[Launcher look](KIOSK_SETTINGS.md#launcher-look) ·
<a id="while-a-device-is-in-kiosk"></a>[While a device is in kiosk](KIOSK_SETTINGS.md#while-a-device-is-in-kiosk) ·
<a id="when-kiosk-mode-ends"></a>[When kiosk mode ends](KIOSK_SETTINGS.md#when-kiosk-mode-ends) ·
<a id="app-permissions-outside-kiosk"></a>[App permissions outside kiosk](KIOSK_SETTINGS.md#app-permissions-outside-kiosk) ·
<a id="leaving-kiosk-mode"></a>[Leaving kiosk mode](KIOSK_EXIT.md) ·
<a id="on-the-device-with-the-exit-pin"></a>[On the device, with the exit PIN](KIOSK_EXIT.md#on-the-device-with-the-exit-pin) ·
<a id="wrong-pins-lock-the-exit"></a>[Wrong PINs lock the exit](KIOSK_EXIT.md#wrong-pins-lock-the-exit) ·
<a id="clear-a-lockout"></a>[Clear a lockout](KIOSK_EXIT.md#clear-a-lockout) ·
<a id="from-the-console"></a>[From the console](KIOSK_EXIT.md#from-the-console) ·
<a id="end-kiosk-for-good"></a>[End kiosk for good](KIOSK_EXIT.md#end-kiosk-for-good) ·
<a id="going-back-into-kiosk-on-the-device"></a>[Going back into kiosk on the device](KIOSK_EXIT.md#going-back-into-kiosk-on-the-device) ·
<a id="troubleshooting"></a>[Troubleshooting](KIOSK_PROBLEMS.md)
