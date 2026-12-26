# Location

<sub>[← README](../README.md) · [Find a device](DEVICES.md) · [Remote actions](REMOTE_ACTIONS.md) · **Location** · [Update the agent](UPDATE_AGENT.md)</sub>

The configuration sets whether devices report their last known location, a fresh GPS fix or nothing. The device page
shows what they reported on a map.

## Choose what devices report

1. Open **Configurations** and choose the devices' configuration.
2. Under **Network**, set **Location reporting**:

   | Option | What the device reports at each check-in |
   |---|---|
   | **Do not track** | Nothing (agent 0.3.4 or later; the server drops what an older agent still reports). |
   | **Last known (passive)** | The location the device already has. |
   | **GPS (fresh fix)** | A new fix each time: more accurate, and more battery. Without one (indoors, say), and always before Android 11, the last known location. |

3. Select **Save and apply**.

**Location services**, in the same section, is a separate setting: it turns Android's own location on or off
([Network and Security](CONFIGURATION_SETTINGS.md#network-and-security)).

## See where a device has been

Open the device's **Location** tab. The map shows its location history for a time range from the last 30 minutes to the
last 7 days, or all of it.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="readme/page-location-dark.webp">
  <img src="readme/page-location-light.webp" alt="The Location history card: a map with a dashed line through the locations, the oldest and the latest labeled with their times, the same locations in a list, and buttons for the last hour, 24 hours, 7 days or all">
</picture>

Pick a location, on the map or in the list, to see its coordinates. **Muted** and **Standard** switch the map's colors.

**Next:** [Update the agent](UPDATE_AGENT.md)
