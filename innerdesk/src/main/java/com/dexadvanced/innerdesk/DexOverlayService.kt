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
import android.content.Intent
import android.content.pm.PackageManager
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
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewConfiguration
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
    private var bubbleView: TextView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var bubbleMenuView: LinearLayout? = null
    private var castTrackpadView: FrameLayout? = null
    private var castTrackpadParams: WindowManager.LayoutParams? = null
    private var bubbleX = 0
    private var bubbleY = 0
    private var bubbleMenuOpen = false
    private var scope: CoroutineScope? = null
    private var activeDisplayId = -1
    private var lastAppliedSpec: String? = null
    private var menuOpen = false
    private var applyingSpec = false
    private var inTrackpadMode = false
    private var watchingOverlay = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val homePackages: Set<String> by lazy {
        buildSet {
            add("com.sec.android.app.launcher")
            add("com.google.android.apps.nexuslauncher")
            try {
                val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
                    ?.activityInfo?.packageName?.let(::add)
                packageManager.queryIntentActivities(home, PackageManager.MATCH_DEFAULT_ONLY)
                    .forEach { add(it.activityInfo.packageName) }
            } catch (_: Exception) {}
        }
    }

    private val keepOverlayRunnable = object : Runnable {
        override fun run() {
            if (!InnerDeskSession.dexRunning) return
            restoreOverlayIfStolen()
            mainHandler.postDelayed(this, 1_500)
        }
    }

    private val overlaySettingObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            if (InnerDeskSession.dexRunning && lastAppliedSpec != null && !applyingSpec) {
                restoreOverlayIfStolen()
            }
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {
            // The cast viewer mirror creates its own VirtualDisplay; reacting to that
            // display addition would restart the mirror in an endless loop.
            if (!InnerDeskSession.dexRunning || DexCastViewer.isRunning()) return
            if (overlayView != null) {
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
                mainHandler.post {
                    relayoutOverlay()
                    relayoutBubble()
                    relayoutCastTrackpad()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        InnerDeskLog.install(this)
        InnerDeskLog.log("overlay", "service onCreate")
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        InnerDeskLog.log("overlay", "service connected")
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
        if (event == null || !InnerDeskSession.dexRunning) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val displayId = event.displayId
        val onPhoneDisplay = displayId == Display.DEFAULT_DISPLAY || displayId == Display.INVALID_DISPLAY
        if (!onPhoneDisplay) return
        val cls = event.className?.toString().orEmpty()
        val pkg = event.packageName?.toString().orEmpty()
        val flexPanel = cls.contains("FlexPanelActivity", ignoreCase = true)
        val touchpad = cls.contains("TouchpadActivity", ignoreCase = true) ||
            cls.contains("dextouchpad", ignoreCase = true)
        if (flexPanel || touchpad) {
            InnerDeskLog.log("overlay", "event flexPanel/touchpad pkg=$pkg cls=$cls -> collapse")
            // Samsung's control panel may rewrite overlay_display_devices while it
            // opens. Collapse to the bubble but never clear the virtual display.
            collapseToBubble()
            restoreOverlaySpecSoon()
            return
        }
        if (overlayView == null) return
        val recents = cls.contains("RecentsActivity", ignoreCase = true) ||
            cls.contains("RecentsView", ignoreCase = true) ||
            (pkg == "com.sec.android.app.launcher" && cls.contains("Recents", ignoreCase = true))
        if (recents || pkg in homePackages) {
            collapseToBubble()
        }
    }

    override fun onInterrupt() = Unit

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        mainHandler.post {
            relayoutOverlay()
            relayoutBubble()
            relayoutCastTrackpad()
        }
    }

    override fun onDestroy() {
        InnerDeskLog.log("overlay", "service onDestroy")
        unwatchOverlayDisplay()
        fullCleanup()
        OverlayMirror.onDisconnected = null
        OverlayMirror.onMirrorError = null
        instance = null
        super.onDestroy()
    }

    fun showFullscreenMirror(displayId: Int, spec: String) {
        InnerDeskLog.log("overlay", "showFullscreenMirror d=$displayId spec=$spec")
        hideBubble()
        InnerDeskSession.setMinimized(false)
        if (overlayView != null) {
            attachDisplay(displayId, spec)
            return
        }
        activeDisplayId = displayId
        lastAppliedSpec = spec
        menuOpen = false
        inTrackpadMode = false
        ensureScope()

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
                if (!applyingSpec && !inTrackpadMode) OverlayMirror.stopForSurface(holder.surface)
            }
        })
        sv.setOnTouchListener { v, ev -> OverlayTouch.handle(v, ev, activeDisplayId) }

        wm.addView(container, params)
        overlayView = container
        overlayParams = params
        surfaceView = sv
        watchOverlayDisplay()
        Log.d(TAG, "showFullscreenMirror d=$displayId spec=$spec")
        InnerDeskLog.log("overlay", "fullscreen overlay attached d=$displayId ${screen.width}x${screen.height}")
    }

    fun attachDisplay(displayId: Int, spec: String) {
        InnerDeskLog.log("overlay", "attachDisplay d=$displayId spec=$spec")
        if (displayId < 0) return
        activeDisplayId = displayId
        lastAppliedSpec = spec
        watchOverlayDisplay()
        if (DexCastViewer.isRunning()) {
            DexCastViewer.rebindMirror()
        } else {
            surfaceView?.let { startMirror(displayId, it) }
        }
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
        addView(trackpadBarButton(getString(R.string.innerdesk_overlay_minimize)) { collapseToBubble() })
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
        addView(menuButton(getString(R.string.innerdesk_overlay_minimize)) {
            hideMenu()
            collapseToBubble()
        })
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

    private fun ensureScope(): CoroutineScope =
        scope ?: CoroutineScope(Dispatchers.Main + SupervisorJob()).also { scope = it }

    private fun expandSession(displayId: Int, spec: String): Boolean = try {
        showFullscreenMirror(displayId, spec)
        if (overlayView == null) {
            restoreBubbleAfterExpandFailure()
            false
        } else {
            true
        }
    } catch (e: Exception) {
        Log.e(TAG, "Could not expand desktop overlay", e)
        restoreBubbleAfterExpandFailure()
        false
    }

    private fun restoreBubbleAfterExpandFailure() {
        if (!InnerDeskSession.dexRunning) return
        watchOverlayDisplay()
        showBubble()
        InnerDeskSession.setMinimized(true)
    }

    /** Tears down only the full-screen window, keeping the virtual display and session alive. */
    fun collapseToBubble() {
        InnerDeskLog.log("overlay", "collapseToBubble running=${InnerDeskSession.dexRunning}")
        if (!InnerDeskSession.dexRunning) return
        detachOverlayView()
        watchOverlayDisplay()
        showBubble()
        InnerDeskSession.setMinimized(true)
    }

    private fun showBubble() {
        if (!InnerDeskSession.dexRunning || bubbleView != null) return
        val screen = OverlayCanvas.screen(this)
        val size = dp(BUBBLE_SIZE_DP)
        val margin = dp(BUBBLE_MARGIN_DP)
        bubbleX = (screen.width - size - margin).coerceAtLeast(margin)
        bubbleY = (screen.height * 0.36f).toInt()
            .coerceIn(margin, (screen.height - size - margin).coerceAtLeast(margin))
        val bubble = TextView(this).apply {
            text = "ID"
            contentDescription = getString(R.string.innerdesk_bubble_desc)
            setTextColor(Color.WHITE)
            textSize = 12f
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(215, 28, 28, 32))
                setStroke(dp(1), Color.argb(150, 255, 255, 255))
            }
            elevation = dp(4).toFloat()
            setOnClickListener { toggleBubbleMenu() }
        }
        attachBubbleDrag(bubble)
        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = bubbleX
            y = bubbleY
        }
        try {
            (getSystemService(WINDOW_SERVICE) as WindowManager).addView(bubble, params)
            bubbleView = bubble
            bubbleParams = params
            Log.d(TAG, "Bubble shown")
            InnerDeskLog.log("overlay", "bubble shown")
        } catch (e: Exception) {
            InnerDeskLog.log("overlay", "bubble show failed: ${e.javaClass.simpleName}: ${e.message}")
            Log.w(TAG, "Bubble show failed", e)
        }
    }

    private fun attachBubbleDrag(view: View) {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        view.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startX = bubbleParams?.x ?: bubbleX
                    startY = bubbleParams?.y ?: bubbleY
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (!dragging && dx * dx + dy * dy > touchSlop * touchSlop) {
                        dragging = true
                        hideBubbleMenu()
                    }
                    if (dragging) moveBubble(startX + dx.toInt(), startY + dy.toInt())
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragging) v.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
    }

    private fun moveBubble(rawX: Int, rawY: Int) {
        val bubble = bubbleView ?: return
        val params = bubbleParams ?: return
        val screen = OverlayCanvas.screen(this)
        val size = params.width
        val margin = dp(BUBBLE_MARGIN_DP)
        bubbleX = rawX.coerceIn(margin, (screen.width - size - margin).coerceAtLeast(margin))
        bubbleY = rawY.coerceIn(margin, (screen.height - size - margin).coerceAtLeast(margin))
        params.x = bubbleX
        params.y = bubbleY
        try {
            (getSystemService(WINDOW_SERVICE) as WindowManager).updateViewLayout(bubble, params)
        } catch (_: Exception) {}
    }

    private fun relayoutBubble() {
        if (bubbleView == null) return
        hideBubbleMenu()
        moveBubble(bubbleX, bubbleY)
    }

    private fun toggleBubbleMenu() {
        if (bubbleView == null) return
        if (bubbleMenuOpen) hideBubbleMenu() else showBubbleMenu()
    }

    private fun showBubbleMenu() {
        if (bubbleView == null || bubbleMenuView != null) return
        val menu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.argb(235, 20, 20, 22))
            }
            setPadding(dp(8), dp(8), dp(8), dp(8))
            elevation = dp(6).toFloat()
        }
        menu.addView(bubbleMenuButton(getString(R.string.innerdesk_bubble_expand)) {
            hideBubbleMenu()
            InnerDeskLog.log("overlay", "bubble action: expand")
            resumeOverlay()
        })
        menu.addView(bubbleMenuButton(getString(R.string.innerdesk_bubble_trackpad)) {
            hideBubbleMenu()
            InnerDeskLog.log("overlay", "bubble action: trackpad castViewer=${DexCastViewer.isRunning()}")
            if (DexCastViewer.isRunning()) {
                openCastTrackpadMode()
            } else {
                openTrackpadMode()
            }
        })
        menu.addView(bubbleMenuButton(getString(R.string.innerdesk_bubble_cast)) {
            hideBubbleMenu()
            InnerDeskLog.log("overlay", "bubble action: cast")
            DexCastViewer.launch(this@DexOverlayService)
        })
        menu.addView(bubbleMenuButton(getString(R.string.innerdesk_bubble_smartview)) {
            hideBubbleMenu()
            InnerDeskLog.log("overlay", "bubble action: smartview")
            DexSmartView.open(this@DexOverlayService)
        })
        menu.addView(bubbleMenuButton(getString(R.string.innerdesk_bubble_close)) {
            hideBubbleMenu()
            InnerDeskLog.log("overlay", "bubble action: close")
            InnerDeskSession.stop(this@DexOverlayService)
        })
        val screen = OverlayCanvas.screen(this)
        val margin = dp(BUBBLE_MARGIN_DP)
        val gap = dp(BUBBLE_GAP_DP)
        menu.measure(
            View.MeasureSpec.makeMeasureSpec(dp(BUBBLE_MENU_WIDTH_DP), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val menuW = menu.measuredWidth.coerceAtLeast(dp(120))
        val menuH = menu.measuredHeight
        val size = bubbleParams?.width ?: dp(BUBBLE_SIZE_DP)
        val leftRoom = bubbleX - gap - menuW
        val x = if (leftRoom >= margin) {
            leftRoom
        } else {
            (bubbleX + size + gap)
                .coerceAtMost((screen.width - menuW - margin).coerceAtLeast(margin))
                .coerceAtLeast(margin)
        }
        val y = (bubbleY + size / 2 - menuH / 2).coerceIn(
            margin,
            (screen.height - menuH - margin).coerceAtLeast(margin),
        )
        val params = WindowManager.LayoutParams(
            menuW,
            menuH,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
        }
        try {
            (getSystemService(WINDOW_SERVICE) as WindowManager).addView(menu, params)
            bubbleMenuView = menu
            bubbleMenuOpen = true
        } catch (e: Exception) {
            Log.w(TAG, "Bubble menu show failed", e)
        }
    }

    private fun bubbleMenuButton(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = 14f
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(Color.argb(40, 255, 255, 255))
        }
        isClickable = true
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(4) }
        setOnClickListener { onClick() }
    }

    private fun hideBubbleMenu() {
        bubbleMenuOpen = false
        val menu = bubbleMenuView
        bubbleMenuView = null
        if (menu != null) {
            try {
                (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(menu)
            } catch (_: Exception) {}
        }
    }

    private fun hideBubble() {
        hideBubbleMenu()
        val bubble = bubbleView
        bubbleView = null
        bubbleParams = null
        if (bubble != null) {
            try {
                (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(bubble)
            } catch (_: Exception) {}
        }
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
            if (!expandSession(id, spec)) return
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
            if (!expandSession(id, spec)) return false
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
        InnerDeskLog.log("overlay", "startMirror d=$displayId view=${sv.width}x${sv.height}")
        val result = OverlayMirror.start(this, displayId, sv, InnerDeskSession.overlayDpi)
        InnerDeskLog.log("overlay", "startMirror d=$displayId result=$result")
        if (result.startsWith("OK") || result == "binding") {
            Log.d(TAG, "startMirror d=$displayId: $result")
        } else {
            Log.e(TAG, "startMirror d=$displayId failed: $result")
        }
    }

    private fun rebindMirror() {
        if (DexCastViewer.isRunning()) {
            DexCastViewer.rebindMirror()
            return
        }
        val sv = surfaceView
        if (sv != null && activeDisplayId >= 0) {
            startMirror(activeDisplayId, sv)
        }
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
        val display = activeDisplayId.takeIf { it >= 0 }?.let { id ->
            try { getSystemService(DisplayManager::class.java).getDisplay(id) } catch (_: Exception) { null }
        }
        if (current == want && display != null) return
        applyOverlaySpec(want)
    }

    private fun restoreOverlaySpecSoon() {
        if (!InnerDeskSession.dexRunning) return
        ensureScope().launch {
            delay(300)
            restoreOverlayIfStolen()
        }
    }

    private fun applyOverlaySpec(spec: String) {
        val jobScope = ensureScope()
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
                if (!InnerDeskSession.dexRunning) return@launch
                InnerDeskLog.log("overlay", "applyOverlaySpec restored display=$id")
                id?.let {
                    attachDisplay(it, spec)
                    if (overlayView != null) relayoutOverlay()
                }
            } catch (e: Exception) {
                InnerDeskLog.log("overlay", "applyOverlaySpec failed: ${e.javaClass.simpleName}: ${e.message}")
                // Keep the current overlay; the next watchdog pass retries.
            } finally {
                applyingSpec = false
            }
        }
    }

    /** Phone-only trackpad while the cast viewer keeps the mirror on the TV. */
    private fun openCastTrackpadMode(): Boolean {
        if (!InnerDeskSession.dexRunning) return false
        InnerDeskLog.log("overlay", "openCastTrackpadMode")
        if (castTrackpadView != null) return true
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val screen = OverlayCanvas.screen(this)
        val root = FrameLayout(this).apply { setBackgroundColor(Color.rgb(16, 16, 18)) }
        val pad = buildTrackpad()
        root.addView(pad, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ))
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.argb(225, 18, 18, 18))
            }
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        bar.addView(trackpadBarButton(getString(R.string.innerdesk_cast_trackpad_back)) {
            closeCastTrackpadMode()
        })
        bar.addView(trackpadBarButton(getString(R.string.innerdesk_overlay_close)) {
            InnerDeskSession.stop(this@DexOverlayService)
        })
        root.addView(bar, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            topMargin = dp(12)
        })
        val params = WindowManager.LayoutParams(
            screen.width,
            screen.height,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.OPAQUE,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        return try {
            wm.addView(root, params)
            castTrackpadView = root
            castTrackpadParams = params
            DexInput.resetPointer()
            Log.d(TAG, "Cast trackpad overlay shown")
            InnerDeskLog.log("overlay", "cast trackpad shown")
            true
        } catch (e: Exception) {
            InnerDeskLog.log("overlay", "cast trackpad failed: ${e.javaClass.simpleName}: ${e.message}")
            Log.w(TAG, "Cast trackpad overlay failed", e)
            false
        }
    }

    private fun closeCastTrackpadMode(): Boolean {
        val view = castTrackpadView ?: return false
        InnerDeskLog.log("overlay", "closeCastTrackpadMode")
        castTrackpadView = null
        castTrackpadParams = null
        try {
            (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(view)
        } catch (_: Exception) {}
        return true
    }

    private fun relayoutCastTrackpad() {
        val view = castTrackpadView ?: return
        val params = castTrackpadParams ?: return
        val screen = OverlayCanvas.screen(this)
        if (params.width != screen.width || params.height != screen.height) {
            params.width = screen.width
            params.height = screen.height
            try {
                (getSystemService(WINDOW_SERVICE) as WindowManager).updateViewLayout(view, params)
            } catch (_: Exception) {}
        }
    }

    private fun detachOverlayView() {
        hideMenu()
        inTrackpadMode = false
        InnerDeskSession.setTrackpadMode(false)
        val view = overlayView
        if (view != null) {
            OverlayMirror.stop()
            try {
                (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(view)
            } catch (_: Exception) {}
        }
        overlayView = null
        overlayParams = null
        surfaceView = null
        arrowView = null
        menuView = null
        loadingLabel = null
        touchpadView = null
        trackpadBar = null
    }

    fun hideOverlay() {
        InnerDeskLog.log("overlay", "hideOverlay")
        unwatchOverlayDisplay()
        closeCastTrackpadMode()
        hideBubble()
        mainHandler.removeCallbacks(keepOverlayRunnable)
        lastAppliedSpec = null
        applyingSpec = false
        activeDisplayId = -1
        scope?.cancel()
        scope = null
        detachOverlayView()
    }

    private fun fullCleanup() {
        InnerDeskLog.log("overlay", "fullCleanup")
        hideOverlay()
        InnerDeskSession.stop(this)
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    companion object {
        private const val TAG = "InnerDeskOverlay"
        private const val BUBBLE_SIZE_DP = 48
        private const val BUBBLE_MENU_WIDTH_DP = 168
        private const val BUBBLE_MARGIN_DP = 8
        private const val BUBBLE_GAP_DP = 8

        @Volatile
        var instance: DexOverlayService? = null
            private set

        fun isRunning(): Boolean = instance != null

        fun hasOverlay(): Boolean = instance?.overlayView != null

        fun hasBubble(): Boolean = instance?.bubbleView != null

        fun minimizeToBubble() {
            instance?.collapseToBubble()
        }

        fun activeDisplay(): Int? =
            instance?.activeDisplayId?.takeIf { it >= 0 }
                ?: InnerDeskSession.activeDisplayId.takeIf { it >= 0 }

        fun enterTrackpadMode(): Boolean = instance?.openTrackpadMode() == true

        fun exitTrackpadMode() {
            instance?.resumeOverlay()
        }

        fun isTrackpadMode(): Boolean = instance?.inTrackpadMode == true

        fun showCastTrackpad(): Boolean = instance?.openCastTrackpadMode() == true

        fun hideCastTrackpad(): Boolean = instance?.closeCastTrackpadMode() == true

        fun isCastTrackpadMode(): Boolean = instance?.castTrackpadView != null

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
