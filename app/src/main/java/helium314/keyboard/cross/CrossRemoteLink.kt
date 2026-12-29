// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.content.Context
import android.os.Handler
import android.os.Looper
import helium314.keyboard.latin.utils.prefs
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * The live connection of a remote screen to the PC. Connects (and reconnects) in the background; commands
 * are only sent once the PC has allowed this phone. [onState] and [onCommand] run on the main thread.
 */
class CrossRemoteLink(
    context: Context,
    private val kind: String,
    private val onState: (String, Boolean) -> Unit,
    private val onCommand: (String) -> Unit = {},
    /** Shown on the PC once when this screen connects, if the setting asks for it. */
    private val tool: String? = null
) {
    private var announced = false

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())

    private class Connection(val session: SyncCore.Session) {
        val queue = LinkedBlockingQueue<Pair<Byte, ByteArray>>(1000)
        val frame = AtomicReference<ByteArray?>()
        @Volatile var open = true
    }

    @Volatile private var connection: Connection? = null
    @Volatile private var running = false
    private var worker: Thread? = null

    fun start() {
        if (running) return
        running = true
        worker = Thread { connectLoop() }.apply { start() }
    }

    fun stop() {
        running = false
        connection?.let { it.open = false; it.session.close() }
        connection = null
        worker?.interrupt()
        worker = null
    }

    fun command(text: String) {
        connection?.queue?.offer(COMMAND to text.toByteArray())
    }

    /** A picture for the PC to paste where its cursor is. */
    fun paste(picture: ByteArray): Boolean = connection?.queue?.offer(PASTE to picture) == true

    /** Only the newest camera picture is kept when the network is slower than the camera. */
    fun frame(data: ByteArray) {
        connection?.frame?.set(data)
    }

    fun photo(data: ByteArray): Boolean = connection?.queue?.offer(PHOTO to data) == true

    private fun state(text: String, connected: Boolean = false) = main.post { if (running) onState(text, connected) }

    private fun connectLoop() {
        var restarted = false
        while (running && worker === Thread.currentThread()) {
            try {
                if (!CrossSync.running) {
                    if (!CrossSync.syncOn(app)) state("Turn on Clipboard sync in the Devices tab first")
                    else {
                        state("Starting sync…")
                        if (!restarted) main.post { if (!CrossSync.running) CrossSync.restart(app) }
                        restarted = true
                    }
                    Thread.sleep(1500)
                    continue
                }
                val target = CrossSync.openRemote(app, kind)
                if (target == null) {
                    state("Looking for your PC… open Cross Clipboard on it")
                    Thread.sleep(1500)
                    continue
                }
                if (!serve(target.first, target.second)) return
                if (running) state("Connection lost, reconnecting…")
                Thread.sleep(1500)
            } catch (_: InterruptedException) {
                return
            } catch (e: Exception) {
                state("Could not connect: ${e.message}")
                try { Thread.sleep(2500) } catch (_: InterruptedException) { return }
            }
        }
    }

    /** Runs one session until it ends. False when the PC said no. */
    private fun serve(session: SyncCore.Session, name: String): Boolean {
        val current = Connection(session)
        var writer: Thread? = null
        try {
            state("Connecting to $name…")
            if (!running) return false
            connection = current
            while (running) {
                val record = session.receive()
                if (record.isEmpty() || record[0] != COMMAND) continue
                when (val text = String(record, 1, record.size - 1)) {
                    "wait" -> state("Click Allow on $name")
                    "denied" -> {
                        state("$name did not allow remote control")
                        return false
                    }
                    "ok" -> {
                        current.queue.clear() // nothing pressed while waiting must be replayed
                        writer = Thread { write(current) }.apply { start() }
                        if (!announced && tool != null && app.prefs().getBoolean(PREF_NOTIFY, true))
                            current.queue.offer(COMMAND to "notify $tool".toByteArray())
                        announced = true
                        state("Connected to $name", true)
                    }
                    else -> main.post { if (running) onCommand(text) }
                }
            }
        } catch (_: IOException) {
            if (writer == null) state("$name did not answer. Is it updated to the newest version?")
        } finally {
            current.open = false
            writer?.interrupt()
            session.close()
            if (connection === current) connection = null
        }
        return true
    }

    private fun write(current: Connection) {
        var last = System.currentTimeMillis()
        try {
            while (current.open) {
                val item = current.queue.poll(if (kind == "camera") 8L else 1000L, TimeUnit.MILLISECONDS)
                    ?: current.frame.getAndSet(null)?.let { FRAME to it }
                val now = System.currentTimeMillis()
                if (item != null) current.session.send(item.first, item.second)
                else if (now - last > 8000) current.session.send(PING, ByteArray(0))
                else continue
                last = now
            }
        } catch (_: InterruptedException) {
        } catch (_: IOException) {
            current.session.close() // wakes the reader, which reconnects
        }
    }

    companion object {
        const val PREF_NOTIFY = "cross_remote_notify"
        private const val COMMAND: Byte = 1
        private const val FRAME: Byte = 2
        private const val PHOTO: Byte = 3
        private const val PING: Byte = 4
        private const val PASTE: Byte = 5
    }
}
