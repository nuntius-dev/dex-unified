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
        InnerDeskLog.install(context)
        InnerDeskLog.log("session", "start requested busy=${_state.value.busy} running=$dexRunning")
        if (_state.value.busy || dexRunning) return
        val support = InnerDeskSupport.detectSupport(context)
        val kind = support.kind
        InnerDeskLog.log("session", "support kind=$kind supported=${support.supported} oneUi=${support.oneUi} sdk=${support.sdk} reason=${support.reason}")
        if (!support.supported || kind == null) {
            InnerDeskLog.log("session", "start rejected: unsupported device")
            _state.value = _state.value.copy(error = support.reason)
            return
        }
        val shizuku = ShizukuAccess.status()
        val accessibility = isAccessibilityEnabled(context)
        InnerDeskLog.log("session", "preconditions shizuku=$shizuku accessibility=$accessibility")
        if (shizuku != ShizukuStatus.READY) {
            InnerDeskLog.log("session", "start rejected: shizuku not ready")
            _state.value = _state.value.copy(error = "Shizuku is not ready (requires ADB shell UID 2000)")
            return
        }
        if (!accessibility) {
            InnerDeskLog.log("session", "start rejected: accessibility disabled")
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
                InnerDeskLog.log("session", "binding mirror service")
                val bound = withContext(Dispatchers.IO) { OverlayMirror.ensureBound(app) }
                InnerDeskLog.log("session", "ensureBound=$bound")
                if (bound == "shizuku not ready" || bound.startsWith("bind failed")) {
                    throw IllegalStateException(bound)
                }
                InnerDeskLog.log("session", "clearSession")
                withContext(Dispatchers.IO) { InnerDeskSupport.clearSession() }
                InnerDeskLog.log("session", "setDesktopFlags kind=$kind")
                withContext(Dispatchers.IO) { InnerDeskSupport.setDesktopFlags(kind) }
                delay(200)
                InnerDeskLog.log("session", "apply overlay spec=${plan.spec}")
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
                InnerDeskLog.log("session", "overlay display id=$displayId")
                val id = displayId ?: throw IllegalStateException("Overlay display did not appear")
                overlayDisplayW = plan.width
                overlayDisplayH = plan.height
                overlayDpi = plan.dpi
                InnerDeskLog.log("session", "show overlay d=$id")
                val overlayError = DexOverlayService.show(id, plan.spec)
                InnerDeskLog.log("session", "overlay result=${overlayError ?: "OK"}")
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
                InnerDeskLog.log("session", "started d=$id startMinimized=$startMinimized")
                if (startMinimized) {
                    main.post { DexOverlayService.minimizeToBubble() }
                }
            } catch (e: Exception) {
                InnerDeskLog.log("session", "start failed: ${e.javaClass.name}: ${e.message}")
                stopInternal(app, clearSettings = true)
                _state.value = InnerDeskState(
                    error = e.message ?: "Could not start desktop",
                )
            }
        }
    }

    fun stop(context: Context) {
        InnerDeskLog.install(context)
        InnerDeskLog.log("session", "stop requested by ${context.javaClass.simpleName}")
        hostBackgrounded = false
        stopInternal(context.applicationContext, clearSettings = true)
    }

    /** Called when the host Activity leaves the foreground; the session stays alive in its bubble. */
    fun onHostBackgrounded() {
        InnerDeskLog.log("session", "host backgrounded running=$dexRunning busy=${_state.value.busy}")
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
        InnerDeskLog.log("session", "stopInternal clearSettings=$clearSettings running=$dexRunning display=${activeDisplayId}")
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
                try {
                    InnerDeskSupport.clearSession()
                    InnerDeskLog.log("session", "settings cleared")
                } catch (e: Exception) {
                    InnerDeskLog.log("session", "clearSession failed: ${e.javaClass.simpleName}: ${e.message}")
                }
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
        InnerDeskLog.log("session", "handleMirrorDisconnected running=$dexRunning")
        if (!dexRunning) return
        main.post { DexOverlayService.rebindMirror() }
    }

    /** Surfaces mirror creation errors from [OverlayMirror] in the panel state. */
    fun reportOverlayError(message: String) {
        val detail = message.trim().ifBlank { "Unknown mirror error" }
        InnerDeskLog.log("session", "mirror error: $detail")
        val apply = Runnable {
            if (dexRunning) {
                _state.value = _state.value.copy(error = detail)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) apply.run() else main.post(apply)
    }
}
