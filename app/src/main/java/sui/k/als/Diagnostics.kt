package sui.k.als

import android.net.LocalSocket
import android.net.LocalSocketAddress
import java.io.File
import java.util.UUID
import org.json.JSONObject

internal class Diagnostics(private val rpc: (JSONObject) -> Any) {
    private val files = File("/data/user/0/sui.k.als/files")
    private val presets = mapOf(
        "boot" to listOf("status", "version", "name", "uuid", "memory-size-summary"),
        "cpu" to listOf("cpus-fast"),
        "network" to listOf("rx-filter"),
        "io" to listOf("blockstats", "iothreads", "pci"),
        "display" to listOf("display-options")
    )

    private fun evidence(run: String): JSONObject {
        val log = RunFiles.all(files).singleOrNull { it.run==run } ?: error("Unknown run")
        val result = JSONObject().put("run", run)
        for (file in log.parts()) {
            if (!file.isFile) continue
            file.useLines { lines ->
                for (line in lines) {
                    if ("INTERNAL_ERROR" in line || ("VCPU" in line && "run error" in line)) {
                        result.put("fault", "vcpu-error").put("evidence", line.take(320))
                    } else if ("Network setup failed" in line || "Disk in use:" in line ||
                        "EADDRINUSE" in line || "ENOENT" in line) {
                        if (!result.has("resourceError") || "/data/" in line) result.put("resourceError", line.take(320))
                    }
                }
            }
        }
        return result
    }

    fun execute(args: Array<String>): JSONObject {
        if (args[1] == "history") return evidence(args[2])
        val preset = args.getOrNull(2) ?: "all"
        val commands = if (preset == "all") presets.values.flatten()
            else requireNotNull(presets[preset]) { "Unknown diagnostic preset" }
        val stats = RunCli(rpc).execute(arrayOf("stats", args[1])) as JSONObject
        val run = stats.getString("run")
        val report = evidence(run).put("worker", stats)
        val values = JSONObject()
        report.put("qmp", values)
        try {
            LocalSocket().use { socket ->
                socket.connect(LocalSocketAddress(files.resolve("$run.qmp").path, LocalSocketAddress.Namespace.FILESYSTEM))
                socket.soTimeout = 3000
                val reader = socket.inputStream.bufferedReader()
                check(JSONObject(reader.readLine()).has("QMP"))
                for (action in listOf("qmp_capabilities") + commands.map { "query-$it" }) {
                    val request = JSONObject().put("execute", action).put("id", action)
                    socket.outputStream.write((request.toString() + "\n").toByteArray())
                    while (true) {
                        val reply = JSONObject(reader.readLine())
                        if (reply.optString("id") != action) continue
                        if (action != "qmp_capabilities") values.put(action, reply.opt("return") ?: reply)
                        break
                    }
                }
            }
        } catch (e: java.io.IOException) {
            report.put("qmpError", e.toString())
        }
        return report
    }
}
