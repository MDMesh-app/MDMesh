Bluetooth, USB storage, Wi-Fi settings, Screenshots and Factory reset: switching one from Block to Not managed lifts
the block on agent 0.7.0. To keep a setting blocked, choose Block. On older agents, choose Allow to lift a block. On
a device in kiosk, Factory reset stays blocked until kiosk ends
([UPGRADING.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#unreleased)). For Bluetooth and USB
storage, Allow reports deferred when something other than MDMesh still blocks them, and Block when Android didn't
record the block (thanks @steveclarke for the design).
