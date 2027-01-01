/*
 * Copyright (C) 2026 Alexandru and the InnerDesk contributors.
 * Adapted for DeX Unified: app-side proxy delegating every whitelisted
 * settings/am operation to the Shizuku UserService (UID 2000). No command is
 * executed from this process.
 * Licensed under AGPL-3.0-or-later; see innerdesk/LICENSE-AGPL-3.0.
 */
package com.dexadvanced.innerdesk

/** Whitelisted settings/am operations proxied to [InnerDeskMirrorService]. */
object InnerDeskShell {
    /** True only when the UserService is connected and reports shell UID 2000. */
    fun available(): Boolean = try {
        val service = OverlayMirror.getService() ?: return false
        service.ping() == 2000
    } catch (_: Exception) {
        false
    }

    fun settingsPutGlobal(key: String, value: String): String =
        settingsPut("global", key, value)

    fun settingsPutSystem(key: String, value: String): String =
        settingsPut("system", key, value)

    fun settingsPutSecure(key: String, value: String): String =
        settingsPut("secure", key, value)

    fun settingsGetGlobal(key: String): String {
        InnerDeskShellPolicy.requireKey("global", key)
        return call("settings get global $key") { it.getSetting("global", key) }
    }

    fun settingsDeleteGlobal(key: String): String {
        InnerDeskShellPolicy.requireKey("global", key)
        return call("settings delete global $key") { it.deleteSetting("global", key) }
    }

    fun broadcast(action: String): String {
        InnerDeskShellPolicy.requireAction(action)
        return call("am broadcast $action") { it.amBroadcast(action) }
    }

    fun startFlexPanelService(): String =
        call("start Flex panel service") { it.startFlexService() }

    fun startFlexPanelActivity(): String =
        call("start Flex panel activity") { it.startFlexActivity() }

    private fun settingsPut(namespace: String, key: String, value: String): String {
        InnerDeskShellPolicy.requirePut(namespace, key, value)
        return call("settings put $namespace $key") { it.putSetting(namespace, key, value) }
    }

    private fun call(action: String, block: (IInnerDeskMirror) -> String?): String {
        val service = OverlayMirror.getService()
            ?: throw IllegalStateException("$action failed: Shizuku UserService is not bound")
        val uid = try {
            service.ping()
        } catch (e: Exception) {
            throw IllegalStateException("$action failed: ${e.message ?: "service unavailable"}")
        }
        if (uid != 2000) {
            throw IllegalStateException("$action failed: requires Shizuku UID 2000 (got $uid)")
        }
        val response = try {
            block(service)
        } catch (e: Exception) {
            throw IllegalStateException("$action failed: ${e.message ?: e.javaClass.simpleName}")
        } ?: throw IllegalStateException("$action failed: empty response")
        if (response.startsWith("OK:")) {
            return response.removePrefix("OK:").trim()
        }
        val error = response.removePrefix("ERR:").trim()
        throw IllegalStateException("$action failed: ${error.ifBlank { response }}")
    }
}
