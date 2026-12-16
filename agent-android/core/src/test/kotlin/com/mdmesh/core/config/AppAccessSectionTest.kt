package com.mdmesh.core.config

import com.mdmesh.core.install.PendingInstalls
import com.mdmesh.core.store.ConfigStateStore
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.testing.FakeAppAccess
import com.mdmesh.core.testing.LoggingStore
import com.mdmesh.core.testing.fixedToggles
import com.mdmesh.core.testing.noKiosk
import com.mdmesh.policy.AppAccess
import com.mdmesh.proto.ConfigAppAccess
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigOutcome
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the app access section does with a document, in the order of its checks, through the real applier. */
class AppAccessSectionTest {
    private val events = mutableListOf<String>()
    private val access = FakeAppAccess(events).apply { installed += listOf(APP, OTHER) }
    private val memory = InMemoryConfigStateStore()
    private val store = LoggingStore(memory, events)
    private val installs = PendingInstalls()
    private var protection: (Set<String>) -> Map<String, String> = { emptyMap() }
    private var elsewhere = emptySet<String>()
    private val applier = ConfigApplier(
        fixedToggles(), noKiosk(), {}, store,
        appAccess = access, protectedApps = { protection(it) }, hiddenElsewhere = { it in elsewhere },
        installs = installs,
    )

    private fun doc(revision: String, vararg rules: Pair<String, String>) = ConfigApplyPayload(
        revision = revision, appAccess = rules.map { (pkg, state) -> ConfigAppAccess(pkg, state) },
    )

    private fun key(pkg: String = APP) = "appAccess.$pkg"
    private val record get() = memory.appAccessRecord

    private suspend fun apply(revision: String, vararg rules: Pair<String, String>) =
        applier.apply(doc(revision, *rules))

    @Test fun `a hidden app is applied, with its record saved before the write`() = runTest {
        val r = apply("r1", APP to HIDDEN)
        assertEquals(ConfigOutcome.APPLIED, r.outcomes[key()])
        assertEquals(listOf("save [hidden $APP]", "hide $APP"), events)
        assertEquals(setOf("hidden $APP"), record)
        assertEquals("r1", store.revision())
    }

    @Test fun `a record that can't be saved fails the rule and writes nothing`() = runTest {
        store.saveFails = true
        val r = apply("r1", APP to HIDDEN)
        assertTrue(ConfigOutcome.isFailed(r.outcomes[key()]!!))
        assertEquals(emptyList<String>(), access.writes)
        assertEquals(emptySet<String>(), access.hidden)
        assertNull("a failed document is not saved, so the server sends it again", store.revision())
    }

    @Test fun `a crash between the record and the write leaves an entry that lifts nothing, then drops`() = runTest {
        memory.saveAppAccessRecord(setOf("hidden $APP")) // saved, then the process died: the app is not hidden
        val r = apply("r2")
        assertEquals(listOf("show $APP"), access.writes)
        assertEquals(emptySet<String>(), record)
        assertFalse(r.outcomes.keys.any { it.startsWith("appAccess") })
    }

    @Test fun `a document without the section lifts what was hidden, reports nothing, and empties the record`() =
        runTest {
            apply("r1", APP to HIDDEN, OTHER to SUSPENDED)
            val r = apply("r2")
            assertEquals(emptySet<String>(), access.hidden + access.suspended)
            assertEquals(emptySet<String>(), record)
            assertEquals(emptyMap<String, String>(), r.outcomes)
            assertEquals("r2", store.revision())
        }

    @Test fun `a document with the section but not the app lifts it, and keeps the others`() = runTest {
        apply("r1", APP to HIDDEN, OTHER to HIDDEN)
        val r = apply("r2", OTHER to HIDDEN)
        assertEquals(setOf(OTHER), access.hidden)
        assertEquals(setOf("hidden $OTHER"), record)
        assertEquals(setOf(key(OTHER)), r.outcomes.keys)
    }

    @Test fun `an app already hidden by someone else is applied without a record, and never shown again`() = runTest {
        access.hidden += APP
        assertEquals(ConfigOutcome.APPLIED, apply("r1", APP to HIDDEN).outcomes[key()])
        assertEquals(emptySet<String>(), record)
        apply("r2")
        assertEquals(emptyList<String>(), access.writes)
        assertEquals(setOf(APP), access.hidden)
    }

    @Test fun `an app that enrollment is still hiding is hidden without a record, and never shown again`() = runTest {
        elsewhere = setOf(APP)
        assertEquals(ConfigOutcome.APPLIED, apply("r1", APP to HIDDEN).outcomes[key()])
        assertEquals(setOf(APP), access.hidden)
        assertEquals(emptySet<String>(), record)
        apply("r2")
        assertEquals(listOf("hide $APP"), access.writes)
        assertEquals(setOf(APP), access.hidden)
    }

