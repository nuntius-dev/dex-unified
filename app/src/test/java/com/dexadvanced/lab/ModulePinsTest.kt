package com.dexadvanced.lab

import org.junit.Assert.assertEquals
import org.junit.Test

class ModulePinsTest {
    private val pins = listOf("displaycontrol", "bypass", "dexweb", "cursorfx")

    @Test fun newlyInstalledModulesAreAppendedInInstallationOrder() {
        val firstInstall = ModulePins.append(pins, "multimonitor")
        val secondInstall = ModulePins.append(firstInstall, "phonemirror")
        assertEquals(pins + listOf("multimonitor", "phonemirror"), secondInstall)
    }

    @Test fun duplicateInstallResultKeepsExistingPinInPlace() {
        assertEquals(pins, ModulePins.append(pins, "bypass"))
    }

    @Test fun movesPinnedModuleInEitherDirection() {
        assertEquals(
            listOf("bypass", "dexweb", "cursorfx", "displaycontrol"),
            ModulePins.reorder(pins, "displaycontrol", "cursorfx"),
        )
        assertEquals(
            listOf("cursorfx", "displaycontrol", "bypass", "dexweb"),
            ModulePins.reorder(pins, "cursorfx", "displaycontrol"),
        )
    }

    @Test fun fixedNavigationItemsCannotBeDraggedOrUsedAsTargets() {
        assertEquals(pins, ModulePins.reorder(pins, "overview", "bypass"))
        assertEquals(pins, ModulePins.reorder(pins, "dexweb", "overview"))
        assertEquals(pins, ModulePins.reorder(pins, "dexweb", "modules"))
        assertEquals(pins, ModulePins.reorder(pins, "settings", "cursorfx"))
    }
}
