/*
 * Copyright (C) 2026 Alexandru and the InnerDesk contributors.
 * Adapted for DeX Unified: attaches the cast viewer SurfaceView directly to
 * the host Activity window so Smart View App Cast captures the virtual
 * desktop #33 instead of a separate task or the panel UI.
 * Licensed under AGPL-3.0-or-later; see innerdesk/LICENSE-AGPL-3.0.
 */
package com.dexadvanced.innerdesk

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import com.dexadvanced.lab.MainActivity
import java.lang.ref.WeakReference

object DexCastViewer {
    private const val TAG = "InnerDeskCast"
    private val handler = Handler(Looper.getMainLooper())

    @Volatile private var active = false
    private var hostRef: WeakReference<ComponentActivity>? = null
    private var activityRef: WeakReference<ComponentActivity>? = null
    private var root: FrameLayout? = null
    private var surfaceView: SurfaceView? = null
    private var statusView: TextView? = null
    private var backCallback: OnBackPressedCallback? = null
    private var displayId = -1
    private var desktopW = OverlayCanvas.DESKTOP_WIDTH
    private var desktopH = OverlayCanvas.DESKTOP_HEIGHT
    private var desktopDpi = OverlayCanvas.DESKTOP_DPI
    private var surfaceKey: String? = null
    private var activeSurface: Surface? = null

    private val sessionWatch = object : Runnable {
        override fun run() {
            if (!active) return
            val activity = activityRef?.get()
            if (activity == null || activity.isDestroyed || !InnerDeskSession.dexRunning) {
                closeInternal()
                return
            }
            val current = displayId.takeIf { it >= 0 && displayExists(activity, it) }
                ?: InnerDeskSupport.overlayDisplayId(activity, desktopW, desktopH, desktopDpi)
            if (current != null && current != displayId) {
                displayId = current
                surfaceKey = null
                startMirror()
            }
            handler.postDelayed(this, 750)
        }
    }

    fun isRunning(): Boolean = active

    fun attachHost(activity: ComponentActivity) {
        hostRef = WeakReference(activity)
    }

    fun detachHost(activity: ComponentActivity) {
        if (hostRef?.get() === activity) hostRef = null
        if (activityRef?.get() === activity) close()
    }

