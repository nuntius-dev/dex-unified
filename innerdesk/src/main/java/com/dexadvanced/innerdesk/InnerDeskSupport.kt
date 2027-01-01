/*
 * Copyright (C) 2026 Alexandru and the InnerDesk contributors.
 * Adapted for DeX Unified: shell calls go through InnerDeskShell (whitelisted
 * core-shizuku commands) instead of PrivilegedShell / daemon.
 * Licensed under AGPL-3.0-or-later; see innerdesk/LICENSE-AGPL-3.0.
 */
package com.dexadvanced.innerdesk

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import java.text.Normalizer
import java.util.Locale

enum class DesktopKind { SAMSUNG, PIXEL }

data class DesktopSupport(
    val kind: DesktopKind?,
    val supported: Boolean,
    val oneUi: Int,
    val sdk: Int,
    val reason: String,
) {
    val label: String
        get() = when (kind) {
            DesktopKind.SAMSUNG -> "One UI desktop"
            DesktopKind.PIXEL -> "Google desktop"
            null -> "Desktop"
        }
}

object InnerDeskSupport {
    /** One UI 8.0 (`ro.build.version.oneui` = 80000). */
    const val MIN_ONE_UI = 80000

    /** Android 16 native desktop mode on a secondary display. */
    const val MIN_ANDROID_SDK = 36

    fun detectSupport(context: Context): DesktopSupport {
        val sdk = Build.VERSION.SDK_INT
        if (isSamsung(context)) {
            val oneUi = oneUiVersion()
            val ok = oneUi >= MIN_ONE_UI && sdk >= MIN_ANDROID_SDK
            return DesktopSupport(
                kind = DesktopKind.SAMSUNG,
                supported = ok,
                oneUi = oneUi,
                sdk = sdk,
                reason = if (ok) "" else
                    "One UI ${formatOneUi(oneUi)} / Android ${sdkRelease()} is below One UI 8 / Android 16.",
            )
        }
        if (isPixel()) {
            val ok = sdk >= MIN_ANDROID_SDK
            return DesktopSupport(
                kind = DesktopKind.PIXEL,
                supported = ok,
                oneUi = 0,
                sdk = sdk,
                reason = if (ok) "" else "Android ${sdkRelease()} is below Android 16.",
            )
        }
        return DesktopSupport(
            kind = null,
            supported = false,
            oneUi = 0,
            sdk = sdk,
            reason = "Requires Samsung One UI 8+ or Pixel Android 16+.",
        )
    }

    fun isSamsung(context: Context): Boolean {
        val mfr = Build.MANUFACTURER.orEmpty()
        val brand = Build.BRAND.orEmpty()
        if (mfr.contains("samsung", ignoreCase = true) || brand.contains("samsung", ignoreCase = true)) return true
        val pm = context.packageManager
        return listOf("com.sec.android.app.desktoplauncher", "com.sec.android.desktopmode.uiservice")
            .any { pkg ->
                try {
                    pm.getPackageInfo(pkg, 0)
                    true
                } catch (_: Exception) {
                    false
                }
            }
    }

    fun isPixel(): Boolean {
        val mfr = Build.MANUFACTURER.orEmpty()
        val brand = Build.BRAND.orEmpty()
        val model = Build.MODEL.orEmpty()
        return mfr.contains("google", ignoreCase = true) ||
            brand.contains("google", ignoreCase = true) ||
            brand.contains("pixel", ignoreCase = true) ||
            model.contains("Pixel", ignoreCase = true)
    }

    fun oneUiVersion(): Int {
        val prop = systemProperty("ro.build.version.oneui").toIntOrNull() ?: 0
        if (prop > 0) return prop
        val sem = semPlatformInt()
        return if (sem >= 150000) sem - 100000 else 0
    }

    fun formatOneUi(version: Int): String {
        if (version <= 0) return "unknown"
        val major = version / 10000
        val minor = (version / 100) % 100
        return if (minor == 0) "$major.0" else "$major.$minor"
    }

    fun setDesktopFlags(kind: DesktopKind) {
        InnerDeskShell.settingsPutGlobal("force_desktop_mode_on_external_displays", "1")
        InnerDeskShell.settingsPutGlobal("force_allow_on_external", "1")
        InnerDeskShell.settingsPutGlobal("desktop_mode_enabled", "1")
        if (kind == DesktopKind.PIXEL) {
            InnerDeskShell.settingsPutGlobal("enable_freeform_support", "1")
            InnerDeskShell.settingsPutGlobal("force_resizable_activities", "1")
            InnerDeskShell.settingsPutGlobal("enable_non_resizable_multi_window", "1")
        }
        InnerDeskShell.settingsPutGlobal("overlay_display_devices", "none")
    }

    fun startAsExternalMonitor(spec: String, kind: DesktopKind) {
        setDesktopFlags(kind)
        InnerDeskShell.settingsPutGlobal("overlay_display_devices", "none")
        InnerDeskShell.settingsDeleteGlobal("overlay_display_devices")
        val putOut = InnerDeskShell.settingsPutGlobal("overlay_display_devices", spec)
        var got = InnerDeskShell.settingsGetGlobal("overlay_display_devices").trim()
        var attempts = 0
        while (got != spec && attempts < 5) {
            Thread.sleep(100)
            got = InnerDeskShell.settingsGetGlobal("overlay_display_devices").trim()
            attempts++
        }
        if (got != spec) {
            throw IllegalStateException(
                "overlay_display_devices mismatch: expected=$spec got=$got output=${putOut.take(200)}",
            )
        }
    }

