# Protocol (v1) — source of truth

Language-neutral contract between the **device agent** (Kotlin) and the **control plane**
(Java server). The admin frontend never speaks this directly — it goes through the server's
REST API.

This directory is the canonical definition. Implementations mirror it:
- Agent: `agent-android/proto/` (kotlinx.serialization `@Serializable` data classes), used by `MdmApi` in
  `agent-android/core/`.
- Server: plain Java DTOs in `common/src/main/java/com/hmdm/rest/json/agent/`, served by `AgentResource`.

Golden fixtures in `common/src/test/resources/contract/v1/` include the enroll and check-in requests a 1.0 agent sends.
`AgentV1ContractTest` reads them and fails the build when a server DTO change drops or renames a field it checks.

## Design goals (the "evolvable / dynamically-typed" requirement)

1. **Versioned.** Every message carries `protocolVersion` (semver). See `VERSIONING.md`.
2. **Unknown-tolerant.** A device MUST ignore command `type`s it doesn't recognize and reply
   `status: "unsupported"`. The server MUST ignore unknown fields in reports.
3. **Capability-gated.** The server MUST NOT send a command whose `requiresCapability` is
   absent from the device's most recent capability matrix. This is what lets old agents and
   new servers coexist — features degrade instead of crashing.
4. **Open registries.** Capability keys and command types are open string registries
   (`registry.md`), not closed enums. Adding one is an additive, backward-compatible change.

<a id="three-message-shapes"></a>
## Messages and their schemas

| Direction | Message | Schema | When |
|-----------|---------|--------|------|
| device → server | **Enroll request** | `agent-enroll-request.schema.json` | `POST /enroll` |
| server → device | **Enroll response** | `agent-enroll-response.schema.json` | the `data` of the `/enroll` reply |
| device → server | **Check-in request** | `agent-checkin-request.schema.json` | `POST /checkin` |
| server → device | **Check-in response** | `agent-checkin-response.schema.json` | the `data` of the `/checkin` reply |
| device → server | **Capability matrix** | `capability-matrix.schema.json` | every check-in / enrollment |
| server → device | **Command envelope** | `command-envelope.schema.json` | when admin acts |
| device → server | **Command result** | `command-result.schema.json` | after handling a command |
| server → device | **`config.apply` payload** | `payloads/config-apply.schema.json` | in a `config.apply` command |
| device → server | **`config.apply` result** | `payloads/config-apply-result.schema.json` | in the command result's `detail` |

`config.apply` is a declarative complement to the imperative commands. Instead of telling the device what to do, it
carries the whole desired-state document (policies/kiosk/location) plus a content-addressed `revision`. The server
re-sends it only when the revision the device last applied differs from the one it just computed. See
`payloads/config-apply.schema.json` for the command payload and `payloads/config-apply-result.schema.json` for the
per-key outcome shape in the command result's `detail`.

### Configuration sections

`config-sections.json` lists the document's sections (its top-level keys other than `revision` and
`configurationId`), in the order agents apply them, one row each:

| field | meaning |
|-------|---------|
| `name` | the section's key in the document |
| `since` | the release whose agent first applies it (a release in `VERSIONING.md`) |
| `capability` | optional: the capability an agent advertises when it applies the section |
| `label` | the console's message id for the section's name |

The server sends a section with a `capability` only to an agent that advertises it, and every other section to every
agent. It never decides by the agent's version: leaving a section out can release it on the device (it does for kiosk).

A new section adds one row, with the release it ships in, and its wire change in that release's `VERSIONING.md` row.
Rows are never removed. A server plugin's policy keys (`policies.x.<pluginId>.<key>`) are part of `policies` and have
no row of their own.

## Shared vectors

A format that two planes read has one shared file in `proto/vectors/`, and each reader's test loads it. When the
readers disagree, a reader's test fails.

