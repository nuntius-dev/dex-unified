/*
 * Copyright (C) 2026 Alexandru and the InnerDesk contributors.
 * Adapted for DeX Unified: fixed, validated command set executed through
 * core-shizuku's runAdbCommand inside UID 2000; no arbitrary exec(String).
 * Licensed under AGPL-3.0-or-later; see innerdesk/LICENSE-AGPL-3.0.
 */
package com.dexadvanced.innerdesk

import com.chargingdisplay.test.runAdbCommand

/** Whitelisted settings/am operations used by the virtual desktop session. */
object InnerDeskShell {
    private val GLOBAL_KEYS = setOf(
        "overlay_display_devices",
        "force_desktop_mode_on_external_displays",
        "force_allow_on_external",
        "desktop_mode_enabled",
        "enable_freeform_support",
        "force_resizable_activities",
        "enable_non_resizable_multi_window",
        "autorun_touchpad",
        "dex_touchpad_desktop_display_id",
    )
    private val SYSTEM_KEYS = setOf("touchpad_enabled")
    private val SECURE_KEYS = setOf("desktop_mode")
    private val ACTIONS = setOf(
        "android.intent.action.AUTORUN_FLEX_PANEL",
        "android.intent.action.EXPAND_FLEX_PANEL",
        "android.intent.action.COLLAPSE_FLEX_PANEL",
    )
    private val SPEC = Regex("^[A-Za-z0-9_,.\\-/=: ]{0,160}$")
    private const val FLEX_SERVICE = "com.android.systemui/com.android.wm.shell.controlpanel.ControlPanelService"
    private const val FLEX_ACTIVITY = "com.android.systemui/com.android.wm.shell.controlpanel.activity.FlexPanelActivity"

    fun available(): Boolean = runAdbCommand(listOf("/system/bin/true")).code == 0

    fun settingsPutGlobal(key: String, value: String): String =
        settingsPut("global", GLOBAL_KEYS, key, value)

    fun settingsPutSystem(key: String, value: String): String =
        settingsPut("system", SYSTEM_KEYS, key, value)

    fun settingsPutSecure(key: String, value: String): String =
        settingsPut("secure", SECURE_KEYS, key, value)

    fun settingsGetGlobal(key: String): String {
        require(key in GLOBAL_KEYS) { "Unlisted global setting: $key" }
        return runAdbCommand(listOf("/system/bin/settings", "get", "global", key)).output
    }

    fun settingsDeleteGlobal(key: String): String {
        require(key in GLOBAL_KEYS) { "Unlisted global setting: $key" }
        return runAdbCommand(listOf("/system/bin/settings", "delete", "global", key)).output
    }

    fun broadcast(action: String): String {
        require(action in ACTIONS) { "Unlisted broadcast: $action" }
        return runAdbCommand(listOf("/system/bin/am", "broadcast", "-a", action)).output
    }

    fun startFlexPanelService(): String =
        runAdbCommand(listOf("/system/bin/am", "startservice", "-n", FLEX_SERVICE)).output

    fun startFlexPanelActivity(): String =
        runAdbCommand(listOf(
            "/system/bin/am", "start", "--user", "0", "--display", "0",
            "-f", "0x14a41000", "-n", FLEX_ACTIVITY,
        )).output

    private fun settingsPut(namespace: String, allowed: Set<String>, key: String, value: String): String {
        require(key in allowed) { "Unlisted $namespace setting: $key" }
        require(SPEC.matches(value)) { "Invalid value for $key" }
        return runAdbCommand(listOf("/system/bin/settings", "put", namespace, key, value)).output
    }
}