    fun clearSession() {
        InnerDeskShell.settingsPutGlobal("overlay_display_devices", "none")
        InnerDeskShell.settingsDeleteGlobal("overlay_display_devices")
        InnerDeskShell.settingsPutGlobal("overlay_display_devices", "")
        InnerDeskShell.settingsDeleteGlobal("overlay_display_devices")
        InnerDeskShell.settingsPutGlobal("force_desktop_mode_on_external_displays", "0")
        InnerDeskShell.settingsPutGlobal("force_allow_on_external", "0")
        InnerDeskShell.settingsPutGlobal("desktop_mode_enabled", "0")
        InnerDeskShell.settingsPutGlobal("enable_freeform_support", "0")
        InnerDeskShell.settingsPutGlobal("enable_non_resizable_multi_window", "0")
        InnerDeskShell.settingsPutSecure("desktop_mode", "0")
        InnerDeskShell.broadcast("android.intent.action.COLLAPSE_FLEX_PANEL")
        InnerDeskShell.settingsPutSystem("touchpad_enabled", "0")
    }

    fun showSamsungTouchpad(overlayDisplayId: Int, overlaySpec: String) {
        val existing = InnerDeskShell.settingsGetGlobal("overlay_display_devices").trim()
        val keep = when {
            overlaySpec.isNotBlank() && overlaySpec != "null" -> overlaySpec
            existing.isNotBlank() && existing != "null" && existing != "none" -> existing
            else -> ""
        }
        InnerDeskShell.settingsPutGlobal("autorun_touchpad", "1")
        if (overlayDisplayId >= 0) {
            InnerDeskShell.settingsPutGlobal("dex_touchpad_desktop_display_id", overlayDisplayId.toString())
        }
        InnerDeskShell.settingsPutSystem("touchpad_enabled", "1")
        InnerDeskShell.startFlexPanelService()
        InnerDeskShell.broadcast("android.intent.action.AUTORUN_FLEX_PANEL")
        InnerDeskShell.broadcast("android.intent.action.EXPAND_FLEX_PANEL")
        InnerDeskShell.startFlexPanelActivity()
        if (keep.isNotBlank() && SPEC_SAFE.matches(keep)) {
            repeat(8) {
                Thread.sleep(250)
                val now = InnerDeskShell.settingsGetGlobal("overlay_display_devices").trim()
                if (now != keep) InnerDeskShell.settingsPutGlobal("overlay_display_devices", keep)
            }
        }
    }

    private val SPEC_SAFE = Regex("^[A-Za-z0-9_,.\\-/=: ]{1,160}$")

    private data class DisplayGeometry(val width: Int, val height: Int, val densityDpi: Int)

    private val DIACRITICS = Regex("\\p{M}+")

    internal fun isOverlayDisplayName(name: String?): Boolean {
        val normalized = Normalizer.normalize(name.orEmpty(), Normalizer.Form.NFD)
            .replace(DIACRITICS, "")
            .lowercase(Locale.ROOT)
        return normalized.contains("overlay") || normalized.contains("superposi")
    }

    private fun displayGeometry(display: Display): DisplayGeometry = try {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        display.getRealMetrics(metrics)
        DisplayGeometry(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
    } catch (_: Exception) {
        @Suppress("DEPRECATION")
        DisplayGeometry(display.width, display.height, 0)
    }

    private fun displayType(display: Display): Int? = try {
        Display::class.java.getMethod("getType").invoke(display) as? Int
    } catch (_: Exception) {
        null
    }

    fun overlayDisplayId(
        context: Context,
        preferW: Int = 0,
        preferH: Int = 0,
        preferDpi: Int = 0,
    ): Int? {
        val dm = context.getSystemService(DisplayManager::class.java)
        val all = buildList {
            addAll(dm.displays)
            try {
                addAll(dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION))
            } catch (_: Exception) {
            }
        }.distinctBy { it.displayId }
        val candidates = all.filter { it.displayId != Display.DEFAULT_DISPLAY }
        if (candidates.isEmpty()) return null

        val geometry = candidates.associateWith(::displayGeometry)
        fun sizeMatches(g: DisplayGeometry): Boolean =
            preferW > 0 && preferH > 0 &&
                ((g.width == preferW && g.height == preferH) || (g.width == preferH && g.height == preferW))
        fun dpiMatches(g: DisplayGeometry): Boolean = preferDpi <= 0 || g.densityDpi == preferDpi

        // Overlay displays are TYPE_OVERLAY (4) and localized as "Overlay" or
        // "Superposición" depending on the system language.
        val named = candidates.filter { display ->
            isOverlayDisplayName(display.name) || displayType(display) == 4
        }
        if (preferW > 0 && preferH > 0) {
            named.firstOrNull { sizeMatches(geometry.getValue(it)) && dpiMatches(geometry.getValue(it)) }
                ?.let { return it.displayId }
            named.firstOrNull { sizeMatches(geometry.getValue(it)) }
                ?.let { return it.displayId }
        }
        named.firstOrNull()?.let { return it.displayId }

        // Last resort on OEM builds with unlocalized/blank names: exact spec geometry.
        if (preferW > 0 && preferH > 0) {
            candidates.firstOrNull {
                val g = geometry.getValue(it)
                sizeMatches(g) && dpiMatches(g)
            }?.let { return it.displayId }
        }
        return null
    }

    private fun sdkRelease(): String =
        Build.VERSION.RELEASE.orEmpty().ifBlank { Build.VERSION.SDK_INT.toString() }

    private fun semPlatformInt(): Int = try {
        Build.VERSION::class.java.getField("SEM_PLATFORM_INT").getInt(null)
    } catch (_: Exception) {
        0
    }

    @Suppress("PrivateApi")
    private fun systemProperty(key: String): String = try {
        Class.forName("android.os.SystemProperties")
            .getMethod("get", String::class.java, String::class.java)
            .invoke(null, key, "") as String
    } catch (_: Exception) {
        ""
    }
}
