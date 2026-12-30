package sui.k.als

import android.content.Context
import android.content.Intent
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.*
import android.os.Process
import android.system.Os
import java.io.FileDescriptor
import java.io.FileInputStream
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import org.json.JSONObject
import sui.k.als.qemu.vm.*

internal object RootHost {
    const val MANAGER = -1
    const val ACTION = "sui.k.als.ROOT_BIND."
    private const val PACKAGE = "sui.k.als"
    var slot = MANAGER
        private set

    fun requireRoot() {
        check(Os.getuid() == 0 && Os.geteuid() == 0) { "ALS requires real and effective UID 0" }
    }

    // On devices where the app domain cannot connect to a root socket, the su
    // bootstrap repeats discovery as UID 0 before opening a new listener.
    fun bindExisting(ticket: String): Boolean {
        repeat(20) {
            tryBind(ticket)?.let { return it }
            Thread.sleep(100)
        }
        error("Previous ALS manager is still retiring")
    }

    // null means the old manager has reserved an idle exit after an update.
    private fun tryBind(ticket: String): Boolean? = LocalSocket().use { socket ->
        try { socket.connect(LocalSocketAddress(managementSocket)) }
        catch (_: java.io.IOException) { return false }
        check(socket.peerCredentials.uid == 0) { "Unexpected manager UID" }
        socket.soTimeout = 5000
        val req = JSONObject().put("op", "bind-controller").put("ticket", ticket)
        socket.outputStream.write((req.toString() + "\n").toByteArray())
        val reply = JSONObject(socket.inputStream.bufferedReader().readLine())
        if (reply.optBoolean("retiring")) return null
        check(reply.optBoolean("result")) { reply.optString("error") }
        true
    }

    @Suppress("DEPRECATION")
    @JvmStatic fun main(args: Array<String>) {
        requireRoot()
        val uid = args[0].toInt()
        slot = args[1].toInt()
        require(slot in MANAGER..1)
        if (slot == MANAGER && bindExisting(args[2])) return
        Looper.prepareMainLooper()
        val type = Class.forName("android.app.ActivityThread")
        val activityThread = type.getMethod("systemMain").invoke(null)
        val system = type.getMethod("getSystemContext").invoke(activityThread) as Context
        val context = system.createPackageContext(PACKAGE, 0)
        check(context.applicationInfo.uid == uid && context.applicationInfo.sourceDir == System.getenv("CLASSPATH"))
        ALSApplication().attachRoot(context)
        val host = Host(uid, system)
        if (slot == MANAGER) {
            val socket = try { LocalServerSocket(managementSocket) } catch (error: java.io.IOException) {
                if (bindExisting(args[2])) return
                throw error
            }
            host.listen(socket)
            host.offer(args[2])
        } else {
            // Keep the manager pipe even after QEMU replaces descriptors 0, 1 and 2.
            val commands = FileInputStream(Os.dup(FileDescriptor.`in`)).bufferedReader()
            val worker = checkNotNull(host.worker)
            worker.launch(decodeLaunch(JSONObject(commands.readLine())))
            thread(name = "als-worker-control") {
                commands.useLines { lines ->
                    for (line in lines) {
                        if (line == "stop") worker.requestStop() else host.offer(line)
                    }
                }
            }
        }
        Looper.loop()
    }

    private class Host(private val uid: Int, private val system: Context) : RootSession.Stub() {
        private val handler = Handler(Looper.getMainLooper())
        val worker = if (slot == MANAGER) null else QemuService(ALSApplication.instance, uid)
        private val guests = if (worker == null) RootGuests(uid) else null
        @Volatile private var client: RootClient? = null
        private val retire = object : Runnable {
            override fun run() {
                if (client != null) return
                if (guests?.idle() == true) exitProcess(0)
                handler.postDelayed(this, 60000)
            }
        }

        fun offer(ticket: String) {
            val key = UUID.fromString(ticket)
            val extras = Bundle().apply { putBinder("session", this@Host) }
            system.sendBroadcast(Intent(ACTION + key).setPackage(PACKAGE)
                .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY or Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtras(extras))
        }

