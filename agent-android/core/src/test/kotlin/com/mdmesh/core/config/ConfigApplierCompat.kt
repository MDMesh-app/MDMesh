package com.mdmesh.core.config

import com.mdmesh.core.install.PendingInstalls
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.core.kiosk.UserSetup
import com.mdmesh.core.store.ConfigStateStore
import com.mdmesh.policy.AppRuntimePermissions
import com.mdmesh.policy.PermissionGrantLock
import com.mdmesh.policy.ResolvedToggles
import com.mdmesh.policy.UnsupportedAppRuntimePermissions
import com.mdmesh.proto.WifiNetworkSpec

/** The tests' applier: [standardSections] over these device sides, so the tests run the app's list and order. */
@Suppress("LongParameterList") // One parameter per section's device side, as the tests were written.
fun ConfigApplier(
    toggles: () -> ResolvedToggles,
    kiosk: KioskApplier,
    setLocationMode: (String) -> Unit,
    store: ConfigStateStore,
    setPowerMode: (String) -> Unit = {},
    appPermissions: AppRuntimePermissions = UnsupportedAppRuntimePermissions,
    grantLock: PermissionGrantLock = PermissionGrantLock(),
    userSetup: UserSetup = UserSetup.Complete,
    installs: PendingInstalls = PendingInstalls(),
    savedNetworks: SavedNetworks = NoSavedNetworks,
): ConfigApplier = ConfigApplier(
    toggles, kiosk, store,
    standardSections(setLocationMode, setPowerMode, store, appPermissions, grantLock, installs, savedNetworks),
    userSetup,
)

/** A device that can't save Wi-Fi networks: the section reports them unsupported and calls nothing else. */
object NoSavedNetworks : SavedNetworks {
    override fun canSave() = false
    override fun save(spec: WifiNetworkSpec): String? = null
    override fun find(ssid: String, security: String): List<Int>? = null
    override fun remove(networkId: Int) = Unit
    override fun isOnlyConnection(ssid: String) = false
}
