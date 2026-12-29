# Kiosk problems

<sub>[← README](../README.md) · [Set up kiosk mode](KIOSK.md) · [Kiosk settings](KIOSK_SETTINGS.md) · [Leaving kiosk mode](KIOSK_EXIT.md) · **Kiosk problems**</sub>

Find what you see on the device or in the console, then check what's next to it.

| What you see | What to check |
|---|---|
| Kiosk takes more than 10 seconds to start | Whether the device is under heavy load, such as slow storage writes. On such a device, entry can take longer than 10 seconds, and occasionally over a minute: a known limit. From agent 0.7.0, the agent does less work while a kiosk starts, and work on this continues in 0.7.x. |
| Kiosk doesn't start | The device page's configuration panel: the device must be in sync and Device Owner. The device's agent must support configuration sync (**Agent too old** means it doesn't). |
| Kiosk **Waiting for setup to finish** (agent 0.6.2: **deferred: setup wizard not finished**) | Finish setup on the device; the kiosk starts by itself, or after the wait. With an agent 0.6.2 the message stays after the kiosk starts, until the next configuration change: check whether the **Kiosk** row says **Running**. |
| The setup wizard comes back at each restart, behind or after the kiosk | Setup was never finished, so the kiosk started without it after the wait. Select **Exit kiosk**, finish setup on the device, then select **Return to configured kiosk** or restart the device. After an exit, each restart while setup reads unfinished runs the wait again. |
| **Return to configured kiosk** is missing or unavailable | The hint under the **Kiosk & apps** buttons says why: for example no configuration, kiosk off in the configuration, no app set to Install and shown in kiosk, or the device is already in that kiosk. |
| Grid instead of the main app | The main app isn't installed yet, or more than one app is shown in kiosk. Use **Install configuration apps** on the device page. |
| Home or notifications still available | Check **Home button** and **Notifications**. A custom kiosk always allows them. |
| **Automatic reopening paused** on the device, or **Kiosk paused automatic reopening** in Activity (**App closed** / **Kiosk app keeps closing** on earlier versions) | Pressing Back repeatedly can pause reopening. Tap **Open again** and leave the device untouched. If it pauses again, check the app and its logs. See [When the pinned app closes repeatedly](KIOSK.md#when-the-pinned-app-closes-repeatedly). |
| Staff locked out by wrong PINs | Select **Clear PIN lockout** on the device page (agent 0.5.0 or later), wait for the lockout to end, or select **Exit kiosk**. |
| **Old PIN: set a new one** on a configuration | Its exit PIN was saved before PINs had to be 6 to 12 digits. Devices keep using it; set a new PIN and save. |
| No lockout email | The server needs `SMTP_HOST` ([configuration reference](SETTINGS.md#server)); the recipient needs an email address, permission to edit devices, and access to the device. |

If the configuration itself failed, see [When a configuration doesn't apply](CONFIGURATION_PROBLEMS.md).
