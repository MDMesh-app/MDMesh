package com.mdmesh.core.testing

import android.content.pm.PackageInfo
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowApplicationPackageManager

/**
 * A package manager whose lookup of the package in [failing] throws something other than `NameNotFoundException`, as
 * a dead binder does. Register it in `@Config(shadows = [...])`; the others are answered as Robolectric does.
 */
@Implements(className = "android.app.ApplicationPackageManager", isInAndroidSdk = false)
class FailingPackageLookup : ShadowApplicationPackageManager() {
    @Implementation
    override fun getPackageInfo(packageName: String?, flags: Any?): PackageInfo {
        check(packageName != failing) { "package manager died" }
        return super.getPackageInfo(packageName, flags)
    }

    @Implementation
    override fun getPackageInfo(packageName: String?, flags: Int): PackageInfo? {
        check(packageName != failing) { "package manager died" }
        return super.getPackageInfo(packageName, flags)
    }

    companion object {
        /** The package whose lookup throws, or null. Reset it in `@Before`. */
        var failing: String? = null
    }
}