    @Test fun `Hidden to Suspended lifts the old state first, and back, with one entry left each time`() = runTest {
        apply("r1", APP to HIDDEN)
        events.clear()
        assertEquals(ConfigOutcome.APPLIED, apply("r2", APP to SUSPENDED).outcomes[key()])
        assertEquals(listOf("show $APP", "suspend $APP"), access.writes)
        assertEquals(setOf("suspended $APP"), record)
        assertEquals(emptySet<String>(), access.hidden)

        events.clear()
        assertEquals(ConfigOutcome.APPLIED, apply("r3", APP to HIDDEN).outcomes[key()])
        assertEquals(listOf("unsuspend $APP", "hide $APP"), access.writes)
        assertEquals(setOf("hidden $APP"), record)
        assertEquals(emptySet<String>(), access.suspended)
    }

    @Test fun `an app that is not installed is final, the document saved and nothing written`() = runTest {
        access.installed -= APP
        val r = apply("r1", APP to HIDDEN)
        assertEquals(ConfigOutcome.NOT_INSTALLED, r.outcomes[key()])
        assertEquals(emptyList<String>(), access.writes)
        assertEquals("r1", store.revision())
        assertTrue(ConfigApplier.succeeded(r))
    }

    @Test fun `an app gone for good has its request withdrawn once, then its entry dropped`() = runTest {
        apply("r1", APP to HIDDEN)
        access.uninstall(APP)
        events.clear()
        assertEquals(ConfigOutcome.NOT_INSTALLED, apply("r2", APP to HIDDEN).outcomes[key()])
        assertEquals(listOf("show $APP", "save []"), events)
        assertEquals(emptySet<String>(), record)
        assertEquals(emptySet<String>(), access.requests)
        assertEquals("r2", store.revision())

        events.clear()
        assertEquals(ConfigOutcome.NOT_INSTALLED, apply("r3", APP to HIDDEN).outcomes[key()])
        assertEquals("a second apply has nothing left to withdraw", emptyList<String>(), events)
    }

    @Test fun `a suspended app gone for good is unsuspended once, then its entry dropped`() = runTest {
        apply("r1", APP to SUSPENDED)
        access.uninstall(APP)
        events.clear()
        assertEquals(ConfigOutcome.NOT_INSTALLED, apply("r2", APP to SUSPENDED).outcomes[key()])
        assertEquals(listOf("unsuspend $APP", "save []"), events)
        assertEquals(emptySet<String>(), record)
    }

    @Test fun `an app hidden, uninstalled and applied again is visible after reinstall and restart`() = runTest {
        apply("r1", APP to HIDDEN)
        access.uninstall(APP)
        apply("r2", APP to HIDDEN)
        apply("r3")
        access.installed += APP
        access.restart()
        assertEquals(emptySet<String>(), access.hidden)
        assertEquals(emptySet<String>(), record)
    }

    @Test fun `an app hidden, uninstalled and unruled in one go is visible after a reinstall and restart`() = runTest {
        apply("r1", APP to HIDDEN)
        access.uninstall(APP)
        apply("r2") // the release path: no rule, the app is gone
        access.installed += APP
        access.restart()
        assertEquals(emptySet<String>(), access.hidden)
        assertEquals(emptySet<String>(), record)
        assertEquals(emptySet<String>(), access.requests)
    }

    @Test fun `a withdrawal that throws keeps its entry for the next apply, and the document is saved`() =
        runTest {
            apply("r1", APP to HIDDEN)
            access.uninstall(APP)
            access.throwOn += "show $APP"
            val r = apply("r2", APP to HIDDEN)
            assertEquals(ConfigOutcome.NOT_INSTALLED, r.outcomes[key()])
            assertEquals(setOf("hidden $APP"), record)
            assertEquals("r2", store.revision())
            assertNotEquals(ConfigStateStore.STALE_REVISION, store.revision())
            assertTrue(ConfigApplier.succeeded(r))

            access.throwOn.clear()
            apply("r3")
            assertEquals(emptySet<String>(), record)
            assertEquals(emptySet<String>(), access.requests)
        }

