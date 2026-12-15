package com.vidzy.app.engine

import ai.onnxruntime.OnnxTensor
import android.content.Context
import com.vidzy.app.log.L
import com.vidzy.app.log.Run
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * The NPU canary (convert/make_canary.py): a small block compiled for SM8750 with the same
 * toolchain as the model packs, shipped in the APK. Running it proves ONNX Runtime + QNN reach
 * the NPU on this phone and that fp16 math is right (compared with the fp32 CPU result).
 */
object Canary {
    private const val NAME = "canary_sm8750_ctx"
    private val SHAPE = longArrayOf(1, 128, 512)
    /** The x86 NPU simulator gave 58.4 dB; below 30 dB something on the phone is wrong. */
    const val MIN_SNR_DB = 30.0

    data class Result(val loadMs: Long, val execMs: List<Long>, val snrDb: Double) {
        val medianMs get() = execMs.sorted()[execMs.size / 2]
        val ok get() = snrDb >= MIN_SNR_DB
    }

    /** The compiled graph must sit next to its .bin in a real folder: copy both out of the APK once. */
    private fun files(ctx: Context): File {
        val dir = File(ctx.noBackupFilesDir, "canary").apply { mkdirs() }
        for (n in listOf("$NAME.onnx", "${NAME}_qnn.bin", "canary_in.f32", "canary_ref.f32")) {
            val f = File(dir, n)
            val size = ctx.assets.openFd("canary/$n").use { it.length }
            if (f.length() != size) ctx.assets.open("canary/$n").use { i -> f.outputStream().use { i.copyTo(it) } }
        }
        return dir
    }

    private fun floats(f: File): FloatArray {
        val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(b.capacity() / 4) { b.getFloat(it * 4) }
    }

    fun run(ctx: Context, run: Run?, repeats: Int = 20): Result {
        val dir = files(ctx)
        val x = floats(File(dir, "canary_in.f32"))
        val ref = floats(File(dir, "canary_ref.f32"))
        val t0 = System.nanoTime()
        val session = run?.stage("טעינת canary ל-NPU") { Npu.env.createSession(File(dir, "$NAME.onnx").absolutePath, Npu.options()) }
            ?: Npu.env.createSession(File(dir, "$NAME.onnx").absolutePath, Npu.options())
        val loadMs = (System.nanoTime() - t0) / 1_000_000
        session.use { s ->
            val times = ArrayList<Long>()
            var got = FloatArray(0)
            val exec = {
                repeat(repeats) {
                    OnnxTensor.createTensor(Npu.env, java.nio.FloatBuffer.wrap(x), SHAPE).use { t ->
                        val a = System.nanoTime()
                        s.run(mapOf("x" to t)).use { r -> got = ((r.get(0) as OnnxTensor).floatBuffer).let { fb -> FloatArray(fb.remaining()).also { fb.get(it) } } }
                        times += (System.nanoTime() - a) / 1_000_000
                    }
                }
            }
            run?.stage("הרצת canary ×$repeats") { exec() } ?: exec()
            val snr = snrDb(ref, got)
            val r = Result(loadMs, times, snr)
            L.i("canary", "load $loadMs ms, median ${r.medianMs} ms, SNR %.1f dB (${if (r.ok) "ok" else "BAD"})".format(snr), run?.id)
            if (!r.ok) L.e("canary", "NPU output differs from the CPU reference (SNR %.1f dB)".format(snr), run = run?.id)
            return r
        }
    }

    fun snrDb(ref: FloatArray, got: FloatArray): Double {
        if (ref.size != got.size) return Double.NEGATIVE_INFINITY
        if (got.any { it.isNaN() || it.isInfinite() }) return Double.NEGATIVE_INFINITY
        var num = 0.0; var den = 0.0
        for (i in ref.indices) { num += ref[i].toDouble() * ref[i]; val d = ref[i].toDouble() - got[i]; den += d * d }
        return if (den == 0.0) 200.0 else 20.0 * log10(sqrt(num) / sqrt(den))
    }
}
