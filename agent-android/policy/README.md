# :policy

The **capability-abstraction layer**. Each policy directory under "Shape" holds an interface with SDK-gated
strategies. Outside tests, the `DevicePolicyManager` setters that `DpmWrites` gates are called only in
`:devicepolicy`'s `DpmWrites`.
Other `DevicePolicyManager` calls, such as reboot and wipe, are direct.

## Shape

- `DeviceControl` — the narrow surface feature code may use. Exposes policy areas
  (currently `wifi`).
- Policies, one directory each: `wifi/` (`wifi`, and `wifiRadio`), `camera/`, `location/` (`locationServices`),
  `screenshots/`, `factoryreset/` (`factoryReset`), `safeboot/` (`safeBoot`); `bluetooth` and `usbStorage` are a
  `UserRestrictionToggle`. These are the keys `CapabilityRegistry` can advertise.
- `PolicyStrategy` — base for SDK-gated implementations. `isSupported()` carries the
  `Build.VERSION.SDK_INT` (+ Device-Owner) check, evaluated once at selection.
- `TogglePolicy` — the sub-interface for every on/off policy (Wi-Fi, camera, Bluetooth,
  screenshots, USB storage, `factoryReset`, `safeBoot`, ...). `config.apply` and `policy.apply` route these
  generically by `capabilityKey`, so there is no per-policy `when` anywhere.
- `CapabilityRegistry` — probes each policy's factory and reports the supported
  capability keys (from `../../proto/registry.md`). Its output feeds
  `capabilities.policy` in the `CapabilityMatrix`.
- `UserRestrictions` — pure capability-key -> `DISALLOW_*` key mapping, kept free of Android types
  so the decision is unit-testable on the JVM. Strategies only apply the returned set.

## Worked example: Wi-Fi (`wifi/`)

The policy with more than one strategy, showing the whole pattern:

```
WifiPolicy (interface)
 ├─ ModernWifiPolicy   (API 30 or later: the same restriction; nothing calls setUserChangesBlocked)
 ├─ LegacyWifiPolicy   (API 24–29: user-restriction fallback)
 └─ WifiPolicyFactory  (picks the first isSupported() strategy)
```

`wifi` only locks or allows the Wi-Fi *settings*. Switching the radio is the separate `wifiRadio` toggle
(`WifiRadioPolicy`, protocol 1.4): `WifiManager.setWifiEnabled` (Device Owners are exempt from the API 29 restriction),
deferred while Wi-Fi is the only validated non-VPN network, plus `DISALLOW_CHANGE_WIFI_STATE` on API 33 or later (lifted
again when the configuration stops managing the key).
Keeping them apart means a configuration stored with `wifi = false` never starts turning Wi-Fi off on upgrade.

Adding a new policy (passwordComplexity, systemUpdatePolicy, ...) means: define its
interface, write its strategies, add a factory, and register the probe in
`CapabilityRegistry`. Nothing in `:core`/`:app` needs to know the SDK details.

An on/off setting backed only by a user restriction that nothing else sets is a `UserRestrictionToggle`: add its
restrictions to `UserRestrictions.forKey`, its minimum SDK to `UserRestrictions.minSdkForKey`, its name to
`UserRestrictions.TOGGLE_KEYS`, and a `restrictionToggle("x")` line to `CapabilityRegistry`'s probe map. Any other
on/off policy takes three files (`XPolicy`, `XStrategy`/`XRestrictionPolicy`, `XPolicyFactory`) plus one probe line in
that map (the `TogglePolicyResolver`) —
that single registration is enough for both the capability advertisement and the generic command routing.
Probes are resolved per call until a strategy is supported (Device Owner arrives partway through QR
provisioning, after the process started), and that instance is then kept. Consumers take
`registry::togglePolicies` and read it once per operation; never inject or store the resulting map.

A `config.apply` section that isn't an on/off toggle (location, connectivity, system, app permissions) is an agent
`ConfigSection` in `:core` (`core/config/ConfigSection.kt`), listed once in `standardSections`. The system section's writes (`SystemSettings`: screen timeout, time zone)
are in `:policy` like every other `DevicePolicyManager` call.
