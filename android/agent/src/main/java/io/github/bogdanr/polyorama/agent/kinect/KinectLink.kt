package io.github.bogdanr.polyorama.agent.kinect

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import android.util.Log
import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import kotlin.concurrent.thread

/**
 * Main-process side of the `:kinect` process (plan kinect-interactive 2.3/2.4): keeps [KinectService]
 * bound (Android restarts it after a crash), sends requests over the local socket and runs the live
 * body feed for effects ([body], [listen]).
 */
class KinectLink(private val ctx: Context) {
    companion object { private const val TAG = "polyorama-kinect" }

    class Resp(val code: Int, val type: String, val body: ByteArray) {
        val ok get() = code in 200..299
        val text get() = String(body, Charsets.UTF_8)
    }

    @Volatile var bound = false; private set
    @Volatile var connectedAt = 0L; private set

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            bound = true; connectedAt = SystemClock.elapsedRealtime()
            Log.i(TAG, "kinect process connected")
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            bound = false
            Log.w(TAG, "kinect process gone; Android restarts it")
        }
    }

    fun bind() {
        ctx.bindService(Intent(ctx, KinectService::class.java), conn, Context.BIND_AUTO_CREATE)
    }

    fun unbind() { runCatching { ctx.unbindService(conn) }; bound = false; feedRunning = false }

    private fun open(timeoutMs: Int): LocalSocket {
        val s = LocalSocket()
        s.connect(LocalSocketAddress(KinectService.socketName(Process.myUid()), LocalSocketAddress.Namespace.ABSTRACT))
        s.soTimeout = timeoutMs
        return s
    }

    private fun readLine(i: InputStream): String {
        val sb = StringBuilder()
        while (true) {
            val b = i.read()
            if (b < 0) throw EOFException("closed")
            if (b == '\n'.code) return sb.toString()
            sb.append(b.toChar())
            if (sb.length > 512) throw EOFException("bad header")
        }
    }

    /** One request; [path] like "/state" or "/frame.jpg?kind=ir". Code -1 = process not reachable. */
    fun call(method: String, path: String, timeoutMs: Int = 3000): Resp = try {
        open(timeoutMs).use { s ->
            s.outputStream.write("$method $path\n".toByteArray())
            s.outputStream.flush()
            val i = s.inputStream
            val h = readLine(i).split(' ')
            val n = h[2].toInt()
            val body = ByteArray(n)
            DataInputStream(i).readFully(body)
            Resp(h[0].toInt(), h[1].replace('_', ' '), body)
        }
    } catch (e: Exception) {
        Resp(-1, "text/plain", "kinect process not reachable (${e.javaClass.simpleName}: ${e.message})".toByteArray())
    }

    // ---- live body feed ---------------------------------------------------------------------

    @Volatile var body: BodyFrame? = null; private set
    @Volatile var bodyAt = 0L; private set
    @Volatile private var feedRunning = false
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<(BodyFrame) -> Unit>()

    /** Feed rate over the last few seconds (Hz), for the state and latency checks. */
    @Volatile var feedHz = 0.0; private set

    /**
     * Adds a live consumer. While at least one is registered the feed runs (and the Kinect process
     * keeps the body pipeline at 30 Hz while the unit is awake); [unlisten] the last one to stop it.
     */
    fun listen(l: (BodyFrame) -> Unit) {
        listeners.add(l)
        if (!feedRunning) {
            feedRunning = true
            thread(name = "kinect-feed", isDaemon = true) { feed() }
        }
    }

    fun unlisten(l: (BodyFrame) -> Unit) {
        listeners.remove(l)
        if (listeners.isEmpty()) feedRunning = false
    }

    private fun feed() {
        val buf = ByteArray(4096)
        while (feedRunning) {
            try {
                open(1500).use { s ->
                    s.outputStream.write("STREAM /body\n".toByteArray())
                    s.outputStream.flush()
                    val i = DataInputStream(s.inputStream)
                    var n0 = 0
                    var t0 = SystemClock.elapsedRealtime()
                    while (feedRunning) {
                        val n = try {
                            i.readUnsignedByte() or (i.readUnsignedByte() shl 8) or (i.readUnsignedByte() shl 16) or (i.readUnsignedByte() shl 24)
                        } catch (e: java.net.SocketTimeoutException) {
                            if (SystemClock.elapsedRealtime() - bodyAt > 1000) body = null
                            continue
                        }
                        if (n <= 0 || n > buf.size) throw EOFException("bad record length $n")
                        i.readFully(buf, 0, n)
                        val f = BodyFrame.decode(buf, n) ?: continue
                        body = f
                        bodyAt = SystemClock.elapsedRealtime()
                        n0++
                        if (bodyAt - t0 >= 3000) { feedHz = n0 * 1000.0 / (bodyAt - t0); n0 = 0; t0 = bodyAt }
                        for (l in listeners) l(f)
                    }
                }
            } catch (e: Exception) {
                body = null
                feedHz = 0.0
                if (feedRunning) SystemClock.sleep(1000)
            }
        }
        body = null
        feedHz = 0.0
    }
}
