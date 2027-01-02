# Configuration settings

<sub>[← README](../README.md) · [Create a configuration](CONFIGURATIONS.md) · **Configuration settings** · [Put devices on it](ASSIGN_CONFIGURATION.md) · [When it doesn't apply](CONFIGURATION_PROBLEMS.md)</sub>

A configuration covers device settings from organization identity and kiosk options to Wi-Fi, camera, factory reset and
Safe Mode. This page explains the **Identity** (organization and lock-screen text), **Network**, **Security** and
**Enrollment** sections of the editor. The others are on [Create a configuration](CONFIGURATIONS.md#apps) (apps and
their permissions) and [Kiosk settings](KIOSK_SETTINGS.md).

## Organization and lock-screen text

In the **Identity** section, **Organization and lock-screen text** (Device Owner only, agent 0.7.0 or later) lets a
configuration manage four Android device-owner identity fields:

| Field | Requirement | Limit | Where Android shows it |
|-------|-------------|-------|------------------------|
| **Organization name** | Android 8.0+ (API 26+) | 128 characters (single line) | Android's managed-device disclosure. |
| **Lock-screen text** | Android 7+ (API 24+) | 256 characters | The Android lock screen. |
| **Short support message** | Android 7+ (API 24+) | 200 characters | The dialog shown when a user taps a setting blocked by your organization. |
| **Long support message** | Android 7+ (API 24+) | 1,000 characters | Android's Device Admin details screen. |

Each field is managed independently:

- Leaving a field blank leaves that field unmanaged on devices that never had it set by a configuration.
- Clearing a field that was previously set by a configuration clears only that field on the device, without touching the
  other fields.
- **Interaction with one-off lock-screen messages:** if **Lock-screen text** is set in the configuration, it is the
  desired state and replaces any text sent with a one-off **Lock-screen message** command on the next configuration
  reconcile. Leave **Lock-screen text** blank if you want to manage the lock screen only with one-off commands.

## Network and Security

Most of these settings have three states:

| State | Meaning |
|-------|---------|
| **Not managed** | MDMesh doesn't change the setting. |
| **Allow** / **On** | MDMesh allows it, or turns it on. |
| **Block** / **Off** | MDMesh blocks it, or turns it off. |

| Section | Settings |
|---------|----------|
| Network | **Wi-Fi settings**, **Wi-Fi radio** (agent 0.3.4), **Bluetooth**, **Bluetooth sharing** (agent 0.7.0, Android 8.0+), **Mobile network settings**, **Data roaming**, **Airplane mode** (Android 9+), **Tethering and hotspot**, **Outgoing calls**, **SMS**, **Network reset** (agent 0.7.0), **Location services** (agent 0.5.0, Android 11 or later), **Location reporting**, **Connectivity** (agent 0.4.0), **Connectivity schedule** (agent 0.7.1), **Private DNS** (agent 0.7.0, Android 10+) |
| Security | **Camera**, **Accounts** (agent 0.7.0), **Install unknown apps** (agent 0.7.0), **App uninstalls** (agent 0.7.0), **USB storage**, **USB data signaling** (agent 0.7.0, Android 12+), **USB debugging** (agent 0.7.0), **Device lock screen** (agent 0.7.0), **Passcode complexity** (agent 0.7.0, Android 12+), **Auto-lock timeout** (agent 0.7.0), **Screenshots**, **Factory reset**, **Safe Mode**, **Date and time settings** (agent 0.7.0, Android 9+), **Automatic time** (agent 0.7.0), **Time zone** (agent 0.7.0, Android 9+), **Screen timeout** (agent 0.7.0, Android 9+), **Keep screen on while plugged in** (agent 0.7.0), **Adaptive brightness** (agent 0.7.0, Android 9+), **Screen brightness** (agent 0.7.0, Android 9+) |

### Lift a block

**Not managed doesn't undo a block.** Switching a setting from Block to Not managed leaves the device as it is,
blocked included. To lift a block, set the setting to **Allow**.

The exceptions:

| Setting | What Not managed does |
|---|---|
| **Wi-Fi radio**, **Location services** | Lifts their lock. |
| **Camera** (agent 0.5.0 or later) | Restores the camera after an MDMesh camera block. |
| **Bluetooth**, **Bluetooth sharing**, **Mobile network settings**, **Data roaming**, **Airplane mode**, **Tethering and hotspot**, **Outgoing calls**, **SMS**, **Network reset**, **USB storage**, **Wi-Fi settings**, **Screenshots**, **Factory reset**, **Install unknown apps**, **App uninstalls**, **USB data signaling**, **Device lock screen**, **Date and time settings** (agent 0.7.0 or later) | Lifts an MDMesh block. On a device in kiosk, the Factory reset and Install unknown apps blocks stay until kiosk ends. |
| **Accounts** (agent 0.7.0 or later) | Lifts a block the configuration set on adding and removing accounts. Block stops people adding accounts; an app that manages its own accounts can still add them itself. |
| **USB debugging** (agent 0.7.0 or later) | Lifts an MDMesh block and turns USB and wireless debugging off (devices never managed by this setting are untouched). |
| **Passcode complexity** and **Auto-lock timeout** (agent 0.7.0 or later) | Resets required passcode complexity to **None** (Android 12+) and removes the auto-lock timeout limit (`0`). |
| **Private DNS** (agent 0.7.0 or later) | Lifts any Private DNS settings lock and resets Private DNS to **Automatic** (opportunistic). |
| **Keep screen on while plugged in** (agent 0.7.0 or later) | Turns stay-awake off if this configuration enabled it. |
| **Automatic time**, **Time zone**, **Screen timeout**, **Adaptive brightness**, **Screen brightness** (agent 0.7.0 or later) | Stops managing the setting without changing or resetting the device's current value. |
| **Safe Mode** (agent 0.3.7 or later) | Blocks Safe Mode on a configuration with kiosk on and on any device in kiosk, and otherwise allows it, lifting an earlier block. |

### Factory reset in kiosk

From agent 0.6.0, a device in kiosk can't be factory reset from its settings, whatever this setting says. **Allow**
takes effect when kiosk ends ([Kiosk mode](KIOSK_SETTINGS.md#while-a-device-is-in-kiosk)).

A configuration applied in kiosk reports it as deferred. The result shown refreshes with the next configuration change,
not when a device enters or leaves kiosk by itself. The console's Wipe still works.

### USB debugging

**USB debugging** (Device Owner only, agent 0.7.0 or later) has three states: **Not managed**, **Block** and **On**.

- **Block** disables USB and wireless debugging and immediately ends active ADB sessions (including on emulators). Block
  makes Developer options unusable; the device may still report them switched on.
- **On** is for test devices: any computer the device has trusted gets a shell. With kiosk mode on, a computer trusted
  before kiosk started can leave the kiosk; in lock task, new computers can only be trusted during setup or after a PIN
  exit.
- **Not managed**: switching back to Not managed clears the debugging restriction and turns USB and wireless debugging
  off so wireless debugging enabled during an On window never survives release. Devices that were never managed by USB
  debugging are untouched.

### App and hardware lockdown

These four Device Owner policies (agent 0.7.0 or later) sit under **Security and restrictions**:

- **Install unknown apps**: **Block** stops users sideloading APKs (`DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY` on
  Android 10+, per-user on Android 7–9). Silent installs from MDMesh are unaffected. While a device is in kiosk mode,
  the kiosk guard keeps unknown sources blocked and **Allow** is deferred until kiosk ends.
- **App uninstalls**: **Block** prevents users from uninstalling apps (`DISALLOW_UNINSTALL_APPS`). When MDMesh sends a
  managed `app.uninstall`, the agent temporarily lifts the block behind a persisted hold for that uninstall and restores
  it afterward (including after an unexpected process restart).
- **USB data signaling**: **Block** disables wired USB data transfer, ADB and USB peripherals on Android 12 (API 31) or
  later devices with USB HAL 1.3 support; charging continues. Devices on Android 11 or earlier, or without USB HAL 1.3,
  report **Not supported**. Switching back to **Not managed** re-enables USB data signaling.
- **Device lock screen**: **Block** disables the swipe lock screen (`setKeyguardDisabled(true)`). Android refuses to
  disable the lock screen while a PIN, pattern or password is set; on secured devices MDMesh reports **Deferred** (not
  failed) until the screen lock is removed. **Allow** or **Not managed** re-enables the lock screen.

### Date, time and display

From agent 0.7.0, the **Security** section includes **Date and time** and **Display** controls:

- **Date and time settings** (Android 9+): **Block** prevents users from changing the date, time or time zone in
  Android Settings (`DISALLOW_CONFIG_DATE_TIME`). Blocking date and time without working automatic time / NTP can break
  HTTPS/TLS connections if the device clock drifts.
- **Automatic time**: enables or disables network time sync (`DevicePolicyManager.setAutoTimeEnabled` on Android 11+,
  `Settings.Global.AUTO_TIME` on Android 7.0–10).
- **Time zone** (Android 9+): sets the device IANA time zone (for example, `UTC` or `America/New_York`). Setting an
  explicit time zone disables automatic time zone on the device so Android accepts the change.
- **Screen timeout** (Android 9+): sets screen sleep timeout in seconds (`15`–`3600`).
- **Keep screen on while plugged in**: keeps the screen awake on AC, USB or wireless power (`STAY_ON_WHILE_PLUGGED_IN`).
- **Adaptive brightness** and **Screen brightness** (Android 9+): toggles automatic brightness and sets manual
  brightness from `0%` to `100%` (mapped to Android's `0`–`255` scale). Turn **Adaptive brightness** Off when enforcing
  a fixed brightness level.

### Passcode complexity and auto-lock

These Device Owner settings (agent 0.7.0 or later) sit under **Security and restrictions → Passcode and auto-lock**:

- **Passcode complexity** (Android 12 / API 31 or later): sets the minimum screen-lock complexity (`None`, `Low`,
  `Medium`, or `High`) via `setRequiredPasswordComplexity`. On Android 7–11, MDMesh still applies **Auto-lock
  timeout** first and reports **Not supported** for the section when **Passcode complexity** is configured. MDMesh
  rejects requiring `Low`, `Medium`, or `High` complexity when **Device lock screen** is set to **Block**.
- **Auto-lock timeout (seconds)** (Android 7 / API 24 or later): sets the maximum idle time before the screen locks
  (`15` to `86,400` seconds; leave blank or `0` for no limit).
- **Passcode compliance telemetry**: devices report `passwordCompliant` (`isActivePasswordSufficient`) on check-in;
  under **Security** on the device's **Telemetry** tab, MDMesh displays **Meets policy** or **Does not meet policy**.

### Private DNS

**Private DNS** (Device Owner only, agent 0.7.0 or later, Android 10 / API 29 or later) sits under **Network → Private
DNS** and configures system-wide DNS-over-TLS:

- **Automatic**: enables opportunistic DNS-over-TLS (`setGlobalPrivateDnsModeOpportunistic`).
- **Custom hostname**: enforces strict DNS-over-TLS to one fully qualified domain name (for example `dns.quad9.net`;
  schemes, ports, whitespace, and IP literals are rejected). If the resolver cannot be reached when config applies
  (`PRIVATE_DNS_SET_ERROR_HOST_NOT_SERVING`), the agent reports **Deferred** instead of **Failed** and retries
  automatically every 30 minutes while connected until it applies.
  If the device then can't reach MDMesh for 30 minutes (outside its quiet hours), the agent switches Private DNS to
  **Automatic**, so a resolver that stopped working can't cut the device off. The device's activity shows **Private DNS
  set to automatic**, and the custom hostname is tried again within about an hour of reconnecting. This fallback
  doesn't touch a hostname the user set themselves, which they can while the settings aren't locked.
- **Lock Private DNS settings**: holds `DISALLOW_CONFIG_PRIVATE_DNS` so users cannot change or turn off Private DNS
  in Android Settings.
- **Not managed**: clears `DISALLOW_CONFIG_PRIVATE_DNS` (if held) and resets Private DNS to **Automatic**.

### Location reporting and Connectivity

**Location reporting** (Do not track, Last known (passive), GPS (fresh fix)) sets what location MDMesh collects.
**Connectivity** (Battery-saver, Always-on, or **—** for not managed) sets how the device keeps its live connection to
the server. Each setting's help text in the console explains the details.

In Battery-saver, the agent's default, a device connects only while its screen is on or it's charging. The rest of the
time Sync now and new commands wait for its next check-in, usually within 10 minutes, and Sync now says so.

Set Always-on here for devices that must take commands at once. When a [Connectivity schedule](#connectivity-schedule)
is active, Always-on stays open during the scheduled window and closes during quiet hours.

### Connectivity schedule

On agent 0.7.1 or later, **Network → Connectivity schedule** limits live connections and routine check-ins to selected
days and device-local active hours.

To configure a schedule:

1. Turn on **Scheduled connectivity window**.
2. Select the allowed days of the week (`Mon` through `Sun`) when the active window opens.
3. Set **Window opens** and **Window closes** in the device's local time zone. Overnight windows that cross midnight
   (for example, `22:00` to `06:00`) are supported. The active window must stay open for at least 1 hour and quiet for
   at least 1 hour.
4. Select **Save and apply**. Devices apply the schedule at their next check-in.

To remove a schedule, select **Clear schedule** and save. Devices return to their normal **Connectivity** mode on
their next check-in.

When the active window opens, devices stagger wake-up over 0–5 minutes to spread check-in traffic.

Outside the active window, the agent pauses its live wake socket and routine check-ins:

- Devices seen within 30 minutes of window close, or during quiet hours, appear as **Outside schedule**
  ([Device status](DEVICES.md#device-status)). Devices that stopped checking in earlier stay **Offline**.
- Standard queued commands stay pending for up to 7 days and run when the window opens.
- Time-sensitive commands (`device.reboot`, `device.ring`, `device.ringStop`, and `device.alert`) expire after 60
  minutes; see [Scheduled quiet hours](REMOTE_ACTIONS.md#scheduled-quiet-hours).
- APK downloads, app installs, and kiosk background image downloads wait until the active window opens. A queued
  update of the MDMesh agent itself doesn't wait.
- Devices still check in outside the window for urgent kiosk events and pending command results. They also attempt a
  best-effort safety check-in after boot or after 24 hours since the last successful server contact.

Operational caveats:

- If a fleet boots together during quiet hours, devices still run their post-boot safety check-in at once and create a
  check-in burst.
- When an agent is older than 0.7.1 and does not advertise connectivity-schedule support, the server withholds the
  unsupported section. After the agent applies the remaining configuration revision, the console shows **Some
  configuration sections not applied** and names **Connectivity schedule**.

## Enrollment

**Setup Wi-Fi name (SSID)**, **Setup Wi-Fi password** and **Setup Wi-Fi security** are not sent to devices. The
**Enroll** page can put this Wi-Fi network in the enrollment QR code, so a new device joins it during setup. The
password is in the QR code in plain text. Left unset, the security is WPA/WPA2.

### Extra QR parameters

**Extra QR parameters** holds any other Android provisioning entry for the enrollment QR code (a name starting with
`android.app.extra.`), as one JSON object:

```
{
  "android.app.extra.PROVISIONING_LOCALE": "fr_FR",
  "android.app.extra.PROVISIONING_TIME_ZONE": "Europe/Paris",
  "android.app.extra.PROVISIONING_USE_MOBILE_DATA": true,
  "android.app.extra.PROVISIONING_ALLOW_OFFLINE": true
}
```

The **Enroll** page adds the entries to the QR code it shows for the configuration and sums them up under **Setup** (a
token used without the code carries none of them). Like the Wi-Fi password, the entries are in the QR code in plain
text.

<details>
<summary>What the field accepts</summary>

The members without the braces, as the legacy launcher's console took them, are read too, and saved as an object the
next time the configuration is saved. A name given twice keeps its last value.

Typed text that isn't one JSON object can't be saved, nor a number JSON can't hold exactly (out of range, or a whole
number past 2^53). Text stored before that can't be read is kept as it is until it is fixed, and stays out of the code.

</details>

### Entries MDMesh checks

MDMesh checks the value of the entries it knows, and leaves out a value the entry doesn't take:

| Entry | Value |
|---|---|
| `PROVISIONING_LOCALE` | A locale, such as `fr_FR`, `es_419` or `zh_Hans_CN` |
| `PROVISIONING_TIME_ZONE` | A tz database name such as `Europe/Paris`, with its capitals |
| `PROVISIONING_SKIP_EDUCATION_SCREENS`, `PROVISIONING_USE_MOBILE_DATA`, `PROVISIONING_ALLOW_OFFLINE`, `PROVISIONING_WIFI_HIDDEN`, `PROVISIONING_SENSORS_PERMISSION_GRANT_OPT_OUT` | true/false |
| `PROVISIONING_LOCAL_TIME` | Milliseconds since 1970 |
| `PROVISIONING_ORGANIZATION_NAME` | Text, up to 100 characters |
| `PROVISIONING_SUPPORT_URL` | An https address, up to 200 characters |

Any other entry named `android.app.extra.NAME`, in capitals, goes in the code as typed when its value is text, a number
or true/false. MDMesh can't check those, and a wrong name or value can stop the device's setup, so the editor and the
Enroll page point them out.

Whether an entry has an effect is up to Android: in a QR code, for instance, Android's own setup ignores
`PROVISIONING_SKIP_EDUCATION_SCREENS`.

### Entries never added

The editor and the Enroll page say so when the field has one of these. They never go in the Enroll page's code:

- Wi-Fi entries. Wi-Fi comes from the setup Wi-Fi above and the Enroll page; only `PROVISIONING_WIFI_HIDDEN` goes in,
  with the Enroll page's network.
- Entries about the agent's package (`PROVISIONING_DEVICE_ADMIN_…`) or a role holder's (`PROVISIONING_ROLE_HOLDER_…`).
- The enrollment extras.
- MDMesh's own defaults (system apps stay enabled, so the Play Store does too; no encryption step).

The legacy launcher's server QR (`LEGACY_DEVICE_API=1`) reads the field in both forms and adds every entry to its own
code, without these checks.

## Legacy launcher settings

Older settings that only the legacy launcher read (collapsed: select **Show settings**). The MDMesh agent doesn't
apply them; they stay stored with the configuration. [Moving from the legacy launcher](LEGACY_LAUNCHER.md) says what
to set again and what replaces each one.

**Next:** [Put devices on a configuration](ASSIGN_CONFIGURATION.md)
