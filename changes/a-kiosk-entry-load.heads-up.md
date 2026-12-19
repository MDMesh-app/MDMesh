Kiosk, known limit: on a device under heavy load, entering a kiosk can take longer than 10 seconds, and occasionally
over a minute. Heavy load here means a device whose system is held up, by slow storage writes for example. This
release cuts the agent's own work while a kiosk starts, and the work continues in 0.7.x
([Kiosk mode](https://github.com/MDMesh-app/MDMesh/blob/main/docs/KIOSK.md#troubleshooting)).
