/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.mdmesh.policy.uninstallapps

import android.content.Context
import android.util.Log
import com.mdmesh.policy.PolicyOutcome

/**
 * Set while an MDMesh-initiated `app.uninstall` runs, so `uninstallApps: false` (`DISALLOW_UNINSTALL_APPS`) is not
 * put back mid-uninstall while `ConfigApplier.mutex` is released during `PackageInstaller.uninstall`.
 *
 * Modeled on [com.mdmesh.policy.factoryreset.FactoryResetWipeHold]: persisted synchronously with
 * `SharedPreferences.Editor.commit()` before lifting `DISALLOW_UNINSTALL_APPS` and cleared when the uninstall ends.
 * If the process dies or the device reboots mid-uninstall, the next start finds a saved hold with no active in-process
 * uninstall ([consumeStaleHold]) and restores `DISALLOW_UNINSTALL_APPS`.
 *
 * Also bounds a saved hold's lifetime by [MAX_HOLD_MS] of uptime so an orphaned hold can never defer `uninstallApps`
 * indefinitely even before startup healing runs.
 */
class UninstallAppsHold(
    private val store: UninstallAppsHoldStore = InMemoryUninstallAppsHoldStore(),
    private val bootId: () -> Long = { 0L },
    private val nowMs: () -> Long = { System.nanoTime() / NANOS_PER_MS },
) {
    /** Non-null only while an uninstall in THIS process holds the lift. */
    private var heldAtMs: Long? = null
    private var activeDepth: Int = 0
    private var wasBlocked: Boolean = false
    private var deferredWhileHeld: Boolean = false

    val held: Boolean
        @Synchronized get() {
            if (activeDepth > 0) return true
            val saved = savedForThisBoot() ?: return false
            val elapsed = nowMs() - saved.atMs
            if (elapsed < 0 || elapsed >= MAX_HOLD_MS) {
                store.saved = null
                return false
            }
            return true
        }

    /** Called under `ConfigApplier.exclusive` right before lifting `DISALLOW_UNINSTALL_APPS`. */
    @Synchronized
    fun hold(wasBlocked: Boolean) {
        val at = nowMs()
        if (activeDepth == 0) {
            heldAtMs = at
            this.wasBlocked = wasBlocked
            deferredWhileHeld = false
            store.saved = SavedUninstallAppsHold(boot = bootId(), atMs = at, wasBlocked = wasBlocked)
        } else if (wasBlocked && !this.wasBlocked) {
            this.wasBlocked = true
            store.saved = store.saved?.copy(wasBlocked = true)
        }
        activeDepth++
    }

    /** Notes that a policy write (`uninstallApps: false`) was deferred while this hold was active. */
    @Synchronized
    fun noteDeferred() {
        if (activeDepth > 0) deferredWhileHeld = true
    }

    /**
     * Notes that `uninstallApps` was explicitly allowed or released (`setEnabled(true)` / `release()`) while a hold
     * is active or awaiting crash-heal, so neither normal completion nor crash-heal re-applies
     * `DISALLOW_UNINSTALL_APPS`.
     */
    @Synchronized
    fun noteCleared() {
        wasBlocked = false
        deferredWhileHeld = false
        store.saved?.let { saved ->
            if (saved.wasBlocked) {
                store.saved = saved.copy(wasBlocked = false)
            }
        }
    }

    /**
     * Called under `ConfigApplier.exclusive` after `installManager.uninstall` returns (or throws/cancels).
     * Returns whether any `uninstallApps: false` apply was deferred while held, and whether this release ended the
     * outermost active hold.
     */
    @Synchronized
    fun release(): ReleaseResult = when {
        activeDepth <= 0 -> {
            clear()
            ReleaseResult(ended = true, wasDeferred = false, wasBlocked = false)
        }
        activeDepth > 1 -> {
            activeDepth--
            ReleaseResult(ended = false, wasDeferred = false, wasBlocked = false)
        }
        else -> {
            val wasDeferred = deferredWhileHeld
            val blocked = wasBlocked
            clear()
            ReleaseResult(ended = true, wasDeferred = wasDeferred, wasBlocked = blocked)
        }
    }

    /**
     * Startup stale-hold heal: if a previous process or boot left a saved hold on disk and THIS process has no active
     * uninstall, clears the persisted record and returns it so the caller can restore `DISALLOW_UNINSTALL_APPS`.
     * Returns `null` when no stale hold exists or when this process is actively uninstalling.
     */
    @Synchronized
    fun consumeStaleHold(): SavedUninstallAppsHold? =
        if (activeDepth > 0) {
            null
        } else {
            store.saved?.also {
                store.saved = null
                heldAtMs = null
                wasBlocked = false
                deferredWhileHeld = false
            }
        }

    private fun clear() {
        activeDepth = 0
        heldAtMs = null
        wasBlocked = false
        deferredWhileHeld = false
        store.saved = null
    }

    private fun savedForThisBoot(): SavedUninstallAppsHold? {
        val saved = store.saved
        val boot = bootId()
        val staleBoot = saved != null && boot != 0L && saved.boot != 0L && saved.boot != boot
        if (staleBoot) store.saved = null
        return if (staleBoot) null else saved
    }

    data class ReleaseResult(val ended: Boolean, val wasDeferred: Boolean, val wasBlocked: Boolean = false)

    companion object {
        const val MAX_HOLD_MS = 10L * 60L * 1000L
        private const val NANOS_PER_MS = 1_000_000L
    }
}

