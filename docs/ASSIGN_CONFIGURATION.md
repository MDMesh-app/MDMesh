# Put devices on a configuration

<sub>[← README](../README.md) · [Create a configuration](CONFIGURATIONS.md) · [Configuration settings](CONFIGURATION_SETTINGS.md) · **Put devices on it** · [When it doesn't apply](CONFIGURATION_PROBLEMS.md)</sub>

Each device uses one configuration. A new device gets it from its enrollment code, and you can move enrolled devices to
another one at any time.

## New devices

On the **Enroll** page, choose the **Configuration** before you share the QR code. The code is tied to that
configuration ([enrolling devices](ENROLL.md)).

## Enrolled devices

1. On **Devices**, use **Change configuration** in a device's menu, or select several devices and choose
   **Change configuration**.
2. Pick the configuration and select **Move**.

The device gets the new configuration's settings and installs the apps it doesn't have yet.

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
([agent compatibility](UPDATE_AGENT.md#agent-compatibility)).

**Next:** [When a configuration doesn't apply](CONFIGURATION_PROBLEMS.md)