    @Test fun `an app reinstalled before the agent noticed is hidden again, its old request withdrawn first`() =
        runTest {
            apply("r1", APP to HIDDEN)
            access.uninstall(APP)
            access.installed += APP
            events.clear()
            applier.recheckAppAccess(APP)
            assertEquals(listOf("show $APP", "hide $APP"), access.writes)
            assertEquals(setOf(APP), access.hidden)
            assertEquals(setOf("hidden $APP"), record)
            assertEquals("r1", store.revision())
            assertNotEquals(ConfigStateStore.STALE_REVISION, store.revision())
        }

    @Test fun `an app not installed but with an install pending is withdrawn and dropped, and waits`() = runTest {
        apply("r1", APP to HIDDEN)
        access.uninstall(APP)
        installs.add(listOf(APP))
        events.clear()
        val r = apply("r2", APP to HIDDEN)
        assertEquals(ConfigOutcome.deferred("install pending"), r.outcomes[key()])
        assertEquals(listOf("show $APP", "save []"), events)
        assertEquals(emptySet<String>(), record)
    }

    @Test fun `an app enrollment hid, with no entry, makes no device call when it is gone`() = runTest {
        elsewhere = setOf(APP)
        apply("r1", APP to HIDDEN)
        access.uninstall(APP)
        events.clear()
        assertEquals(ConfigOutcome.NOT_INSTALLED, apply("r2", APP to HIDDEN).outcomes[key()])
        assertEquals(emptyList<String>(), events)
    }

    @Test fun `a lookup that throws fails that rule only, keeps its entry, and is retried`() = runTest {
        apply("r1", APP to HIDDEN)
        access.lookupFails += APP
        events.clear()
        val r = apply("r2", APP to HIDDEN, OTHER to HIDDEN)
        assertEquals(ConfigOutcome.failed("package manager died"), r.outcomes[key()])
        assertEquals(ConfigOutcome.APPLIED, r.outcomes[key(OTHER)])
        assertEquals("no write for the app whose lookup failed", listOf("hide $OTHER"), access.writes)
        assertEquals(setOf("hidden $APP", "hidden $OTHER"), record)
        assertEquals("a failed document is not saved", "r1", store.revision())

        access.lookupFails.clear()
        val next = apply("r2", APP to HIDDEN, OTHER to HIDDEN)
        assertEquals(ConfigOutcome.APPLIED, next.outcomes[key()])
        assertEquals(ConfigOutcome.APPLIED, next.outcomes[key(OTHER)])
        assertEquals("r2", store.revision())
    }

    @Test fun `a lookup that throws at release fails that rule, keeps its entry, and the next document lifts it`() =
        runTest {
            apply("r1", APP to HIDDEN)
            access.lookupFails += APP
            val r = apply("r2")
            assertTrue(ConfigOutcome.isFailed(r.outcomes[key()]!!))
            assertEquals(setOf("hidden $APP"), record)
            assertEquals(setOf(APP), access.hidden)

            access.lookupFails.clear()
            assertTrue(ConfigApplier.succeeded(apply("r3")))
            assertEquals(emptySet<String>(), access.hidden)
            assertEquals(emptySet<String>(), record)
        }

    @Test fun `an app this check-in installs waits, and is applied when the batch ends`() = runTest {
        access.installed -= APP
        installs.add(listOf(APP))
        val first = apply("r1", APP to HIDDEN)
        assertEquals(ConfigOutcome.deferred("install pending"), first.outcomes[key()])
        assertEquals(emptyList<String>(), access.writes)

        access.installed += APP
        installs.remove(listOf(APP))
        val after = applier.applyWaitingRules("r1")!!
        assertEquals(ConfigOutcome.APPLIED, after.outcomes[key()])
        assertEquals(setOf(APP), access.hidden)
        assertEquals(setOf("hidden $APP"), record)
    }

    @Test fun `a protected app is kept, reported with its reason, the document saved, and an earlier hide lifted`() =
        runTest {
            apply("r1", APP to HIDDEN)
            protection = { mapOf(APP to "the keyboard in use") }
            val r = apply("r2", APP to HIDDEN)
            assertEquals(ConfigOutcome.deferred("kept: the keyboard in use"), r.outcomes[key()])
            assertEquals(emptySet<String>(), access.hidden)
            assertEquals(emptySet<String>(), record)
            assertEquals("r2", store.revision())
        }

    @Test fun `a protected app is not hidden at all, and the others still are`() = runTest {
        protection = { mapOf(APP to "Settings") }
        val r = apply("r1", APP to SUSPENDED, OTHER to SUSPENDED)
        assertEquals(ConfigOutcome.deferred("kept: Settings"), r.outcomes[key()])
        assertEquals(ConfigOutcome.APPLIED, r.outcomes[key(OTHER)])
        assertEquals(setOf(OTHER), access.suspended)
    }

