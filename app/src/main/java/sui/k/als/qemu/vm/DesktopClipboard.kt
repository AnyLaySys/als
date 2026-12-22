package sui.k.als.qemu.vm

import sui.k.als.ui.su
import androidx.compose.runtime.*
import java.io.*
import java.nio.*
import kotlinx.coroutines.*
import sui.k.als.ALSApplication

// SPICE vd_agent.h: client port, UTF-8 clipboard by demand, no primary selection.
internal class DesktopClipboard(run: String) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var relay: Process? = null
    private val path = ALSApplication.instance.filesDir.resolve("$run.clip")
    var ready by mutableStateOf(false)
        private set
    var available by mutableStateOf(false)
        private set
    @Volatile private var offered: ByteArray? = null
    private var receive: ((String?) -> Unit)? = null

    init {
        scope.launch {
            try {
                withTimeout(15000) { while (!path.exists()) delay(150) }
                val socket = ProcessBuilder(su, "-c", "exec /system/bin/nc -q 1 -U ${path.path}").start()
                relay = socket
                ensureActive()
                val input = DataInputStream(socket.inputStream.buffered())
                caps(1)
                while (isActive) {
                    val message = readMessage(input)
                    check(message.int == 1)
                    val type = message.int
                    message.position(20)
                    when (type) {
                        6 -> {
                            val request = message.int
                            ready = message.int and 32 != 0
                            if (request != 0) caps(0)
                        }
                        7 -> {
                            offered = null
                            available = (0 until message.remaining()/4).any { message.int == 1 }
                        }
                        8 -> {
                            val data = offered
                            if (message.int == 1 && data != null) send(4, ints(1) + data)
                            else send(4, ints(0))
                        }
                        9 -> available = false
                        4 -> {
                            val value = if (message.int == 1) Charsets.UTF_8.decode(message).toString().trimEnd('\u0000') else null
                            withContext(Dispatchers.Main) { receive?.invoke(value); receive = null }
                        }
                    }
                }
            } catch (e: Exception) {
                if (isActive) android.util.Log.w("ALSClip", "Desktop channel closed", e)
            } finally {
                ready = false
                available = false
                relay?.destroy()
            }
        }
    }

    fun copy(callback: (String?) -> Unit) {
        if (!available || receive != null) return
        receive = callback
        scope.launch {
            runCatching { send(8, ints(1)) }
            delay(3000)
            withContext(Dispatchers.Main) {
                if (receive === callback) { receive = null; callback(null) }
            }
        }
    }

    fun offer(text: String, done: (Boolean) -> Unit) {
        scope.launch {
            val sent = runCatching {
                offered = text.toByteArray()
                available = false
                send(7, ints(1))
            }.isSuccess
            withContext(Dispatchers.Main) { done(sent) }
        }
    }

    private fun ints(vararg values: Int) = ByteBuffer.allocate(values.size * 4)
        .order(ByteOrder.LITTLE_ENDIAN).apply { values.forEach { putInt(it) } }.array()

    private fun caps(request: Int) = send(6, ints(request, 32))

    @Synchronized private fun send(type: Int, payload: ByteArray) {
        val wire = ints(1, type, 0, 0, payload.size) + payload
        val output = checkNotNull(relay).outputStream
        for (offset in wire.indices step 1024) {
            val size = minOf(1024, wire.size-offset)
            output.write(ints(1, size))
            output.write(wire, offset, size)
        }
        output.flush()
    }

    private fun readMessage(input: DataInputStream): ByteBuffer {
        val bytes = ByteArrayOutputStream()
        var total = 20
        do {
            val port = Integer.reverseBytes(input.readInt())
            val size = Integer.reverseBytes(input.readInt())
            require(size in 1..2048)
            val chunk = ByteArray(size)
            input.readFully(chunk)
            if (port != 1) continue
            bytes.write(chunk)
            if (total == 20 && bytes.size() >= 20) {
                val length = ByteBuffer.wrap(bytes.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).getInt(16)
                require(length in 0..262144)
                total += length
            }
        } while (bytes.size() < total)
        require(bytes.size() == total)
        return ByteBuffer.wrap(bytes.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
    }

    fun close() {
        scope.cancel()
        relay?.destroy()
        path.delete()
    }
}
