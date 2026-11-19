package com.marin.talkingai.data

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Saves the details of a crash to a file so the next launch can show them
 * (Settings → Problem report), which makes problems on real phones fixable.
 */
object CrashLog {
    private const val FILE = "last_problem.txt"

    @Volatile private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                record(app, "CRASH on thread ${thread.name}", e)
            } catch (_: Throwable) {}
            previous?.uncaughtException(thread, e)
        }
    }

    /** Also used for serious errors that were caught, so they can be reported. */
    fun record(context: Context, title: String, e: Throwable) {
        val sw = StringWriter()
        e.printStackTrace(PrintWriter(sw))
        val text = buildString {
            append(title).append('\n')
            append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ENGLISH).format(Date())).append('\n')
            append("Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}\n\n")
            append(sw.toString().take(6000))
        }
        File(context.filesDir, FILE).writeText(text)
    }

    fun read(context: Context): String? = File(context.filesDir, FILE).takeIf { it.exists() }?.readText()

    fun clear(context: Context) {
        File(context.filesDir, FILE).delete()
    }
}
