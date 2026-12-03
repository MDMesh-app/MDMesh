package com.mdmesh.core.testing

import android.content.ComponentName
import android.content.Context
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.core.kiosk.KioskHomeSwitch
import com.mdmesh.core.store.InMemoryKioskStateStore
import com.mdmesh.kiosk.KioskController
import com.mdmesh.kiosk.KioskResult

/** A kiosk that enters and exits without a device, for tests of the other configuration sections. */
fun noKiosk(): KioskApplier = KioskApplier(
    object : KioskController {
        override fun enter(homeComponent: ComponentName, allowedPackages: List<String>, features: Int) = KioskResult.Ok
        override fun exit() = KioskResult.Ok
        override fun isLocked(context: Context) = false
        override fun allowedPackages(): List<String> = emptyList()
    },
    InMemoryKioskStateStore(),
    object : KioskHomeSwitch {
        override fun setClaimEnabled(enabled: Boolean) = Unit
        override fun showLauncher() = Unit
        override fun showOemHome() = Unit
    },
    ComponentName("a", "b"),
) { false }
