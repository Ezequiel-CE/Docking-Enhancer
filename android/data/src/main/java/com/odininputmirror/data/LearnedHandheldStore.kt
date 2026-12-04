package com.odininputmirror.data

import android.content.Context

/**
 * The firmware vendor inferred for a handheld that is not in [HANDHELD_PROFILES], kept across
 * restarts so the built-in pad is still recognised with no external pad connected.
 */
internal class LearnedHandheldStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun firmwareVendor(): Int? = prefs.getInt(KEY_FIRMWARE_VENDOR, NONE).takeIf { it != NONE }

    fun setFirmwareVendor(vendor: Int?) {
        prefs.edit().putInt(KEY_FIRMWARE_VENDOR, vendor ?: NONE).apply()
    }

    private companion object {
        const val PREFS = "learned_handheld"
        const val KEY_FIRMWARE_VENDOR = "firmware_vendor"
        const val NONE = -1
    }
}
