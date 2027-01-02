/*
 * Copyright (C) 2026 Alexandru and the InnerDesk contributors.
 * Adapted for DeX Unified: binds the mirror as a core-shizuku UserService
 * instead of PrivDaemon / PrivProvider / ServiceManager binder handoff.
 * Licensed under AGPL-3.0-or-later; see innerdesk/LICENSE-AGPL-3.0.
 */
package com.dexadvanced.innerdesk

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.SurfaceControl
import android.view.SurfaceView
import com.dexadvanced.shizuku.ShizukuAccess
import com.dexadvanced.shizuku.ShizukuStatus
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Client for [InnerDeskMirrorService], hosted in Shizuku's shell UID 2000 process. */
object OverlayMirror {
    private const val TAG = "InnerDeskMirror"
    private const val PROCESS_SUFFIX = "innerdesk_mirror"
    private const val VERSION = 1

    private val main = Handler(Looper.getMainLooper())
    private var serviceArgs: Shizuku.UserServiceArgs? = null
    private var connection: ServiceConnection? = null
    @Volatile private var service: IInnerDeskMirror? = null
    @Volatile private var binding = false
    @Volatile private var bindLatch: CountDownLatch? = null
    @Volatile private var lastBindResult: String? = null
    private var pendingStart: PendingMirror? = null
    @Volatile private var generation = 0L
    @Volatile private var activeSurface: Surface? = null

    var onDisconnected: (() -> Unit)? = null
    var onMirrorError: ((String) -> Unit)? = null
    var onDiagnostic: ((String) -> Unit)? = null

    private data class PendingMirror(
        val displayId: Int,
        val surface: Surface,
        val parent: SurfaceControl?,
        val width: Int,
        val height: Int,
        val dpi: Int,
        val generation: Long,
    )

    fun getService(): IInnerDeskMirror? = service?.takeIf { it.asBinder().pingBinder() }

    fun pingAlive(): Boolean = getService() != null

