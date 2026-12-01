package com.mdmesh.kiosk

import android.content.Context
import android.provider.Settings

/** Which boot the device is in. */
object Boot {

    /** Settings.Global.BOOT_COUNT (API 24+, no permission), or 0 when the ROM doesn't keep it or it can't be read. */
    fun count(context: Context): Long =
        runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0).toLong() }
            .getOrDefault(0L)

    /** The agent's own count of boots ([counted]), for a ROM that keeps no [count]. */
    fun agentCount(context: Context): Long = prefs(context).getLong(KEY_BOOTS, 0L)

    /** One more boot, for [agentCount]: called once per BOOT_COMPLETED. Committed at once, before anything reads it. */
    fun counted(context: Context) {
        val p = prefs(context)
        p.edit().putLong(KEY_BOOTS, p.getLong(KEY_BOOTS, 0L) + 1).commit()
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private const val PREFS = "boot"
    private const val KEY_BOOTS = "boots"
}
