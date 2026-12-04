package com.mdmesh.policy

import android.os.Build

/**
 * An on/off setting that is only `DISALLOW_*` user restrictions ([UserRestrictions.forKey]): Block adds each one,
 * Allow clears each one, and so does [release] when the configuration stops managing the key. Each call then reads
 * back what is in force:
 *  - Block that Android didn't record (it drops a key this SDK doesn't know, without an error) is deferred;
 *  - Allow while another admin, an OEM default or a system app still blocks the setting is deferred.
 * The readback sees what Android recorded, not whether the Bluetooth or USB stack obeys it.
 *
 * Only for [UserRestrictions.TOGGLE_KEYS], so [release] never lifts a block another MDMesh feature set.
 */
class UserRestrictionToggle private constructor(
    override val capabilityKey: String,
    private val access: RestrictionAccess,
    private val sdkInt: Int,
) : TogglePolicy, ReleasablePolicy {

    private val name = UserRestrictions.TOGGLE_KEYS.getValue(capabilityKey)
    private val restrictions = requireNotNull(UserRestrictions.forKey(capabilityKey))
    private val minSdk = requireNotNull(UserRestrictions.minSdkForKey(capabilityKey))

    /** Not wrapped: a throw reaches [TogglePolicyResolver] as a probe error, so the key fails closed. */
    override fun isSupported() = sdkInt >= minSdk && access.isDeviceOwner()

    /**
     * `policy.apply` calls this outside the configuration's lock, so a boot re-apply in between can make one
     * readback see the other's write: one spurious deferred, cleared by the next apply.
     */
    override fun setEnabled(enabled: Boolean): PolicyOutcome = runCatching {
        restrictions.forEach { if (enabled) access.clearRestriction(it) else access.addRestriction(it) }
        val wrong = restrictions.filter { access.hasRestriction(it) == enabled }.joinToString()
        when {
            wrong.isEmpty() -> PolicyOutcome.Applied
            enabled ->
                PolicyOutcome.Deferred("$name: allowed, but another admin or the system still blocks it ($wrong)")
            else -> PolicyOutcome.Deferred("$name: blocked, but Android didn't record it ($wrong)")
        }
    }.getOrElse { PolicyOutcome.Failed(it.message ?: "$capabilityKey setEnabled failed") }

    override fun release(): PolicyOutcome = setEnabled(true)

    companion object {
        /** The toggle for [key] (one of [UserRestrictions.TOGGLE_KEYS]), or null when this device can't apply it. */
        fun create(
            key: String,
            access: RestrictionAccess,
            sdkInt: Int = Build.VERSION.SDK_INT,
        ): UserRestrictionToggle? {
            require(key in UserRestrictions.TOGGLE_KEYS) { "$key is not a restriction toggle" }
            return UserRestrictionToggle(key, access, sdkInt).takeIf { it.isSupported() }
        }
    }
}
