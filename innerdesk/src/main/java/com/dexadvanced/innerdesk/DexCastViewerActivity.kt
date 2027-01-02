/*
 * Copyright (C) 2026 Alexandru and the InnerDesk contributors.
 * Adapted for DeX Unified: full-screen SurfaceView viewer for Smart View
 * App Casting. It mirrors the virtual desktop display (#overlay) through
 * InnerDeskMirrorService without touching overlay_display_devices.
 * Licensed under AGPL-3.0-or-later; see innerdesk/LICENSE-AGPL-3.0.
 */
package com.dexadvanced.innerdesk

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView

/**
 * Dedicated cast-friendly viewer. One UI Smart View App Casting casts the
 * foreground app task; this Activity is a plain, resizable, landscape task
 * whose only content is the mirrored virtual desktop SurfaceView. It stays
 * alive while the phone shows the bubble or the accessibility trackpad.
 */
class DexCastViewerActivity : Activity() {
    private lateinit var root: FrameLayout
    private lateinit var surfaceView: SurfaceView
    private var statusView: TextView? = null
    private var displayId = -1
    private var desktopW = OverlayCanvas.DESKTOP_WIDTH
    private var desktopH = OverlayCanvas.DESKTOP_HEIGHT
    private var desktopDpi = OverlayCanvas.DESKTOP_DPI
    private var surfaceKey: String? = null
    private var activeSurface: Surface? = null
    private val handler = Handler(Looper.getMainLooper())

