# Configurations

<sub>[← README](../README.md) · [Deploy](../DEPLOY.md) · [Upgrading](UPGRADING.md) · [Operations](OPERATIONS.md) · [Users and roles](USER_MANAGEMENT.md) · [Devices](DEVICES.md) · **Configurations** · [Kiosk mode](KIOSK.md)</sub>

A configuration is the set of apps, kiosk rules and restrictions a group of devices follows. Each device uses one
configuration. When you change it, every device that uses it applies the change and reports the result for each
setting.

A configuration covers device settings from kiosk options to Wi-Fi, camera, factory reset and Safe Mode. It can also
grant or deny each app's permissions.

**On this page:** [Create a configuration](#create-a-configuration) · [What a configuration
contains](#what-a-configuration-contains) · [Put devices on a configuration](#put-devices-on-a-configuration) · [How a
configuration reaches devices](#how-a-configuration-reaches-devices) · [When a configuration doesn't
apply](#when-a-configuration-doesnt-apply) · [Who can edit configurations](#who-can-edit-configurations)

## Create a configuration

1. Open **Configurations** and select **New configuration**.
2. If there are built-in templates, choose **Blank configuration**, or **Based on** a template to copy its settings
   and apps, then select **Create**. With no templates, a blank configuration opens directly.
3. Give it a **Name** (it must be unique) and optionally a **Description**.
4. Set the apps and settings (below), then select **Create configuration**.

### Templates and copies

The built-in templates (marked **Built-in**) are view only. Use **Duplicate to edit** to make an editable copy.

Any configuration can be copied with **Duplicate**; devices stay on the configuration they had. When the list has both
kinds, **All**, **Custom** (made on this server) and **Built-in** filter it. The list shows custom configurations
first, the ones the most devices use at the top, then the built-in templates.

**Delete** is refused while devices still use the configuration: move them to another one first.

## What a configuration contains

The editor has these sections: **Identity**, **Apps**, **Kiosk**, **Network**, **Security**, **Enrollment** and
**Legacy launcher settings**. A setting you change is marked **Changed** until you save.

### Apps

Select **Add apps** to pick apps from your app library (the **Uploaded** and **System** tabs). For each app, **On
devices** says what happens:

| On devices | What happens |
|---|---|
| **Install** | Devices install it: within seconds with a live connection, otherwise at their next check-in. |
| **Do not install** | The app stays listed but is not installed. |
| **Remove** | The app is taken out of this configuration. It is **not** uninstalled from devices. |

The library takes your own APK uploads, apps from the F-Droid catalog, and links to an APK. Every install is checked
against the app's SHA-256: uploads and F-Droid apps have one already, and for a link you add it. The agent installs
apps without asking the device's user.

**Follow latest versions** (off by default) moves the apps in this configuration to a version the moment it becomes the
app's latest in the library, whether it is uploaded in the console or added through the API. Apps set to Remove stay as
they are. While it is on, a save that sends the app list keeps them on the latest version, whatever version it sends.
Each device installs the new version of an app set to Install at its next check-in, as after a manual version change. A
device whose agent can't install silently is skipped. An APK without a SHA-256, or a version with no APK for the
device's CPU, is recorded as a failed install and not tried again: once that is fixed, use **Install configuration
apps** on the device page. Turn the switch off to pin a configuration to the versions it has. Reload the editor first
if it was open when a new version came: a save then keeps the versions the editor loaded. A new version of a shared app
from your provider moves every configuration that follows. Deleting a version is refused while a configuration uses it:
remove it from every configuration first.

The **Main app** and the **Show in kiosk** column (shown once Kiosk mode is on) are kiosk settings: see
[Kiosk mode](KIOSK.md).

#### App permissions

Under an app set to Install, **Permissions** lets you **Grant** or **Deny** each runtime permission the app asks for,
or leave it at **Default** (agent 0.5.0 or later, Device Owner). Each device applies what its Android version and the
installed app support.

While an app with permission rules isn't installed yet, the device reports the configuration as **Apply failed**.

A device that is installing the app at the time, as a new device does, waits for the install instead (agent 0.7.0 or
later). Once its installs end, it applies those rules and reports at its next check-in, so the rules show as applied,
or failed if the install failed.

### Kiosk

Locks devices to the apps you choose. See [Kiosk mode](KIOSK.md).

### Network and Security

Most of these settings have three states:

| State | Meaning |
|-------|---------|
| **Not managed** | MDMesh doesn't change the setting. |
| **Allow** / **On** | MDMesh allows it, or turns it on. |
| **Block** / **Off** | MDMesh blocks it, or turns it off. |

| Section | Settings |
|---------|----------|
| Network | **Wi-Fi settings**, **Wi-Fi radio** (agent 0.3.4), **Location services** (agent 0.5.0, Android 11 or later), **Bluetooth**, **Location reporting**, **Connectivity** (agent 0.4.0) |
| Security | **Camera**, **Accounts** (agent 0.7.0), **USB storage**, **Screenshots**, **Factory reset**, **Safe Mode** |

#### Lift a block

**Not managed doesn't undo a block.** Switching a setting from Block to Not managed leaves the device as it is,
blocked included. To lift a block, set the setting to **Allow**.

The exceptions:

| Setting | What Not managed does |
|---|---|
| **Wi-Fi radio**, **Location services** | Lifts their lock. |
| **Camera** (agent 0.5.0 or later) | Restores the camera after an MDMesh camera block. |
| **Bluetooth**, **USB storage**, **Wi-Fi settings**, **Screenshots**, **Factory reset** (agent 0.7.0 or later) | Lifts an MDMesh block. On a device in kiosk, the Factory reset block stays until kiosk ends. |
| **Accounts** (agent 0.7.0 or later) | Lifts a block the configuration set on adding and removing accounts. Block stops people adding accounts; an app that manages its own accounts can still add them itself. |
| **Safe Mode** (agent 0.3.7 or later) | Blocks Safe Mode on a configuration with kiosk on and on any device in kiosk, and otherwise allows it, lifting an earlier block. |

#### Factory reset in kiosk

From agent 0.6.0, a device in kiosk can't be factory reset from its settings, whatever this setting says. **Allow**
takes effect when kiosk ends ([Kiosk mode](KIOSK.md#while-a-device-is-in-kiosk)).

A configuration applied in kiosk reports it as deferred. The result shown refreshes with the next configuration change,
not when a device enters or leaves kiosk by itself. The console's Wipe still works.

#### Location reporting and Connectivity

**Location reporting** (Do not track, Last known (passive), GPS (fresh fix)) sets what location MDMesh collects.
**Connectivity** (Battery-saver, Always-on, or **—** for not managed) sets how the device keeps its live connection to
the server. Each setting's help text in the console explains the details.

In Battery-saver, the agent's default, a device connects only while its screen is on or it's charging. The rest of the
time Sync now and new commands wait for its next check-in, usually within 10 minutes, and Sync now says so.

Set Always-on here for devices that must take commands at once.

### Enrollment

**Setup Wi-Fi name (SSID)**, **Setup Wi-Fi password** and **Setup Wi-Fi security** are not sent to devices. The
**Enroll** page can put this Wi-Fi network in the enrollment QR code, so a new device joins it during setup. The
password is in the QR code in plain text. Left unset, the security is WPA/WPA2.

#### Extra QR parameters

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

#### Entries MDMesh checks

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

#### Entries never added

The editor and the Enroll page say so when the field has one of these. They never go in the Enroll page's code:

- Wi-Fi entries. Wi-Fi comes from the setup Wi-Fi above and the Enroll page; only `PROVISIONING_WIFI_HIDDEN` goes in,
  with the Enroll page's network.
- Entries about the agent's package (`PROVISIONING_DEVICE_ADMIN_…`) or a role holder's (`PROVISIONING_ROLE_HOLDER_…`).
- The enrollment extras.
- MDMesh's own defaults (system apps stay enabled, so the Play Store does too; no encryption step).

The legacy launcher's server QR (`LEGACY_DEVICE_API=1`) reads the field in both forms and adds every entry to its own
code, without these checks.

### Legacy launcher settings

Older settings that only the legacy launcher read (collapsed: select **Show settings**). The MDMesh agent doesn't
apply them; they stay stored with the configuration. [Moving from the legacy launcher](LEGACY_LAUNCHER.md) says what
to set again and what replaces each one.

## Put devices on a configuration

| Devices | How |
|---|---|
| **New devices** | On the **Enroll** page, choose the **Configuration** before you share the QR code. The code is tied to that configuration ([enrolling devices](../DEPLOY.md#first-login-and-enrolling-devices)). |
| **Enrolled devices** | On **Devices**, use **Change configuration** in a device's menu, or select several devices and choose **Change configuration**. Pick the configuration and select **Move**. The device gets the new configuration's settings and installs the apps it doesn't have yet. |

On the Configurations page, a link shows how many devices have no configuration, and leads to them.

## How a configuration reaches devices

There is no separate Save: **Save and apply** saves the configuration and sends it to its devices.

1. The server wakes every device that uses the configuration. A device with a live connection checks in within
   seconds.
2. A device without a live connection (offline, or asleep) gets the change at its next regular check-in.
3. At check-in, the server compares the configuration with what the device last applied. If they differ, it sends
   the whole configuration once.
4. The device applies each setting and reports a result per setting: **Applied**, **Failed**, **Deferred** or **Not
   supported**.

The device keeps the last configuration it applied and applies it again after a restart or an agent update, even
without a network. Apps are installed separately from the settings, at check-in.

### Which agent a configuration needs

A configuration needs agent 0.3.0 or later. Some settings need a newer agent, as noted next to them.

An older agent reports most of them as not supported. It ignores **Connectivity** and the kiosk background image, and a
configuration with app permission rules shows as **Out of sync** on it
([agent compatibility](UPGRADING.md#agent-compatibility)).

### Sync status

Each device shows one of these:

| Status | Meaning |
|--------|---------|
| **In sync** | The device applied the current configuration. |
| **In sync (some settings deferred)** | Applied, but the device postponed some settings. It tries them again at the next configuration change, restart or agent update. |
| **Applying** | The configuration is on its way, or being applied. |
| **Apply failed** | At least one setting failed. |
| **Out of sync** | The device has an older version of the configuration. It applies the current one at its next check-in. |
| **Not reported yet** | The device hasn't reported a configuration yet. |
| **Agent too old** | The agent is too old for configurations. Update it from **Settings → Agent rollout**. |
| **Out of date on the device** | The device asked for its configuration again, and the server re-sends it. This happens when the device turned Wi-Fi back on because it couldn't reach the server after **Wi-Fi radio** turned it off (Wi-Fi then stays on until the configuration changes), restored settings its storage damaged, lost its record of the configuration, went back to its settings after a factory reset that didn't start, or couldn't fully apply a configuration. The device page names the cause when the device reported it; the Wi-Fi case and a lost record report none. |
| **No configuration** | Nothing is assigned, so nothing is enforced. |

Where to look:

| Page | What it shows |
|---|---|
| **Overview** | **Configuration in sync** across the fleet, **By configuration**, and **Needs attention** for the devices that failed, are out of sync or have old agents. |
| **Configurations** | Each card shows how many of its devices are in sync, applying, on too old an agent or not reported yet. After a save the cards update for about two minutes. |
| **The device page**, **Control** tab | The configuration's status, each setting's result, and the reason a setting failed or was deferred. |

## When a configuration doesn't apply

| You see | What to do |
|---|---|
| **Apply failed** | Open the device's **Control** tab to see which setting failed and why, and fix the cause. Then use **Retry apply** (below). |
| **Not supported** | The device's agent or Android version can't apply that setting. Update the agent, or leave the setting Not managed for those devices. |
| **Applying** for a long time | The device is probably offline. It gets the configuration when it checks in. |
| An app didn't install | Use **Install configuration apps** on the device page to send every Install app again. |

### Retry apply or Sync now

If a setting fails, the device doesn't record the configuration as applied. On its own, the server sends the same
configuration again an hour after the failure, so a device that can't apply it isn't sent it at every check-in. When
you save a change to the configuration, the server sends it right away, without waiting for that hour.

**Retry apply** sends the configuration again now, without waiting for that hour, and wakes the device to get it. A
device without a live connection gets it at its next check-in. If it fails again, the hour starts over.

**Sync now** only makes the device check in. That sends the configuration to a device that is out of sync, but within
the hour after a failure it doesn't send it again: use Retry apply. On the device's page the button says how far it
got: Sending, Waiting (for the device to check in), Checked in, then Applying while a configuration is on its way.

## Who can edit configurations

Roles decide who can open, create, copy and delete configurations, and who can move devices. An account can also be
limited to selected configurations in **Settings → Users & roles**
([users and roles](USER_MANAGEMENT.md)).
