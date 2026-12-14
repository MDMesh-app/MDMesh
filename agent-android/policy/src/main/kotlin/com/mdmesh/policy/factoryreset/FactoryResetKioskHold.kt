package com.mdmesh.policy.factoryreset

import com.mdmesh.policy.PolicyOutcome

/**
 * Whether kiosk mode holds Factory reset: Block on right now. The kiosk guard (`KioskGuard` in `:core`) sets the
 * block while the device is in kiosk and, when kiosk ends, puts back what the configuration says. While it holds it,
 * an Allow from any writer (`config.apply` and its release, the boot re-apply, `policy.apply`) waits for the kiosk
 * to end, and whatever was asked last ([remember]) is what the device gets then, unless the configuration manages
 * the setting.
 */
fun interface FactoryResetKioskHold {
    fun held(): Boolean

    /**
     * A setting that reached the device while [held]: [blocked] is what to put back when kiosk ends. True only once it
     * is persisted or the configuration manages it: otherwise the exit would lose it, so it isn't reported applied.
     */
    fun remember(blocked: Boolean): Boolean = true

    /**
     * [remember] if [held], as one step: null when not held, to apply it now. A hold that ends concurrently (the kiosk
     * guard's disarm) overrides it, so a setting is either remembered before the exit puts Factory reset back, or
     * applied after it. A hold whose ending is unfinished also remembers it first (false when it can't), so the run
     * that finishes it puts back this setting.
     */
    fun rememberIfHeld(blocked: Boolean): Boolean? = if (held()) remember(blocked) else null

    companion object {
        /** No kiosk guard: for tests and wiring that have none. */
        val None = FactoryResetKioskHold { false }
    }
}

/**
 * The convergence point for every writer of Factory reset, as [WipeHeldFactoryResetPolicy] is for a wipe: while the
 * kiosk holds the block, Allow is deferred instead of applied. Block still applies.
 */
class KioskHeldFactoryResetPolicy(
    private val policy: FactoryResetPolicy,
    private val kiosk: FactoryResetKioskHold,
) : FactoryResetPolicy by policy {

    // Not delegated: a release is an Allow, and must pass this hold like one.
    override fun release(): PolicyOutcome = setEnabled(true)

    override fun setEnabled(enabled: Boolean): PolicyOutcome {
        // Kept first: a setting the guard couldn't persist is reported failed (and re-sent), never applied.
        val kept = kiosk.rememberIfHeld(blocked = !enabled) ?: return policy.setEnabled(enabled)
        val outcome = if (enabled) PolicyOutcome.Deferred(IN_KIOSK) else policy.setEnabled(false)
        return if (kept) outcome else PolicyOutcome.Failed(NOT_KEPT)
    }

    companion object {
        const val IN_KIOSK = "Factory reset stays blocked while the device is in kiosk mode."
        const val NOT_KEPT = "The device couldn't save this setting for when kiosk mode ends; it is sent again."
    }
}
