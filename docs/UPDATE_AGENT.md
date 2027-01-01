# Update the agent

<sub>[← README](../README.md) · [Find a device](DEVICES.md) · [Remote actions](REMOTE_ACTIONS.md) · [Location](LOCATION.md) · **Update the agent**</sub>

A server update doesn't update the agents on your devices. You roll a new agent version out from
**Settings → Agent rollout**, which is shown once an agent APK is available. It goes to a few canary devices first.

1. In **Settings → Agent rollout**, select **Roll out agent**.
2. Choose the canary devices.
3. Once the canaries have updated, select **Promote to everyone else**. Devices that are offline update when they next
   check in.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="readme/page-agent-rollout-dark.webp">
  <img src="readme/page-agent-rollout-light.webp" alt="The Agent rollout card: 2 of 4 canary devices have updated, and everyone else waits until you promote the rollout">
</picture>

A rollout that says **Stalled** has an agent newer than the server, so devices don't get it. Update the server to the
agent's version, or select the button under the message: **Cancel rollout** or **Finish rollout**.

## Agent compatibility

Older agents keep working across server updates ([ADR 0009](adr/0009-agent-v1-contract-stability.md)).

Agent 0.4.0 speaks protocol 1.5: it applies a configuration's connectivity mode, which older agents ignore. It also
works with a 0.3.9 server.

Agent 0.5.0 speaks protocol 1.11. It:

- applies a configuration's Location services setting (1.6) and app permissions (1.7);
- resumes an enrollment whose answer was lost (1.9: it sends an enroll attempt id, and gets back the device it already
  created instead of a used-up code);
- draws a kiosk background image with its fit and focal point (1.10);
- takes **Clear PIN lockout** (1.11).

Older agents report Location services unsupported, can't apply app permissions (their devices show as out of sync
while a configuration has a rule), ignore the background image, and don't get Clear PIN lockout (the console disables
it for a device on an older agent, and the server holds it from older agents).

Agent 0.5.0 also works with a 0.4.0 server, which sends none of these and ignores the attempt id: an enrollment there
works as before but can't be resumed.

Agent 0.6.0 speaks protocol 1.12: after a long offline period it sends up to 500 kept events in a check-in and sends
again the ones the server didn't take, and it reports how many a full buffer dropped.

Agent 0.6.0 also works with a 0.5.x server, which takes the first 100 of a check-in's events: the agent then sends at
most 100 at a time ([VERSIONING](../proto/VERSIONING.md)).

Agent 0.7.0 speaks protocol 1.15: it blocks adding and removing accounts when a configuration says so, enforces the new
configuration policies (OS updates, passcode complexity and auto-lock, Private DNS, system and display controls,
cellular/app/hardware locks, USB debugging, organization and lock-screen text, and custom kiosk titles), follows a
[Connectivity schedule](CONFIGURATION_SETTINGS.md#connectivity-schedule), and reports when a configured kiosk waits for
the setup wizard. Older agents report unsupported policy keys; the server withholds
unsupported capability-gated sections and reports them once the rest of the configuration applies.

A kiosk held for the setup wizard reports **Applied**, where agent 0.6.2 reported it deferred. Older servers and
consoles ignore the new report ([VERSIONING](../proto/VERSIONING.md)).

Downgrading the agent below 0.5.1 and upgrading again can bring back agent state removed meanwhile, such as a kiosk
exited or credentials cleared while the older agent ran.

**Next:** [Create a configuration](CONFIGURATIONS.md)
