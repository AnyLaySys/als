package sui.k.als

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

internal class RunCli(private val rpc: (JSONObject) -> Any) {
    private val dir = File("/data/user/0/sui.k.als/files/runs")

    private fun status(id: String? = null) =
        rpc(JSONObject().put("op", "status").put("id", id)) as JSONObject

    private fun stats(id: String): JSONObject {
        val s = status(id)
        val pid = s.optInt("pid")
        check(pid > 0 && s.getString("state") == "Running") { "VM inactive" }
        val proc = File("/proc/$pid")
        val fields = proc.resolve("stat").readText().substringAfterLast(") ").split(' ')
        s.put("timestampMs", System.currentTimeMillis())
            .put("cpuTicks", fields[11].toLong() + fields[12].toLong())
            .put("ticksPerSecond", android.system.Os.sysconf(android.system.OsConstants._SC_CLK_TCK))
            .put("rssPages", fields[21].toLong())
            .put("pageBytes", android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE))
        if (s.optBoolean("network")) {
            val ports = JSONArray()
            val modes = rpc(JSONObject().put("op", "networks")) as JSONArray
            for (i in 0 until modes.length()) {
                val mode = modes.getJSONObject(i)
                val port = mode.getJSONArray("ports").getJSONObject(s.getInt("slot"))
                if (port.optString("profile") != id) continue
                val tap = port.getString("device")
                val counters = File("/sys/class/net/$tap/statistics")
                val data = JSONObject().put("tap", tap).put("mode", mode.getString("mode"))
                for (field in listOf("rx_bytes", "tx_bytes", "rx_packets", "tx_packets")) {
                    val value = counters.resolve(field).readText().trim().toLong()
                    data.put(field, value)
                    if (ports.length() == 0) s.put("tap", tap).put(field, value)
                }
                ports.put(data)
            }
            s.put("ports", ports)
        }
        check(status(id).optInt("pid") == pid) { "Worker changed" }
        return s
    }

    fun execute(args: Array<String>): Any {
        if (args[0] == "stats") return stats(args[1])
        val active = status().getJSONArray("instances")
        val busy = (0 until active.length()).map { active.getJSONObject(it).getString("run") }.toSet()
        val logs = dir.listFiles().orEmpty().filter { it.extension == "log" }.sortedByDescending { it.lastModified() }
        fun File.side(ext: String) = dir.resolve("$nameWithoutExtension.$ext")
        fun File.previous() = dir.resolve("$name.1")
        fun File.bytes() = length() + previous().length()
        fun owner(log: File) = log.side("owner").takeIf { it.isFile }?.readText()
        fun delete(log: File) {
            check(log.nameWithoutExtension !in busy) { "Run active" }
            check(!log.side("pin").exists()) { "Unpin first" }
            if (log.previous().exists()) check(log.previous().delete())
            check(log.delete())
            log.side("owner").delete()
        }
        if (args[1] == "list") return JSONArray().apply {
            for (log in logs) {
                val id = owner(log)
                if (args.size > 2 && args[2] != id) continue
                put(JSONObject().put("id", id).put("run", log.nameWithoutExtension)
                    .put("active", log.nameWithoutExtension in busy).put("bytes", log.bytes())
                    .put("pinned", log.side("pin").exists()).put("modifiedMs", log.lastModified()))
            }
        }
        if (args[1] == "prune") {
            var bytes = 0L
            val counts = mutableMapOf<String, Int>()
            val removed = JSONArray()
            for (log in logs) {
                val id = owner(log) ?: continue
                if (log.side("pin").exists() || log.nameWithoutExtension in busy) continue
                val count = counts.getOrDefault(id, 0)
                if (count >= 20 || System.currentTimeMillis() - log.lastModified() > 7L * 86400000 ||
                    bytes + log.bytes() > 256L * 1024 * 1024) {
                    delete(log)
                    removed.put(log.nameWithoutExtension)
                } else {
                    bytes += log.bytes()
                    counts[id] = count + 1
                }
            }
            return removed
        }
        val log = logs.singleOrNull { it.nameWithoutExtension == args[2] } ?: error("Unknown run")
        when (args[1]) {
            "delete" -> delete(log)
            "pin" -> log.side("pin").createNewFile()
            "unpin" -> log.side("pin").delete()
            "save", "export" -> {
                val output = File(args[3])
                check(output.createNewFile()) { "Destination exists" }
                try {
                    output.bufferedWriter().use { out ->
                        for (part in listOf(log.previous(), log)) {
                            if (!part.isFile) continue
                            part.forEachLine { line ->
                                if (args[1] == "save") out.appendLine(line)
                                else {
                                    // Only export predefined events. Free-form errors may contain private data.
                                    val event = events.firstOrNull { line.endsWith(it) || line.contains("I/VM: $it") }
                                    if (event != null) out.appendLine(event)
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    output.delete()
                    throw e
                }
                return output.path
            }
            else -> error("Unknown log operation")
        }
        return log.nameWithoutExtension
    }

    private val events = listOf("process started", "Preflight started", "Preflight passed",
        "QEMU initialized", "QEMU restarting", "QEMU returned 0", "QEMU process exited unexpectedly",
        "QEMU launch failed", "Stopped", "Restarting")
}
