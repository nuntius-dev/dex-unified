/*
 * Copyright (C) 2026 Alexandru and the InnerDesk contributors.
 * Adapted for DeX Unified: opens Samsung Smart View directly from the app
 * instead of navigating through system Settings.
 * Licensed under AGPL-3.0-or-later; see innerdesk/LICENSE-AGPL-3.0.
 */
package com.dexadvanced.innerdesk

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log

object DexSmartView {
    private const val TAG = "InnerDeskCast"
    private const val SAMSUNG_PACKAGE = "com.samsung.android.smartmirroring"
    private const val SAMSUNG_CASTING_DIALOG = "com.samsung.android.smartmirroring.CastingDialog"

    /** Opens the Smart View device picker, falling back to system cast/wireless settings. */
    fun open(context: Context): Boolean {
        InnerDeskLog.install(context)
        val candidates = listOf(
            Intent().setComponent(ComponentName(SAMSUNG_PACKAGE, SAMSUNG_CASTING_DIALOG)),
            Intent("com.samsung.android.intent.action.LAUNCH_SMART_VIEW").setPackage(SAMSUNG_PACKAGE),
            Intent(Settings.ACTION_CAST_SETTINGS),
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
        )
        for (candidate in candidates) {
            val intent = Intent(candidate).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val label = candidate.component?.flattenToShortString() ?: candidate.action.orEmpty()
            try {
                InnerDeskLog.log("smartview", "opening via $label")
                context.startActivity(intent)
                Log.d(TAG, "Smart View opened via $label")
                InnerDeskLog.log("smartview", "opened via $label")
                return true
            } catch (e: Exception) {
                InnerDeskLog.log("smartview", "failed $label: ${e.javaClass.simpleName}: ${e.message}")
                Log.w(TAG, "Smart View intent failed: $label (${e.javaClass.simpleName})")
            }
        }
        InnerDeskLog.log("smartview", "all intents failed")
        return false
    }
}
