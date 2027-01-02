/*
 * Copyright (C) 2026 Alexandru and the InnerDesk contributors.
 * Adapted for DeX Unified: dynamic feature entry for the host's ModularFeature
 * contract.
 * Licensed under AGPL-3.0-or-later; see innerdesk/LICENSE-AGPL-3.0.
 */
package com.dexadvanced.lab.innerdesk

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import com.dexadvanced.bridge.HostContext
import com.dexadvanced.bridge.ModularFeature
import com.dexadvanced.bridge.OverviewCardState
import com.dexadvanced.bridge.OverviewItem
import com.dexadvanced.innerdesk.InnerDeskSession
import com.dexadvanced.innerdesk.R
import com.dexadvanced.sdk.CoreServices
import com.dexadvanced.shizuku.ShizukuStatus

class InnerDeskFeatureEntry : ModularFeature {
    override val id: String = "innerdesk"
    private var panel: InnerDeskPanel? = null
    private var host: HostContext? = null
    private var pendingCast = false

    override suspend fun prepareForPackageChange(context: Context) {
        InnerDeskSession.shutdownBlocking(context)
        CoreServices.resources().release(id)
    }

    override fun handlesIntent(intent: Intent): Boolean {
        if (intent.getBooleanExtra(InnerDeskSession.OPEN_CAST, false)) {
            intent.removeExtra(InnerDeskSession.OPEN_CAST)
            val current = host
            if (current != null && !current.activity.isDestroyed) {
                current.activity.runOnUiThread { com.dexadvanced.innerdesk.DexCastViewer.open(current.activity) }
            } else {
                pendingCast = true
            }
            return true
        }
        return intent.getBooleanExtra(InnerDeskSession.OPEN_PAGE, false) ||
            intent.getBooleanExtra(InnerDeskSession.OPEN_TRACKPAD, false)
    }

    override fun onHostCreate(host: HostContext, savedInstanceState: Bundle?) {
        this.host = host
        com.dexadvanced.innerdesk.DexCastViewer.attachHost(host.activity)
        panel = InnerDeskPanel(host)
    }

    override fun onHostResume(host: HostContext) {
        val castIntent = host.activity.intent?.getBooleanExtra(InnerDeskSession.OPEN_CAST, false) == true
        if (pendingCast || castIntent) {
            pendingCast = false
            host.activity.intent?.removeExtra(InnerDeskSession.OPEN_CAST)
            com.dexadvanced.innerdesk.DexCastViewer.open(host.activity)
        }
    }

    override fun onHostStop(host: HostContext) {
        // Keep the virtual display and foreground service alive; the overlay
        // collapses into its floating bubble so other apps stay usable.
        if (!host.activity.isChangingConfigurations) {
            InnerDeskSession.onHostBackgrounded()
        }
    }

    override fun onHostDestroy() {
        host?.let { com.dexadvanced.innerdesk.DexCastViewer.detachHost(it.activity) }
        host = null
        panel = null
    }

    override fun onHostConfigurationChanged() {
        com.dexadvanced.innerdesk.DexCastViewer.onConfigurationChanged()
    }

    @Composable
    override fun buildOverviewCard(host: HostContext, shizuku: ShizukuStatus): OverviewCardState {
        val state by InnerDeskSession.state.collectAsState()
        val status = if (state.running) {
            stringResource(R.string.innerdesk_status_running, state.width, state.height, state.dpi)
        } else {
            stringResource(R.string.innerdesk_status_idle)
        }
        return OverviewCardState(
            title = stringResource(R.string.innerdesk_dist_title),
            lines = listOf(OverviewItem(stringResource(R.string.innerdesk_title), status)),
            openPageLabel = stringResource(R.string.innerdesk_title),
        )
    }

    @Composable
    override fun ComposeContent(
        host: HostContext,
        shizuku: ShizukuStatus,
        dark: Boolean,
        primaryColor: Int,
        onPrimaryColor: Int,
        surfaceColor: Int,
        iconRes: Int,
        tooltip: @Composable (String, @Composable () -> Unit) -> Unit,
        heading: @Composable () -> Unit,
    ) {
        val currentPanel = panel ?: InnerDeskPanel(host).also { panel = it }
        currentPanel.Content(
            shizuku = shizuku,
            iconRes = iconRes,
            tooltip = tooltip,
            heading = heading,
        )
    }

    override fun collectDiagnostics(context: Context): List<String> {
        val state = InnerDeskSession.state.value
        return listOf(
            "innerdesk.running=${state.running}",
            "innerdesk.display=${state.displayId}",
            "innerdesk.accessibility=${InnerDeskSession.isAccessibilityEnabled(context)}",
            "innerdesk.overlay=${com.dexadvanced.innerdesk.DexOverlayService.hasOverlay()}",
            "innerdesk.bubble=${com.dexadvanced.innerdesk.DexOverlayService.hasBubble()}",
            "innerdesk.minimized=${state.minimized}",
            "innerdesk.castViewer=${com.dexadvanced.innerdesk.DexCastViewer.isRunning()}",
            "innerdesk.castTrackpad=${com.dexadvanced.innerdesk.DexOverlayService.isCastTrackpadMode()}",
        )
    }
}
