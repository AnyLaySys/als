package sui.k.als

import android.app.*
import android.content.Intent
import sui.k.als.qemu.gzvm.prefix
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.*
import sui.k.als.qemu.gzvm.*
import sui.k.als.qemu.vm.*
import sui.k.als.tty.*
import java.util.UUID

internal const val managementSocket = "sui.k.als.manager.v1"

class ManagerService : Service() {
    internal enum class Status {
        Stopped, Starting, Ready, Stopping, Disconnected;
        fun autoStart(paused: Boolean) = this == Stopped && !paused
        fun requestStop() = if (this == Ready) Stopping else this
        fun afterLoss() = if (this == Stopping) Stopping else Disconnected
    }
    companion object {
        private const val STOP = "sui.k.als.STOP"
        private fun prefs(c: android.content.Context) = c.getSharedPreferences("manager", 0)
        // dumpsys must never disclose tickets, su arguments or guest configuration.
        internal fun diagnostics(c: android.content.Context): String {
            val paused = paused(c)
            return "state=${status.value} paused=$paused stage=$stage"
        }
        private var stage = "idle"
        internal fun paused(c: android.content.Context) = prefs(c).getBoolean("paused", false)

        fun autoStart(c: android.content.Context) {
            if (status.value.autoStart(paused(c))) start(c)
        }
        fun start(c: android.content.Context) {
            if (status.value != Status.Stopped && status.value != Status.Disconnected) return
            prefs(c).edit().putBoolean("paused", false).apply()
            c.startForegroundService(Intent(c, ManagerService::class.java))
        }
        fun stop(c: android.content.Context) {
            if (status.value == Status.Ready) c.startService(Intent(c, ManagerService::class.java).setAction(STOP))
        }
        private val serviceStatus = MutableStateFlow(Status.Stopped)
        internal val status = serviceStatus.asStateFlow()
        private val failure = MutableStateFlow<String?>(null)
        internal val lastFailure = failure.asStateFlow()
        private val managerPid = MutableStateFlow(0)
        internal val pid = managerPid.asStateFlow()
        private val host = MutableStateFlow<RootSession?>(null)

        internal suspend fun connectWorker(slot: Int, ticket: String, vm: VMLaunch, reconnect: Boolean) {
            status.first { it != Status.Starting }
            check(status.value == Status.Ready) { "Root manager unavailable" }
            val endpoint = checkNotNull(host.value)
            if (reconnect) endpoint.reconnect(slot, ticket, vm.runId)
            else endpoint.launch(slot, ticket, vm.encode().toString())
        }

        internal fun switchStats(slot: Int) = runCatching {
            host.value?.switchStats(slot)?.takeIf(String::isNotBlank)?.let(::JSONObject)
        }.getOrNull()

        internal fun stopWorker(slot: Int, run: String) {
            val endpoint = host.value ?: return
            kotlin.concurrent.thread {
                runCatching { endpoint.stopWorker(slot, run) }
                    .onFailure { Log.error("Manager", "Stop failed", it) }
            }
        }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var connection: RootConnection? = null

    override fun onCreate() {
        super.onCreate()
        serviceStatus.value = Status.Starting
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("manager", "ALS", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val confirm = PendingIntent.getActivity(this, 1,
            Intent(this, MainActivity::class.java).putExtra("confirmManagerStop", true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        startForeground(1, Notification.Builder(this, "manager").setSmallIcon(R.drawable.preview)
            .setContentTitle("ALS").setContentText(getString(R.string.daemon_manager_title)).setContentIntent(open)
            .addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, R.drawable.lu_server),
                getString(R.string.daemon_stop), confirm).build())
            .setOngoing(true).build())
        scope.launch(Dispatchers.Main.immediate) { VmStatusWindow(applicationContext).monitor() }
    }

    override fun onBind(intent: Intent) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            val manager = host.value ?: run { if (connection == null) stopSelf(); return START_NOT_STICKY }
            if (status.value != Status.Ready) return START_NOT_STICKY
            serviceStatus.value = status.value.requestStop()
            prefs(this).edit().putBoolean("paused", true).apply()
            VMRuntime.workers.filter { it.busy }.forEach { it.stop() }
            scope.launch {
                val result = runCatching {
                    manager.stopManager()
                    withTimeout(30000) {
                        while (manager.asBinder().isBinderAlive) delay(100)
                    }
                }
                withContext(Dispatchers.Main) {
                    if (result.isSuccess) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        Log.error("Manager", "Shutdown not confirmed", result.exceptionOrNull()!!)
                        clearManager(Status.Disconnected)
                    }
                }
            }
            return START_NOT_STICKY
        }
        if (status.value == Status.Stopping) return START_NOT_STICKY
        if (connection == null) {
            failure.value = null
            serviceStatus.value = Status.Starting
            stage = "connecting"
            val link = RootConnection(RootHost.MANAGER, ready = { endpoint, process ->
                val manager = RootSession.Stub.asInterface(endpoint)
                stage = "inventory"
                host.value = manager
                scope.launch {
                    val inventory = runCatching { JSONArray(manager.inventory()) }
                    withContext(Dispatchers.Main) {
                        if (host.value !== manager) return@withContext
                        runCatching { VMRuntime.restore(inventory.getOrThrow()) }.fold({
                            stage = "ready"
                            managerPid.value = process
                            serviceStatus.value = Status.Ready
                        }, {
                            Log.error("Manager", "Cannot recover root sessions", it)
                            clearManager(Status.Disconnected)
                        })
                    }
                }
            }, lost = { reason ->
                if (status.value.afterLoss() == Status.Disconnected) {
                    if (stage == "connecting") stage = connection?.stage ?: "closed"
                    failure.value = reason.removePrefix("java.lang.IllegalStateException: ").take(240)
                    clearManager(Status.Disconnected)
                    if (reason == "Root process exited" || reason == "Client disconnected") Log.info("Manager", reason)
                    else Log.error("Manager", reason)
                }
            }, dispatch = { request ->
                runCatching {
                    val result = runBlocking(Dispatchers.IO) { execute(JSONObject(request)) }
                    JSONObject().put("result", result)
                }.getOrElse { JSONObject().put("error", it.message ?: it.javaClass.simpleName) }.toString()
            })
            connection = link
            link.start()
        }
        return START_NOT_STICKY
    }

    private fun clearManager(state: Status) {
        if (state == Status.Stopped) stage = "idle"
        serviceStatus.value = state
        managerPid.value = 0
        host.value = null
        connection?.close()
        connection = null
        if (state == Status.Disconnected) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        if (status.value != Status.Disconnected) clearManager(Status.Stopped)
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun execute(request: JSONObject): Any {
        val op = request.getString("op")
        val id = request.optString("id")
        val context = applicationContext
        if (op == "media-guards") return withContext(Dispatchers.Main) {
            check(!VMRuntime.busy) { "VM active" }
            val settings = AppSettings.load(context)
            val paths = linkedSetOf<String>()
            val disks = linkedSetOf<String>()
            fun collect(c: QemuEditorState) {
                paths += c.diskPaths + c.isoPaths + c.uefiPath + c.efiVirtioRomPath
                disks += c.diskPaths
            }
            synchronized(profileRevision) {
                profileFiles(context).forEach { p ->
                    val c = p.raw(context)
                    collect(c)
                    paths += c.extraArgs.filter { it.startsWith("/") }
                }
            }
            paths += settings.mediaDisk + settings.mediaIso
            disks += settings.mediaDisk
            JSONObject().put("paths", JSONArray(paths.filter(String::isNotBlank)))
                .put("disks", JSONArray(disks.filter(String::isNotBlank)))
        }
        if (op == "media") {
            val kind = request.getString("kind")
            require(kind == "disk" || kind == "iso")
            if (id == "list") {
                val current = AppSettings.load(context)
                return JSONArray((if (kind == "disk") current.mediaDisk else current.mediaIso).sorted())
            }
            val path = request.getString("path")
            require(path.startsWith("/") && '\n' !in path)
            // execute() already runs on IO. Keep read-modify-write inside the settings lock.
            AppSettings.update(context) { current ->
                val paths = if (kind == "disk") current.mediaDisk else current.mediaIso
                val next = when (id) {
                    "add" -> paths + path
                    "remove" -> paths - path
                    else -> error("Unknown media operation")
                }
                if (kind == "disk") current.copy(mediaDisk = next) else current.copy(mediaIso = next)
            }
            return path
        }
        if (op == "networks") return withContext(Dispatchers.Main) {
            val configs = VMRuntime.workers.associateWith { worker ->
                worker.currentLaunch?.takeIf { worker.busy && it.backend == VMBackend.Gzvm }?.let { parseQemuGzvmConfigJson(it.configuration) }
            }
            JSONArray(listOf("nat", "host", "isolated").map { mode ->
                JSONObject().put("mode", mode).put("ports", JSONArray(VMRuntime.workers.map { worker ->
                    val index = VMNetwork.index(worker.slot, mode)
                    val cfg = configs[worker]
                    val switched = mode == "nat" && cfg?.usesSwitch == true
                    JSONObject().put("device", if (switched) "vm$index" else "tap$index")
                        .put("subnet", if (mode == "isolated" || cfg?.network != true || mode !in cfg.networks) JSONObject.NULL else "${cfg.prefix(mode, index)}.0/24")
                        .put("profile", if (cfg?.network == true && mode in cfg.networks) worker.currentLaunch?.profileId else JSONObject.NULL)
                        .apply {
                            if (switched && request.optBoolean("stats") && worker.state == VMRunState.Running)
                                put("counters", UserSwitch.counters(worker.slot))
                        }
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
                val console = createQemuTTYInstance(context, TTYSessionStub(), TTYViewStub())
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
        .put("uid", if (worker.busy && worker.pid > 0) worker.verifiedUid else JSONObject.NULL)
        .put("id", worker.currentLaunch?.profileId).put("run", worker.currentLaunch?.runId)
        .put("network", worker.currentLaunch?.let { JSONObject(it.configuration).optBoolean("network") })
        .put("failure", worker.failureMessage)
        .put("keyboard", worker.currentLaunch?.let { JSONObject(it.configuration).optBoolean("keyboard") })
}
