package com.vidzy.app

import com.vidzy.app.engine.Codec
import com.vidzy.app.engine.DType
import com.vidzy.app.engine.Half
import com.vidzy.app.engine.IoSpec
import com.vidzy.app.log.Bench
import com.vidzy.app.log.Redact
import com.vidzy.app.log.RunRec
import com.vidzy.app.log.StageRec
import com.vidzy.app.log.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34])
class CoreTest {
    @Test fun uint16RoundTrip() {
        // QNN encoding: real = (q + offset) * scale, offset negative.
        val spec = IoSpec("x", DType.UINT16, longArrayOf(5), scale = 0.0001, offset = -30000.0)
        val v = floatArrayOf(-3f, -1.2345f, 0f, 0.5f, 3.5f)
        val back = Codec.decode(spec, Codec.encode(spec, v))
        for (i in v.indices) assertTrue("$i: ${v[i]} vs ${back[i]}", abs(v[i] - back[i]) <= 0.0001f)
    }

    @Test fun uint16Clamps() {
        val spec = IoSpec("x", DType.UINT16, longArrayOf(2), scale = 0.001, offset = -100.0)
        val back = Codec.decode(spec, Codec.encode(spec, floatArrayOf(-1000f, 1000f)))
        assertEquals(-0.1f, back[0], 1e-6f)              // q = 0
        assertEquals((65535 - 100) * 0.001f, back[1], 1e-3f) // q = 65535
    }

    @Test fun uint8RoundTrip() {
        val spec = IoSpec("x", DType.UINT8, longArrayOf(3), scale = 0.01, offset = -128.0)
        val back = Codec.decode(spec, Codec.encode(spec, floatArrayOf(-1f, 0f, 1f)))
        assertEquals(-1f, back[0], 0.01f); assertEquals(0f, back[1], 0.01f); assertEquals(1f, back[2], 0.01f)
    }

    @Test fun fp16AndFloat() {
        val v = floatArrayOf(0f, 1f, -2.5f, 65504f, 1e-5f, 3.14159f)
        for (x in v) assertEquals(x, Half.toFloat(Half.fromFloat(x)), abs(x) * 1e-3f + 1e-7f)
        val f16 = IoSpec("h", DType.FLOAT16, longArrayOf(6), null, null)
        val back = Codec.decode(f16, Codec.encode(f16, v))
        for (i in v.indices) assertEquals(v[i], back[i], abs(v[i]) * 1e-3f + 1e-7f)
        val f32 = IoSpec("f", DType.FLOAT32, longArrayOf(6), null, null)
        assertTrue(v.contentEquals(Codec.decode(f32, Codec.encode(f32, v))))
    }

    @Test fun int32() {
        val s = IoSpec("t", DType.INT32, longArrayOf(3), null, null)
        assertTrue(floatArrayOf(49406f, 320f, 49407f).contentEquals(Codec.decode(s, Codec.encode(s, floatArrayOf(49406f, 320f, 49407f)))))
    }

    @Test fun redactsSecrets() {
        val s = Redact.line("GET x Authorization: Bearer abcdefghijklmnop token=12345 hf_ABCDEFGHIJKLMNOPQRSTUVWX ghp_ABCDEFGHIJKLMNOPQRSTUVWX")
        assertFalse(s, s.contains("abcdefghijklmnop")); assertFalse(s.contains("12345"))
        assertFalse(s.contains("hf_ABC")); assertFalse(s.contains("ghp_ABC"))
        assertEquals("plain message 42", Redact.line("plain message 42"))
    }

    @Test fun benchCsvAndMedian() {
        val st = listOf(StageRec("טעינת a, b", 120, true, 100, 200, 5000, 4900, 0), StageRec("MMDiT", 900, true, 200, 900, 4900, 4000, 1))
        val r = RunRec("r1", 0, "benchmark", "neodragon", mapOf("mode" to "neodragon", "cold" to true), Status.OK, 1100, null, null,
            st, 900, 0, 1, 80, 79, false)
        val rows = Bench.csv(listOf(r)).trim().lines()
        assertEquals(3, rows.size)
        assertTrue(rows[1], rows[1].contains("\"טעינת a, b\""))
        assertEquals(rows[0].split(",").size, rows[2].split(",").size)
        assertEquals(3L, Bench.median(listOf(5, 1, 3)))
        assertEquals(2L, Bench.median(listOf(1, 3)))
        assertEquals(0L, Bench.median(emptyList()))
    }

    @Test fun runRecRoundTrip() {
        val r = RunRec("r2", 123, "generate", "neodragon", mapOf("seed" to 42), Status.FAILED, 50, "MMDiT יחידה 3", "oom",
            listOf(StageRec("x", 5, false, 1, 2, 3, 4, 2, "n")), 1500, 1, 3, 60, 58, true)
        assertEquals(r.copy(params = emptyMap()), RunRec.parse(r.json())!!.copy(params = emptyMap()))
        assertEquals(42, (RunRec.parse(r.json())!!.params["seed"] as Number).toInt())
    }
}

class ThermalGuardTest {
    private fun r(c: Float, charging: Boolean = false, head: Float = 0.5f, status: Int = 0) =
        com.vidzy.app.engine.ThermalGuard.Reading(c, charging, head, status)
    private val G = com.vidzy.app.engine.ThermalGuard
    private val RUN = com.vidzy.app.engine.ThermalGuard.Action.RUN
    private val PAUSE = com.vidzy.app.engine.ThermalGuard.Action.PAUSE
    private val STOP = com.vidzy.app.engine.ThermalGuard.Action.STOP

    @Test fun batteryThresholds() {
        assertEquals(RUN, G.decide(r(41.9f), false))
        assertEquals(PAUSE, G.decide(r(42f), false))
        assertEquals(RUN, G.decide(r(39.9f, charging = false), false))
        assertEquals(PAUSE, G.decide(r(40f, charging = true), false))   // stricter while charging
    }

    @Test fun hysteresis() {
        // Paused at 42: 40 is not cool enough to go on, 38.9 is.
        assertEquals(PAUSE, G.decide(r(40f), true))
        assertEquals(PAUSE, G.decide(r(39f), true))
        assertEquals(RUN, G.decide(r(38.9f), true))
        // Headroom: pause at 0.95, resume only below 0.85.
        assertEquals(PAUSE, G.decide(r(30f, head = 0.95f), false))
        assertEquals(PAUSE, G.decide(r(30f, head = 0.9f), true))
        assertEquals(RUN, G.decide(r(30f, head = 0.84f), true))
    }

    @Test fun unknownHeadroomAndStatus() {
        assertEquals(RUN, G.decide(r(30f, head = Float.NaN), false))
        assertEquals(RUN, G.decide(r(30f, head = Float.NaN), true))
        assertEquals(PAUSE, G.decide(r(30f, status = 3), false))
        assertEquals(STOP, G.decide(r(30f, status = 4), false))
        assertEquals(STOP, G.decide(r(30f, status = 4), true))
    }

    @Test fun chargingWarning() {
        assertTrue(G.chargingWarning(38f, true))
        assertFalse(G.chargingWarning(38f, false))
        assertFalse(G.chargingWarning(37f, true))
    }
}
