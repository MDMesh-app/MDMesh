package com.mdmesh.agent.service

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The watch that has a rule set again for an app that was installed or reinstalled while the agent runs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppAccessWatchTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val installed = mutableListOf<String>()

    private fun broadcast(action: String, pkg: String, replacing: Boolean = false) {
        context.sendBroadcast(
            Intent(action, Uri.fromParts("package", pkg, null)).putExtra(Intent.EXTRA_REPLACING, replacing),
        )
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    @Test fun `an added package is passed on, a reinstall too`() {
        AppAccessWatch(context) { installed += it }.start()
        broadcast(Intent.ACTION_PACKAGE_ADDED, "com.example.new")
        broadcast(Intent.ACTION_PACKAGE_ADDED, "com.example.back", replacing = true)
        assertEquals(listOf("com.example.new", "com.example.back"), installed)
    }

    @Test fun `a removed package, or one only changed, is not passed on`() {
        AppAccessWatch(context) { installed += it }.start()
        broadcast(Intent.ACTION_PACKAGE_REMOVED, "com.example.gone")
        broadcast(Intent.ACTION_PACKAGE_CHANGED, "com.example.changed")
        assertEquals(emptyList<String>(), installed)
    }

    @Test fun `nothing is heard before start`() {
        AppAccessWatch(context) { installed += it }
        broadcast(Intent.ACTION_PACKAGE_ADDED, "com.example.new")
        assertEquals(emptyList<String>(), installed)
    }
}