    @Test fun `the protection check gets every package of the document, once, and only when there is a rule`() =
        runTest {
            val asked = mutableListOf<Set<String>>()
            protection = { asked += it; emptyMap() }
            apply("r1", APP to HIDDEN, OTHER to HIDDEN)
            assertEquals(listOf(setOf(APP, OTHER)), asked)

            asked.clear()
            applier.recheckAppAccess(APP)
            assertEquals("the whole set, as the last-launcher rule needs it", listOf(setOf(APP, OTHER)), asked)

            asked.clear()
            apply("r2")
            assertEquals(emptyList<Set<String>>(), asked)
        }

    @Test fun `a protection check that throws fails each rule, hides nothing, and still lets releases run`() =
        runTest {
            apply("r1", APP to HIDDEN)
            protection = { error("package manager died") }
            events.clear()
            val r = apply("r2", OTHER to HIDDEN)
            assertEquals(ConfigOutcome.failed("package manager died"), r.outcomes[key(OTHER)])
            assertEquals(listOf("show $APP"), access.writes)
            assertEquals(emptySet<String>(), access.hidden)
            assertFalse(ConfigApplier.succeeded(r))
            assertEquals("r1", store.revision())
        }

    @Test fun `Android refusing to hide is final, withdrawn, no entry, reported, the document saved`() = runTest {
        access.refuse += "hide $APP"
        val r = apply("r1", APP to HIDDEN)
        assertEquals(ConfigOutcome.refused("Android doesn't allow hiding this app"), r.outcomes[key()])
        val once = "the opposite setter once, since Android 16 keeps a refused request"
        assertEquals(once, listOf("hide $APP", "show $APP"), access.writes)
        assertEquals(emptySet<String>(), record)
        assertTrue(ConfigApplier.succeeded(r))
        assertEquals("r1", store.revision())
    }

    @Test fun `Android refusing to suspend the Play Store is withdrawn and reported`() = runTest {
        access.installed += AppAccess.PLAY_STORE
        access.refuse += "suspend ${AppAccess.PLAY_STORE}"
        val r = apply("r1", AppAccess.PLAY_STORE to SUSPENDED)
        assertEquals(
            ConfigOutcome.refused("Android doesn't allow suspending this app"), r.outcomes[key(AppAccess.PLAY_STORE)],
        )
        assertEquals(
            listOf("suspend ${AppAccess.PLAY_STORE}", "unsuspend ${AppAccess.PLAY_STORE}"), access.writes,
        )
        assertEquals(emptySet<String>(), record)
        assertEquals("r1", store.revision())
    }

    @Test fun `the same document after a refusal asks again once, reports the same, and marks nothing stale`() =
        runTest {
            access.refuse += "suspend $APP"
            val first = apply("r1", APP to SUSPENDED)
            events.clear()
            val second = apply("r1", APP to SUSPENDED)
            assertEquals(first.outcomes, second.outcomes)
            assertEquals(listOf("suspend $APP", "unsuspend $APP"), access.writes)
            assertEquals("r1", store.revision())
            assertNotEquals(ConfigStateStore.STALE_REVISION, store.revision())
        }

    @Test fun `a refused change from Hidden to Suspended leaves the app shown, and says so`() = runTest {
        apply("r1", APP to HIDDEN)
        access.refuse += "suspend $APP"
        val r = apply("r2", APP to SUSPENDED)
        assertEquals(
            ConfigOutcome.refused("Android doesn't allow suspending this app (it is no longer restricted)"),
            r.outcomes[key()],
        )
        assertEquals(emptySet<String>(), access.hidden + access.suspended)
        assertEquals(emptySet<String>(), record)
    }

    @Test fun `a refused app doesn't hold back a good one, and the document is saved`() = runTest {
        access.refuse += "hide $APP"
        val r = apply("r1", APP to HIDDEN, OTHER to HIDDEN)
        assertTrue(r.outcomes[key()]!!.startsWith("refused"))
        assertEquals(ConfigOutcome.APPLIED, r.outcomes[key(OTHER)])
        assertEquals(setOf(OTHER), access.hidden)
        assertEquals("r1", store.revision())
    }

    @Test fun `a state this agent doesn't know is unsupported and nothing is written`() = runTest {
        val r = apply("r1", APP to "required")
        assertEquals(ConfigOutcome.UNSUPPORTED, r.outcomes[key()])
        assertEquals(emptyList<String>(), access.writes)
        assertEquals(emptySet<String>(), record)
        assertEquals("r1", store.revision())
    }

