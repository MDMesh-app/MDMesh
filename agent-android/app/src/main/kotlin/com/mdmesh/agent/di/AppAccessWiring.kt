package com.mdmesh.agent.di

import android.content.Context
import com.mdmesh.agent.provisioning.EnrollmentHideDevice
import com.mdmesh.core.apps.EssentialPackages
import com.mdmesh.core.config.AppAccessSection
import com.mdmesh.core.install.PendingInstalls
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.core.store.ConfigStateStore
import com.mdmesh.policy.AppAccess

/**
 * The app access section with what the device decides: which apps must stay available, and which one enrollment is
 * still hiding. In order, so the stronger reason wins for an app with two: a launcher while a kiosk is the home app
 * (left out when the section already restricts it, so what was hidden before the kiosk stays so), what an essential
 * app is for, and the kiosk's own apps.
 */
internal fun appAccessSection(
    context: Context,
    store: ConfigStateStore,
    access: AppAccess,
    kiosk: KioskApplier,
    installs: PendingInstalls,
): AppAccessSection = AppAccessSection(
    store, access, installs = installs,
    protectedApps = { asked ->
        val essential = EssentialPackages(context)
        (essential.launchersBehindKiosk() - AppAccessSection.recordedPackages(store))
            .associateWith { "a launcher, while a kiosk is the home app" } +
            essential.forAppAccess(asked) +
            asked.filter(kiosk::protectsApp).associateWith { "a kiosk app" }
    },
    hiddenElsewhere = { it in EnrollmentHideDevice.progress(context).load()?.first.orEmpty() },
)
