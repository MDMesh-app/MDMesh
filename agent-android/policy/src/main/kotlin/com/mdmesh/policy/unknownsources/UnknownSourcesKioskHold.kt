/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.mdmesh.policy.unknownsources

import com.mdmesh.policy.PolicyOutcome

/**
 * Whether kiosk mode holds unknown-sources installation blocked right now. The kiosk guard (`KioskGuard` in `:core`)
 * sets the block while the device is in kiosk and, when kiosk ends, puts back what the configuration says (or what
 * was set before kiosk when unmanaged). While it holds it, an Allow or release from any writer waits for the kiosk to
 * end, and whatever was asked last ([remember]) is what the device gets then unless the configuration manages it.
 */
fun interface UnknownSourcesKioskHold {
    fun held(): Boolean

    /**
     * A setting that reached the device while [held]: [blocked] is what to put back when kiosk ends. True only once it
     * is persisted or the configuration manages it; otherwise the exit would lose it, so it isn't reported applied.
     */
    fun remember(blocked: Boolean): Boolean = true

    /**
     * [remember] if [held], as one step: null when not held, to apply it now. A hold that ends concurrently (the kiosk
     * guard's disarm) orders against it so a setting is either remembered before the exit puts unknown sources back,
     * or applied after it.
     */
    fun rememberIfHeld(blocked: Boolean): Boolean? = if (held()) remember(blocked) else null

    companion object {
        /** No kiosk guard: for tests and wiring that have none. */
        val None = UnknownSourcesKioskHold { false }
    }
}

/**
 * Convergence point for every writer of `installUnknownSources`: while kiosk mode holds unknown sources blocked,
 * Allow (and release) is deferred instead of applied. Block still applies cleanly.
 */
class KioskHeldInstallUnknownSourcesPolicy(
    private val policy: InstallUnknownSourcesPolicy,
    private val kiosk: UnknownSourcesKioskHold,
) : InstallUnknownSourcesPolicy by policy {

    // Not delegated: a release is an Allow and must pass this hold like one.
    override fun release(): PolicyOutcome = setEnabled(true)

    override fun setEnabled(enabled: Boolean): PolicyOutcome {
        // Kept first: a setting the guard couldn't persist is reported failed (and re-sent), never applied.
        val kept = kiosk.rememberIfHeld(blocked = !enabled) ?: return policy.setEnabled(enabled)
        val outcome = if (enabled) PolicyOutcome.Deferred(IN_KIOSK) else policy.setEnabled(false)
        return if (kept) outcome else PolicyOutcome.Failed(NOT_KEPT)
    }

    companion object {
        const val IN_KIOSK = "Unknown sources stay blocked while the device is in kiosk mode."
        const val NOT_KEPT = "The device couldn't save this setting for when kiosk mode ends; it is sent again."
    }
}