    fun open(activity: ComponentActivity): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            activity.runOnUiThread { open(activity) }
            return true
        }
        return openOnMain(activity)
    }

    private fun openOnMain(activity: ComponentActivity): Boolean {
        if (!InnerDeskSession.dexRunning || activity.isDestroyed) return false
        if (active && activityRef?.get() === activity && root != null) {
            restartMirror()
            return true
        }
        if (active) closeInternal()
        val w = InnerDeskSession.overlayDisplayW.takeIf { it > 0 } ?: OverlayCanvas.DESKTOP_WIDTH
        val h = InnerDeskSession.overlayDisplayH.takeIf { it > 0 } ?: OverlayCanvas.DESKTOP_HEIGHT
        val dpi = InnerDeskSession.overlayDpi.takeIf { it > 0 } ?: OverlayCanvas.DESKTOP_DPI
        val targetDisplay = InnerDeskSupport.overlayDisplayId(activity, w, h, dpi)
            ?: DexOverlayService.activeDisplay()?.takeIf { displayExists(activity, it) }
            ?: return false
        val decor = activity.window.decorView as? ViewGroup ?: return false

        desktopW = w
        desktopH = h
        desktopDpi = dpi
        displayId = targetDisplay
        activityRef = WeakReference(activity)
        active = true
        configureWindow(activity)

        val frame = FrameLayout(activity).apply { setBackgroundColor(Color.BLACK) }
        val surface = SurfaceView(activity).apply { setBackgroundColor(Color.BLACK) }
        frame.addView(surface, FrameLayout.LayoutParams(w, h).apply {
            gravity = Gravity.CENTER
        })
        val status = TextView(activity).apply {
            text = activity.getString(R.string.innerdesk_cast_connecting)
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
            setBackgroundColor(Color.argb(190, 0, 0, 0))
            setPadding(dp(activity, 14), dp(activity, 8), dp(activity, 14), dp(activity, 8))
        }
        frame.addView(status, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        ).apply { gravity = Gravity.CENTER })
        frame.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            fitSurface((right - left).coerceAtLeast(1), (bottom - top).coerceAtLeast(1))
        }
        surface.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = Unit

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                if (width > 0 && height > 0) {
                    fitSurface(frame.width.coerceAtLeast(1), frame.height.coerceAtLeast(1))
                    startMirror(holder)
                }
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceKey = null
                OverlayMirror.stopForSurface(holder.surface)
                if (activeSurface === holder.surface) activeSurface = null
            }
        })
        decor.addView(frame, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        frame.bringToFront()
        root = frame
        surfaceView = surface
        statusView = status
        val callback = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                close()
            }
        }
        activity.onBackPressedDispatcher.addCallback(activity, callback)
        backCallback = callback
        handler.removeCallbacks(sessionWatch)
        handler.post(sessionWatch)
        Log.d(TAG, "Cast viewer attached to ${activity.javaClass.simpleName} d=$displayId")
        return true
    }

    fun close() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            closeInternal()
        } else {
            handler.post { closeInternal() }
        }
    }

    private fun closeInternal() {
        if (!active && root == null) return
        active = false
        handler.removeCallbacks(sessionWatch)
        val activity = activityRef?.get()
        val surface = activeSurface ?: surfaceView?.holder?.surface?.takeIf { it.isValid }
        if (surface != null) OverlayMirror.stopForSurface(surface)
        activeSurface = null
        surfaceKey = null
        runCatching { backCallback?.remove() }
        backCallback = null
        val view = root
        root = null
        surfaceView = null
        statusView = null
        if (view != null) {
            (view.parent as? ViewGroup)?.removeView(view)
        }
        activityRef = null
        restoreWindow(activity)
        Log.d(TAG, "Cast viewer detached")
    }

    fun rebindMirror() {
        if (Looper.myLooper() == Looper.getMainLooper()) restartMirror() else handler.post { restartMirror() }
    }

    private fun restartMirror() {
        if (!active) return
        val activity = activityRef?.get() ?: return
        if (!InnerDeskSession.dexRunning || activity.isDestroyed) {
            closeInternal()
            return
        }
        if (displayId < 0 || !displayExists(activity, displayId)) {
            displayId = InnerDeskSupport.overlayDisplayId(activity, desktopW, desktopH, desktopDpi) ?: -1
        }
        surfaceKey = null
        if (surfaceView?.holder?.surface?.isValid == true) startMirror()
    }

    /** Called when the viewer needs to be shown from a panel or the floating bubble. */
    fun launch(context: Context): Boolean {
        if (!InnerDeskSession.dexRunning) return false
        val w = InnerDeskSession.overlayDisplayW.takeIf { it > 0 } ?: OverlayCanvas.DESKTOP_WIDTH
        val h = InnerDeskSession.overlayDisplayH.takeIf { it > 0 } ?: OverlayCanvas.DESKTOP_HEIGHT
        val dpi = InnerDeskSession.overlayDpi.takeIf { it > 0 } ?: OverlayCanvas.DESKTOP_DPI
        val targetDisplay = InnerDeskSupport.overlayDisplayId(context, w, h, dpi)
            ?: DexOverlayService.activeDisplay()?.takeIf { displayExists(context, it) }
            ?: return false
        DexOverlayService.hideCastTrackpad()
        DexOverlayService.minimizeToBubble()
        val host = hostRef?.get()
        if (host != null && !host.isDestroyed) {
            host.runOnUiThread { openOnMain(host) }
        }
        val intent = Intent(context, MainActivity::class.java).apply {
            putExtra(InnerDeskSession.OPEN_CAST, true)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP,
            )
        }
        return try {
            context.startActivity(intent)
            Log.d(TAG, "Requested cast viewer on MainActivity d=$targetDisplay")
            true
        } catch (e: Exception) {
            Log.w(TAG, "Could not launch cast viewer", e)
            false
        }
    }

    private fun configureWindow(activity: Activity) {
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        activity.window.insetsController?.apply {
            hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
            systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun restoreWindow(activity: Activity?) {
        if (activity == null || activity.isDestroyed) return
        runCatching { activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        runCatching {
            activity.window.insetsController?.show(WindowInsets.Type.systemBars())
        }
    }

    private fun fitSurface(width: Int, height: Int) {
        val sv = surfaceView ?: return
        val fit = OverlayFit.contain(desktopW, desktopH, width, height)
        val lp = sv.layoutParams
        if (lp is FrameLayout.LayoutParams && (lp.width != fit.width || lp.height != fit.height)) {
            lp.width = fit.width
            lp.height = fit.height
            sv.layoutParams = lp
        }
    }

    private fun startMirror() {
        val holder = surfaceView?.holder ?: return
        if (!holder.surface.isValid || displayId < 0) return
        val key = "${System.identityHashCode(holder.surface)}:${surfaceView?.width}x${surfaceView?.height}:$displayId"
        if (key == surfaceKey) return
        surfaceKey = key
        startMirror(holder)
    }

    private fun startMirror(holder: SurfaceHolder) {
        if (!holder.surface.isValid || displayId < 0) return
        val key = "${System.identityHashCode(holder.surface)}:${surfaceView?.width}x${surfaceView?.height}:$displayId"
        if (key == surfaceKey) return
        surfaceKey = key
        activeSurface = holder.surface
        val context = activityRef?.get()?.applicationContext ?: return
        val sv = surfaceView ?: return
        val result = OverlayMirror.start(context, displayId, sv, desktopDpi)
        val ok = result.startsWith("OK") || result == "binding"
        statusView?.apply {
            if (ok) {
                visibility = View.GONE
            } else {
                visibility = View.VISIBLE
                text = context.getString(R.string.innerdesk_cast_error, result)
                surfaceKey = null
            }
        }
        if (!ok) Log.w(TAG, "Cast mirror start failed: $result")
    }

    fun onConfigurationChanged() {
        if (Looper.myLooper() != Looper.getMainLooper()) return
        val view = root ?: return
        view.post { fitSurface(view.width.coerceAtLeast(1), view.height.coerceAtLeast(1)) }
    }

    private fun displayExists(context: Context, id: Int): Boolean = id >= 0 && try {
        context.getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(id) != null
    } catch (_: Exception) {
        false
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}
