package com.mdmesh.agent

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * The launcher entry (the manifest's `.MainActivity` alias): opens [StatusActivity] unless a kiosk is active. It draws
 * nothing (a transparent window), and Android draws no starting window or splash for it either: a launch inside a kiosk
 * (an app drawer, an OEM sidebar, `am start`) leaves the kiosk in front without a flash.
 */
class LaunchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!StatusActivity.inKiosk(this)) startActivity(Intent(this, StatusActivity::class.java))
        finish()
    }

    override fun onResume() {
        super.onResume()
        // Still open: Android refused the finish, as this task is the root of a lock (an older agent's status screen
        // could lock its task). It can't close; the kiosk comes back in front of it, so its window covers nothing.
        if (!isFinishing && StatusActivity.inKiosk(this)) startActivity(Intent(this, KioskLauncherActivity::class.java))
    }
}
