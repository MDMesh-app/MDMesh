Enroll: the QR carries the configuration's **Extra QR parameters**, any Android provisioning entry such as
`PROVISIONING_LOCALE` or `PROVISIONING_TIME_ZONE`
([CONFIGURATIONS.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/CONFIGURATIONS.md#enrollment)). Known entries
are checked, and MDMesh's own entries and Wi-Fi never come from this field (thanks @clepoittevin). Enroll also says
that WPA / WPA2 joins a WPA2/WPA3 network, with WPA3 where the phone supports it (thanks @MastermanT).
