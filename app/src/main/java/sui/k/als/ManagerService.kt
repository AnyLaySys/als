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
import sui.k.als.ui.HubState
import java.util.UUID

internal const val managementSocket = "sui.k.als.manager.v1"

class ManagerService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var server: LocalServerSocket

    override fun onCreate() {
        super.onCreate()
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
        if (request.has("run")) check(request.getString("run") == VMRuntime.currentLaunch?.runId) { "Run changed" }
        val context = applicationContext
        if (op == "list") {
            return JSONArray().apply {
                profiles(context).forEach { (p, c) ->
                    put(JSONObject().put("id", p.id).put("name", c?.name ?: JSONObject.NULL))
                }
            }
        }
        if (op == "status") return withContext(Dispatchers.Main) { status() }
        val profile = if (op in listOf("create", "import")) GzvmProfile(UUID.randomUUID().toString())
            else GzvmProfile(id).also { require(it.exists(context)) { "Unknown profile" } }
        when (op) {
            "create", "import", "update" -> {
                val cfg = parseQemuGzvmConfigJson(request.getString("config"))
                require(cfg.cpuCores > 0 && cfg.memMiB > 0 && cfg.validPaths()) { "Invalid VM settings" }
                withContext(Dispatchers.Main) {
                    check(!VMRuntime.busy || VMRuntime.currentLaunch?.profileId != id) { "VM active" }
                    profile.save(context, cfg)
                }
                return profile.id
            }
            "delete" -> {
                withContext(Dispatchers.Main) {
                    check(!VMRuntime.busy || VMRuntime.currentLaunch?.profileId != id) { "VM active" }
                    profile.remove(context)
                }
                return id
            }
            "show", "export" -> return JSONObject(profile.load(context).toQemuGzvmJson())
            "args" -> return JSONArray(profile.load(context).toQemuGzvmArgs().toList())
            "start" -> return withContext(Dispatchers.Main) {
                check(!VMRuntime.busy) { "VM active" }
                val config = profile.load(context)
                require(config.validPaths() && (config.disk && config.diskPaths.any(String::isNotBlank) ||
                    config.cdrom && config.isoPaths.any(String::isNotBlank))) { "No boot media" }
                HubState.qemuConsole?.session?.finishIfRunning()
                val console = createQemuTTYInstance(context, TTYSessionStub(), object : TTYViewStub() {})
                HubState.qemuConsole = console
                val launch = config.toVMLaunch().copy(profileId = id, consolePid = console.session.pid)
                HubState.vmLaunch = launch
                VMRuntime.prepare(launch)
                status()
            }
            "attach", "shutdown", "restart", "force-stop" -> return withContext(Dispatchers.Main) {
                check(VMRuntime.busy && VMRuntime.currentLaunch?.profileId == id) { "VM inactive" }
                if (op == "force-stop") VMRuntime.stop()
                status()
            }
            else -> error("Unknown operation")
        }
    }

    private fun status() = JSONObject().put("state", VMRuntime.state.name)
        .put("id", VMRuntime.currentLaunch?.profileId).put("run", VMRuntime.currentLaunch?.runId)
        .put("failure", VMRuntime.failureMessage)
        .put("keyboard", VMRuntime.currentLaunch?.let { JSONObject(it.configuration).optBoolean("keyboard") })
}
