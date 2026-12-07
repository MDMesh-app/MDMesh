package com.mdmesh.core.testing

import com.mdmesh.policy.RestrictionAccess

/**
 * User restrictions in memory. [held] is our admin's own; [elsewhere] are set by another admin or the system;
 * adds of a key in [dropped] are ignored without an error, as Android does for a key this SDK doesn't know.
 */
class FakeRestrictionAccess(
    var deviceOwner: Boolean = true,
    val held: MutableSet<String> = mutableSetOf(),
    val elsewhere: MutableSet<String> = mutableSetOf(),
    val dropped: Set<String> = emptySet(),
) : RestrictionAccess {
    /** Thrown by the next add or clear, when set. */
    var writeError: Exception? = null

    override fun isDeviceOwner() = deviceOwner
    override fun holdsRestriction(key: String) = key in held
    override fun hasRestriction(key: String) = key in held || key in elsewhere
    override fun addRestriction(key: String) {
        writeError?.let { throw it }
        if (key !in dropped) held += key
    }
    override fun clearRestriction(key: String) {
        writeError?.let { throw it }
        held -= key
    }
}
