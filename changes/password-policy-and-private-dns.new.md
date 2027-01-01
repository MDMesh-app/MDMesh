Configurations (agent 0.7.0+, Device Owner): added passcode complexity (Android 12+) and auto-lock timeout
(`policies.passwordPolicy`, #153) with `passwordCompliant` telemetry on the device Security tab, and system-wide Private
DNS over TLS (`policies.privateDns`, #191, thanks to @detobel36 in #184) with settings lock (Android 10+) and automatic
30-minute retry when a custom resolver is unreachable.
