package com.vidzy.app

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vidzy.app.engine.Canary
import com.vidzy.app.engine.GenRequest
import com.vidzy.app.engine.GenResult
import com.vidzy.app.engine.Neodragon
import com.vidzy.app.engine.Packs
import com.vidzy.app.engine.Quality
import com.vidzy.app.log.L
import com.vidzy.app.log.Mem
import com.vidzy.app.log.RunRec
import com.vidzy.app.log.Runs
import com.vidzy.app.log.Sensors
import com.vidzy.app.log.Status
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

enum class JobKind(val he: String) { GENERATE("יצירת סרטון"), BENCHMARK("מדידת מהירות"), DOWNLOAD("הורדת מודל"), IMPORT("ייבוא מודל") }

/** What the running job is doing now, for the screens and the notification. */
data class JobState(val kind: JobKind, val step: String = "", val fraction: Float = 0f, val detail: String = "",
                    val index: Int = 0, val count: Int = 1, val startedAt: Long = System.currentTimeMillis())

/** What the benchmark measures. */
enum class BenchTarget(val he: String, val detail: String) {
    CANARY("בדיקת NPU", "גרף קטן מקומפל ל-NPU, טעינה ו-20 הרצות"),
    NEODRAGON("Neodragon מלא", "אותו פרומפט ואותו seed בכל ריצה"),
}

/**
 * Runs one long job at a time (generation, benchmark, download, import) in the background,
 * inside a foreground service so Android doesn't stop it halfway. Every job is a tracked run in
 * the reports.
 */
object Jobs {
    const val BENCH_PROMPT = "a red fox running through fresh snow at golden hour"
    const val BENCH_SEED = 42L

    var active by mutableStateOf<JobState?>(null); internal set
    var lastVideo by mutableStateOf<GenResult?>(null); private set
    var lastRun by mutableStateOf<RunRec?>(null); private set
    var message by mutableStateOf<String?>(null)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    @Volatile private var cancelFlag = false
    /** Kept between runs, so a second run finds its graphs already loaded ("warm"). */
    private var engine: Neodragon? = null
    private var enginePack: String? = null

    val busy get() = active != null

    private fun launch(ctx: Context, kind: JobKind, body: suspend () -> Unit) {
        if (busy) { message = "כבר רצה משימה: ${active?.kind?.he}"; return }
        cancelFlag = false
        message = null
        active = JobState(kind)
        WorkService.start(ctx, kind)
        job = scope.launch {
            try { body() }
            catch (e: Throwable) { L.e("job", "${kind.name} failed: ${e.message}", e); message = e.message ?: e.toString() }
            finally { active = null; WorkService.stop(ctx) }
        }
    }

    fun cancel() {
        if (!busy) return
        L.i("job", "cancel requested by user")
        cancelFlag = true
        job?.cancel()
    }

    private fun update(s: JobState) { active = s; WorkService.progress(s) }

    private fun cancelCheck(): () -> Unit = { if (cancelFlag) throw kotlinx.coroutines.CancellationException("בוטל") }

    private fun engineFor(ctx: Context): Neodragon {
        val m = Packs.manifest(ctx, Packs.NEODRAGON) ?: throw IllegalStateException("המודל Neodragon לא מותקן. אפשר להוריד אותו במסך המודלים")
        val key = "${m.id}:${m.version}"
        if (engine == null || enginePack != key) {
            engine?.close()
            engine = Neodragon(ctx, Packs.dir(ctx, m.id), m); enginePack = key
        }
        return engine!!
    }

    /** Frees loaded graphs when the app is idle and Android asks for memory back. */
    fun trim(level: Int) {
        if (busy) return
        engine?.let { L.i("job", "trim memory (level $level): closing loaded graphs"); it.close() }
        engine = null; enginePack = null
    }

    private fun videoFile(ctx: Context, runId: String) = File(ctx.filesDir, "videos/$runId.mp4")

    // ---- generate --------------------------------------------------------------------------

