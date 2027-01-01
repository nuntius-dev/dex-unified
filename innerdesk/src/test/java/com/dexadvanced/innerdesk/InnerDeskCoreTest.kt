package com.dexadvanced.innerdesk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class InnerDeskCoreTest {
    @Test
    fun overlaySpecUsesFlagsAndEvenDimensions() {
        assertEquals(
            "1920x1080/420,own_content_only,should_show_system_decorations,gravity_top_left",
            OverlayCanvas.specString(1920, 1080, 420),
        )
        assertTrue(OverlayCanvas.OVERLAY_FLAGS.contains("gravity_top_left"))
    }

    @Test
    fun oneUiFormattingMatchesSamsungVersioning() {
        assertEquals("8.0", InnerDeskSupport.formatOneUi(80000))
        assertEquals("8.1", InnerDeskSupport.formatOneUi(80100))
        assertEquals("unknown", InnerDeskSupport.formatOneUi(0))
    }

    @Test
    fun overlayFitCentersContent() {
        val box = OverlayFit.contain(1000, 500, 500, 500)
        assertEquals(0, box.x)
        assertEquals(125, box.y)
        assertEquals(500, box.width)
        assertEquals(250, box.height)
        assertEquals(0.5f, box.scale)
    }

    @Test
    fun overlayDisplayNameMatchesLocalizedOverlay() {
        assertTrue(InnerDeskSupport.isOverlayDisplayName("Overlay #1: 1080 x 2340, 388 ppp"))
        assertTrue(InnerDeskSupport.isOverlayDisplayName("Superposición #1: 1080 x 2340, 388 ppp"))
        assertTrue(InnerDeskSupport.isOverlayDisplayName("superposicion #1"))
        assertFalse(InnerDeskSupport.isOverlayDisplayName("Chromecast"))
    }

    @Test
    fun shellRejectsUnlistedSettingsAndUnsafeValues() {
        assertThrows(IllegalArgumentException::class.java) {
            InnerDeskShell.settingsPutGlobal("unsafe_key", "1")
        }
        assertThrows(IllegalArgumentException::class.java) {
            InnerDeskShell.settingsPutGlobal("overlay_display_devices", "1920x1080/420; sh -c id")
        }
        assertThrows(IllegalArgumentException::class.java) {
            InnerDeskShell.settingsGetGlobal("unsafe_key")
        }
        assertThrows(IllegalArgumentException::class.java) {
            InnerDeskShell.broadcast("android.intent.action.BOOT_COMPLETED")
        }
    }
}
