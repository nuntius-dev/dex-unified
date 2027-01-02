/*
 * Copyright (C) 2026 Alexandru and the InnerDesk contributors.
 * Adapted for DeX Unified: persistent in-app diagnostic log so failures can be
 * inspected and copied from the phone without ADB or logcat access.
 * Licensed under AGPL-3.0-or-later; see innerdesk/LICENSE-AGPL-3.0.
 */
package com.dexadvanced.innerdesk

import android.content.Context
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object InnerDeskLog {
    private const val LOGCAT_TAG = "InnerDesk"
    private const val FILE_NAME = "innerdesk.log"
    private const val MAX_BYTES = 384 * 1024L
    private const val KEEP_BYTES = 192 * 1024
    private val lock = Any()
    private val timeFormat = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    @Volatile private var file: File? = null

    @Volatile private var crashHandlerInstalled = false

    fun install(context: Context) {
        if (file == null) {
            synchronized(lock) {
                if (file == null) {
                    file = File(context.applicationContext.filesDir, FILE_NAME)
                }
            }
        }
        if (!crashHandlerInstalled) {
            synchronized(lock) {
                if (!crashHandlerInstalled) {
                    crashHandlerInstalled = true
                    val previous = Thread.getDefaultUncaughtExceptionHandler()
                    Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                        try {
                            log("crash", "Uncaught exception in ${thread.name}: ${throwable.javaClass.name}: ${throwable.message}")
                            log("crash", stackTrace(throwable))
                            teardownOverlayBestEffort()
                        } catch (_: Exception) {}
                        if (previous != null) {
                            previous.uncaughtException(thread, throwable)
                        } else {
                            android.os.Process.killProcess(android.os.Process.myPid())
                            Runtime.getRuntime().halt(10)
                        }
                    }
                }
            }
        }
    }

    fun log(tag: String, message: String) {
        val clean = message.replace('\u0000', ' ').trimEnd()
        val safeTag = tag.take(24)
        try {
            Log.d("$LOGCAT_TAG/$safeTag", clean.take(1000))
        } catch (_: Exception) {}
        synchronized(lock) {
            val target = file ?: return
            try {
                val stamp = timeFormat.format(Date())
                val lines = clean.lineSequence().joinToString("\n") { "$stamp [$safeTag] $it" }
                target.appendText(lines + "\n")
                if (target.length() > MAX_BYTES) trimLocked(target)
            } catch (_: Exception) {}
        }
    }

    fun read(): String = synchronized(lock) {
        try { file?.readText().orEmpty() } catch (_: Exception) { "" }
    }

    fun tailLines(maxLines: Int): String {
        val all = read()
        if (all.isBlank()) return ""
        return all.trimEnd().lines().takeLast(maxLines).joinToString("\n")
    }

    fun clear() {
        synchronized(lock) {
            try { file?.writeText("") } catch (_: Exception) {}
        }
    }

    private fun trimLocked(target: File) {
        try {
            val bytes = target.readBytes()
            val start = (bytes.size - KEEP_BYTES).coerceAtLeast(0)
            val cut = bytes.copyOfRange(start, bytes.size)
            val text = String(cut)
            val firstNewline = text.indexOf('\n')
            val clean = if (firstNewline >= 0) text.substring(firstNewline + 1) else text
            target.writeText(clean)
        } catch (_: Exception) {}
    }

    /** Best-effort cleanup so a fatal crash does not leave a virtual display or flags behind. */
    private fun teardownOverlayBestEffort() {
        val worker = Thread({
            try {
                val service = OverlayMirror.getService() ?: return@Thread
                for (key in listOf(
                    "force_desktop_mode_on_external_displays",
                    "force_allow_on_external",
                    "desktop_mode_enabled",
                    "enable_freeform_support",
                    "enable_non_resizable_multi_window",
                )) {
                    try { service.putSetting("global", key, "0") } catch (_: Throwable) {}
                }
                try { service.putSetting("global", "overlay_display_devices", "none") } catch (_: Throwable) {}
                try { service.deleteSetting("global", "overlay_display_devices") } catch (_: Throwable) {}
            } catch (_: Throwable) {
            }
        }, "innerdesk-crash-cleanup")
        worker.isDaemon = true
        worker.start()
        try { worker.join(800) } catch (_: InterruptedException) {}
    }

    private fun stackTrace(throwable: Throwable): String {
        val sw = StringWriter()
        PrintWriter(sw).use { throwable.printStackTrace(it) }
        return sw.toString().take(6000)
    }
}
