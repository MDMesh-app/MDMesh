package com.mdmesh.core.config

import com.mdmesh.core.install.PendingInstalls
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.core.kiosk.UserSetup
import com.mdmesh.core.store.ConfigStateStore
import com.mdmesh.policy.AppAccess
import com.mdmesh.policy.AppRuntimePermissions
import com.mdmesh.policy.PermissionGrantLock
import com.mdmesh.policy.ResolvedToggles
import com.mdmesh.policy.UnsupportedAppAccess
import com.mdmesh.policy.UnsupportedAppRuntimePermissions

/** The tests' applier: [standardSections] over these device sides, so the tests run the app's list and order. */
@Suppress("LongParameterList") // One parameter per section's device side, as the tests were written.
fun ConfigApplier(
    toggles: () -> ResolvedToggles,
    kiosk: KioskApplier,
    setLocationMode: (String) -> Unit,
    store: ConfigStateStore,
    setPowerMode: (String) -> Unit = {},
    appAccess: AppAccess = UnsupportedAppAccess,
    protectedApps: (Set<String>) -> Map<String, String> = { emptyMap() },
    hiddenElsewhere: (String) -> Boolean = { false },
    appPermissions: AppRuntimePermissions = UnsupportedAppRuntimePermissions,
    grantLock: PermissionGrantLock = PermissionGrantLock(),
    userSetup: UserSetup = UserSetup.Complete,
    installs: PendingInstalls = PendingInstalls(),
): ConfigApplier = ConfigApplier(
    toggles, kiosk, store,
    standardSections(
        setLocationMode, setPowerMode, store,
        AppAccessSection(store, appAccess, protectedApps, hiddenElsewhere, installs),
        appPermissions, grantLock, installs,
    ),
    userSetup,
)