        @Synchronized override fun attach(callback: RootClient) {
            check(Binder.getCallingUid() == uid)
            callback.asBinder().linkToDeath({ drop(callback) }, 0)
            client = callback
            handler.removeCallbacks(retire)
            handler.post {
                if (client === callback) runCatching { callback.ready(worker?.binder ?: this) }
                    .onFailure { drop(callback) }
            }
        }

        private fun manager(): RootGuests {
            check(Binder.getCallingUid() == uid && client != null)
            return checkNotNull(guests)
        }
        override fun stopManager() {
            val owner = manager()
            owner.drain()
            handler.postDelayed(object : Runnable {
                override fun run() {
                    if (owner.idle()) return UserSwitch.afterCleanup { exitProcess(0) }
                    handler.postDelayed(this, 100)
                }
            }, 100)
        }

        override fun inventory() = manager().inventory()
        override fun launch(slot: Int, ticket: String, launch: String) {
            val owner = manager()
            check(apkAvailable()) { "ALS updated. Shut down remaining guests and restart the manager." }
            owner.launch(slot, ticket, decodeLaunch(JSONObject(launch)))
        }
        override fun reconnect(slot: Int, ticket: String, run: String) = manager().reconnect(slot, ticket, run)
        override fun stopWorker(slot: Int, run: String) = manager().stop(slot, run)
        override fun switchStats(slot: Int): String {
            manager()
            return UserSwitch.snapshot(slot)
        }

        override fun detach(callback: RootClient) {
            check(Binder.getCallingUid() == uid)
            drop(callback)
        }

        @Synchronized private fun drop(callback: RootClient) {
            if (client?.asBinder() != callback.asBinder()) return
            Log.info("Manager", "Client disconnected")
            client = null
            worker?.disconnect()
            if (guests != null) handler.postDelayed(retire, 60000)
        }

        fun listen(server: LocalServerSocket) {
            val pool = Executors.newFixedThreadPool(4)
            handler.postDelayed(retire, 60000)
            thread(name = "als-manager") {
                while (true) {
                    val peer = server.accept()
                    if (peer.peerCredentials.uid !in intArrayOf(0, uid)) {
                        peer.close()
                        continue
                    }
                    pool.execute { runCatching { peer.use { serve(it) } } }
                }
            }
        }

        private fun apkAvailable() = java.io.File(checkNotNull(System.getenv("CLASSPATH"))).isFile

        private fun serve(peer: LocalSocket) {
            var retireAfterReply = false
            peer.soTimeout = 5000
            val reply = runCatching {
                val request = JSONObject(peer.inputStream.bufferedReader().readLine() ?: return)
                if (request.optString("op") == "bind-controller") {
                    val ticket = UUID.fromString(request.getString("ticket")).toString()
                    // Workers inherit this process's CLASSPATH. A removed APK
                    // cannot load RootHost, even when the manager still replies.
                    if (!apkAvailable() && checkNotNull(guests).retireIfIdle()) {
                        retireAfterReply = true
                        return@runCatching JSONObject().put("retiring", true).toString()
                    }
                    offer(ticket)
                    return@runCatching JSONObject().put("result", true).toString()
                }
                val controller = client
                val response = if (controller == null) checkNotNull(guests).offline(request)
                    else JSONObject(controller.execute(request.toString()))
                if (request.optString("op") == "status") {
                    response.optJSONObject("result")?.apply {
                        put("managerPid", Process.myPid())
                        put("managerUid", Os.geteuid())
                        put("managerApkAvailable", apkAvailable())
                    }
                }
                response.toString()
            }.getOrElse { JSONObject().put("error", it.message ?: it.javaClass.simpleName).toString() }
            try {
                peer.outputStream.write((reply + "\n").toByteArray())
            } finally {
                if (retireAfterReply) UserSwitch.afterCleanup { exitProcess(0) }
            }
        }
    }
}
