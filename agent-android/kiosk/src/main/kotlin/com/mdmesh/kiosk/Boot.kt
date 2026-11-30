package com.mdmesh.kiosk

import android.content.Context
import android.provider.Settings

/** Which boot the device is in. */
object Boot {

    /** Settings.Global.BOOT_COUNT (API 24+, no permission), or 0 when the ROM doesn't keep it or it can't be read. */
    fun count(context: Context): Long =
        runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0).toLong() }
            .getOrDefault(0L)

    /** [count], or where the ROM doesn't keep one, the agent's own count of boots ([counted]). */
    fun id(context: Context): Long = count(context).takeIf { it > 0 } ?: prefs(context).getLong(KEY_BOOTS, 0L)

    /** One more boot, for [id]: called once per BOOT_COMPLETED. Committed at once, before anything reads it. */
    fun counted(context: Context) {
        val p = prefs(context)
        p.edit().putLong(KEY_BOOTS, p.getLong(KEY_BOOTS, 0L) + 1).commit()
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private const val PREFS = "boot"
    private const val KEY_BOOTS = "boots"
}
