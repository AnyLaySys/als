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
        val files=dir.parentFile!!
        val exports=File("/data/local/als/backups/diagnostics")
        if(args[1]=="exports" || args[1]=="remove-export"){
            val saved=exports.listFiles().orEmpty().filter{it.isFile && it.name.matches(Regex("[a-fA-F0-9-]+-(filter|save|export)-[0-9]+[.]log"))}
            if(args[1]=="exports")return JSONArray(saved.sortedByDescending{it.lastModified()}.map{
                JSONObject().put("file",it.name).put("bytes",it.length()).put("time",it.lastModified())
            })
            check(saved.single{it.name==args[2]}.delete())
            return "已删除导出文件"
        }
        if(args[1]=="capture"){
            val id=args[2]
            require(id=="config" || java.util.UUID.fromString(id).toString()==id)
            val next=files.resolve("logs/$id/next")
            check(next.parentFile!!.isDirectory){"请先启动一次虚拟机"}
            if(args.size==3)return if(next.isFile)next.readText() else "off"
            val mode=args[3]
            require(mode in RunFiles.modes)
            if(mode=="off")next.delete() else{
                val tmp=File.createTempFile("capture",".tmp",next.parentFile)
                tmp.writeText(mode)
                tmp.setReadable(true,false)
                android.system.Os.rename(tmp.path,next.path)
            }
            return "下次启动 · "+RunFiles.modes[mode]
        }
        val logs = RunFiles.all(dir.parentFile!!).sortedByDescending { it.started }
        fun delete(log: RunFiles) {
            check(log.run !in busy) { "Run active" }
            check(!log.pin.exists()) { "Unpin first" }
            if (log.legacy) {
                log.parts().forEach { check(it.delete()) }
                dir.resolve("${log.run}.owner").delete()
                log.note.delete()
            } else check(log.base.deleteRecursively())
        }
        if (args[1] == "list") return summaries(logs,busy,args.getOrNull(2))
        if(args[1]=="before"){
            val day=java.time.LocalDate.parse(args[2]).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            val targets=logs.filter{it.started<day && it.run !in busy && !it.pin.exists() && (args.size==3 || it.owner==args[3])}
            targets.forEach(::delete)
            return "已清理 ${targets.size} 条记录"
        }
        if (args[1] == "prune") {
            var bytes = 0L
            val counts = mutableMapOf<String, Int>()
            val removed = JSONArray()
            for (log in logs) {
                val id = log.owner ?: continue
                if (log.pin.exists() || log.run in busy) continue
                val count = counts.getOrDefault(id, 0)
                if (count >= 20 || System.currentTimeMillis() - log.started > 7L * 86400000 ||
                    bytes + log.bytes() > 256L * 1024 * 1024) {
                    delete(log)
                    removed.put(log.run)
                } else {
                    bytes += log.bytes()
                    counts[id] = count + 1
                }
            }
            return removed
        }
        val log = logs.singleOrNull { it.run == args[2] } ?: error("Unknown run")
        when (args[1]) {
            "delete" -> args.drop(2).map{key -> logs.single{it.run==key}}.distinctBy{it.run}.forEach{delete(it)}
            "note" -> log.note.writeText(args[3].take(200))
            "pin" -> log.pin.createNewFile()
            "unpin" -> log.pin.delete()
            "save", "export" -> {
                val output = File(args[3])
                if(output.parent=="/data/local/als/backups/diagnostics") output.parentFile!!.mkdirs()
                val sources=args.drop(4)
                require(sources.all{source->log.channels().any{it.name==source}})
                check(output.createNewFile()) { "Destination exists" }
                android.system.Os.chmod(output.path,384)
                try {
                    output.bufferedWriter().use { out ->
                        for (part in log.parts()) {
                            if(sources.isNotEmpty() && part.name.removeSuffix(".1") !in sources) continue
                            if(!log.legacy) out.appendLine("--- ${part.name} ---")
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
        return log.run
    }

    private val events = listOf("process started", "Preflight started", "Preflight passed",
        "QEMU initialized", "QEMU restarting", "QEMU returned 0", "QEMU process exited unexpectedly",
        "QEMU launch failed", "Stopped", "Restarting")
    fun summaries(logs:List<RunFiles>,busy:Set<String>,owner:String?=null)= JSONArray().apply {
            for (log in logs) {
                val id = log.owner
                if (owner!=null && owner!=id) continue
                val meta=log.metadata()
                put(JSONObject().put("note",log.note.takeIf{it.isFile}?.readText()).put("name",meta.optString("name")).put("state",if(log.run !in busy && meta.optString("state")=="running")"interrupted" else meta.optString("state"))
                    .put("files",JSONArray(log.channels().map { it.name })).put("id", id).put("run", log.run)
                    .put("active", log.run in busy).put("bytes", log.bytes())
                    .put("pinned", log.pin.exists()).put("modifiedMs", log.started))
            }
        }
}