    fun generate(ctx: Context, prompt: String, seed: Long, quality: Quality, image: Bitmap?) = launch(ctx, JobKind.GENERATE) {
        val params = mapOf("prompt" to Prefs.promptForLog(prompt), "seed" to seed, "quality" to quality.name,
            "mode" to if (image != null) "image" else "text")
        val (rec, res) = Runs.track("generate", "neodragon", params) { run ->
            withContext(Dispatchers.Default) {
                val e = engineFor(ctx)
                e.generate(GenRequest(prompt, seed, quality, image), run, videoFile(ctx, run.id), cancelCheck()) { p ->
                    update(JobState(JobKind.GENERATE, p.step, p.fraction, p.detail))
                }
            }
        }
        lastRun = rec
        if (res != null) lastVideo = res
        else message = rec.error ?: rec.status.he
    }

    // ---- benchmark -------------------------------------------------------------------------

    /**
     * Runs [target] [count] times in a row with the same input. The first Neodragon run starts
     * cold (graphs closed first), the rest are warm; heat and battery are recorded per run, so the
     * first and the fifth run can be compared.
     */
    fun benchmark(ctx: Context, target: BenchTarget, count: Int, quality: Quality, cooldownSec: Int) = launch(ctx, JobKind.BENCHMARK) {
        L.i("bench", "start ${target.name} x$count (${quality.name}), thermal ${Sensors.thermalName()}, battery ${Sensors.battery().percent}%")
        if (target == BenchTarget.NEODRAGON) { engine?.close(); engine = null; enginePack = null }
        for (i in 0 until count) {
            coroutineContext.ensureActive()
            if (i > 0 && cooldownSec > 0) {
                update(JobState(JobKind.BENCHMARK, "cooldown", 0f, "הפסקה של $cooldownSec שניות", i, count))
                delay(cooldownSec * 1000L)
            }
            val params = mapOf("mode" to target.name.lowercase(), "series_index" to i + 1, "series_count" to count,
                "cold" to (i == 0), "quality" to quality.name, "seed" to BENCH_SEED, "prompt" to Prefs.promptForLog(BENCH_PROMPT),
                "avail_mb" to Mem.availMb())
            val (rec, res) = Runs.track("benchmark", if (target == BenchTarget.CANARY) "canary" else "neodragon", params) { run ->
                withContext(Dispatchers.Default) {
                    when (target) {
                        BenchTarget.CANARY -> {
                            update(JobState(JobKind.BENCHMARK, "canary", 0.5f, "ריצה ${i + 1} מתוך $count", i, count))
                            val r = Canary.run(ctx, run)
                            if (!r.ok) throw IllegalStateException("תוצאת ה-NPU לא תואמת (SNR %.1f dB)".format(r.snrDb))
                            r
                        }
                        BenchTarget.NEODRAGON -> engineFor(ctx).generate(GenRequest(BENCH_PROMPT, BENCH_SEED, quality, null), run,
                            videoFile(ctx, run.id), cancelCheck()) { p ->
                            update(JobState(JobKind.BENCHMARK, p.step, p.fraction, p.detail, i, count))
                        }.also { lastVideo = it }
                    }
                }
            }
            lastRun = rec
            if (rec.status != Status.OK) { message = rec.error ?: rec.status.he; break }
            if (res == null) break
        }
        L.i("bench", "series done, thermal ${Sensors.thermalName()}, battery ${Sensors.battery().percent}%")
    }

    // ---- packs -----------------------------------------------------------------------------

    fun download(ctx: Context, url: String) = launch(ctx, JobKind.DOWNLOAD) {
        if (url.isBlank()) throw IllegalStateException("צריך כתובת של חבילת המודל")
        engine?.close(); engine = null; enginePack = null
        withContext(Dispatchers.IO) {
            Packs.download(ctx, Packs.NEODRAGON, url, { cancelFlag }) { p ->
                update(JobState(JobKind.DOWNLOAD, p.file, p.done.toFloat() / p.total, "${p.done shr 20} / ${p.total shr 20} MB",
                    p.fileIndex, p.files))
            }
        }
        message = "המודל הותקן"
    }

    fun import(ctx: Context, tree: Uri) = launch(ctx, JobKind.IMPORT) {
        engine?.close(); engine = null; enginePack = null
        withContext(Dispatchers.IO) {
            Packs.importFolder(ctx, Packs.NEODRAGON, tree) { p ->
                update(JobState(JobKind.IMPORT, p.file, p.done.toFloat() / p.total, "${p.done shr 20} / ${p.total shr 20} MB",
                    p.fileIndex, p.files))
            }
        }
        message = "המודל הותקן"
    }
}
