# Create a configuration

<sub>[← README](../README.md) · **Create a configuration** · [Configuration settings](CONFIGURATION_SETTINGS.md) · [Put devices on it](ASSIGN_CONFIGURATION.md) · [When it doesn't apply](CONFIGURATION_PROBLEMS.md)</sub>

<a id="configurations"></a>A configuration is the set of apps, kiosk rules and restrictions a group of devices follows. Each device uses one
configuration. When you change it, every device that uses it applies the change and reports the result for each
setting.

1. Open **Configurations** and select **New configuration**.
2. If there are built-in templates, choose **Blank configuration**, or **Based on** a template to copy its settings
   and apps, then select **Create**. With no templates, a blank configuration opens directly.
3. Give it a **Name** (it must be unique) and optionally a **Description**.
4. Set the [apps](#apps) and [settings](CONFIGURATION_SETTINGS.md), then select **Create configuration**.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="readme/page-configuration-dark.webp">
  <img src="readme/page-configuration-light.webp" alt="The configuration editor: its sections on the left, then the name, the apps to install and the kiosk switch">
</picture>

<a id="what-a-configuration-contains"></a>The editor has these sections: **Identity**, **Apps**, **Updates**, **Kiosk**, **Network**, **Security**, **Enrollment** and
**Legacy launcher settings**. A setting you change is marked **Changed** until you save. **Kiosk** includes
**Background image** and **Image address** (used as the legacy launcher's wallpaper; changing it removes the managed
kiosk image — upload or choose an image to replace it, since MDMesh agents do not fetch arbitrary URLs). **Legacy launcher settings** stays collapsed for fields read only by the legacy
launcher (`LEGACY_DEVICE_API=1`) and links each superseded setting to its MDMesh replacement.

Under **Network**, configurations (agent 0.7.0 or later, Device Owner) can also allow or block **Mobile network
settings**, **Data roaming**, **Airplane mode** (Android 9 / API 28+), **Tethering and hotspot**, **Outgoing calls**,
**SMS**, **Network reset**, and **Bluetooth sharing** (Android 8.0 / API 26+). Leaving any of them **Not managed**
omits it from the desired state and lifts an earlier MDMesh block; see
[Configuration settings](CONFIGURATION_SETTINGS.md#network-and-security).

## Apps

Select **Add apps** to pick apps from your app library (the **Uploaded** and **System** tabs). For each app, **On
devices** says what happens:

| On devices | What happens |
|---|---|
| **Install** | Devices install it: within seconds with a live connection, otherwise at their next check-in. |
| **Do not install** | The app stays listed but is not installed. |
| **Remove** | The app is taken out of this configuration. Only the legacy launcher uninstalls it. |

The library takes your own APK uploads, apps from the F-Droid catalog, and links to an APK. Every install is checked
against the app's SHA-256: uploads and F-Droid apps have one already, and for a link you add it. The agent installs
apps without asking the device's user.

**Follow latest versions** (`autoUpdate`, off by default) moves the apps in a configuration to a version the moment it
becomes the app's latest in the library — whether uploaded in the console under **Apps → Custom APK** or added or
updated through `PUT /private/applications/versions` (which also accepts `sha256` and split-bundle `parts`). Turn it
on or off with the **Follow latest app versions** switch in the configuration editor's **Apps** section. Apps set to
Remove stay as they are. Turning **Follow latest app versions** (`autoUpdate`) on moves existing non-Remove apps to
their latest version, and while it is on, any configuration save keeps them on the latest version. Turning the switch
off pins each app to the version currently assigned to the configuration. Leaving `autoUpdate` out (or `null`) on an
API configuration update keeps the stored setting.

When a configuration moves to a new version, its devices are woken as after a configuration save and install each app
set to Install (within seconds with a live connection, otherwise at their next check-in). While **Follow latest app
versions** stays on, saving from an editor tab opened before an auto-update still keeps non-Remove apps on their latest
versions. Before turning **Follow latest app versions** off in an editor tab opened before an auto-update, reload the
page (and reapply any unsaved edits) before saving so you don't pin the older app versions from that tab. A device
whose agent can't install silently is skipped. An APK without a SHA-256, or a version with no APK for the device's CPU,
is recorded as a failed install and not tried again: once that is fixed, use **Install configuration apps** on the
device page. A new version of a shared app from your provider moves every configuration that follows. Deleting a
version is refused while a configuration uses it: remove it from every configuration first.

The **Main app** and the **Show in kiosk** column (shown once Kiosk mode is on) are kiosk settings: see
[Kiosk mode](KIOSK.md).

### App permissions

Under an app set to Install, **Permissions** lets you **Grant** or **Deny** each runtime permission the app asks for,
or leave it at **Default** (agent 0.5.0 or later, Device Owner). Each device applies what its Android version and the
installed app support.

While an app with permission rules isn't installed yet, the device reports the configuration as **Apply failed**.

A device that is installing the app at the time, as a new device does, waits for the install instead (agent 0.7.0 or
later). Once its installs end, it applies those rules and reports at its next check-in, so the rules show as applied,
or failed if the install failed.

## OS updates

In the **Updates** section, **OS update policy** controls how Android handles over-the-air OS updates on Device Owner
devices (agent 0.7.0 or later):

| Policy | What happens |
|---|---|
| **Not managed** | Leaves unmanaged devices untouched; clears any update policy MDMesh previously set. |
| **Automatic** | Installs OS updates as soon as they arrive. |
| **Windowed** | Installs OS updates during a daily local time window (overnight windows such as 23:00 to 02:00 are supported). |
| **Postpone (30 days)** | Postpones OS updates for up to 30 days. |

When **OS update policy** is managed, you can also add up to 10 **Freeze periods** (`MM-DD` start and end dates,
each at most 90 days long and separated by at least 60 days, including across year end) during which Android holds OS
updates. Freeze periods require Android 9 or later; devices on Android 8 and earlier report `Not supported` rather than
dropping freeze windows.

On a device's **Telemetry** tab under **Security**, MDMesh shows the security patch staleness (**Current** under 90
days, **Stale** from 90 to 179 days, **Overdue** at 180 days or more) and any pending OS update reported by Device
Owner devices on Android 8 or later.

## USB debugging

Under **Security and restrictions**, **USB debugging** (Device Owner only, agent 0.7.0 or later) offers **Not managed**,
**Block** and **On** (see [Configuration settings](CONFIGURATION_SETTINGS.md#usb-debugging)):

- **Block** ends active USB and wireless ADB sessions immediately (including on emulators). Block makes Developer
  options unusable; the device may still report them switched on.
- **On** is for test devices: any computer this device has trusted gets a shell. When kiosk mode is also on, a computer
  trusted before kiosk started can leave the kiosk; in lock task, new computers can only be trusted during setup or
  after a PIN exit.
- **Not managed**: switching back to Not managed turns USB and wireless debugging off (and clears the restriction), so
  wireless debugging turned on during an **On** window never survives release. Devices never managed by USB debugging
  are untouched.

## Templates and copies

The built-in templates (marked **Built-in**) are view only. Use **Duplicate to edit** to make an editable copy.

Any configuration can be copied with **Duplicate**; devices stay on the configuration they had. When the list has both
kinds, **All**, **Custom** (made on this server) and **Built-in** filter it. The list shows custom configurations
first, the ones the most devices use at the top, then the built-in templates.

**Delete** is refused while devices still use the configuration: move them to another one first.

## Who can edit configurations

Roles decide who can open, create, copy and delete configurations, and who can move devices. An account can also be
limited to selected configurations in **Settings → Users & roles**
([Accounts](USER_MANAGEMENT.md#limit-what-an-account-reaches)).

**Next:** [Configuration settings](CONFIGURATION_SETTINGS.md)

## On other pages

These sections moved. Old links to them land here.

<a id="network-and-security"></a>[Network and Security](CONFIGURATION_SETTINGS.md#network-and-security) ·
<a id="lift-a-block"></a>[Lift a block](CONFIGURATION_SETTINGS.md#lift-a-block) ·
<a id="factory-reset-in-kiosk"></a>[Factory reset in kiosk](CONFIGURATION_SETTINGS.md#factory-reset-in-kiosk) ·
<a id="location-reporting-and-connectivity"></a>[Location reporting and Connectivity](CONFIGURATION_SETTINGS.md#location-reporting-and-connectivity) ·
<a id="kiosk"></a>[Kiosk](KIOSK.md) ·
<a id="enrollment"></a>[Enrollment](CONFIGURATION_SETTINGS.md#enrollment) ·
<a id="extra-qr-parameters"></a>[Extra QR parameters](CONFIGURATION_SETTINGS.md#extra-qr-parameters) ·
<a id="entries-mdmesh-checks"></a>[Entries MDMesh checks](CONFIGURATION_SETTINGS.md#entries-mdmesh-checks) ·
<a id="entries-never-added"></a>[Entries never added](CONFIGURATION_SETTINGS.md#entries-never-added) ·
<a id="legacy-launcher-settings"></a>[Legacy launcher settings](CONFIGURATION_SETTINGS.md#legacy-launcher-settings) ·
<a id="put-devices-on-a-configuration"></a>[Put devices on a configuration](ASSIGN_CONFIGURATION.md) ·
<a id="how-a-configuration-reaches-devices"></a>[How a configuration reaches devices](ASSIGN_CONFIGURATION.md#how-a-configuration-reaches-devices) ·
<a id="which-agent-a-configuration-needs"></a>[Which agent a configuration needs](ASSIGN_CONFIGURATION.md#which-agent-a-configuration-needs) ·
<a id="sync-status"></a>[Sync status](CONFIGURATION_PROBLEMS.md#sync-status) ·
<a id="when-a-configuration-doesnt-apply"></a>[When a configuration doesn't apply](CONFIGURATION_PROBLEMS.md) ·
<a id="retry-apply-or-sync-now"></a>[Retry apply or Sync now](CONFIGURATION_PROBLEMS.md#retry-apply-or-sync-now)
