package sui.k.als

import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.system.Os
import org.json.JSONObject
import java.io.File
import kotlin.system.exitProcess

object Cli {
    private const val home = AppPaths.DEFAULT_HOME
    @JvmStatic fun main(args: Array<String>) {
        try {
            val op = args.firstOrNull() ?: "help"
            if (op == "help") {
                println("als diagnose ID [all|boot|cpu|network|io|display] | diagnose history RUN")
                println("als capabilities [TEXT ...]")
                println("als tasks submit disk|backup|restore ... | tasks list | tasks show/delete ID")
                println("als stats ID | logs list [ID] | logs save/export RUN FILE [CHANNEL.log] | logs note RUN TEXT | logs pin/unpin RUN | logs delete RUN... | logs prune | logs before YYYY-MM-DD [ID] | logs exports | logs remove-export NAME | logs capture ID [off|boot|network|io|display|cpu|serial|kernel]")
                println("als media list|add|remove disk|iso [PATH]")
                println("als disk graph PATH... | grow SOURCE NEW.qcow2 BYTES | create PATH FORMAT SIZE | info/check/map PATH | branch/clone/flatten SOURCE DEST | convert SOURCE DEST FORMAT")
                println("als backup ID NEW_DIR | restore BACKUP NEW_DIR")
                println("als list|networks|status [ID]|create FILE|import FILE|show ID|export ID|args ID [--once FILE]|update ID FILE|delete ID|start ID [--once FILE]|attach ID|shutdown ID|restart ID [--hard]|force-stop ID")
                return
            }
            if (op == "diagnose") { println(Diagnostics(::rpc).execute(args)); return }
            if (op == "capabilities") {
                java.util.zip.ZipFile(System.getenv("CLASSPATH")).use { apk ->
                    apk.getInputStream(apk.getEntry("assets/als-mapping.tsv")).bufferedReader().useLines { rows ->
                        rows.filter { row -> args.drop(1).all { row.contains(it, true) } }.forEach(::println)
                    }
                }
                return
            }
            if (op == "tasks") { println(TaskCli(::rpc).execute(args)); return }
            if (op == "logs" || op == "stats") {
                println(RunCli(::rpc).execute(args))
                return
            }
            if (op in listOf("disk", "backup", "restore")) {
                println(DiskCli(::rpc).execute(args))
                return
            }
            val req = JSONObject().put("op", op).put("id", args.getOrNull(1))
            if(op=="media"){
                req.put("kind",args[2])
                if(args[1]!="list"){
                    if(args[1]=="add")require(File(args[3]).isFile){"File not found"}
                    req.put("path",args[3])
                }
            }
            if (op in listOf("create", "import", "update")) {
                val file = File(args[if (op == "update") 2 else 1])
                require(file.isFile && file.length() in 1L..65536L) { "Expected a JSON file up to 64 KiB" }
                req.put("config", file.readText())
            }
            if (op in listOf("args", "start") && args.size > 2) {
                require(args.size == 4 && args[2] == "--once") { "Expected --once FILE" }
                val patch = File(args[3])
                require(patch.isFile && patch.length() in 1L..65536L)
                req.put("once", JSONObject(patch.readText()))
            }
            var result = rpc(req)
            when (op) {
                "attach" -> if (!(result as JSONObject).optBoolean("displayResumed")) check(ProcessBuilder("/system/bin/am","start","-n","sui.k.als/.MainActivity",
                    "-a","sui.k.als.ATTACH","--es","destination","Display").start().waitFor() == 0)
                "restart", "shutdown" -> {
                    val run = (result as JSONObject).getString("run")
                    if (op == "restart" && args.getOrNull(2) == "--hard") {
                        rpc(req.put("op", "force-stop").put("run", run))
                    } else {
                        powerDown(run, result.optBoolean("keyboard"))
                    }
                    val deadline = android.os.SystemClock.elapsedRealtime() + 45000
                    while (true) {
                        Thread.sleep(400)
                        val state = rpc(JSONObject().put("op", "status").put("id", args[1])) as JSONObject
                        check(state.optString("run") == run) { "Run changed" }
                        if (state.getString("state") == "Stopped") {
                            result = state
                            break
                        }
                        check(state.getString("state") != "Failed") { state.toString() }
                        check(android.os.SystemClock.elapsedRealtime() < deadline) { "Guest did not power off" }
                    }
                    if (op == "restart") {
                        req.remove("run")
                        result = rpc(req.put("op", "start"))
                    }
                }
            }
            println(result)
        } catch (e: Exception) {
            System.err.println(e.message ?: e.javaClass.simpleName)
            exitProcess(1)
        }
    }

    private fun rpc(req: JSONObject): Any {
        val reply = LocalSocket().use { socket ->
            socket.connect(LocalSocketAddress(managementSocket))
            check(socket.peerCredentials.uid == Os.stat(home).st_uid) { "Unexpected service UID" }
            socket.soTimeout = 10000
            socket.outputStream.write((req.toString() + "\n").toByteArray())
            JSONObject(socket.inputStream.bufferedReader().readLine())
        }
        if (reply.has("error")) error(reply.getString("error"))
        return reply.get("result")
    }

    private fun powerDown(run: String, keyboard: Boolean) = LocalSocket().use { socket ->
        socket.connect(LocalSocketAddress(AppPaths.qmpSocket(run).path, LocalSocketAddress.Namespace.FILESYSTEM))
        socket.soTimeout = 5000
        val reader = socket.inputStream.bufferedReader()
        check(JSONObject(reader.readLine()).has("QMP"))
        val power = if (keyboard) {
            JSONObject("""{"execute":"send-key","arguments":{"keys":[{"type":"qcode","data":"power"}],"hold-time":200}}""")
        } else JSONObject().put("execute", "system_powerdown")
        for (request in listOf(JSONObject().put("execute", "qmp_capabilities"), power)) {
            socket.outputStream.write((request.toString() + "\n").toByteArray())
            while (true) {
                val message = JSONObject(reader.readLine())
                if (message.has("error")) error(message.toString())
                if (message.has("return")) break
            }
        }
    }
}
