package sui.k.als.qemu.vm

import android.os.*
import android.view.*
import androidx.compose.runtime.*
import sui.k.als.*
import sui.k.als.tty.*
import org.json.JSONArray

enum class VMRunState {
    Idle, Starting, Running, Stopping, Stopped, Failed
}

internal object VMRuntime {
    var displayResumed = false
    val workers = listOf(VMInstance(0), VMInstance(1))
    var selected by mutableStateOf(workers.first())
        private set
    val busy get() = workers.any { it.busy }
    val state get() = selected.state
    val currentLaunch get() = selected.currentLaunch
    fun stop() = selected.stop()
    fun find(id: String) = workers.firstOrNull { it.currentLaunch?.profileId == id }

    fun restore(inventory: JSONArray) {
        val app = ALSApplication.instance
        val preferred = app.getSharedPreferences("view", 0).getString("run", null)
        for (i in 0 until inventory.length()) {
            val row = inventory.getJSONObject(i)
            val worker = workers[row.getInt("slot")]
            if (!worker.busy) worker.adopt(decodeLaunch(row))
        }
        workers.firstOrNull { it.busy && it.currentLaunch?.runId == preferred }
            ?.let(::select) ?: workers.firstOrNull { it.busy }?.let(::select)
    }

    fun reserve(value: VMLaunch): VMInstance {
        check(ManagerService.status.value == ManagerService.Status.Ready) { "Root manager unavailable" }
        check(workers.none { it.busy && (it.currentLaunch?.profileId == value.profileId ||
            it.currentLaunch?.backend != value.backend || value.backend != VMBackend.Gzvm) }) { "VM active" }
        return workers.firstOrNull { !it.busy && it.currentLaunch?.profileId == value.profileId } ?: workers.firstOrNull { !it.busy } ?: error("Both VM workers in use")
    }

    fun select(worker: VMInstance) {
        if (worker !== selected) selected.detach()
        selected = worker
        ALSApplication.instance.getSharedPreferences("view", 0).edit()
            .putString("run", worker.currentLaunch?.runId).apply()
        sui.k.als.ui.HubState.vmLaunch = worker.currentLaunch
        sui.k.als.ui.HubState.qemuConsole = worker.console
    }
}

internal class VMInstance(val slot: Int) {
    var keysHidden = androidx.compose.runtime.mutableStateOf(false)
    var pid = 0
        private set
    var console: sui.k.als.tty.TTYInstance? = null
    private val main = Handler(Looper.getMainLooper())
    private var launch: VMLaunch? = null
    private var surface: Surface? = null
    private var refreshRate = 0f
    private var connection: RootConnection? = null
    private var qemu: Qemu? = null
    var verifiedUid: Int? = null
        private set
    private var restarting = false
    private var cleanExit = false
    private var token = 0L
    var clipboard by mutableStateOf<DesktopClipboard?>(null)
        private set
    var bootDisplay by mutableStateOf<BootDisplay?>(null)
        private set
    var reachedRunning = false
        private set
    var state by mutableStateOf(VMRunState.Idle)
        private set
    var failureMessage by mutableStateOf<String?>(null)
        private set

    internal val busy get() = state in listOf(VMRunState.Starting, VMRunState.Running, VMRunState.Stopping)
    internal val currentLaunch: VMLaunch?
        get() = launch

    internal fun prepare(value: VMLaunch, tty: sui.k.als.tty.TTYInstance, foreground: Boolean = true) = onMain {
        console?.session?.finishIfRunning()
        console = tty
        if (state != VMRunState.Idle && state != VMRunState.Stopped && state != VMRunState.Failed) {
            return@onMain
        }
        begin(value.copy(consolePid = tty.session.pid), false)
        if (foreground) VMRuntime.select(this)
    }

    fun adopt(vm: VMLaunch) {
        check(!busy)
        val tty = createQemuTTYInstance(ALSApplication.instance, TTYSessionStub(), TTYViewStub())
        console = tty
        begin(vm.copy(consolePid = tty.session.pid), false, reconnect = true)
    }

    private fun begin(value: VMLaunch, preserveSurface: Boolean, reconnect: Boolean = false) {
        keysHidden.value = value.hideKeyboard
        pid = 0
        verifiedUid = null
        cleanExit = false
        token++
        if (!reconnect) RunFiles.forVM(value).start(value)
        reachedRunning = false
        launch = value
        bootDisplay = if (!reconnect && value.backend == VMBackend.Gzvm && runCatching {
                val config = org.json.JSONObject(value.configuration)
                config.optBoolean("windowsArm64") && config.optString("displayDevice") == "virtio-gpu-kbase-pci"
            }.getOrDefault(false)) BootDisplay(SystemClock.elapsedRealtime()) else null
        if (!preserveSurface) {
            surface = null
            refreshRate = 0f
        }
        failureMessage = null
        restarting = false
        state = VMRunState.Starting
        val generation = token
        val current = RootConnection(slot, vm = value, reconnect = reconnect, ready = { binder, _ ->
            val link = connection
            if (generation == token && link != null) {
                qemu = Qemu.Stub.asInterface(binder)
                call(link) {
                    it.bindConsole(token, value.runId, value.consolePid, surface?.takeIf { it.isValid }, refreshRate, replies)
                    if (state == VMRunState.Stopping) it.stop(token)
                }
            }
        }, lost = { reason ->
            if (generation == token) connection?.let { link ->
                if (qemu == null) receiveFailed(generation, reason) else lost(link)
            }
        })
        connection = current
        current.start()
    }

