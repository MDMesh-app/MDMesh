Kiosk: a restart or agent update no longer locks a kiosk over an unfinished setup wizard; the kiosk reports
**Applied** and the device page says **Waiting for setup to finish**. Needs agent 0.7.0. Devices that agent 0.6.2 or
earlier kiosked over an unfinished wizard leave the kiosk after the agent update, for 30 to about 45 minutes or until
their third restart, then return by themselves
([UPGRADING.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#unreleased)).
