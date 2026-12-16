package com.vidzy.app.engine

import android.content.Context
import com.vidzy.app.log.L
import java.io.File
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.io.Serializable
import java.util.Random

/**
 * The state of a generation after its last finished MMDiT unit. Written after every unit; if
 * Android kills the app (or the phone stays too hot), the next start can continue from here
 * instead of from the beginning. Kept in the app's private storage only.
 */
class Checkpoint(
    val runId: String,
    val prompt: String,
    val seed: Long,
    val quality: String,
    val nextUnit: Int,
    val numUnits: Int,
    val pooled: FloatArray,
    val context: FloatArray,
    val t5mask: FloatArray,
    val history: List<Lat>,
    val noise: Lat,
    val rng: Random,
    val time: Long = System.currentTimeMillis(),
) : Serializable {
    class Lat(val c: Int, val t: Int, val h: Int, val w: Int, val d: FloatArray) : Serializable {
        fun latent() = Latent(c, t, h, w, d.copyOf())
        companion object { fun of(l: Latent) = Lat(l.c, l.t, l.h, l.w, l.d.copyOf()) }
    }

    companion object {
        private const val serialVersionUID = 1L
        private fun file(ctx: Context) = File(ctx.filesDir, "resume/neodragon.bin")

        fun save(ctx: Context, cp: Checkpoint) {
            val f = file(ctx); f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            ObjectOutputStream(tmp.outputStream().buffered()).use { it.writeObject(cp) }
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }

        fun load(ctx: Context): Checkpoint? {
            val f = file(ctx)
            if (!f.exists()) return null
            return runCatching { ObjectInputStream(f.inputStream().buffered()).use { it.readObject() as Checkpoint } }
                .onFailure { L.w("resume", "unreadable checkpoint dropped: ${it.message}"); f.delete() }.getOrNull()
        }

        fun clear(ctx: Context) { file(ctx).delete() }
    }
}