    private val sessionWatch = object : Runnable {
        override fun run() {
            if (!InnerDeskSession.dexRunning) {
                finish()
                return
            }
            val current = displayId.takeIf { it >= 0 && displayExists(it) }
                ?: InnerDeskSupport.overlayDisplayId(this@DexCastViewerActivity, desktopW, desktopH, desktopDpi)
            if (current != null && current != displayId) {
                displayId = current
                surfaceKey = null
                startMirror()
            }
            handler.postDelayed(this, 750)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        readExtras(intent)
        if (!InnerDeskSession.dexRunning) {
            finish()
            return
        }
        if (displayId < 0) displayId = InnerDeskSession.activeDisplayId
        if (displayId < 0 || !displayExists(displayId)) {
            displayId = InnerDeskSupport.overlayDisplayId(this, desktopW, desktopH, desktopDpi) ?: -1
        }
        if (displayId < 0) {
            finish()
            return
        }
        instance = this
        configureWindow()
        val frame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val surface = SurfaceView(this).apply { setBackgroundColor(Color.BLACK) }
        frame.addView(surface, FrameLayout.LayoutParams(desktopW, desktopH).apply {
            gravity = Gravity.CENTER
        })
        val status = TextView(this).apply {
            text = getString(R.string.innerdesk_cast_connecting)
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
            setBackgroundColor(Color.argb(190, 0, 0, 0))
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        frame.addView(status, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        ).apply { gravity = Gravity.CENTER })
        frame.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            fitSurface((right - left).coerceAtLeast(1), (bottom - top).coerceAtLeast(1))
        }
        root = frame
        surfaceView = surface
        statusView = status
        setContentView(frame)
        surface.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = Unit

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                if (width > 0 && height > 0) {
                    fitSurface(root.width.coerceAtLeast(1), root.height.coerceAtLeast(1))
                    startMirror(holder)
                }
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceKey = null
                OverlayMirror.stopForSurface(holder.surface)
                if (activeSurface === holder.surface) activeSurface = null
            }
        })
        Log.d(TAG, "Cast viewer created for display #$displayId")
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!::surfaceView.isInitialized || !InnerDeskSession.dexRunning) return
        readExtras(intent)
        if (displayId < 0 || !displayExists(displayId)) {
            displayId = InnerDeskSupport.overlayDisplayId(this, desktopW, desktopH, desktopDpi) ?: -1
        }
        if (displayId >= 0) {
            surfaceKey = null
            startMirror()
        }
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(sessionWatch)
        handler.post(sessionWatch)
    }

    override fun onPause() {
        handler.removeCallbacks(sessionWatch)
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(sessionWatch)
        if (::surfaceView.isInitialized) {
            val surface = activeSurface ?: surfaceView.holder.surface.takeIf { it.isValid }
            if (surface != null) OverlayMirror.stopForSurface(surface)
        }
        activeSurface = null
        surfaceKey = null
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::root.isInitialized) {
            root.post { fitSurface(root.width.coerceAtLeast(1), root.height.coerceAtLeast(1)) }
        }
    }

    private fun readExtras(source: Intent) {
        displayId = source.getIntExtra(EXTRA_DISPLAY_ID, -1)
        desktopW = source.getIntExtra(EXTRA_WIDTH, OverlayCanvas.DESKTOP_WIDTH)
            .takeIf { it > 0 } ?: OverlayCanvas.DESKTOP_WIDTH
        desktopH = source.getIntExtra(EXTRA_HEIGHT, OverlayCanvas.DESKTOP_HEIGHT)
            .takeIf { it > 0 } ?: OverlayCanvas.DESKTOP_HEIGHT
        desktopDpi = source.getIntExtra(EXTRA_DPI, OverlayCanvas.DESKTOP_DPI)
            .takeIf { it > 0 } ?: OverlayCanvas.DESKTOP_DPI
    }

    private fun configureWindow() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_FULLSCREEN,
            WindowManager.LayoutParams.FLAG_FULLSCREEN,
        )
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.BLACK
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.BLACK
        window.setDecorFitsSystemWindows(false)
        window.insetsController?.apply {
            hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
            systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun fitSurface(width: Int, height: Int) {
        val fit = OverlayFit.contain(desktopW, desktopH, width, height)
        val lp = surfaceView.layoutParams
        if (lp is FrameLayout.LayoutParams && (lp.width != fit.width || lp.height != fit.height)) {
            lp.width = fit.width
            lp.height = fit.height
            surfaceView.layoutParams = lp
        }
    }

    private fun startMirror() {
        val surface = surfaceView.holder.surface
        if (!surface.isValid || displayId < 0) return
        val key = "${System.identityHashCode(surface)}:${surfaceView.width}x${surfaceView.height}:$displayId"
        if (key == surfaceKey) return
        surfaceKey = key
        startMirrorWithKey(key, surfaceView.holder)
    }

    private fun startMirror(holder: SurfaceHolder) {
        if (!holder.surface.isValid || displayId < 0) return
        val key = "${System.identityHashCode(holder.surface)}:${surfaceView.width}x${surfaceView.height}:$displayId"
        if (key == surfaceKey) return
        surfaceKey = key
        startMirrorWithKey(key, holder)
    }

    private fun startMirrorWithKey(key: String, holder: SurfaceHolder) {
        activeSurface = holder.surface
        val result = OverlayMirror.start(applicationContext, displayId, surfaceView, desktopDpi)
        val ok = result.startsWith("OK") || result == "binding"
        statusView?.apply {
            if (ok) {
                visibility = View.GONE
            } else {
                visibility = View.VISIBLE
                text = getString(R.string.innerdesk_cast_error, result)
                surfaceKey = null
            }
        }
        if (!ok) Log.w(TAG, "Cast mirror start failed: $result (key=$key valid=${holder.surface.isValid})")
    }

    private fun restartMirror() {
        if (!InnerDeskSession.dexRunning || !::surfaceView.isInitialized) return
        if (displayId < 0 || !displayExists(displayId)) {
            displayId = InnerDeskSupport.overlayDisplayId(this, desktopW, desktopH, desktopDpi) ?: -1
        }
        surfaceKey = null
        if (surfaceView.holder.surface.isValid) startMirror()
    }

    private fun displayExists(id: Int): Boolean = displayExists(this, id)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val TAG = "InnerDeskCast"
        private const val EXTRA_DISPLAY_ID = "display_id"
        private const val EXTRA_WIDTH = "width"
        private const val EXTRA_HEIGHT = "height"
        private const val EXTRA_DPI = "dpi"

        @Volatile
        private var instance: DexCastViewerActivity? = null

        fun isRunning(): Boolean = instance != null

        fun rebindMirror() {
            instance?.restartMirror()
        }

        /** Finishes the cast viewer after an explicit session stop. */
        fun close() {
            val current = instance ?: return
            val action = Runnable {
                if (!current.isFinishing) current.finish()
            }
            if (Looper.myLooper() == Looper.getMainLooper()) action.run() else current.runOnUiThread(action)
        }

        private fun displayExists(context: Context, id: Int): Boolean = id >= 0 && try {
            context.getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(id) != null
        } catch (_: Exception) {
            false
        }

        fun launch(context: Context): Boolean {
            if (!InnerDeskSession.dexRunning) return false
            val w = InnerDeskSession.overlayDisplayW.takeIf { it > 0 } ?: OverlayCanvas.DESKTOP_WIDTH
            val h = InnerDeskSession.overlayDisplayH.takeIf { it > 0 } ?: OverlayCanvas.DESKTOP_HEIGHT
            val dpi = InnerDeskSession.overlayDpi.takeIf { it > 0 } ?: OverlayCanvas.DESKTOP_DPI
            val displayId = InnerDeskSupport.overlayDisplayId(context, w, h, dpi)
                ?: DexOverlayService.activeDisplay()?.takeIf { displayExists(context, it) }
                ?: return false
            DexOverlayService.hideCastTrackpad()
            DexOverlayService.minimizeToBubble()
            val intent = Intent(context, DexCastViewerActivity::class.java).apply {
                putExtra(EXTRA_DISPLAY_ID, displayId)
                putExtra(EXTRA_WIDTH, w)
                putExtra(EXTRA_HEIGHT, h)
                putExtra(EXTRA_DPI, dpi)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            return try {
                context.startActivity(intent)
                true
            } catch (e: Exception) {
                Log.w(TAG, "Could not launch cast viewer", e)
                false
            }
        }
    }
}
