/*
 * Copyright (C) 2026 Alexandru and the InnerDesk contributors.
 * Adapted for DeX Unified: Compose MVP panel using the host Material theme.
 * Licensed under AGPL-3.0-or-later; see innerdesk/LICENSE-AGPL-3.0.
 */
package com.dexadvanced.lab.innerdesk

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ActivityInfo
import android.widget.Toast
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.dexadvanced.bridge.HostContext
import com.dexadvanced.innerdesk.DexCastViewer
import com.dexadvanced.innerdesk.DexOverlayService
import com.dexadvanced.innerdesk.DexSmartView
import com.dexadvanced.innerdesk.InnerDeskLog
import com.dexadvanced.innerdesk.InnerDeskSession
import com.dexadvanced.innerdesk.InnerDeskSupport
import com.dexadvanced.innerdesk.R
import com.dexadvanced.shizuku.ShizukuStatus
import kotlinx.coroutines.delay

/** MVP controls: requirements, permission state, Start/Stop and Trackpad. */
class InnerDeskPanel(private val host: HostContext) {
    @Composable
    fun Content(
        shizuku: ShizukuStatus,
        iconRes: Int,
        tooltip: @Composable (String, @Composable () -> Unit) -> Unit,
        heading: @Composable () -> Unit,
    ) {
        val context = LocalContext.current
        val lifecycleOwner = LocalLifecycleOwner.current
        val state by InnerDeskSession.state.collectAsState()
        val support = remember { InnerDeskSupport.detectSupport(context) }
        var accessibilityEnabled by remember { mutableStateOf(InnerDeskSession.isAccessibilityEnabled(context)) }
        var accessibilityConnected by remember { mutableStateOf(DexOverlayService.isRunning()) }
        var overlayVisible by remember { mutableStateOf(DexOverlayService.hasOverlay()) }
        var castViewerActive by remember { mutableStateOf(DexCastViewer.isRunning()) }
        var logTail by remember { mutableStateOf(InnerDeskLog.tailLines(18)) }
        var orientationChanged by remember { mutableStateOf(false) }
        val accessibilityOn = accessibilityEnabled && accessibilityConnected
        val trackpadOpen = state.trackpad

        LaunchedEffect(state.running) {
            val activity = host.activity
            if (state.running) {
                if (activity.requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) {
                    orientationChanged = true
                    activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                }
            } else if (orientationChanged) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                orientationChanged = false
            }
        }

        DisposableEffect(Unit) {
            onDispose {
                if (orientationChanged) {
                    runCatching {
                        host.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                    }
                    orientationChanged = false
                }
            }
        }