    fun attach(value: Surface, refreshRate: Float) = onMain {
        if (!value.isValid || state == VMRunState.Stopping) return@onMain
        surface = value
        this.refreshRate = refreshRate
        call { it.setSurface(token, value, refreshRate) }
    }

    fun detach(refreshRate: Float = 0f, owner: Surface? = null) = onMain {
        if (owner != null && surface !== owner) return@onMain
        surface = null
        this.refreshRate = refreshRate
        call { it.setSurface(token, null, refreshRate) }
    }

    fun stop() = onMain {
        if (state != VMRunState.Starting && state != VMRunState.Running && state != VMRunState.Stopping) {
            return@onMain
        }
        restarting = false
        state = VMRunState.Stopping
        surface = null
        refreshRate = 0f
        if (qemu == null) {
            launch?.let { ManagerService.stopWorker(slot, it.runId) }
        } else {
            call { it.stop(token) }
        }
    }

    fun pointer(x: Float, y: Float, buttons: Int) = onMain {
        if (acceptsInput()) {
            if (buttons != 0) bootDisplay?.stop()
            call { it.pointer(token, x, y, buttons) }
        }
    }

    fun scroll(x: Float, y: Float) = onMain {
        if (acceptsInput()) {
            bootDisplay?.stop()
            call { it.scroll(token, x, y) }
        }
    }

    fun key(scanCode: Int, down: Boolean) = onMain {
        if (acceptsInput()) {
            if (down) bootDisplay?.stop()
            call { it.key(token, scanCode, down) }
        }
    }

    private fun call(current: RootConnection? = connection, action: (Qemu) -> Unit) {
        if (current == null || connection !== current) return
        val target = qemu ?: return
        if (!target.asBinder().isBinderAlive) return lost(current)
        runCatching { action(target) }.onFailure {
            lost(current)
        }
    }

    private fun acceptsInput(): Boolean =
        state == VMRunState.Starting || state == VMRunState.Running

    private fun receiveRunning(value: Long, process: Int, uid: Int) = onMain {
        if (value == token && state == VMRunState.Starting) {
            if (process != connection?.pid) {
                receiveFailed(value, "Unexpected QEMU process")
                return@onMain
            }
            verifiedUid = uid
            pid = process
            launch?.takeIf { it.backend == VMBackend.Gzvm }?.let { clipboard = DesktopClipboard(it.runId) }
            reachedRunning = true
            state = VMRunState.Running
        }
    }

    private fun receiveExited(value: Long, status: Int) = onMain {
        if (value != token) {
            return@onMain
        }
        if (status == qemuRestartStatus) {
            restarting = state != VMRunState.Stopping
            if (restarting) state = VMRunState.Starting
            return@onMain
        }
        // Wait for Binder death so the old worker releases disk locks before reuse.
        cleanExit = true
        failureMessage = if (state == VMRunState.Stopping || status == 0) null else "QEMU exited with status $status"
        state = VMRunState.Stopping
    }

    private fun receiveFailed(value: Long, error: String) = onMain {
        if (value != token) {
            return@onMain
        }
        val stopped = state == VMRunState.Stopping
        failureMessage = if (stopped) null else error
        release(connection)
        state = if (stopped) VMRunState.Stopped else VMRunState.Failed
    }

    private fun lost(current: RootConnection) = onMain {
        if (connection !== current) {
            return@onMain
        }
        val restart = restarting && state != VMRunState.Stopping
        val value = launch
        val stopped = state == VMRunState.Stopping
        release(current)
        if (cleanExit) {
            state = if (failureMessage == null) VMRunState.Stopped else VMRunState.Failed
            return@onMain
        }
        if (restart && value != null) {
            begin(value, true, reconnect = true)
            return@onMain
        }
        restarting = false
        state = if (stopped) VMRunState.Stopped else VMRunState.Failed
        failureMessage = if (stopped) null else "QEMU process exited unexpectedly"
        if (!stopped) {
            Log.error("VM", failureMessage.orEmpty())
        }
    }

    private fun release(current: RootConnection?) {
        if (current == null || connection !== current) {
            return
        }
        clipboard?.close()
        clipboard = null
        if (cleanExit && AppSettings.load().autoPruneLogs) {
            val busy = VMRuntime.workers.filter { it.busy }.mapNotNull { it.currentLaunch?.runId }.toSet()
            kotlin.concurrent.thread {
                runCatching {
                    val profiles = sui.k.als.qemu.gzvm.profileFiles(ALSApplication.instance).map { it.id }.toSet()
                    LogRetention.prune(AppPaths.vmLogsDir(), busy, System.currentTimeMillis(), profiles)
                }
                    .onFailure { Log.error("Manager", "Log cleanup failed", it) }
            }
        }
        if (!restarting) console?.session?.finishIfRunning()
        connection = null
        qemu = null
        current.close()
    }

    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            main.post(action)
        }
    }

    private val replies = object : QemuCallback.Stub() {
        override fun running(token: Long, pid: Int) {
            // QemuCallback is oneway. Binder supplies the UID, but the PID may be zero.
            val uid = Binder.getCallingUid()
            check(uid == 0)
            receiveRunning(token, pid, uid)
        }

        override fun exited(token: Long, status: Int) {
            check(Binder.getCallingUid() == 0)
            receiveExited(token, status)
        }

        override fun failed(token: Long, error: String) {
            check(Binder.getCallingUid() == 0)
            receiveFailed(token, error)
        }
    }
}
