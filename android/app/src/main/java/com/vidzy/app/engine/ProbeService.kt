package com.vidzy.app.engine

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import com.vidzy.app.log.L
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Runs [Canary] in the ":probe" process and sends the numbers back. */
class ProbeService : Service() {
    private val thread = HandlerThread("probe").apply { start() }
    private val handler = Handler(thread.looper) { m ->
        val reply = m.replyTo
        val out = Bundle()
        try {
            val r = Canary.run(this, null)
            out.putLong("load", r.loadMs); out.putLongArray("exec", r.execMs.toLongArray()); out.putDouble("snr", r.snrDb)
        } catch (e: Throwable) {
            out.putString("error", "${e::class.simpleName}: ${e.message}")
        }
        runCatching { reply.send(Message.obtain(null, Probe.MSG_RESULT).apply { data = out }) }
        true
    }
    override fun onBind(intent: Intent): IBinder = Messenger(handler).binder
    override fun onDestroy() { thread.quitSafely(); super.onDestroy() }
}

class ProbeCrashed(msg: String) : Exception(msg)

object Probe {
    const val MSG_RUN = 1
    const val MSG_RESULT = 2
    private const val TIMEOUT_MS = 180_000L

    /** The NPU check in a separate process. Throws [ProbeCrashed] if that process dies. */
    suspend fun canary(ctx: Context): Canary.Result = withTimeout(TIMEOUT_MS) {
        suspendCancellableCoroutine { cont ->
            lateinit var conn: ServiceConnection
            fun done() = runCatching { ctx.unbindService(conn) }
            val replies = Handler(Looper.getMainLooper()) { m ->
                if (m.what == MSG_RESULT && cont.isActive) {
                    val b = m.data
                    done()
                    val err = b.getString("error")
                    if (err != null) cont.resumeWithException(IllegalStateException(err))
                    else cont.resume(Canary.Result(b.getLong("load"), b.getLongArray("exec")!!.toList(), b.getDouble("snr")))
                }
                true
            }
            conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                    binder.linkToDeath({
                        L.e("probe", "the NPU check process died (native crash or killed)")
                        if (cont.isActive) cont.resumeWithException(ProbeCrashed("תהליך בדיקת ה-NPU קרס. האפליקציה עצמה בסדר; הפרטים בקריסות"))
                    }, 0)
                    Messenger(binder).send(Message.obtain(null, MSG_RUN).apply { replyTo = Messenger(replies) })
                }
                override fun onServiceDisconnected(name: ComponentName) {
                    if (cont.isActive) cont.resumeWithException(ProbeCrashed("תהליך בדיקת ה-NPU נסגר באמצע"))
                }
            }
            if (!ctx.bindService(Intent(ctx, ProbeService::class.java), conn, Context.BIND_AUTO_CREATE))
                cont.resumeWithException(IllegalStateException("לא ניתן להפעיל את תהליך הבדיקה"))
            cont.invokeOnCancellation { done() }
        }
    }
}
