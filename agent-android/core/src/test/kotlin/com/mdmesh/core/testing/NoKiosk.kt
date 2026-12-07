package com.mdmesh.core.testing

import android.content.ComponentName
import com.mdmesh.core.kiosk.FakeController
import com.mdmesh.core.kiosk.FakeHome
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.core.store.InMemoryKioskStateStore
import com.mdmesh.kiosk.KioskResult

/** A kiosk that enters and exits without a device, for tests of the other configuration sections. */
fun noKiosk(): KioskApplier = KioskApplier(
    FakeController(KioskResult.Ok), InMemoryKioskStateStore(), FakeHome(), ComponentName("a", "b"),
) { false }
