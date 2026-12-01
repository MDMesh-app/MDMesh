package com.mdmesh.agent

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * The launcher entry (the manifest's `.MainActivity` alias): opens [StatusActivity] unless a kiosk is active. It has
 * no window (Theme.NoDisplay), so Android draws no starting window or splash for it either: a launch inside a kiosk
 * (an app drawer, an OEM sidebar, `am start`) leaves the kiosk in front without a flash.
 */
class LaunchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!StatusActivity.inKiosk(this)) startActivity(Intent(this, StatusActivity::class.java))
        finish()
    }
}
