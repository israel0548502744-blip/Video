package com.vidzy.app.log

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import org.json.JSONObject
import java.io.File

/** A crash or unexpected exit, from this app's own handler or from Android's exit records. */
data class CrashRec(val time: Long, val kind: String, val reason: String, val detail: String, val rssMb: Long, val pssMb: Long) {
    fun json(): String = JSONObject().put("t", time).put("kind", kind).put("reason", reason).put("detail", detail)
        .put("rss_mb", rssMb).put("pss_mb", pssMb).toString()
    companion object {
        fun parse(l: String) = runCatching {
            val o = JSONObject(l)
            CrashRec(o.getLong("t"), o.getString("kind"), o.getString("reason"), o.optString("detail"),
                o.optLong("rss_mb", -1), o.optLong("pss_mb", -1))
        }.getOrNull()
    }
}

/**
 * Crashes and unexpected exits.
 *
 * A Kotlin crash is caught by the uncaught-exception handler and written (with its stack trace)
 * before the app closes. A crash inside ONNX Runtime or QNN (native code), a freeze (ANR) or a
 * kill for lack of memory can't be caught that way, so on every launch the app asks Android why
 * its previous process ended (ApplicationExitInfo) and records anything that wasn't a normal exit.
 * Large models tend to be killed for memory without any message, so this matters here.
 */
object Crashes {
    private lateinit var store: File
    private lateinit var ctx: Context
    val tick = mutableIntStateOf(0)

    fun init(app: Context) {
        ctx = app
        store = File(File(app.filesDir, "logs").apply { mkdirs() }, "crashes.jsonl")
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                L.e("crash", "uncaught exception on thread ${thread.name}", e)
                add(CrashRec(System.currentTimeMillis(), "crash", "קריסה בקוטלין (${e::class.simpleName})",
                    "thread ${thread.name}\n" + e.stackTraceToString().take(12000), Mem.rssMb(), -1))
                L.flush()
            }
            previous?.uncaughtException(thread, e)
        }
        readExitInfo()
    }

    /** Reads exits that happened during this session too (the NPU check's process). */
    fun refresh() { runCatching { readExitInfo() }; tick.intValue++ }

    private fun readExitInfo() {
        val am = ctx.getSystemService(ActivityManager::class.java) ?: return
        val prefs = ctx.getSharedPreferences("crashes", Context.MODE_PRIVATE)
        val seen = prefs.getLong("last_exit", 0L)
        val exits = runCatching { am.getHistoricalProcessExitReasons(ctx.packageName, 0, 20) }.getOrDefault(emptyList())
        var newest = seen
        for (x in exits.sortedBy { it.timestamp }) {
            if (x.timestamp <= seen) continue
            newest = maxOf(newest, x.timestamp)
            val (kind, he0) = describe(x) ?: continue
            val he = if (x.processName.endsWith(":probe")) "$he0 (תהליך בדיקת ה-NPU)" else he0
            val trace = when (x.reason) {
                ApplicationExitInfo.REASON_ANR, ApplicationExitInfo.REASON_CRASH_NATIVE ->
                    runCatching { x.traceInputStream?.bufferedReader()?.useLines { it.take(200).joinToString("\n") } }.getOrNull()
                else -> null
            }
            val detail = buildString {
                append("process ${x.processName}, pid ${x.pid}, status ${x.status}, importance ${x.importance}\n")
                x.description?.let { append("description: $it\n") }
                trace?.let { append("\n$it") }
            }
            add(CrashRec(x.timestamp, kind, he, detail, x.rss shr 10, x.pss shr 10))
            L.w("crash", "previous process ended: $kind ($he)", extra = mapOf("pss_mb" to (x.pss shr 10), "rss_mb" to (x.rss shr 10),
                "description" to x.description))
        }
        prefs.edit().putLong("last_exit", newest).apply()
    }

    /** Kind and Hebrew reason for an abnormal exit, or null for an ordinary one (user swipe, normal exit). */
    private fun describe(x: ApplicationExitInfo): Pair<String, String>? = when (x.reason) {
        ApplicationExitInfo.REASON_CRASH -> "crash" to "קריסה בקוטלין"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native" to "קריסה בקוד המקורי (ONNX Runtime / QNN / דרייבר)"
        ApplicationExitInfo.REASON_ANR -> "anr" to "האפליקציה נתקעה (ANR)"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "memory" to "נסגרה בגלל חוסר זיכרון"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "resources" to "נסגרה בגלל שימוש מופרז במשאבים"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "init" to "נכשלה בעלייה"
        ApplicationExitInfo.REASON_SIGNALED -> if (x.status == 9) "killed" to "נסגרה על ידי המערכת (SIGKILL, לרוב זיכרון)" else "signal" to "נעצרה באות ${x.status}"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "dependency" to "רכיב שהיא תלויה בו נסגר"
        ApplicationExitInfo.REASON_FREEZER -> "freezer" to "הוקפאה ונסגרה ברקע"
        else -> null
    }

    private fun add(c: CrashRec) {
        synchronized(this) { store.appendText(c.json() + "\n") }
        tick.intValue++
    }

    fun all(): List<CrashRec> = if (!::store.isInitialized || !store.exists()) emptyList()
        else synchronized(this) { store.readLines() }.mapNotNull { CrashRec.parse(it) }.sortedByDescending { it.time }

    fun clear() { synchronized(this) { store.delete() }; tick.intValue++ }

    fun file(): File = store
}