/**
 * Convergence point for every writer of `uninstallApps`: while [hold] is active, Block is deferred instead of applied
 * so MDMesh's own uninstall is not interrupted. Allow and release still apply immediately.
 */
class HeldUninstallAppsPolicy(
    private val policy: UninstallAppsPolicy,
    private val hold: UninstallAppsHold,
) : UninstallAppsPolicy by policy {

    override fun release(): PolicyOutcome = setEnabled(true)

    override fun setEnabled(enabled: Boolean): PolicyOutcome =
        if (!enabled && hold.held) {
            hold.noteDeferred()
            PolicyOutcome.Deferred(UNINSTALLING)
        } else {
            policy.setEnabled(enabled).also { outcome ->
                if (enabled && outcome !is PolicyOutcome.Failed) {
                    hold.noteCleared()
                }
            }
        }

    companion object {
        const val UNINSTALLING = "A managed app uninstall is under way."
    }
}

/** Persisted record of an in-flight managed uninstall hold. */
data class SavedUninstallAppsHold(val boot: Long, val atMs: Long, val wasBlocked: Boolean)

/** Where [UninstallAppsHold] persists its active hold; null when none. */
interface UninstallAppsHoldStore {
    var saved: SavedUninstallAppsHold?
}

class InMemoryUninstallAppsHoldStore : UninstallAppsHoldStore {
    @Volatile
    override var saved: SavedUninstallAppsHold? = null
}

/**
 * [UninstallAppsHoldStore] in SharedPreferences (`commit()`, not `apply()`: must hit disk before lifting the block).
 */
class SharedPrefsUninstallAppsHoldStore(context: Context) : UninstallAppsHoldStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override var saved: SavedUninstallAppsHold?
        get() {
            if (!prefs.getBoolean(KEY_ACTIVE, false)) return null
            return SavedUninstallAppsHold(
                boot = prefs.getLong(KEY_BOOT, 0L),
                atMs = prefs.getLong(KEY_AT, 0L),
                wasBlocked = prefs.getBoolean(KEY_WAS_BLOCKED, false),
            )
        }
        set(v) {
            val committed = prefs.edit().apply {
                if (v == null) {
                    remove(KEY_ACTIVE)
                    remove(KEY_BOOT)
                    remove(KEY_AT)
                    remove(KEY_WAS_BLOCKED)
                } else {
                    putBoolean(KEY_ACTIVE, true)
                    putLong(KEY_BOOT, v.boot)
                    putLong(KEY_AT, v.atMs)
                    putBoolean(KEY_WAS_BLOCKED, v.wasBlocked)
                }
            }.commit()
            if (!committed) {
                Log.w(TAG, if (v == null) "uninstall hold not cleared on disk" else "uninstall hold not saved")
            }
        }

    private companion object {
        const val TAG = "UninstallAppsHold"
        const val PREFS_NAME = "mdm_uninstall_apps_hold"
        const val KEY_ACTIVE = "active"
        const val KEY_BOOT = "heldBoot"
        const val KEY_AT = "heldAtMs"
        const val KEY_WAS_BLOCKED = "wasBlocked"
    }
}
