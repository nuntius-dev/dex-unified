/*
 * Copyright (C) 2026 Alexandru and the InnerDesk contributors.
 * Adapted for DeX Unified: MVP AccessibilityService overlay showing the
 * virtual desktop mirror and its side controls. No fold/tabletop or DPI
 * sliders (deferred to a later phase).
 * Licensed under AGPL-3.0-or-later; see innerdesk/LICENSE-AGPL-3.0.
 */
package com.dexadvanced.innerdesk

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DexOverlayService : AccessibilityService() {
    private var overlayView: FrameLayout? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var surfaceView: SurfaceView? = null
    private var arrowView: TextView? = null
    private var menuView: View? = null
    private var loadingLabel: TextView? = null
    private var touchpadView: TouchpadView? = null
    private var trackpadBar: View? = null
    private var scope: CoroutineScope? = null
    private var activeDisplayId = -1
    private var lastAppliedSpec: String? = null
    private var menuOpen = false
    private var applyingSpec = false
    private var inTrackpadMode = false
    private var watchingOverlay = false
    private val mainHandler = Handler(Looper.getMainLooper())

    private val keepOverlayRunnable = object : Runnable {
        override fun run() {
            if (!InnerDeskSession.dexRunning) return
            restoreOverlayIfStolen()
            mainHandler.postDelayed(this, 1_500)
        }
    }

    private val overlaySettingObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            if (InnerDeskSession.dexRunning && overlayView != null && !applyingSpec) {
                restoreOverlayIfStolen()
            }
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {
            if (InnerDeskSession.dexRunning && overlayView != null) {
                mainHandler.post { rebindMirror() }
            }
        }
        override fun onDisplayRemoved(displayId: Int) {
            if (displayId == activeDisplayId && InnerDeskSession.dexRunning) {
                mainHandler.post { restoreOverlayIfStolen() }
            }
        }
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) {
                mainHandler.post { relayoutOverlay() }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        serviceInfo = AccessibilityServiceInfo().apply {
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            notificationTimeout = 100
        }
        OverlayMirror.onDisconnected = { InnerDeskSession.handleMirrorDisconnected() }
        OverlayMirror.onMirrorError = { message ->
            mainHandler.post {
                Log.e(TAG, "Mirror error: $message")
                InnerDeskSession.reportOverlayError(message)
            }
        }
        Log.d(TAG, "onServiceConnected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || !InnerDeskSession.dexRunning || overlayView == null) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val cls = event.className?.toString().orEmpty()
        val pkg = event.packageName?.toString().orEmpty()
        val recents = cls.contains("RecentsActivity", ignoreCase = true) ||
            cls.contains("RecentsView", ignoreCase = true) ||
            (pkg == "com.sec.android.app.launcher" && cls.contains("Recents", ignoreCase = true))
        if (recents) {
            hideOverlay()
            return
        }
        val flexPanel = cls.contains("FlexPanelActivity", ignoreCase = true)
        val touchpad = cls.contains("TouchpadActivity", ignoreCase = true) ||
            cls.contains("dextouchpad", ignoreCase = true)
        if (flexPanel || touchpad) {
            scope?.launch(Dispatchers.IO) {
                try { InnerDeskSupport.clearSession() } catch (_: Exception) {}
            }
            scope?.launch {
                delay(300)
                lastAppliedSpec?.let { applyOverlaySpec(it) }
            }
        }
    }

    override fun onInterrupt() = Unit

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        mainHandler.post { relayoutOverlay() }
    }

    override fun onDestroy() {
        unwatchOverlayDisplay()
        fullCleanup()
        OverlayMirror.onDisconnected = null
        OverlayMirror.onMirrorError = null
        instance = null
        super.onDestroy()
    }

    fun showFullscreenMirror(displayId: Int, spec: String) {
        if (overlayView != null) {
            attachDisplay(displayId, spec)
            return
        }
        activeDisplayId = displayId
        lastAppliedSpec = spec
        menuOpen = false
        inTrackpadMode = false
        scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

        val screen = OverlayCanvas.screen(this)
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val params = WindowManager.LayoutParams(
            screen.width,
            screen.height,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            overlayFlags(),
            PixelFormat.OPAQUE,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
        }

        val container = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val plan = desktopSize()
        val fit = OverlayFit.contain(plan.first, plan.second, screen.width, screen.height)
        val sv = SurfaceView(this)
        container.addView(sv, FrameLayout.LayoutParams(
            fit.width,
            fit.height,
        ).apply { gravity = Gravity.CENTER })

        val label = TextView(this).apply {
            text = getString(R.string.innerdesk_status_starting)
            setTextColor(Color.WHITE)
            textSize = 18f
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
        }
        container.addView(label, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ).apply { gravity = Gravity.CENTER })
        loadingLabel = label

        val arrow = buildArrow()
        val menu = buildMenu()
        container.addView(arrow, FrameLayout.LayoutParams(dp(28), dp(64)).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
        })
        container.addView(menu, FrameLayout.LayoutParams(
            dp(188),
            FrameLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            marginEnd = dp(36)
        })
        arrowView = arrow
        menuView = menu

        val pad = buildTrackpad().apply { visibility = View.GONE }
        container.addView(pad, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ))
        touchpadView = pad

        val bar = buildTrackpadBar().apply { visibility = View.GONE }
        container.addView(bar, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            topMargin = dp(12)
        })
        trackpadBar = bar

        sv.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                if (activeDisplayId >= 0) startMirror(activeDisplayId, sv)
                loadingLabel?.visibility = View.GONE
            }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                if (activeDisplayId >= 0 && width > 0 && height > 0) startMirror(activeDisplayId, sv)
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                if (!applyingSpec && !inTrackpadMode) OverlayMirror.stop()
            }
        })
        sv.setOnTouchListener { v, ev -> OverlayTouch.handle(v, ev, activeDisplayId) }

        wm.addView(container, params)
        overlayView = container
        overlayParams = params
        surfaceView = sv
        watchOverlayDisplay()
        Log.d(TAG, "showFullscreenMirror d=$displayId spec=$spec")
    }

    fun attachDisplay(displayId: Int, spec: String) {
        if (displayId < 0) return
        activeDisplayId = displayId
        lastAppliedSpec = spec
        watchOverlayDisplay()
        surfaceView?.let { startMirror(displayId, it) }
        loadingLabel?.visibility = View.GONE
    }

    private fun desktopSize(): Pair<Int, Int> {
        val w = InnerDeskSession.overlayDisplayW.takeIf { it > 0 } ?: OverlayCanvas.DESKTOP_WIDTH
        val h = InnerDeskSession.overlayDisplayH.takeIf { it > 0 } ?: OverlayCanvas.DESKTOP_HEIGHT
        return w to h
    }

    private fun buildTrackpad(): TouchpadView = TouchpadView(this).apply {
        setBackgroundColor(Color.rgb(16, 16, 18))
        onMove = { dx, dy -> DexInput.move(dx * 2.8f, dy * 2.8f) }
        onClick = { DexInput.click() }
        onRightClick = { DexInput.clickRight() }
        onScroll = { dx, dy -> DexInput.scroll(dx, dy) }
        onPinchBegin = { x0, y0, x1, y1 -> DexInput.pinchBegin(x0, y0, x1, y1) }
        onPinch = { x0, y0, x1, y1 -> DexInput.pinch(x0, y0, x1, y1) }
        onPinchEnd = { DexInput.pinchEnd() }
    }

    private fun buildTrackpadBar(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
            setColor(Color.argb(225, 18, 18, 18))
        }
        setPadding(dp(6), dp(6), dp(6), dp(6))
        addView(trackpadBarButton(getString(R.string.innerdesk_resume_overlay)) { resumeOverlay() })
        addView(trackpadBarButton(getString(R.string.innerdesk_overlay_close)) {
            InnerDeskSession.stop(this@DexOverlayService)
        })
    }

    private fun trackpadBarButton(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = 14f
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(10), dp(14), dp(10))
        background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(Color.argb(48, 255, 255, 255))
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { setMargins(dp(4), 0, dp(4), 0) }
        setOnClickListener { onClick() }
    }

    private fun buildArrow(): TextView = TextView(this).apply {
        text = "‹"
        setTextColor(Color.WHITE)
        textSize = 22f
        gravity = Gravity.CENTER
        typeface = Typeface.DEFAULT_BOLD
        background = GradientDrawable().apply {
            cornerRadii = floatArrayOf(
                dp(12).toFloat(), dp(12).toFloat(), 0f, 0f, 0f, 0f,
                dp(12).toFloat(), dp(12).toFloat(),
            )
            setColor(Color.argb(170, 20, 20, 20))
        }
        setOnClickListener { toggleMenu() }
    }

    private fun buildMenu(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(Color.argb(210, 18, 18, 18))
        }
        setPadding(dp(10), dp(10), dp(10), dp(10))
        addView(menuButton(getString(R.string.innerdesk_overlay_trackpad)) { openTrackpad() })
        addView(menuButton(getString(R.string.innerdesk_overlay_close)) {
            hideMenu()
            InnerDeskSession.stop(this@DexOverlayService)
        })
    }

    private fun menuButton(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = 15f
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(12), dp(12), dp(12))
        background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(Color.argb(40, 255, 255, 255))
        }
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(8) }
        layoutParams = lp
        setOnClickListener { onClick() }
    }

    private fun toggleMenu() {
        menuOpen = !menuOpen
        menuView?.visibility = if (menuOpen) View.VISIBLE else View.GONE
        arrowView?.text = if (menuOpen) "›" else "‹"
    }

    private fun hideMenu() {
        menuOpen = false
        menuView?.visibility = View.GONE
        arrowView?.text = "‹"
    }

    /** Switches the existing full-screen overlay to a giant touchpad. */
    private fun openTrackpad() {
        hideMenu()
        openTrackpadMode()
    }

    fun resumeOverlay() {
        if (overlayView == null) {
            val id = activeDisplayId.takeIf { it >= 0 } ?: return
            val spec = lastAppliedSpec ?: OverlayCanvas.plan(this).spec
            showFullscreenMirror(id, spec)
        }
        inTrackpadMode = false
        touchpadView?.visibility = View.GONE
        trackpadBar?.visibility = View.GONE
        arrowView?.visibility = View.VISIBLE
        menuView?.visibility = View.GONE
        InnerDeskSession.setTrackpadMode(false)
        relayoutOverlay()
    }

    private fun openTrackpadMode(): Boolean {
        if (!InnerDeskSession.dexRunning) return false
        if (overlayView == null) {
            val id = activeDisplayId.takeIf { it >= 0 }
                ?: InnerDeskSupport.overlayDisplayId(
                    this,
                    InnerDeskSession.overlayDisplayW,
                    InnerDeskSession.overlayDisplayH,
                    InnerDeskSession.overlayDpi,
                )
                ?: return false
            val spec = lastAppliedSpec ?: OverlayCanvas.plan(this).spec
            showFullscreenMirror(id, spec)
        }
        if (overlayView == null) return false
        hideMenu()
        inTrackpadMode = true
        arrowView?.visibility = View.GONE
        menuView?.visibility = View.GONE
        touchpadView?.visibility = View.VISIBLE
        trackpadBar?.visibility = View.VISIBLE
        DexInput.resetPointer()
        InnerDeskSession.setTrackpadMode(true)
        relayoutOverlay()
        return true
    }

    private fun relayoutOverlay() {
        val container = overlayView ?: return
        val params = overlayParams ?: return
        val screen = OverlayCanvas.screen(this)
        if (params.width != screen.width || params.height != screen.height) {
            params.width = screen.width
            params.height = screen.height
            try {
                (getSystemService(WINDOW_SERVICE) as WindowManager).updateViewLayout(container, params)
            } catch (_: Exception) {}
        }
        val sv = surfaceView ?: return
        val plan = desktopSize()
        val fit = OverlayFit.contain(plan.first, plan.second, screen.width, screen.height)
        val lp = sv.layoutParams
        if (lp is FrameLayout.LayoutParams && (lp.width != fit.width || lp.height != fit.height)) {
            lp.width = fit.width
            lp.height = fit.height
            sv.layoutParams = lp
        }
    }

    private fun overlayFlags(): Int =
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

    private fun startMirror(displayId: Int, sv: SurfaceView) {
        if (displayId < 0) return
        val result = OverlayMirror.start(this, displayId, sv, InnerDeskSession.overlayDpi)
        if (result.startsWith("OK") || result == "binding") {
            Log.d(TAG, "startMirror d=$displayId: $result")
        } else {
            Log.e(TAG, "startMirror d=$displayId failed: $result")
        }
    }

    private fun rebindMirror() {
        val sv = surfaceView ?: return
        if (activeDisplayId >= 0) startMirror(activeDisplayId, sv)
    }

    private fun watchOverlayDisplay() {
        if (!watchingOverlay) {
            watchingOverlay = true
            try {
                contentResolver.registerContentObserver(
                    Settings.Global.getUriFor("overlay_display_devices"),
                    false,
                    overlaySettingObserver,
                )
            } catch (_: Exception) {}
            try {
                getSystemService(DisplayManager::class.java)
                    .registerDisplayListener(displayListener, mainHandler)
            } catch (_: Exception) {}
        }
        mainHandler.removeCallbacks(keepOverlayRunnable)
        mainHandler.post(keepOverlayRunnable)
    }

    private fun unwatchOverlayDisplay() {
        watchingOverlay = false
        mainHandler.removeCallbacks(keepOverlayRunnable)
        try { contentResolver.unregisterContentObserver(overlaySettingObserver) } catch (_: Exception) {}
        try {
            getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener)
        } catch (_: Exception) {}
    }

    private fun restoreOverlayIfStolen() {
        if (!InnerDeskSession.dexRunning || applyingSpec) return
        val want = lastAppliedSpec ?: return
        val current = try {
            Settings.Global.getString(contentResolver, "overlay_display_devices")
        } catch (_: Exception) {
            null
        }
        if (current == want) return
        applyOverlaySpec(want)
    }

    private fun applyOverlaySpec(spec: String) {
        val jobScope = scope ?: CoroutineScope(Dispatchers.Main + SupervisorJob()).also { scope = it }
        if (applyingSpec) return
        applyingSpec = true
        lastAppliedSpec = spec
        jobScope.launch {
            try {
                val kind = InnerDeskSupport.detectSupport(this@DexOverlayService).kind ?: return@launch
                withContext(Dispatchers.IO) { InnerDeskSupport.startAsExternalMonitor(spec, kind) }
                val plan = OverlayCanvas.plan(this@DexOverlayService)
                var id: Int? = null
                repeat(35) {
                    id = InnerDeskSupport.overlayDisplayId(
                        this@DexOverlayService,
                        plan.width,
                        plan.height,
                        plan.dpi,
                    )
                    if (id != null) return@repeat
                    delay(150)
                }
                id?.let {
                    attachDisplay(it, spec)
                    relayoutOverlay()
                }
            } catch (_: Exception) {
                // Keep the current overlay; the next watchdog pass retries.
            } finally {
                applyingSpec = false
            }
        }
    }

    fun hideOverlay() {
        unwatchOverlayDisplay()
        hideMenu()
        mainHandler.removeCallbacks(keepOverlayRunnable)
        lastAppliedSpec = null
        applyingSpec = false
        inTrackpadMode = false
        InnerDeskSession.setTrackpadMode(false)
        scope?.cancel()
        scope = null
        OverlayMirror.stop()
        try {
            overlayView?.let { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) }
        } catch (_: Exception) {}
        overlayView = null
        overlayParams = null
        surfaceView = null
        arrowView = null
        menuView = null
        loadingLabel = null
        touchpadView = null
        trackpadBar = null
    }

    private fun fullCleanup() {
        hideOverlay()
        InnerDeskSession.stop(this)
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    companion object {
        private const val TAG = "InnerDeskOverlay"

        @Volatile
        var instance: DexOverlayService? = null
            private set

        fun isRunning(): Boolean = instance != null

        fun hasOverlay(): Boolean = instance?.overlayView != null

        fun activeDisplay(): Int? = instance?.activeDisplayId?.takeIf { it >= 0 }

        fun enterTrackpadMode(): Boolean = instance?.openTrackpadMode() == true

        fun exitTrackpadMode() {
            instance?.resumeOverlay()
        }

        fun isTrackpadMode(): Boolean = instance?.inTrackpadMode == true

        /** Returns null when the overlay window is visible, otherwise the exact error. */
        fun show(displayId: Int, spec: String): String? {
            val svc = instance
            if (svc == null) {
                val message = "Accessibility service is not connected (DexOverlayService)"
                Log.w(TAG, "show() called but AccessibilityService instance is null")
                return message
            }
            return try {
                svc.showFullscreenMirror(displayId, spec)
                if (svc.overlayView == null) {
                    val message = "Accessibility overlay window was not created"
                    Log.e(TAG, message)
                    try { svc.hideOverlay() } catch (_: Exception) {}
                    message
                } else {
                    null
                }
            } catch (e: Exception) {
                val message = "Could not create accessibility overlay: ${e.message ?: e.javaClass.simpleName}"
                Log.e(TAG, "show() failed", e)
                try { svc.hideOverlay() } catch (_: Exception) {}
                message
            }
        }

        fun hide() {
            instance?.hideOverlay()
        }

        fun rebindMirror() {
            instance?.rebindMirror()
        }
    }
}
