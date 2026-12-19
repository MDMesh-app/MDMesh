Bluetooth, USB storage, Wi-Fi settings, Screenshots and Factory reset: on agent 0.7.0, Not managed lifts a block, so
choose Block to keep one; on older agents, Allow lifts it. In kiosk, Factory reset stays blocked until kiosk ends, and
with agent 0.7.0 an Allow sent as it ends is no longer lost
([UPGRADING.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#unreleased)). For Bluetooth and USB
storage, the result says what Android recorded, and Allow reports deferred while something else still blocks them
(thanks @steveclarke for the design).
