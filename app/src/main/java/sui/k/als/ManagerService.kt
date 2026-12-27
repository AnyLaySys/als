package sui.k.als

import android.app.*
import android.content.Intent
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.os.Process
import kotlinx.coroutines.*
import org.json.*
import sui.k.als.qemu.gzvm.*
import sui.k.als.qemu.vm.*
import sui.k.als.tty.*
import java.util.UUID

internal const val managementSocket = "sui.k.als.manager.v1"

class ManagerService : Service() {
    companion object {
        @Volatile var running = false
            private set
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var server: LocalServerSocket

    override fun onCreate() {
        super.onCreate()
        running = true
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("manager", "ALS", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        startForeground(1, Notification.Builder(this, "manager").setSmallIcon(R.drawable.preview)
            .setContentTitle("ALS").setContentText("VM manager").setContentIntent(open).setOngoing(true).build())
        server = LocalServerSocket(managementSocket)
        scope.launch {
            while (isActive) {
                val peer = try { server.accept() } catch (_: java.io.IOException) { break }
                launch {
                    runCatching { peer.use { serve(it) } }
                        .onFailure { Log.error("Manager", "Client disconnected", it) }
                }
            }
        }
    }

    override fun onBind(intent: Intent) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

    override fun onDestroy() {
        running = false
        scope.cancel()
        server.close()
        super.onDestroy()
    }

    private suspend fun serve(peer: LocalSocket) {
        if (peer.peerCredentials.uid !in listOf(0, Process.myUid())) return
        peer.soTimeout = 5000
        val result = runCatching {
            val request = JSONObject(peer.inputStream.bufferedReader().readLine())
            JSONObject().put("result", execute(request))
        }.getOrElse { JSONObject().put("error", it.message ?: it.javaClass.simpleName) }
        peer.outputStream.write((result.toString() + "\n").toByteArray())
    }

    private suspend fun execute(request: JSONObject): Any {
        val op = request.getString("op")
        val id = request.optString("id")
        val context = applicationContext
        if(op=="media")return withContext(Dispatchers.Main){
            val kind=request.getString("kind")
            require(kind=="disk" || kind=="iso")
            val current=AppSettings.load(context)
            val paths=(if(kind=="disk") current.mediaDisk else current.mediaIso).toMutableSet()
            if(id=="list")return@withContext JSONArray(paths.sorted())
            val path=request.getString("path")
            require(path.startsWith("/") && '\n' !in path)
            when(id){
                "add"->paths.add(path)
                "remove"->paths.remove(path)
                else->error("Unknown media operation")
            }
            AppSettings.update(context){
                if(kind=="disk") it.copy(mediaDisk=paths) else it.copy(mediaIso=paths)
            }
            path
        }
        if (op == "networks") return withContext(Dispatchers.Main) {
            JSONArray(listOf("nat", "host", "isolated").map { mode ->
                JSONObject().put("mode", mode).put("ports", JSONArray(VMRuntime.workers.map { worker ->
                    val index = VMNetwork.index(worker.slot, mode)
                    val cfg = worker.currentLaunch?.takeIf { worker.busy && it.backend == VMBackend.Gzvm }?.let { parseQemuGzvmConfigJson(it.configuration) }
                    JSONObject().put("device", "tap$index").put("subnet", if (mode == "isolated") JSONObject.NULL else "${VMNetwork.prefixFor(index)}.0/24")
                        .put("profile", if (cfg?.network == true && mode in cfg.networks) worker.currentLaunch?.profileId else JSONObject.NULL)
                }))
            })
        }
        if (op == "list") {
            return JSONArray().apply {
                profiles(context).forEach { (p, c) ->
                    put(JSONObject().put("id", p.id).put("name", c?.name ?: JSONObject.NULL))
                }
            }
        }
        if (op == "status") return withContext(Dispatchers.Main) {
            if (id.isEmpty()) status(VMRuntime.selected).put("instances",
                JSONArray(VMRuntime.workers.filter { it.busy }.map { status(it) }))
            else VMRuntime.find(id)?.let { status(it) } ?: JSONObject().put("id", id).put("state", "Idle")
        }
        val profile = if (op in listOf("create", "import")) GzvmProfile(UUID.randomUUID().toString())
            else GzvmProfile(id).also { require(it.exists(context)) { "Unknown profile" } }
        fun launchConfig(): QemuGzvmConfig {
            val saved = profile.load(context)
            val patch = request.optJSONObject("once") ?: return saved
            val merged = JSONObject(saved.toQemuGzvmJson())
            if(patch.has("cdromFirst") && !patch.has("bootOrder"))merged.remove("bootOrder")
            if(patch.has("bootOrder"))merged.put("bootOrder",JSONArray())
            for (key in patch.keys()) {
                require(merged.has(key) && key !in listOf("name", "schemaVersion") && !patch.isNull(key)) {
                    "Invalid launch option: $key"
                }
                merged.put(key, patch.get(key))
            }
            return parseQemuGzvmConfigJson(merged.toString()).also {
                require(it.cpuCores > 0 && it.memMiB > 0 && it.validPaths()) { "Invalid launch settings" }
            }
        }
        when (op) {
            "create", "import", "update" -> {
                val cfg = parseQemuGzvmConfigJson(request.getString("config"))
                require(cfg.cpuCores > 0 && cfg.memMiB > 0 && cfg.validPaths()) { "Invalid VM settings" }
                withContext(Dispatchers.Main) {
                    check(VMRuntime.find(id)?.busy != true) { "VM active" }
                    profile.save(context, cfg)
                }
                return profile.id
            }
            "delete" -> {
                withContext(Dispatchers.Main) {
                    check(VMRuntime.find(id)?.busy != true) { "VM active" }
                    profile.remove(context)
                }
                return id
            }
            "show", "export" -> return JSONObject(profile.load(context).toQemuGzvmJson())
            "args" -> return JSONArray(launchConfig().toQemuGzvmArgs(withContext(Dispatchers.Main) { VMRuntime.find(id)?.slot ?: 0 }, id).toList())
            "start" -> return withContext(Dispatchers.Main) {
                val config = launchConfig()
                require(config.validPaths() && (config.extraArgs.contains("-kernel") || config.disk && config.diskPaths.any(String::isNotBlank) ||
                    config.cdrom && config.isoPaths.any(String::isNotBlank))) { "No boot media" }
                val launch = config.toVMLaunch().copy(profileId = id)
                val worker = VMRuntime.reserve(launch)
                val console = createQemuTTYInstance(context, TTYSessionStub(), object : TTYViewStub() {})
                worker.prepare(launch, console, !VMRuntime.selected.busy)
                status(worker)
            }
            "attach", "shutdown", "restart", "force-stop" -> return withContext(Dispatchers.Main) {
                val worker = VMRuntime.find(id)?.takeIf { it.busy } ?: error("VM inactive")
                if (request.has("run")) check(request.getString("run") == worker.currentLaunch?.runId) { "Run changed" }
                if (op == "force-stop") worker.stop()
                if (op == "attach") {
                    VMRuntime.select(worker)
                    return@withContext status(worker).put("displayResumed", VMRuntime.displayResumed)
                }
                status(worker)
            }
            else -> error("Unknown operation")
        }
    }

    private fun status(worker: VMInstance) = JSONObject().put("pid", if (worker.busy) worker.pid else 0).put("slot", worker.slot).put("state", worker.state.name)
        .put("id", worker.currentLaunch?.profileId).put("run", worker.currentLaunch?.runId)
        .put("network", worker.currentLaunch?.let { JSONObject(it.configuration).optBoolean("network") })
        .put("failure", worker.failureMessage)
        .put("keyboard", worker.currentLaunch?.let { JSONObject(it.configuration).optBoolean("keyboard") })
}
