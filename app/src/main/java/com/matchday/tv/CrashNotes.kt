package com.matchday.tv

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.SystemClock

/**
 * Remembers what ShedTV was doing, so if it closes by itself the next start can show it on screen for a photo.
 * Nothing is sent anywhere, and web addresses (which can hold a provider login) are left out.
 */
object CrashNotes {
    private var sp: SharedPreferences? = null
    private var place = ""
    private var visible = false

    /** Call once per process, before anything else. Returns what to show if the last run closed by itself. */
    fun start(context: Context, build: Int): String? {
        if (sp != null) return null
        val p = context.applicationContext.getSharedPreferences("shedtv_crash", Context.MODE_PRIVATE)
        sp = p
        val at = p.getString("place", null)
        val error = p.getString("error", null)
        // A power cut also ends the app without warning: the device's clock since start-up has gone backwards.
        val restarted = SystemClock.elapsedRealtime() < p.getLong("up", 0)
        p.edit().clear().apply()

        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching { p.edit().putString("error", describe(e)).commit() }
            before?.uncaughtException(thread, e)
        }
        if (error == null && (at == null || restarted)) return null
        return "Build $build · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}\n" +
            "Where: ${at ?: "in the background"}\n" +
            (error ?: "No error was recorded (stopped by the device, or a fault in the picture system)")
    }

    /** The page and category on screen. */
    fun at(where: String) { place = where; if (visible) save() }

    /** On screen or not: being closed while in the background is normal. */
    fun shown(on: Boolean) {
        visible = on
        if (on) save() else sp?.edit()?.remove("place")?.apply()
    }

    private fun save() { sp?.edit()?.putString("place", place)?.putLong("up", SystemClock.elapsedRealtime())?.apply() }

    private fun describe(e: Throwable): String {
        val causes = generateSequence(e) { it.cause }.take(4).toList()
        val root = causes.last()
        val lines = root.stackTrace.take(6).map { "  ${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
        val ours = root.stackTrace.firstOrNull { it.className.startsWith("com.matchday") }?.let { "\n  ShedTV: ${it.fileName}:${it.lineNumber}" }.orEmpty()
        return (causes.joinToString("\n") { "${it.javaClass.simpleName}: ${it.message.orEmpty().take(200)}" }.replace(Regex("\\S+://\\S+"), "(address)") +
            "\n" + lines.joinToString("\n") + ours).take(1200)
    }
}
