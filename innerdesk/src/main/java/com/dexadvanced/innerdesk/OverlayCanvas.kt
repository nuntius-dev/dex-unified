/*
 * Copyright (C) 2026 Alexandru and the InnerDesk contributors.
 * Adapted for DeX Unified: MVP uses the full screen with no tabletop/fold
 * layout or DPI sliders (deferred to tabletop phase).
 * Licensed under AGPL-3.0-or-later; see innerdesk/LICENSE-AGPL-3.0.
 */
package com.dexadvanced.innerdesk

import android.content.Context
import android.view.WindowManager

object OverlayCanvas {
    data class Screen(val width: Int, val height: Int, val dpi: Int)

    const val OVERLAY_FLAGS = "own_content_only,should_show_system_decorations,gravity_top_left"

    data class Plan(val screen: Screen, val width: Int, val height: Int, val dpi: Int) {
        val spec: String get() = specString(width, height, dpi)
    }

    fun screen(context: Context): Screen {
        val wm = context.getSystemService(WindowManager::class.java)
        val bounds = wm.maximumWindowMetrics.bounds
        val dpi = context.resources.displayMetrics.densityDpi.coerceIn(160, 560)
        return Screen(
            width = bounds.width().coerceAtLeast(1),
            height = bounds.height().coerceAtLeast(1),
            dpi = dpi,
        )
    }

    fun plan(context: Context): Plan {
        val screen = screen(context)
        return Plan(screen, screen.width, screen.height, screen.dpi)
    }

    fun specString(width: Int, height: Int, dpi: Int): String =
        "${width}x${height}/$dpi,$OVERLAY_FLAGS"
}
