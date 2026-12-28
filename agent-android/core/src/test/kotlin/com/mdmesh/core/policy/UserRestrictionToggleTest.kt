package com.mdmesh.core.policy

import com.mdmesh.core.testing.FakeRestrictionAccess
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.RestrictionAccess
import com.mdmesh.policy.UserRestrictionToggle
import com.mdmesh.policy.UserRestrictions.DISALLOW_AIRPLANE_MODE
import com.mdmesh.policy.UserRestrictions.DISALLOW_BLUETOOTH
import com.mdmesh.policy.UserRestrictions.DISALLOW_BLUETOOTH_SHARING
import com.mdmesh.policy.UserRestrictions.DISALLOW_CONFIG_MOBILE_NETWORKS
import com.mdmesh.policy.UserRestrictions.DISALLOW_CONFIG_TETHERING
import com.mdmesh.policy.UserRestrictions.DISALLOW_DATA_ROAMING
import com.mdmesh.policy.UserRestrictions.DISALLOW_MODIFY_ACCOUNTS
import com.mdmesh.policy.UserRestrictions.DISALLOW_MOUNT_PHYSICAL_MEDIA
import com.mdmesh.policy.UserRestrictions.DISALLOW_NETWORK_RESET
import com.mdmesh.policy.UserRestrictions.DISALLOW_OUTGOING_CALLS
import com.mdmesh.policy.UserRestrictions.DISALLOW_SMS
import com.mdmesh.policy.UserRestrictions.DISALLOW_USB_FILE_TRANSFER
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UserRestrictionToggleTest {
    private val usb = setOf(DISALLOW_USB_FILE_TRANSFER, DISALLOW_MOUNT_PHYSICAL_MEDIA)

    private fun toggle(key: String, access: RestrictionAccess) =
        requireNotNull(UserRestrictionToggle.create(key, access, sdkInt = 34))

    @Test fun `unsupported below the key's floor or without Device Owner`() {
        assertNull(UserRestrictionToggle.create("bluetooth", FakeRestrictionAccess(), sdkInt = 25))
        assertNull(UserRestrictionToggle.create("usbStorage", FakeRestrictionAccess(deviceOwner = false), sdkInt = 34))
    }

    @Test fun `keys another MDMesh feature also writes can't be toggles`() {
        for (key in listOf("safeBoot", "factoryReset", "camera")) {
            assertThrows(IllegalArgumentException::class.java) {
                UserRestrictionToggle.create(key, FakeRestrictionAccess(), sdkInt = 34)
            }
        }
    }

    @Test fun `a support check that throws is not swallowed, so the key fails closed`() {
        var failing = false
        val access = object : RestrictionAccess by FakeRestrictionAccess() {
            override fun isDeviceOwner(): Boolean {
                check(!failing) { "binder died" }
                return true
            }
        }
        val bluetooth = toggle("bluetooth", access)
        failing = true
        assertThrows(IllegalStateException::class.java) { bluetooth.isSupported() }
    }

    @Test fun `Block adds every restriction and Allow clears every one`() {
        val access = FakeRestrictionAccess()
        val toggle = toggle("usbStorage", access)

        assertEquals(PolicyOutcome.Applied, toggle.setEnabled(false))
        assertEquals(usb, access.held)
        assertEquals(PolicyOutcome.Applied, toggle.setEnabled(true))
        assertEquals(emptySet<String>(), access.held)
    }

    @Test fun `Block that Android didn't record is deferred, naming the setting and the key`() {
        val access = FakeRestrictionAccess(dropped = setOf(DISALLOW_MOUNT_PHYSICAL_MEDIA))
        val outcome = toggle("usbStorage", access).setEnabled(false)
        assertEquals(
            PolicyOutcome.Deferred(
                "USB storage: blocked, but Android didn't record it ($DISALLOW_MOUNT_PHYSICAL_MEDIA)",
            ),
            outcome,
        )
    }

    @Test fun `Allow while something else still blocks it is deferred`() {
        val access =
            FakeRestrictionAccess(held = mutableSetOf(DISALLOW_BLUETOOTH), elsewhere = mutableSetOf(DISALLOW_BLUETOOTH))
        val outcome = toggle("bluetooth", access).setEnabled(true)
        assertEquals(
            PolicyOutcome.Deferred(
                "Bluetooth: allowed, but another admin or the system still blocks it ($DISALLOW_BLUETOOTH)",
            ),
            outcome,
        )
        assertEquals("ours is cleared all the same", emptySet<String>(), access.held)
    }

    @Test fun `a restriction call that throws is a failure`() {
        val access = FakeRestrictionAccess().apply { writeError = SecurityException("not the device owner") }
        val outcome = toggle("bluetooth", access).setEnabled(false)
        assertTrue(outcome is PolicyOutcome.Failed && "not the device owner" in outcome.reason)
    }

    @Test fun `release lifts our block`() {
        val access = FakeRestrictionAccess(held = usb.toMutableSet())
        assertEquals(PolicyOutcome.Applied, toggle("usbStorage", access).release())
        assertEquals(emptySet<String>(), access.held)
    }

    @Test fun `Accounts blocks with DISALLOW_MODIFY_ACCOUNTS and release lifts it`() {
        val access = FakeRestrictionAccess()
        val accounts = toggle("modifyAccounts", access)

        assertEquals(PolicyOutcome.Applied, accounts.setEnabled(false))
        assertEquals(setOf(DISALLOW_MODIFY_ACCOUNTS), access.held)
        assertEquals(PolicyOutcome.Applied, accounts.release())
        assertEquals(emptySet<String>(), access.held)
    }

    @Test fun `all 8 cellular and connectivity toggles block, allow, and release their UserManager restriction`() {
        val cases = listOf(
            "mobileNetworks" to DISALLOW_CONFIG_MOBILE_NETWORKS,
            "dataRoaming" to DISALLOW_DATA_ROAMING,
            "airplaneMode" to DISALLOW_AIRPLANE_MODE,
            "tethering" to DISALLOW_CONFIG_TETHERING,
            "outgoingCalls" to DISALLOW_OUTGOING_CALLS,
            "sms" to DISALLOW_SMS,
            "networkReset" to DISALLOW_NETWORK_RESET,
            "bluetoothSharing" to DISALLOW_BLUETOOTH_SHARING,
        )
        for ((key, restriction) in cases) {
            val access = FakeRestrictionAccess()
            val policy = toggle(key, access)

            assertEquals(key, PolicyOutcome.Applied, policy.setEnabled(false))
            assertEquals(key, setOf(restriction), access.held)
            assertEquals(key, PolicyOutcome.Applied, policy.setEnabled(true))
            assertEquals(key, emptySet<String>(), access.held)
            assertEquals(key, PolicyOutcome.Applied, policy.setEnabled(false))
            assertEquals(key, setOf(restriction), access.held)
            assertEquals(key, PolicyOutcome.Applied, policy.release())
            assertEquals(key, emptySet<String>(), access.held)
        }
    }

    @Test fun `airplaneMode requires API 28 and bluetoothSharing requires API 26`() {
        assertNull(UserRestrictionToggle.create("airplaneMode", FakeRestrictionAccess(), sdkInt = 27))
        assertEquals(
            PolicyOutcome.Applied,
            requireNotNull(UserRestrictionToggle.create("airplaneMode", FakeRestrictionAccess(), sdkInt = 28))
                .setEnabled(false),
        )

        assertNull(UserRestrictionToggle.create("bluetoothSharing", FakeRestrictionAccess(), sdkInt = 25))
        assertEquals(
            PolicyOutcome.Applied,
            requireNotNull(UserRestrictionToggle.create("bluetoothSharing", FakeRestrictionAccess(), sdkInt = 26))
                .setEnabled(false),
        )
    }
}
