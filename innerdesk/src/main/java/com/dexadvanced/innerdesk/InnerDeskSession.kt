/*
 * Copyright (C) 2026 Alexandru and the InnerDesk contributors.
 * Adapted for DeX Unified: session lifecycle driven by the core-shizuku
 * UserService mirror and whitelisted settings/am commands. No daemon, PIN,
 * watchdog or telemetry.
 * Licensed under AGPL-3.0-or-later; see innerdesk/LICENSE-AGPL-3.0.
 */
package com.dexadvanced.innerdesk

import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.dexadvanced.shizuku.ShizukuAccess
import com.dexadvanced.shizuku.ShizukuStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class InnerDeskState(
    val running: Boolean = false,
    val busy: Boolean = false,
    val message: String = "",
    val error: String = "",
    val displayId: Int = -1,
    val width: Int = 0,
    val height: Int = 0,
    val dpi: Int = 0,
    val trackpad: Boolean = false,
    val minimized: Boolean = false,
)

/** Owns the MVP desktop session and the state shown by the module panel. */
object InnerDeskSession {
    const val OPEN_PAGE = "com.dexadvanced.innerdesk.OPEN_PAGE"
    const val OPEN_TRACKPAD = "com.dexadvanced.innerdesk.OPEN_TRACKPAD"
    const val OPEN_CAST = "com.dexadvanced.innerdesk.OPEN_CAST"

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var work: Job? = null
    @Volatile private var hostBackgrounded = false

    private val _state = MutableStateFlow(InnerDeskState())
    val state: StateFlow<InnerDeskState> = _state.asStateFlow()

    @Volatile var dexRunning: Boolean = false
        private set
    @Volatile var overlayDisplayW: Int = 0
        private set
    @Volatile var overlayDisplayH: Int = 0
        private set
    @Volatile var overlayDpi: Int = OverlayCanvas.DESKTOP_DPI
        private set
    @Volatile var activeDisplayId: Int = -1
        private set

    fun isAccessibilityEnabled(context: Context): Boolean {
        if (DexOverlayService.isRunning()) return true
        val enabled = try {
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ).orEmpty()
        } catch (_: Exception) {
            ""
        }
        val component = ComponentName(context, DexOverlayService::class.java).flattenToString()
        return enabled.split(':').any { it.equals(component, ignoreCase = true) }
    }

    fun start(context: Context) {
        if (_state.value.busy || dexRunning) return
        val support = InnerDeskSupport.detectSupport(context)
        val kind = support.kind
        if (!support.supported || kind == null) {
            _state.value = _state.value.copy(error = support.reason)
            return
        }
        if (ShizukuAccess.status() != ShizukuStatus.READY) {
            _state.value = _state.value.copy(error = "Shizuku is not ready (requires ADB shell UID 2000)")
            return
        }
        if (!isAccessibilityEnabled(context)) {
            _state.value = _state.value.copy(error = "Enable InnerDesk in Android Accessibility settings first")
            return
        }
        val app = context.applicationContext
        val plan = OverlayCanvas.plan(app)
        hostBackgrounded = false
        work?.cancel()
        work = scope.launch {
            _state.value = InnerDeskState(busy = true, message = "Starting desktop…")
            try {
                val bound = withContext(Dispatchers.IO) { OverlayMirror.ensureBound(app) }
                if (bound == "shizuku not ready" || bound.startsWith("bind failed")) {
                    throw IllegalStateException(bound)
                }
                withContext(Dispatchers.IO) { InnerDeskSupport.clearSession() }
                withContext(Dispatchers.IO) { InnerDeskSupport.setDesktopFlags(kind) }
                delay(200)
                withContext(Dispatchers.IO) {
                    InnerDeskSupport.startAsExternalMonitor(plan.spec, kind)
                }
                var displayId: Int? = null
                repeat(35) {
                    displayId = InnerDeskSupport.overlayDisplayId(
                        app,
                        plan.width,
                        plan.height,
                        plan.dpi,
                    )
                    if (displayId != null) return@repeat
                    delay(150)
                }
                val id = displayId ?: throw IllegalStateException("Overlay display did not appear")
                overlayDisplayW = plan.width
                overlayDisplayH = plan.height
                overlayDpi = plan.dpi
                val overlayError = DexOverlayService.show(id, plan.spec)
                if (overlayError != null) {
                    activeDisplayId = -1
                    throw IllegalStateException(overlayError)
                }
                activeDisplayId = id
                dexRunning = true
                DexInput.resetPointer()
                HudService.showSession(app)
                val startMinimized = hostBackgrounded
                _state.value = InnerDeskState(
                    running = true,
                    displayId = id,
                    width = plan.width,
                    height = plan.height,
                    dpi = plan.dpi,
                    minimized = startMinimized,
                )
                if (startMinimized) {
                    main.post { DexOverlayService.minimizeToBubble() }
                }
            } catch (e: Exception) {
                stopInternal(app, clearSettings = true)
                _state.value = InnerDeskState(
                    error = e.message ?: "Could not start desktop",
                )
            }
        }
    }

    fun stop(context: Context) {
        hostBackgrounded = false
        stopInternal(context.applicationContext, clearSettings = true)
    }

    /** Called when the host Activity leaves the foreground; the session stays alive in its bubble. */
    fun onHostBackgrounded() {
        if (dexRunning) {
            hostBackgrounded = true
            main.post { DexOverlayService.minimizeToBubble() }
        } else if (_state.value.busy) {
            hostBackgrounded = true
        }
    }

    /** Releases resources before Base APK replacement (ModularFeature contract). */
    fun shutdownBlocking(context: Context) {
        work?.cancel()
        work = null
        stopInternal(context.applicationContext, clearSettings = true)
        OverlayMirror.release(context.applicationContext)
    }

    private fun stopInternal(context: Context, clearSettings: Boolean) {
        dexRunning = false
        hostBackgrounded = false
        activeDisplayId = -1
        main.post {
            DexOverlayService.hide()
            DexCastViewer.close()
        }
        HudService.stopQuiet(context)
        scope.launch(Dispatchers.IO) {
            if (clearSettings) {
                try { InnerDeskSupport.clearSession() } catch (_: Exception) {}
            }
        }
        _state.value = InnerDeskState()
    }

    fun setTrackpadMode(active: Boolean) {
        val current = _state.value
        if (!current.running || current.trackpad == active) return
        _state.value = current.copy(trackpad = active)
    }

    fun setMinimized(minimized: Boolean) {
        val current = _state.value
        if (!current.running || current.minimized == minimized) return
        _state.value = current.copy(minimized = minimized)
    }

    fun handleMirrorDisconnected() {
        if (!dexRunning) return
        main.post { DexOverlayService.rebindMirror() }
    }

    /** Surfaces mirror creation errors from [OverlayMirror] in the panel state. */
    fun reportOverlayError(message: String) {
        val detail = message.trim().ifBlank { "Unknown mirror error" }
        val apply = Runnable {
            if (dexRunning) {
                _state.value = _state.value.copy(error = detail)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) apply.run() else main.post(apply)
    }
}
