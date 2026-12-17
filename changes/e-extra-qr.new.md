Enroll: the enrollment QR carries the configuration's **Extra QR parameters** (Enrollment section): any Android
provisioning entry, such as `PROVISIONING_LOCALE` or `PROVISIONING_TIME_ZONE`. The entries MDMesh knows are checked,
and a value an entry doesn't take is left out; the others go in as typed, and the editor and the Enroll page point
them out. Entries about the agent's or a role holder's package, the enrollment extras and MDMesh's defaults are never
taken from this field, and Wi-Fi comes only from the setup Wi-Fi and the Enroll page (thanks @clepoittevin). The
Enroll page also says that WPA / WPA2 joins a WPA2/WPA3 network, with WPA3 where the phone supports it.
