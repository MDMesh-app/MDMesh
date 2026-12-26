# When a configuration doesn't apply

<sub>[← README](../README.md) · [Create a configuration](CONFIGURATIONS.md) · [Configuration settings](CONFIGURATION_SETTINGS.md) · [Put devices on it](ASSIGN_CONFIGURATION.md) · **When it doesn't apply**</sub>

Open the device and select its **Control** tab. It shows the configuration's status, each setting's result, and the
reason a setting failed or was deferred.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="readme/page-configuration-status-dark.webp">
  <img src="readme/page-configuration-status-light.webp" alt="A configuration that did not fully apply: four settings applied, USB storage failed with Permission denied, Bluetooth is not supported, and a Retry apply button">
</picture>

| You see | What to do |
|---|---|
| **Apply failed** | Open the device's **Control** tab to see which setting failed and why, and fix the cause. Then use **Retry apply** ([below](#retry-apply-or-sync-now)). |
| **Not supported** | The device's agent or Android version can't apply that setting. Update the agent, or leave the setting Not managed for those devices. |
| **Applying** for a long time | The device is probably offline. It gets the configuration when it checks in. |
| An app didn't install | Use **Install configuration apps** on the device page to send every Install app again. |

## Retry apply or Sync now

If a setting fails, the device doesn't record the configuration as applied. On its own, the server sends the same
configuration again an hour after the failure, so a device that can't apply it isn't sent it at every check-in. When
you save a change to the configuration, the server sends it right away, without waiting for that hour.

**Retry apply** sends the configuration again now, without waiting for that hour, and wakes the device to get it. A
device without a live connection gets it at its next check-in. If it fails again, the hour starts over.

**Sync now** only makes the device check in. That sends the configuration to a device that is out of sync, but within
the hour after a failure it doesn't send it again: use Retry apply.

On the device's page the button says how far it got: Sending, Waiting (for the device to check in), Checked in, then
Applying while a configuration is on its way.

## Sync status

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

## Where to look

| Page | What it shows |
|---|---|
| **Overview** | **Configuration in sync** across the fleet, **By configuration**, and **Needs attention** for the devices that failed, are out of sync or have old agents. |
| **Configurations** | Each card shows how many of its devices are in sync, applying, on too old an agent or not reported yet. After a save the cards update for about two minutes. |
| **The device page**, **Control** tab | The configuration's status, each setting's result, and the reason a setting failed or was deferred. |

**Next:** [Set up kiosk mode](KIOSK.md)