| File | Readers' tests |
|------|----------------|
| `vectors/server-addresses.json` | server `AgentAddressesTest`, agent `ServerUrlsTest`, `tests/installer-answers/run.sh` |
| `vectors/kiosk-scrim.json` | console `kioskScrim.test.ts` and `kioskLabelLines.test.ts`; agent `KioskScrimVectorsTest`, `LabelLineVectorsTest` and `LabelViewTest` |
| `vectors/wake-signal.json` | server `AgentWakeHubTest`, agent `WakeSignalTest` |
| `vectors/network-telemetry.json` | agent `NetworkTelemetryVectorsTest`, console `deviceDetailFormat.test.ts` and `deviceTelemetryNetwork.test.tsx` |
| `vectors/daily-time-window.json` | server `TimeWindowsTest`, agent `DailyTimeWindowTest`, console `timeWindow.test.ts` |
| `vectors/system-update-policy.json` | server `UpdatePoliciesTest`, agent `SystemUpdateControlTest`, console `systemUpdatePolicy.test.ts` |
| `vectors/system-settings.json` | server `SystemPoliciesTest`, agent `ConfigCommandTest` and `SystemSettingsControlTest`, console `systemSettingsPolicy.test.ts` |
| `vectors/private-dns.json` | server `PrivateDnsPoliciesTest`, agent `PrivateDnsControlTest`, console `privateDnsPolicy.test.ts` |
| `vectors/checkin-schedule.json` | server `ConnectivitySchedulePoliciesTest`, agent `CheckInScheduleTest`, console `checkInSchedulePolicy.test.ts`, `tests/proto/test_proto_schemas.py` |

The console's `configFields.test.ts` also reads `payloads/config-apply.schema.json`. The rules behind
`kiosk-scrim.json` are in [docs/kiosk-background-scrim.md](../docs/kiosk-background-scrim.md).

JSON Schema enforces structural shapes and per-field bounds only. Cross-field schedule semantics (`startMinute != endMinute`
and `60..1380`-minute open duration in `vectors/checkin-schedule.json`) are enforced by all three runtime validators, while
strict integer token syntax (rejecting zero-fraction/exponent JSON numbers like `1.0` and `1e0`) is enforced by the Java and
Kotlin parsers (JSON Schema Draft 2020-12 and JavaScript `timeWindow.ts` treat `1.0`/`1e0` as integers, matching
`vectors/daily-time-window.json`). On check-in `state`, the JSON schema enforces pairing and individual bounds
(`0..691199` / `1..691200`), `AgentDeviceState` decodes representable integral values without coercion or request failure,
and server-side semantic validation (`0 <= quietInSec < quietForSec <= 691200`) and persistence are deferred to the server
runtime implementation. These boundaries are pinned in `tests/proto/test_proto_schemas.py`.

## Transport

Commands are delivered in the `/checkin` response (see `endpoints.md`). To get them there quickly,
the agent holds a WebSocket wake channel, `/agent/ws/{deviceNumber}` (`AgentWakeEndpoint` on the
server, `TransportManager` in the agent): when a command is queued the server sends a small wake
signal and the agent checks in. The socket carries no commands. A periodic WorkManager check-in is
the fallback when it is down. The matrix is posted on the enrollment and check-in calls. Nothing here
assumes the wake channel is reliable; it is an optimization, the check-in loop is the source of truth.

A wake signal is one JSON text frame: `{"wake":"commands"}` (check in now) or
`{"wake":"interactive","ttlSec":120}` (a console is open: check in every few seconds for `ttlSec` seconds). The agent
ignores keys it doesn't know, treats a kind it doesn't know like `commands`, and drops a frame without `wake`.
`vectors/wake-signal.json` has the exact frames.

## Capability tiers for remote control

`capabilities.remoteControl.tier`:
- `none` — no capture/inject available.
- `view` — MediaProjection screen capture only (per-session consent). Universal Tier 0.
- `control` — capture + AccessibilityService input injection. Universal Tier 1.
- (`oem` / `system` tiers are future; advertised via `capabilities.oem`.)
