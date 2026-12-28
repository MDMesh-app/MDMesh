package com.mdmesh.core.telemetry

import android.Manifest
import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.UserManager
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.policy.wifi.DpmHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSubscriptionManager.SubscriptionInfoBuilder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SimIccidCollectorTest {

    private fun app(): Application = ApplicationProvider.getApplicationContext()

    private fun grantTelephonyAndPermission(context: Application) {
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_TELEPHONY, true)
        shadowOf(context).grantPermissions(Manifest.permission.READ_PHONE_STATE)
    }

    private fun subInfo(
        id: Int,
        slotIndex: Int,
        iccid: String?,
        carrierName: String?,
        embedded: Boolean = false,
    ): SubscriptionInfo = SubscriptionInfoBuilder.newBuilder()
        .setId(id)
        .setSimSlotIndex(slotIndex)
        .apply {
            if (iccid != null) setIccId(iccid)
            if (carrierName != null) setCarrierName(carrierName)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) setIsEmbedded(embedded)
        }
        .buildSubscriptionInfo()

    @Test
    fun `collects dual SIM with physical SIM and eSIM sorted by slot`() {
        val context = app()
        grantTelephonyAndPermission(context)
        val sm = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
        val esim = subInfo(SUB_B, slotIndex = 1, iccid = ICCID_B, carrierName = "Carrier B", embedded = true)
        val physical = subInfo(SUB_A, slotIndex = 0, iccid = ICCID_A, carrierName = "Carrier A", embedded = false)
        shadowOf(sm).setActiveSubscriptionInfoList(listOf(esim, physical))

        val collector = SimIccidCollector(context)
        val result = collector.collect()

        assertEquals(2, result.size)
        assertEquals(0, result[0].slotIndex)
        assertEquals(ICCID_A, result[0].iccid)
        assertEquals("Carrier A", result[0].carrierName)
        assertEquals(false, result[0].embedded)

        assertEquals(1, result[1].slotIndex)
        assertEquals(ICCID_B, result[1].iccid)
        assertEquals("Carrier B", result[1].carrierName)
        assertEquals(true, result[1].embedded)
    }

    @Test
    fun `returns empty list when no SIMs are active`() {
        val context = app()
        grantTelephonyAndPermission(context)
        val sm = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
        shadowOf(sm).setActiveSubscriptionInfoList(emptyList())

        assertTrue(SimIccidCollector(context).collect().isEmpty())
    }

    @Test
    fun `returns empty list when device lacks telephony feature`() {
        val context = app()
        val pm = shadowOf(context.packageManager)
        pm.setSystemFeature(PackageManager.FEATURE_TELEPHONY, false)
        pm.setSystemFeature(PackageManager.FEATURE_TELEPHONY_EUICC, false)
        pm.setSystemFeature(PackageManager.FEATURE_TELEPHONY_SUBSCRIPTION, false)
        shadowOf(context).grantPermissions(Manifest.permission.READ_PHONE_STATE)
        val sm = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
        shadowOf(sm).setActiveSubscriptionInfoList(
            listOf(subInfo(SUB_A, slotIndex = 0, iccid = ICCID_A, carrierName = "Carrier A")),
        )

        assertTrue(SimIccidCollector(context).collect().isEmpty())
    }

    @Test
    fun `returns empty list when READ_PHONE_STATE permission is denied`() {
        val context = app()
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_TELEPHONY, true)
        shadowOf(context).denyPermissions(Manifest.permission.READ_PHONE_STATE)
        val sm = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
        shadowOf(sm).setActiveSubscriptionInfoList(
            listOf(subInfo(SUB_A, slotIndex = 0, iccid = ICCID_A, carrierName = "Carrier A")),
        )

        assertTrue(SimIccidCollector(context).collect().isEmpty())
    }

    @Test
    fun `falls back to activeSubscriptionInfoList when completeActiveSubscriptionInfoList throws SecurityException`() {
        val context = app()
        grantTelephonyAndPermission(context)
        val sub = subInfo(SUB_A, slotIndex = 0, iccid = ICCID_A, carrierName = "Carrier A", embedded = false)
        val collector = SimIccidCollector(
            context = context,
            readCompleteSubscriptions = { throw SecurityException("READ_PRIVILEGED_PHONE_STATE required") },
            readActiveSubscriptions = { listOf(sub) },
            readSimSerialNumber = { _, _ -> throw SecurityException("no privileged identifier access") },
        )

        val result = collector.collect()

        assertEquals(1, result.size)
        assertEquals(ICCID_A, result.single().iccid)
        assertEquals("Carrier A", result.single().carrierName)
    }

    @Test
    fun `returns empty list when both subscription queries throw SecurityException`() {
        val context = app()
        grantTelephonyAndPermission(context)
        val deny: () -> Nothing = { throw SecurityException("denied") }
        val collector = SimIccidCollector(
            context = context,
            readCompleteSubscriptions = { deny() },
            readActiveSubscriptions = { deny() },
            readSimSerialNumber = { _, _ -> deny() },
        )

        assertTrue(collector.collect().isEmpty())
    }

    @Test
    fun `keeps slot and carrier metadata when ICCID reads throw SecurityException`() {
        val context = app()
        grantTelephonyAndPermission(context)
        val sub = subInfo(SUB_A, slotIndex = 0, iccid = null, carrierName = "Carrier A", embedded = false)
        val collector = SimIccidCollector(
            context = context,
            readCompleteSubscriptions = { listOf(sub) },
            readActiveSubscriptions = { listOf(sub) },
            readSimSerialNumber = { _, _ -> throw SecurityException("denied") },
        )

        val result = collector.collect()

        assertEquals(1, result.size)
        assertNull(result.single().iccid)
        assertEquals(0, result.single().slotIndex)
        assertEquals("Carrier A", result.single().carrierName)
    }

    @Test
    @Config(sdk = [26])
    fun `leaves embedded null on Android 8 before API 28`() {
        val context = app()
        grantTelephonyAndPermission(context)
        val sm = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
        shadowOf(sm).setActiveSubscriptionInfoList(
            listOf(subInfo(SUB_A, slotIndex = 0, iccid = ICCID_A, carrierName = "Carrier A", embedded = true)),
        )

        val result = SimIccidCollector(context).collect()

        assertEquals(1, result.size)
        assertNull(result.single().embedded)
        assertEquals(ICCID_A, result.single().iccid)
    }

    @Test
    fun `IdentityCollector populates both iccid and simSubscriptions`() {
        val context = app()
        grantTelephonyAndPermission(context)
        val sm = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
        shadowOf(sm).setActiveSubscriptionInfoList(
            listOf(
                subInfo(SUB_A, slotIndex = 0, iccid = ICCID_A, carrierName = "Carrier A", embedded = false),
                subInfo(SUB_B, slotIndex = 1, iccid = null, carrierName = "Carrier B", embedded = true),
            ),
        )

        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        val users = context.getSystemService(UserManager::class.java)
        val handle = DpmHandle(dpm, ComponentName(context, "com.mdmesh.agent.admin.AdminReceiver"), users)
        val identity = IdentityCollector(context, SimIccidCollector(context), handle).collect()

        assertEquals(listOf(ICCID_A), identity.iccid)
        assertEquals(2, identity.simSubscriptions.size)
        assertEquals("Carrier A", identity.simSubscriptions[0].carrierName)
        assertEquals("Carrier B", identity.simSubscriptions[1].carrierName)
    }

    private companion object {
        const val SUB_A = 10
        const val SUB_B = 20
        const val ICCID_A = "0012345678901234567"
        const val ICCID_B = "8912345678901234567"
    }
}
