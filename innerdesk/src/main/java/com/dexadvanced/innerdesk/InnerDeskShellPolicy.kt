/*
 * Copyright (C) 2026 Alexandru and the InnerDesk contributors.
 * Adapted for DeX Unified: fixed whitelist shared by the app-side shell proxy
 * and the Shizuku UserService (UID 2000). No arbitrary commands.
 * Licensed under AGPL-3.0-or-later; see innerdesk/LICENSE-AGPL-3.0.
 */
package com.dexadvanced.innerdesk

internal object InnerDeskShellPolicy {
    const val FLEX_SERVICE = "com.android.systemui/com.android.wm.shell.controlpanel.ControlPanelService"
    const val FLEX_ACTIVITY = "com.android.systemui/com.android.wm.shell.controlpanel.activity.FlexPanelActivity"

    val GLOBAL_KEYS = setOf(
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
    private val VALUE = Regex("^[A-Za-z0-9_,.\\-/=: ]{0,160}$")

    fun requireKey(namespace: String, key: String) {
        val allowed = when (namespace) {
            "global" -> GLOBAL_KEYS
            "system" -> SYSTEM_KEYS
            "secure" -> SECURE_KEYS
            else -> throw IllegalArgumentException("Unlisted setting namespace: $namespace")
        }
        require(key in allowed) { "Unlisted $namespace setting: $key" }
    }

    fun requirePut(namespace: String, key: String, value: String) {
        requireKey(namespace, key)
        require(VALUE.matches(value)) { "Invalid value for $key" }
    }

    fun requireAction(action: String) {
        require(action in ACTIONS) { "Unlisted broadcast: $action" }
    }
}
