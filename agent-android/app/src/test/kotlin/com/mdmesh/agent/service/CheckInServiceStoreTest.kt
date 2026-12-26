package com.mdmesh.agent.service

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.agent.stress.StoreCorruption
import com.mdmesh.core.store.AgentDataStores
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/** The service's start on a device whose storage can't be read: its first check-in fails, the process goes on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CheckInServiceStoreTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val storage by lazy { StoreCorruption(app) }

    private fun startsWithUnreadable(vararg stores: String) {
        stores.forEach(storage::unreadable)
        var waited = Result.success(Unit)
        val uncaught = catchingUncaught {
            val service = Robolectric.buildService(CheckInService::class.java, Intent(app, CheckInService::class.java))
                .create().startCommand(0, 1).get()
            storage.eventually("the first check-in to fail") { service.syncStatus.lastError.value != null }
            // The start's own read, then the re-read of a service without credentials.
            waited = runCatching { storage.eventually("two failed credential reads") { failedReads() >= 2 } }
        }
        assertNull(uncaught)
        waited.getOrThrow()
    }

    private fun failedReads() = ShadowLog.getLogs().count { it.msg == "credentials unreadable, retrying" }

    @Test fun `an unreadable identity store ends no process`() = startsWithUnreadable(AgentDataStores.IDENTITY)

    @Test fun `unreadable identity and enrollment stores end no process`() =
        startsWithUnreadable(AgentDataStores.IDENTITY, AgentDataStores.ENROLL)
}
