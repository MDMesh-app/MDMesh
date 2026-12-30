package com.mdmesh.core.config

import com.mdmesh.core.install.PendingInstalls
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.core.kiosk.UserSetup
import com.mdmesh.core.schedule.CheckInScheduleStore
import com.mdmesh.core.store.ConfigStateStore
import com.mdmesh.policy.AppRuntimePermissions
import com.mdmesh.policy.PermissionGrantLock
import com.mdmesh.policy.ResolvedToggles
import com.mdmesh.policy.UnsupportedAppRuntimePermissions
import com.mdmesh.policy.organization.OrganizationControl
import com.mdmesh.policy.organization.UnsupportedOrganizationControl
import com.mdmesh.policy.password.PasswordPolicyControl
import com.mdmesh.policy.password.UnsupportedPasswordPolicyControl
import com.mdmesh.policy.privatedns.PrivateDnsControl
import com.mdmesh.policy.privatedns.UnsupportedPrivateDnsControl
import com.mdmesh.policy.systemsettings.SystemSettingsControl
import com.mdmesh.policy.systemsettings.UnsupportedSystemSettingsControl
import com.mdmesh.policy.systemupdate.SystemUpdateControl
import com.mdmesh.policy.systemupdate.UnsupportedSystemUpdateControl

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
    systemUpdate: SystemUpdateControl = UnsupportedSystemUpdateControl,
    organization: OrganizationControl = UnsupportedOrganizationControl,
    systemSettings: SystemSettingsControl = UnsupportedSystemSettingsControl,
    passwordPolicy: PasswordPolicyControl = UnsupportedPasswordPolicyControl,
    privateDns: PrivateDnsControl = UnsupportedPrivateDnsControl,
    privateDnsRetry: PrivateDnsRetryScheduler = PrivateDnsRetryScheduler.NoOp,
    checkInSchedule: CheckInScheduleStore = CheckInScheduleStore.inMemory(),
): ConfigApplier = ConfigApplier(
    toggles, kiosk, store,
    standardSections(
        setLocationMode,
        setPowerMode,
        store,
        appPermissions,
        grantLock,
        installs,
        systemUpdate,
        organization,
        systemSettings,
        passwordPolicy,
        privateDns,
        checkInSchedule,
    ),
    userSetup,
    privateDnsRetry,
)