    @Test fun `without Device Owner every rule is unsupported, nothing is written, nothing released`() = runTest {
        access.supported = false
        val r = apply("r1", APP to HIDDEN)
        assertEquals(ConfigOutcome.UNSUPPORTED, r.outcomes[key()])
        assertEquals(emptyList<String>(), access.writes)

        memory.saveAppAccessRecord(setOf("hidden $APP"))
        apply("r2")
        assertEquals(emptyList<String>(), access.writes)
        assertEquals("the record waits for Device Owner", setOf("hidden $APP"), record)
    }

    @Test fun `an unsuspend Android refuses keeps its entry, reports nothing, and is lifted at the next apply`() =
        runTest {
            apply("r1", APP to SUSPENDED)
            access.refuse += "unsuspend $APP"
            val r = apply("r2")
            assertEquals(emptyMap<String, String>(), r.outcomes)
            assertEquals(setOf("suspended $APP"), record)
            assertEquals("r2", store.revision())

            access.refuse.clear()
            apply("r3")
            assertEquals(emptySet<String>(), access.suspended)
            assertEquals(emptySet<String>(), record)
        }

    @Test fun `an unhide that throws is that rule's failure, not saved, and retried by the next document`() = runTest {
        apply("r1", APP to HIDDEN)
        access.throwOn += "show $APP"
        val r = apply("r2")
        assertTrue(ConfigOutcome.isFailed(r.outcomes[key()]!!))
        assertEquals("r1", store.revision())
        assertEquals(setOf("hidden $APP"), record)

        access.throwOn.clear()
        val next = apply("r3")
        assertTrue(ConfigApplier.succeeded(next))
        assertEquals(emptySet<String>(), access.hidden)
        assertEquals(emptySet<String>(), record)
    }

    @Test fun `the record outlives the store being cleared, so a later document still lifts`() = runTest {
        apply("r1", APP to HIDDEN)
        memory.clear()
        assertEquals(setOf("hidden $APP"), record)
        apply("r2")
        assertEquals(emptySet<String>(), access.hidden)
        assertEquals(emptySet<String>(), record)
    }

    @Test fun `a reinstalled app is restricted again by the recheck for it`() = runTest {
        apply("r1", APP to SUSPENDED)
        access.suspended.clear() // Android drops a suspension when the app is reinstalled
        events.clear()
        applier.recheckAppAccess(APP)
        assertEquals(setOf(APP), access.suspended)
        assertEquals(setOf("suspended $APP"), record)
    }

    @Test fun `a recheck for an app without a rule, or with no document, makes no device call`() = runTest {
        applier.recheckAppAccess(APP)
        assertEquals(emptyList<String>(), events)

        apply("r1", APP to HIDDEN)
        events.clear()
        applier.recheckAppAccess(OTHER)
        assertEquals(emptyList<String>(), events)
    }

    @Test fun `a recheck that fails marks the revision stale so the server sends it again`() = runTest {
        apply("r1", APP to SUSPENDED)
        access.throwOn += "suspend $APP"
        applier.recheckAppAccess(APP)
        assertEquals(ConfigStateStore.STALE_REVISION, store.revision())
    }

    @Test fun `a recheck leaves the revision alone when nothing fails`() = runTest {
        apply("r1", APP to SUSPENDED)
        applier.recheckAppAccess()
        assertEquals("r1", store.revision())
    }

    @Test fun `the kiosk's app is usable while the kiosk runs, and restricted again after, by rechecks`() = runTest {
        apply("r1", APP to HIDDEN)
        protection = { mapOf(APP to "a kiosk app") }
        applier.recheckAppAccess()
        assertEquals(emptySet<String>(), access.hidden)
        assertEquals(emptySet<String>(), record)
        assertEquals("a recheck reports nothing and moves no revision", "r1", store.revision())

        protection = { emptyMap() }
        applier.recheckAppAccess()
        assertEquals(setOf(APP), access.hidden)
        assertEquals(setOf("hidden $APP"), record)
    }

    @Test fun `a recheck releases nothing, so an entry no rule names stays`() = runTest {
        apply("r1", APP to HIDDEN)
        access.installed += GONE
        access.hidden += GONE
        memory.saveAppAccessRecord(record + "hidden $GONE")
        events.clear()
        applier.recheckAppAccess()
        assertTrue(GONE in access.hidden)
        assertEquals(setOf("hidden $APP", "hidden $GONE"), record)
    }

    private companion object {
        const val APP = "com.example.app"
        const val OTHER = "com.example.other"
        const val GONE = "com.example.gone"
        const val HIDDEN = ConfigAppAccess.HIDDEN
        const val SUSPENDED = ConfigAppAccess.SUSPENDED
    }
}
