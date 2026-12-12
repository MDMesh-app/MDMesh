package com.mdmesh.kiosk

import org.junit.Assert.assertEquals
import org.junit.Test

/** The kiosk HOME's hide-overlays flag follows the kiosk apps' access, also a change after it was set. */
class OverlayHideTest {
    private val granted = mutableSetOf<String>()
    private val reads = object : OverlayReads {
        override fun grantedToAny(apps: Collection<String>) = apps.any { it in granted }
        override fun requestedByAny(apps: Collection<String>) = true
        override fun restricted() = false
    }
    private var listener: ((String?) -> Unit)? = null
    private val flags = mutableListOf<Boolean>()
    private val hide = OverlayHide(reads, { onChange ->
        listener = onChange
        AutoCloseable { listener = null }
    }) { flags += it }

    @Test fun `hidden in a kiosk none of whose apps has the access, shown otherwise`() {
        hide.update(null)
        hide.update(listOf("com.kiosk"))
        granted += "com.kiosk"
        hide.update(listOf("com.other", "com.kiosk"))
        assertEquals(listOf(false, true, false), flags)
    }

    @Test fun `a change after the flag was set sets it again, until stopped`() {
        hide.start { listOf("com.kiosk") }
        granted += "com.kiosk" // read blind before the guard's lift: the lift's change names no app
        listener!!(null)
        hide.stop()
        granted.clear()
        listener?.invoke("com.kiosk")
        assertEquals(listOf(true, false), flags)
    }
}
