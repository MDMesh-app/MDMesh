package com.mdmesh.proto

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

/**
 * Request/response bodies for the `/rest/public/agent/v1` endpoints.
 * Mirrors `proto/agent-*.schema.json` and `proto/endpoints.md`.
 *
 * These reuse the capability-matrix building blocks ([AgentInfo], [DeviceInfo],
 * [Capabilities], [CommandEnvelope], [CommandResult]) so there is a single source of
 * truth for the wire shapes.
 */

/** POST /enroll body. Token-gated; the server issues the device id (so [device].id is ignored here). */
@Serializable
data class AgentEnrollRequest(
    val protocolVersion: String = ProtocolJson.PROTOCOL_VERSION,
    val enrollToken: String,
    val agent: AgentInfo,
    val device: DeviceInfo,
    val capabilities: Capabilities,
    /** Stable, permission-free device id (enrollment-specific id / ANDROID_ID) so the server
     *  can recognise a re-enrolling physical device and flag duplicate rows. */
    val hardwareId: String? = null,
    /** Random id of this enrollment, kept until the first check-in succeeds and sent again on every retry, so a retry
     *  whose response was lost gets the same device back (protocol 1.9; older servers ignore it). */
    val enrollAttempt: String? = null,
    /** True on the agent's credential recovery: the server only resumes this attempt's device, never makes one
     *  (protocol 1.9; sent only to servers that answered [AgentEnrollResponse.resumeSupported]). */
    val resumeOnly: Boolean? = null,
)

/**
 * `data` payload of the enroll response: the server-issued opaque device id and the
 * per-device secret. The secret is presented as `Authorization: Bearer <secret>` on every
 * check-in; it is returned exactly once, here, and must be persisted immediately.
 */
@Serializable
data class AgentEnrollResponse(
    val protocolVersion: String = ProtocolJson.PROTOCOL_VERSION,
    val deviceId: String,
    val configurationName: String? = null,
    val deviceSecret: String? = null,
    /** True from servers that resume enrollments (protocol 1.9): the agent may recover refused credentials. */
    val resumeSupported: Boolean? = null,
)

/** POST /checkin body: re-advertise capabilities, ack prior commands, pull the next batch. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class AgentCheckInRequest(
    /**
     * Always sent, unlike other defaults (protocol 1.12): the server learns from it that this agent keeps the events
     * past `eventsAccepted`. To an agent that doesn't say, it can't report a partial batch, so it fails the check-in.
     */
    @EncodeDefault
    val protocolVersion: String = ProtocolJson.PROTOCOL_VERSION,
    val deviceId: String,
    val capabilities: Capabilities,
    /** Acks for commands delivered in a previous cycle. */
    val results: List<CommandResult> = emptyList(),
    /** Accept/report only: do not pull another command in this cycle (protocol 1.13). */
    val resultOnly: Boolean = false,
    /** This agent can stage one following app while the preceding app installs (protocol 1.13). */
    @EncodeDefault
    val appInstallWindow: Int = 2,
    /** Compact device-state snapshot piggybacked on each check-in (powers the admin console). */
    val state: AgentDeviceStateDto? = null,
    /** Full device census (supersedes [state], which stays for one version for back-compat). */
    val telemetry: TelemetrySnapshot? = null,
    /** Buffered lifecycle events flushed on this check-in. */
    val events: List<TelemetryEventDto> = emptyList(),
    /** Same stable device id as enroll — lets already-enrolled devices backfill it. */
    val hardwareId: String? = null,
)

/** Compact device-state snapshot (device -> server) reported on each check-in. */
@Serializable
data class AgentDeviceStateDto(
    val battery: Int,
    val charging: Boolean,
    val locked: Boolean,
    val kioskActive: Boolean,
    val androidRelease: String,
    val lastBootAt: Long,
    /** Installed agent versionName, e.g. "0.1.4". Null on older agents that don't report it. */
    val agentVersion: String? = null,
    /** Current connectivity power mode ("adaptive" | "alwaysOn"). */
    val powerMode: String? = null,
    /** Revision of the last desired-state document the agent fully applied; null until the first successful config.apply. */
    val appliedConfigRevision: String? = null,
)

/** `data` payload of the checkin response: capability-gated commands to reconcile. */
@Serializable
data class AgentCheckInResponse(
    val protocolVersion: String = ProtocolJson.PROTOCOL_VERSION,
    val commands: List<CommandEnvelope> = emptyList(),
    /**
     * [INSTALL_INTEGRITY_REQUIRED] when the server puts a SHA-256 on every `app.install` it queues, so the agent can
     * refuse one without. Absent from older servers (since protocol 1.3).
     */
    val installIntegrity: String? = null,
    /**
     * How many of the request's `results`, counted from the first, the server took; the agent keeps the rest for the
     * next check-in. Null (older servers): all of them.
     */
    val resultsAccepted: Int? = null,
    /**
     * How many of the request's `events`, counted from the first, the server consumed (stored, or skipped as invalid);
     * the agent sends the rest on the next check-in. Null (servers before protocol 1.12): the first 100.
     */
    val eventsAccepted: Int? = null,
    /**
     * More commands remain after this bounded response (protocol 1.13). A newer agent continues immediately after
     * it has persisted the outcomes from this response; absent from older servers means no requested continuation.
     */
    val moreCommands: Boolean = false,
) {
    companion object {
        const val INSTALL_INTEGRITY_REQUIRED: String = "required"
    }
}
