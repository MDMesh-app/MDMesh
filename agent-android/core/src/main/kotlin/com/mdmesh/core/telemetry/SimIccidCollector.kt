package com.mdmesh.core.telemetry

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import com.mdmesh.proto.SimSubscriptionInfo
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Best-effort snapshot of ACTIVE SIM subscriptions with slot and carrier metadata.
 * Android's slotIndex is not an IMEI index and subscriptionId is not persistent.
 * Inactive eSIM profiles are not enumerated. Fail-safe on devices without telephony,
 * without READ_PHONE_STATE, or when OEM / OS rules raise SecurityException.
 */
@Singleton
class SimIccidCollector internal constructor(
    private val context: Context,
    private val readCompleteSubscriptions: (SubscriptionManager) -> List<SubscriptionInfo>?,
    private val readActiveSubscriptions: (SubscriptionManager) -> List<SubscriptionInfo>?,
    private val readSimSerialNumber: (TelephonyManager, Int) -> String?,
) {
    @Inject
    @SuppressLint("MissingPermission", "HardwareIds")
    constructor(@ApplicationContext context: Context) : this(
        context = context,
        readCompleteSubscriptions = { sm ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                sm.completeActiveSubscriptionInfoList
            } else {
                null
            }
        },
        readActiveSubscriptions = { sm -> sm.activeSubscriptionInfoList },
        readSimSerialNumber = { tm, subId ->
            @Suppress("DEPRECATION")
            tm.createForSubscriptionId(subId).simSerialNumber
        },
    )

    fun collect(): List<SimSubscriptionInfo> =
        collectRecords().map {
            SimSubscriptionInfo(
                iccid = it.iccid,
                slotIndex = it.slotIndex,
                subscriptionId = it.subscriptionId,
                embedded = it.embedded,
                carrierName = it.carrierName,
            )
        }

    private fun collectRecords(): List<SimIdentity> {
        if (!hasTelephonyFeature() || !hasReadPhoneStatePermission()) return emptyList()
        val tm = runCatching {
            context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        }.getOrNull()
        val subscriptions = runCatching {
            context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
        }.getOrNull()
        return if (tm == null || subscriptions == null) {
            emptyList()
        } else {
            val records = activeSubscriptions(subscriptions).mapNotNull { sub ->
                mapSubscription(tm, sub)
            }
            SimIdentityMapper.unique(records)
        }
    }

    private fun hasTelephonyFeature(): Boolean {
        val pm = runCatching { context.packageManager }.getOrNull() ?: return false
        return pm.hasSystemFeature(PackageManager.FEATURE_TELEPHONY) ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                pm.hasSystemFeature(PackageManager.FEATURE_TELEPHONY_EUICC)) ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                pm.hasSystemFeature(PackageManager.FEATURE_TELEPHONY_SUBSCRIPTION))
    }

    private fun hasReadPhoneStatePermission(): Boolean =
        runCatching {
            context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) ==
                PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

    private fun activeSubscriptions(subscriptions: SubscriptionManager): List<SubscriptionInfo> {
        val complete = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { readCompleteSubscriptions(subscriptions) }.getOrNull()
        } else {
            null
        }
        return if (!complete.isNullOrEmpty()) {
            complete
        } else {
            runCatching { readActiveSubscriptions(subscriptions) }.getOrNull().orEmpty()
        }
    }

    @Suppress("DEPRECATION")
    private fun mapSubscription(tm: TelephonyManager, sub: SubscriptionInfo): SimIdentity? {
        val subId = runCatching { sub.subscriptionId }.getOrNull()
        val fromTm = if (subId != null && subId >= 0) {
            runCatching { readSimSerialNumber(tm, subId) }.getOrNull()
        } else {
            null
        }
        val fromSub = runCatching { sub.iccId }.getOrNull()
        val embedded = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { sub.isEmbedded }.getOrNull()
        } else {
            null
        }
        return SimIdentityMapper.create(
            iccid = IccidSanitizer.validOrNull(fromTm) ?: fromSub,
            slotIndex = runCatching { sub.simSlotIndex }.getOrNull(),
            subscriptionId = subId,
            embedded = embedded,
            carrierName = runCatching { sub.carrierName?.toString() }.getOrNull(),
        )
    }
}
