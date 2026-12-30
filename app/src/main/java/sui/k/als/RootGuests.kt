package sui.k.als

import java.io.BufferedWriter
import java.util.UUID
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject
import sui.k.als.qemu.gzvm.*
import sui.k.als.qemu.vm.*

/** The root manager owns the process handles, network lifetime and run identities. */
internal class RootGuests(private val uid: Int) {
    private class Guest(val slot: Int, val vm: VMLaunch) {
        val ready = CountDownLatch(1)
        var control: BufferedWriter? = null
        var stopping = false
        var nextTicket: String? = null
        val files = RunFiles.forVM(vm)
    }

    private val active = mutableMapOf<Int, Guest>()
    private val lastExit = mutableMapOf<Int, JSONObject>()

    private var draining = false
    fun drain() {
        val pending = synchronized(this) {
            draining = true
            active.values.toList()
        }
        pending.forEach { guest ->
            synchronized(guest) {
                guest.stopping = true
                runCatching { guest.control?.apply { write("stop\n"); flush() } }
            }
        }
    }

    // Reserve retirement under the same lock as active[slot] insertion.
    // A live guest must remain attachable across an APK replacement.
    @Synchronized fun retireIfIdle(): Boolean {
        if (active.isNotEmpty()) return false
        draining = true
        return true
    }

    @Synchronized fun idle() = active.isEmpty()
    @Synchronized fun inventory() = JSONArray(active.values.map {
        it.vm.encode().put("slot", it.slot)
    }).toString()

    @Synchronized private fun lookup(slot: Int, run: String): Guest =
        checkNotNull(active[slot]?.takeIf { it.vm.runId == run }) { "VM run changed" }

    fun launch(slot: Int, ticket: String, vm: VMLaunch) {
        require(slot in 0..1)
        val directory = ALSApplication.instance.filesDir.path
        require(vm.workDir == directory)
        vm.profileId?.let { GzvmProfile(it) }
        val guest = Guest(slot, vm)
        guest.nextTicket = UUID.fromString(ticket).toString()
        synchronized(this) {
            check(slot !in active && active.values.none { it.vm.profileId == vm.profileId ||
                it.vm.backend != vm.backend || vm.backend != VMBackend.Gzvm }) { "VM already active" }
            lastExit.remove(slot)
            check(!draining)
            active[slot] = guest
        }
        thread(name = "als-slot-$slot") { supervise(guest) }
    }

    fun reconnect(slot: Int, ticket: String, run: String) {
        val guest = lookup(slot, run)
        val key = UUID.fromString(ticket).toString()
        synchronized(guest) {
            val pipe = guest.control
            if (pipe == null || guest.files.metadata().optString("state") == "restart") {
                guest.nextTicket = key
            } else {
                pipe.write("$key\n")
                pipe.flush()
            }
        }
    }

    fun stop(slot: Int, run: String) {
        val guest = lookup(slot, run)
        synchronized(guest) {
            guest.stopping = true
            guest.control?.apply { write("stop\n"); flush() }
        }
    }

    private fun supervise(g: Guest) {
        val vm = g.vm
        var switched = false
        try {
            if (vm.backend == VMBackend.Gzvm) {
                val cfg = parseQemuGzvmConfigJson(vm.configuration)
                if (cfg.usesSwitch) {
                    var error: Throwable? = null
                    UserSwitch.attach(g.slot, cfg, g.files) {
                        error = it.exceptionOrNull()
                        g.ready.countDown()
                    }
                    g.ready.await()
                    error?.let { throw it }
                    switched = true
                }
            }
            while (true) {
                val child = synchronized(g) {
                    if (g.stopping) {
                        g.files.finish("Stopped")
                        return
                    }
                    g.files.update { put("state", "starting"); remove("ended"); remove("result"); remove("pid") }
                    val name = if (g.slot == 0) "qemu" else "qemu2"
                    val libs = ALSApplication.instance.applicationInfo.nativeLibraryDir
                    val process = ProcessBuilder("/system/bin/app_process",
                        "-Djava.library.path=$libs:" + System.getProperty("java.library.path"),
                        "/", "--nice-name=sui.k.als:$name",
                        RootHost::class.java.name, uid.toString(), g.slot.toString())
                        .redirectOutput(ProcessBuilder.Redirect.INHERIT)
                        .redirectError(ProcessBuilder.Redirect.INHERIT).start()
                    try {
                        g.control = process.outputStream.bufferedWriter().apply {
                            write(vm.encode().toString() + "\n")
                            g.nextTicket?.let { write("$it\n") }
                            flush()
                        }
                        g.nextTicket = null
                    } catch (e: Exception) {
                        process.destroyForcibly().waitFor()
                        throw e
                    }
                    process
                }
                child.waitFor()
                synchronized(g) {
                    runCatching { g.control?.close() }
                    g.control = null
                }
                AppPaths.qmpSocket(vm.runId).delete()
                AppPaths.clipSocket(vm.runId).delete()
                when (g.files.metadata().optString("state")) {
                    "restart" -> continue
                    "failed", "stopped" -> return
                    else -> {
                        if (!switched && JSONObject(vm.configuration).optBoolean("network")) VMNetwork(g.slot).recover()
                        error("QEMU process exited unexpectedly")
                    }
                }
            }
        } catch (e: Exception) {
            runCatching { g.files.finish(e.message ?: e.toString()) }
        } finally {
            if (switched) UserSwitch.detach(g.slot)
            val stopped = runCatching { g.files.metadata().optString("state") == "stopped" }.getOrDefault(false)
            synchronized(this) {
                active.remove(g.slot)
                lastExit[g.slot] = JSONObject().put("id", vm.profileId).put("run", vm.runId)
                    .put("state", if (stopped) "Stopped" else "Failed").put("pid", 0).put("slot", g.slot)
            }
        }
    }

    // The local CLI can still inspect and stop a VM with no Android controller.
    @Synchronized fun offline(request: JSONObject): JSONObject {
        val id = request.optString("id")
        val g = active.values.firstOrNull { id.isEmpty() || it.vm.profileId == id }
        fun describe(item: Guest): JSONObject {
            val meta = item.files.metadata()
            return JSONObject().put("slot", item.slot).put("id", item.vm.profileId)
                .put("run", item.vm.runId).put("pid", meta.optInt("pid"))
                .put("uid", meta.opt("uid")).put("keyboard", JSONObject(item.vm.configuration).optBoolean("keyboard"))
                .put("state", meta.optString("state", "starting").replaceFirstChar { it.uppercase() })
        }
        when (request.getString("op")) {
            "status" -> Unit
            "force-stop" -> stop(checkNotNull(g).slot, request.optString("run", g.vm.runId))
            "shutdown", "attach" -> checkNotNull(g)
            else -> error("Open ALS to manage configurations")
        }
        val result = g?.let { describe(it) }
            ?: lastExit.values.firstOrNull { id.isNotEmpty() && it.optString("id") == id }
            ?: JSONObject().put("id", id).put("state", "Idle")
        if (id.isEmpty()) result.put("instances", JSONArray(active.values.map(::describe)))
        return JSONObject().put("result", result)
    }
}
