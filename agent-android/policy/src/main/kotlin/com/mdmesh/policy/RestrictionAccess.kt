package com.mdmesh.policy

import android.os.UserManager
import com.mdmesh.policy.wifi.DpmHandle

/** The user-restriction calls a policy makes; [DpmRestrictionAccess] on a device, a fake in tests. */
interface RestrictionAccess {
    fun isDeviceOwner(): Boolean

    /** Whether our admin sets [key]. */
    fun holdsRestriction(key: String): Boolean

    /** Whether [key] is in force from any source (another admin, the system), ours included. */
    fun hasRestriction(key: String): Boolean
    fun addRestriction(key: String)
    fun clearRestriction(key: String)
}

/** [holdsRestriction] reads our admin's own restrictions; [hasRestriction] asks [UserManager], which sees all. */
class DpmRestrictionAccess(
    private val handle: DpmHandle,
    private val users: UserManager,
) : RestrictionAccess {
    override fun isDeviceOwner() = handle.dpm.isDeviceOwnerApp(handle.admin.packageName)
    override fun holdsRestriction(key: String) = handle.dpm.getUserRestrictions(handle.admin).getBoolean(key)
    override fun hasRestriction(key: String) = users.hasUserRestriction(key)
    override fun addRestriction(key: String) = handle.dpm.addUserRestriction(handle.admin, key)
    override fun clearRestriction(key: String) = handle.dpm.clearUserRestriction(handle.admin, key)
}
