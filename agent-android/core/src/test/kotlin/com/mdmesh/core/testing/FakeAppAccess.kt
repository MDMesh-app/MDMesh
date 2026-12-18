package com.mdmesh.core.testing

import com.mdmesh.core.store.ConfigStateStore
import com.mdmesh.policy.AppAccess

/**
 * A device for the app access tests, as Android 15 and 16 behave. Each write is logged in [events] as `hide pkg`,
 * `show pkg`, `suspend pkg` or `unsuspend pkg`, in the list a [LoggingStore] shares, so a test sees what came first.
 *
 * Android keeps a request to hide in [requests]: hiding an app that has one changes nothing and answers whether it is
 * hidden, and showing removes it.
 * For an app that is not installed both setters update the request only, and return false. [uninstall] takes the app
 * away but keeps its request, and [restart] hides every installed app with one.
 *
 * [refuse] holds the writes Android refuses (they return false and change nothing), [throwOn] the ones that throw,
 * and [lookupFails] the apps whose [installed] lookup throws.
 */
class FakeAppAccess(val events: MutableList<String> = mutableListOf()) : AppAccess {
    override var supported = true
    val installed = mutableSetOf<String>()
    val hidden = mutableSetOf<String>()
    val suspended = mutableSetOf<String>()
    val refuse = mutableSetOf<String>()
    val throwOn = mutableSetOf<String>()
    val lookupFails = mutableSetOf<String>()

    /** The packages Android holds a request to hide for. */
    val requests = mutableSetOf<String>()

    /** The device writes only, without the store's saves. */
    val writes: List<String> get() = events.filterNot { it.startsWith(SAVED) }

    override fun installed(pkg: String): Boolean {
        check(pkg !in lookupFails) { "package manager died" }
        return pkg in installed
    }

    /** The app is removed with its hidden and suspended state; Android keeps the request to hide it. */
    fun uninstall(pkg: String) {
        installed -= pkg
        hidden -= pkg
        suspended -= pkg
    }

    /** A reboot: Android applies each stored request to the apps that are installed. */
    fun restart() {
        hidden += requests.filter { it in installed }
    }

    override fun isHidden(pkg: String) = pkg in hidden

    override fun setHidden(pkg: String, hidden: Boolean) = write(if (hidden) "hide" else "show", pkg) {
        // A hide for an app that has a request changes nothing: it answers whether the app is hidden.
        if (hidden && pkg in requests) return@write pkg in this.hidden
        if (hidden) requests += pkg else requests -= pkg
        if (pkg !in installed) return@write false
        if (hidden) this.hidden += pkg else this.hidden -= pkg
        true
    }

    override fun setSuspended(pkg: String, suspended: Boolean) =
        write(if (suspended) "suspend" else "unsuspend", pkg) {
            if (pkg !in installed) return@write false
            if (suspended) this.suspended += pkg else this.suspended -= pkg
            true
        }

    private fun write(what: String, pkg: String, change: () -> Boolean): Boolean {
        events += "$what $pkg"
        check("$what $pkg" !in throwOn) { "$what failed" }
        if ("$what $pkg" in refuse) return false
        return change()
    }

    companion object {
        const val SAVED = "save "
    }
}

/** A store that logs each save of the app access record in [events], and can be made to fail them. */
class LoggingStore(
    private val inner: ConfigStateStore,
    private val events: MutableList<String>,
) : ConfigStateStore by inner {
    var saveFails = false

    override fun saveAppAccessRecord(record: Set<String>): Boolean {
        if (saveFails) return false
        events += FakeAppAccess.SAVED + record.sorted()
        return inner.saveAppAccessRecord(record)
    }
}
