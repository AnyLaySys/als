package sui.k.als

import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal class TaskCli(private val rpc: (JSONObject) -> Any) {
    private val dir = File("/data/user/0/sui.k.als/files/tasks").apply { mkdirs() }
    private fun file(id: String) = File(dir, "${UUID.fromString(id)}.json")
    private fun read(file: File): JSONObject {
        val task = JSONObject(file.readText())
        if (task.getString("state") == "running" && !File("/proc/${task.getInt("pid")}").exists()) {
            task.put("state", "interrupted")
        }
        return task
    }
    private fun save(file: File, task: JSONObject) {
        val temp = File(dir, file.name + ".tmp")
        temp.writeText(task.put("updated", System.currentTimeMillis()).toString())
        android.system.Os.rename(temp.path, file.path)
    }
    fun execute(args: Array<String>): Any = when (args[1]) {
        "list" -> JSONArray(dir.listFiles().orEmpty().filter { it.extension == "json" }.map { read(it) })
        "show" -> read(file(args[2]))
        "delete" -> {
            val target = file(args[2])
            check(read(target).getString("state") !in listOf("queued", "running")) { "Task active" }
            target.delete()
        }
        "submit" -> {
            require(args[2] in listOf("disk", "backup", "restore"))
            val id = UUID.randomUUID().toString()
            val target = file(id)
            save(target, JSONObject().put("id", id).put("state", "queued")
                .put("created", System.currentTimeMillis()).put("command", JSONArray(args.drop(2))))
            val dev = File("/dev/null")
            try {
                ProcessBuilder("/system/bin/setsid", "/system/bin/app_process", "/", "sui.k.als.Cli",
                    "tasks", "worker", id).redirectInput(dev).redirectOutput(dev).redirectError(dev).start()
            } catch (e: Exception) {
                target.delete()
                throw e
            }
            id
        }
        "worker" -> {
            val target = file(args[2])
            val task = read(target)
            check(task.getString("state") == "queued")
            task.put("state", "running").put("pid", android.os.Process.myPid())
            save(target, task)
            val cmd = task.getJSONArray("command")
            try {
                val result = DiskCli(rpc) { phase, percent ->
                    task.put("phase", phase).put("percent", percent ?: JSONObject.NULL)
                    save(target, task)
                }.execute(Array(cmd.length()) { cmd.getString(it) })
                task.put("state", "succeeded").put("result", result).put("percent", 100)
            } catch (e: Exception) {
                task.put("state", "failed").put("error", e.message ?: e.toString())
            }
            save(target, task)
            args[2]
        }
        else -> error("Unknown task operation")
    }
}