    fun ensureBound(context: Context): String {
        if (ShizukuAccess.status() != ShizukuStatus.READY) return "shizuku not ready"
        val current = getService()
        if (current != null) {
            val uid = safePing()
            if (uid != 2000) return "bind failed: Shizuku UserService UID $uid (requires 2000)"
            return "already bound"
        }
        if (!binding) {
            val started = bind(context)
            if (started != "binding") return started
        }
        val latch = bindLatch ?: return "bind failed: no pending UserService binding"
        val connected = try {
            latch.await(5, TimeUnit.SECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        val bound = getService()
        if (!connected || bound == null) {
            val error = lastBindResult
            return if (!error.isNullOrBlank() && error.startsWith("bind failed")) error
            else "bind failed: timeout waiting for Shizuku UserService"
        }
        val uid = safePing()
        if (uid != 2000) return "bind failed: Shizuku UserService UID $uid (requires 2000)"
        return "bound uid=$uid"
    }

    fun start(context: Context, displayId: Int, surfaceView: SurfaceView, dpi: Int): String {
        InnerDeskLog.install(context)
        InnerDeskLog.log("mirror", "start d=$displayId view=${surfaceView.width}x${surfaceView.height} dpi=$dpi")
        val runGeneration = ++generation
        activeSurface = null
        try { getService()?.stopMirror() } catch (_: Exception) {}
        pendingStart = null
        val surface = surfaceView.holder.surface
        if (!surface.isValid) return failStart(displayId, "surface not valid")
        val parent = try { surfaceView.surfaceControl } catch (_: Exception) { null }
        val width = surfaceView.width.takeIf { it > 0 } ?: OverlayCanvas.DESKTOP_WIDTH
        val height = surfaceView.height.takeIf { it > 0 } ?: OverlayCanvas.DESKTOP_HEIGHT
        val targetDpi = dpi.takeIf { it > 0 } ?: OverlayCanvas.DESKTOP_DPI
        val existing = getService()
        if (existing != null) {
            return doStartMirror(existing, displayId, surface, parent, width, height, targetDpi, runGeneration)
        }
        pendingStart = PendingMirror(displayId, surface, parent, width, height, targetDpi, runGeneration)
        val bound = bind(context)
        if (bound != "binding" && !isMirrorOk(bound)) {
            pendingStart = null
            return failStart(displayId, bound)
        }
        return bound
    }

    /** Starts mirroring directly into an app-owned Surface (e.g. TextureView), without SurfaceControl parenting. */
    fun startOnSurface(
        context: Context,
        displayId: Int,
        surface: Surface,
        width: Int,
        height: Int,
        dpi: Int,
    ): String {
        InnerDeskLog.install(context)
        InnerDeskLog.log("mirror", "startOnSurface d=$displayId ${width}x$height dpi=$dpi parent=null")
        val runGeneration = ++generation
        activeSurface = null
        try { getService()?.stopMirror() } catch (_: Exception) {}
        pendingStart = null
        if (!surface.isValid) return failStart(displayId, "surface not valid")
        val targetWidth = width.takeIf { it > 0 } ?: OverlayCanvas.DESKTOP_WIDTH
        val targetHeight = height.takeIf { it > 0 } ?: OverlayCanvas.DESKTOP_HEIGHT
        val targetDpi = dpi.takeIf { it > 0 } ?: OverlayCanvas.DESKTOP_DPI
        val existing = getService()
        if (existing != null) {
            return doStartMirror(existing, displayId, surface, null, targetWidth, targetHeight, targetDpi, runGeneration)
        }
        pendingStart = PendingMirror(displayId, surface, null, targetWidth, targetHeight, targetDpi, runGeneration)
        val bound = bind(context)
        InnerDeskLog.log("mirror", "bind result=$bound")
        if (bound != "binding" && !isMirrorOk(bound)) {
            pendingStart = null
            return failStart(displayId, bound)
        }
        return bound
    }

    private fun bind(context: Context): String {
        if (ShizukuAccess.status() != ShizukuStatus.READY) return "shizuku not ready"
        val args = ShizukuAccess.service(
            ComponentName(context.packageName, InnerDeskMirrorService::class.java.name),
            PROCESS_SUFFIX,
            VERSION,
        )
        val latch = CountDownLatch(1)
        bindLatch = latch
        lastBindResult = "bind failed: timeout waiting for Shizuku UserService"
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (binder == null) {
                    binding = false
                    lastBindResult = "bind failed: connected with null binder"
                    latch.countDown()
                    report("Mirror: connected with null binder")
                    return
                }
                try {
                    binder.linkToDeath({
                        main.post {
                            service = null
                            binding = false
                            connection = null
                            serviceArgs = null
                            report("Mirror: service binder died")
                            onDisconnected?.invoke()
                        }
                    }, 0)
                } catch (_: Exception) {}
                service = IInnerDeskMirror.Stub.asInterface(binder)
                binding = false
                val uid = safePing()
                lastBindResult = if (uid == 2000) "bound uid=$uid"
                    else "bind failed: Shizuku UserService UID $uid (requires 2000)"
                latch.countDown()
                val pending = pendingStart
                pendingStart = null
                report("Mirror: service connected (uid=$uid)")
                InnerDeskLog.log("mirror", "service connected uid=$uid pending=${pending != null}")
                if (pending != null && pending.generation == generation) {
                    val mirror = getService()
                    if (mirror != null) {
                        val result = doStartMirror(mirror, pending.displayId, pending.surface, pending.parent,
                            pending.width, pending.height, pending.dpi, pending.generation)
                        InnerDeskLog.log("mirror", "pending start result=$result")
                        report(result)
                    }
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                service = null
                binding = false
                lastBindResult = "bind failed: service disconnected"
                latch.countDown()
                connection = null
                serviceArgs = null
                report("Mirror: service disconnected")
                onDisconnected?.invoke()
            }
        }
        serviceArgs = args
        connection = conn
        binding = true
        return try {
            ShizukuAccess.bind(args, conn)
            "binding"
        } catch (e: Exception) {
            binding = false
            connection = null
            serviceArgs = null
            lastBindResult = "bind failed: ${e.message}"
            latch.countDown()
            "bind failed: ${e.message}"
        }
    }

    private fun doStartMirror(
        mirror: IInnerDeskMirror,
        displayId: Int,
        surface: Surface,
        parent: SurfaceControl?,
        width: Int,
        height: Int,
        dpi: Int,
        runGeneration: Long,
    ): String = try {
        if (runGeneration != generation) {
            "superseded"
        } else {
            val result = mirror.startMirror(displayId, surface, parent, width, height, dpi)
                ?: "empty response"
            InnerDeskLog.log("mirror", "startMirror d=$displayId parent=${parent != null} -> $result")
            if (runGeneration == generation && isMirrorOk(result)) {
                activeSurface = surface
                Log.d(TAG, "startMirror d=$displayId: $result")
                result.lines().filter { it.isNotBlank() }.forEach(::report)
                result
            } else if (runGeneration != generation) {
                InnerDeskLog.log("mirror", "start superseded")
                "superseded"
            } else {
                failStart(displayId, result)
            }
        }
    } catch (e: Exception) {
        val message = "startMirror d=$displayId failed: ${e.cause?.message ?: e.message}"
        Log.e(TAG, message, e)
        report(message)
        onMirrorError?.invoke(message)
        message
    }

    private fun isMirrorOk(result: String): Boolean = result.startsWith("OK")

    private fun failStart(displayId: Int, message: String): String {
        val detail = "Mirror d=$displayId failed: $message"
        InnerDeskLog.log("mirror", detail)
        Log.e(TAG, detail)
        onDiagnostic?.invoke(detail)
        onMirrorError?.invoke(detail)
        return message
    }

    private fun safePing(): Int = try { service?.ping() ?: -1 } catch (_: Exception) { -1 }

    private fun report(message: String) {
        Log.d(TAG, message)
        onDiagnostic?.invoke(message)
    }

    fun stop() {
        val stopGeneration = ++generation
        InnerDeskLog.log("mirror", "stop requested service=${getService() != null}")
        pendingStart = null
        activeSurface = null
        val current = getService()
        Thread {
            if (stopGeneration != generation) return@Thread
            try { current?.stopMirror() } catch (_: Exception) {}
        }.start()
    }

    /** Stops the mirror only if the given Surface still owns it. */
    fun stopForSurface(surface: Surface) {
        if (activeSurface == surface || pendingStart?.surface === surface) stop()
    }

    fun release(context: Context) {
        InnerDeskLog.install(context)
        InnerDeskLog.log("mirror", "release")
        stop()
        val args = serviceArgs
        val conn = connection
        serviceArgs = null
        connection = null
        service = null
        binding = false
        if (args != null && conn != null) {
            try { ShizukuAccess.unbind(args, conn) } catch (_: Exception) {}
        }
    }
}