        DisposableEffect(lifecycleOwner) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    accessibilityEnabled = InnerDeskSession.isAccessibilityEnabled(context)
                    accessibilityConnected = DexOverlayService.isRunning()
                    overlayVisible = DexOverlayService.hasOverlay()
                    castViewerActive = DexCastViewer.isRunning()
                    logTail = InnerDeskLog.tailLines(18)
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }

        LaunchedEffect(lifecycleOwner) {
            while (true) {
                if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    accessibilityEnabled = InnerDeskSession.isAccessibilityEnabled(context)
                    accessibilityConnected = DexOverlayService.isRunning()
                    overlayVisible = DexOverlayService.hasOverlay()
                    castViewerActive = DexCastViewer.isRunning()
                    logTail = InnerDeskLog.tailLines(18)
                }
                delay(1000)
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            heading()

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Text(
                    stringResource(R.string.innerdesk_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.innerdesk_credit),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        stringResource(R.string.innerdesk_credit_url),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(context.getString(R.string.innerdesk_credit_url))),
                                )
                            }
                        },
                    )
                }
            }

            StatusCard(
                label = stringResource(R.string.innerdesk_shizuku_ready).let {
                    if (shizuku == ShizukuStatus.READY) it
                    else stringResource(R.string.innerdesk_shizuku_not_ready)
                },
                ok = shizuku == ShizukuStatus.READY,
                actionLabel = stringResource(R.string.innerdesk_manage_shizuku),
                onAction = { host.manageShizuku() },
            )

            tooltip(stringResource(R.string.innerdesk_accessibility_description)) {
                val accessibilityLabel = when {
                    accessibilityConnected -> R.string.innerdesk_accessibility_on
                    accessibilityEnabled -> R.string.innerdesk_accessibility_not_connected
                    else -> R.string.innerdesk_accessibility_off
                }
                StatusCard(
                    label = stringResource(accessibilityLabel),
                    ok = accessibilityOn,
                    actionLabel = stringResource(R.string.innerdesk_open_accessibility),
                    onAction = {
                        runCatching {
                            context.startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        }
                    },
                )
            }

            if (!support.supported) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            stringResource(R.string.innerdesk_device_unsupported),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            "One UI ${InnerDeskSupport.formatOneUi(support.oneUi)} · Android SDK ${support.sdk}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            } else {
                Text(
                    stringResource(
                        R.string.innerdesk_device_supported,
                        "${support.label} (One UI ${InnerDeskSupport.formatOneUi(support.oneUi)} · SDK ${support.sdk})",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            val status = when {
                state.error.isNotBlank() -> stringResource(R.string.innerdesk_status_error, state.error)
                state.busy -> stringResource(R.string.innerdesk_status_starting)
                state.running -> stringResource(
                    R.string.innerdesk_status_running,
                    state.width,
                    state.height,
                    state.dpi,
                )
                else -> stringResource(R.string.innerdesk_status_idle)
            }
            Text(status, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            if (state.running && castViewerActive) {
                Text(
                    stringResource(R.string.innerdesk_cast_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (state.running && state.minimized) {
                Text(
                    stringResource(R.string.innerdesk_minimized_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (state.running && overlayVisible && !trackpadOpen) {
                Text(
                    stringResource(R.string.innerdesk_overlay_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (!support.supported || shizuku != ShizukuStatus.READY || !accessibilityOn) {
                Text(
                    stringResource(R.string.innerdesk_need_both),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    enabled = support.supported && shizuku == ShizukuStatus.READY &&
                        accessibilityOn && !state.busy && !state.running,
                    onClick = { InnerDeskSession.start(context) },
                ) {
                    Text(stringResource(R.string.innerdesk_start))
                }
                FilledTonalButton(
                    enabled = state.running || state.busy,
                    onClick = { InnerDeskSession.stop(context) },
                ) {
                    Text(stringResource(R.string.innerdesk_stop))
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    enabled = state.running && !trackpadOpen,
                    onClick = {
                        if (castViewerActive || DexCastViewer.isRunning()) {
                            DexOverlayService.showCastTrackpad()
                        } else if (DexOverlayService.enterTrackpadMode()) {
                            overlayVisible = DexOverlayService.hasOverlay()
                        }
                    },
                ) {
                    Text(stringResource(R.string.innerdesk_overlay_trackpad))
                }
                if (trackpadOpen && state.running) {
                    OutlinedButton(
                        onClick = {
                            DexOverlayService.exitTrackpadMode()
                            overlayVisible = DexOverlayService.hasOverlay()
                        },
                    ) {
                        Text(stringResource(R.string.innerdesk_resume_overlay))
                    }
                }
            }

            if (trackpadOpen && state.running) {
                Text(
                    stringResource(R.string.innerdesk_trackpad_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    enabled = state.running && !state.busy,
                    onClick = {
                        castViewerActive = DexCastViewer.launch(context)
                    },
                ) {
                    Text(stringResource(R.string.innerdesk_cast_start))
                }
                OutlinedButton(
                    enabled = state.running && !state.busy,
                    onClick = { DexSmartView.open(context) },
                ) {
                    Text(stringResource(R.string.innerdesk_smartview))
                }
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.innerdesk_log_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (logTail.isBlank()) {
                        Text(
                            stringResource(R.string.innerdesk_log_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Text(
                            logTail,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            enabled = logTail.isNotBlank(),
                            onClick = {
                                val text = InnerDeskLog.read()
                                val clipboard = context.getSystemService(ClipboardManager::class.java)
                                if (clipboard != null) {
                                    clipboard.setPrimaryClip(ClipData.newPlainText("InnerDesk log", text))
                                    Toast.makeText(
                                        context,
                                        context.getString(R.string.innerdesk_log_copied),
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            },
                        ) {
                            Text(stringResource(R.string.innerdesk_log_copy))
                        }
                        OutlinedButton(
                            onClick = {
                                InnerDeskLog.clear()
                                logTail = ""
                            },
                        ) {
                            Text(stringResource(R.string.innerdesk_log_clear))
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
        }
    }

    @Composable
    private fun StatusCard(
        label: String,
        ok: Boolean,
        actionLabel: String,
        onAction: () -> Unit,
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error),
                )
                Text(
                    label,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                FilledTonalButton(onClick = onAction) {
                    Text(actionLabel, fontSize = 12.sp)
                }
            }
        }
    }
}
