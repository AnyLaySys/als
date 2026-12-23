package sui.k.als.qemu.vm

import android.content.*
import android.os.*
import android.view.*
import androidx.compose.runtime.*
import sui.k.als.*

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

    fun reserve(value: VMLaunch): VMInstance {
        check(workers.none { it.busy && (it.currentLaunch?.profileId == value.profileId ||
            it.currentLaunch?.backend != value.backend || value.backend != VMBackend.Gzvm) }) { "VM active" }
        return workers.firstOrNull { !it.busy && it.currentLaunch?.profileId == value.profileId } ?: workers.firstOrNull { !it.busy } ?: error("Both VM workers in use")
    }

    fun select(worker: VMInstance) {
        if (worker !== selected) selected.detach()
        selected = worker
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
    private var connection: ServiceConnection? = null
    private var qemu: Qemu? = null
    private var bound = false
    private var restarting = false
    private var cleanExit = false
    private var token = 0L
    var clipboard by mutableStateOf<DesktopClipboard?>(null)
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

    private fun begin(value: VMLaunch, preserveSurface: Boolean) {
        keysHidden.value = value.hideKeyboard
        pid = 0
        cleanExit = false
        token++
        RunFiles.forVM(value).start(value)
        reachedRunning = false
        launch = value
        if (!preserveSurface) {
            surface = null
            refreshRate = 0f
        }
        failureMessage = null
        restarting = false
        state = VMRunState.Starting
        val current = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (connection !== this) {
                    return
                }
                qemu = Qemu.Stub.asInterface(binder)
                start(this)
            }

            override fun onServiceDisconnected(name: ComponentName) = lost(this)

            override fun onBindingDied(name: ComponentName) = lost(this)

            override fun onNullBinding(name: ComponentName) = lost(this)
        }
        connection = current
        bound = ALSApplication.instance.bindService(
            Intent(ALSApplication.instance, if (slot == 0) QemuService::class.java else SecondQemuService::class.java),
            current,
            Context.BIND_AUTO_CREATE,
        )
        if (!bound) {
            connection = null
            state = VMRunState.Failed
            failureMessage = "QEMU process could not start"
            RunFiles.forVM(value).finish(failureMessage!!)
        }
    }

    fun attach(value: Surface, refreshRate: Float) = onMain {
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
            release(connection)
            state = VMRunState.Stopped
        } else {
            call { it.stop(token) }
        }
    }

    fun pointer(x: Float, y: Float, buttons: Int) = onMain {
        if (acceptsInput()) {
            call { it.pointer(token, x, y, buttons) }
        }
    }

    fun scroll(x: Float, y: Float) = onMain {
        if (acceptsInput()) {
            call { it.scroll(token, x, y) }
        }
    }

    fun key(scanCode: Int, down: Boolean) = onMain {
        if (acceptsInput()) {
            call { it.key(token, scanCode, down) }
        }
    }

    private fun start(current: ServiceConnection) {
        if (connection !== current) {
            return
        }
        val value = launch ?: return
        call(current) {
            it.start(
                token,
                value.backend.name,
                value.workDir,
                org.json.JSONObject(value.configuration).put("_run", value.runId).put("_profile", value.profileId).toString(),
                value.consolePid,
                surface,
                refreshRate,
                replies,
            )
        }
    }

    private fun call(current: ServiceConnection? = connection, action: (Qemu) -> Unit) {
        val target = qemu ?: return
        runCatching { action(target) }.onFailure {
            current?.let(::lost)
        }
    }

    private fun acceptsInput(): Boolean =
        state == VMRunState.Starting || state == VMRunState.Running

    private fun receiveRunning(value: Long, process: Int) = onMain {
        if (value == token && state == VMRunState.Starting) {
            pid = process
            launch?.let { vm -> runCatching { RunFiles.forVM(vm).update { put("state","running").put("pid",process) } } }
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
            call { it.restart(token) }
            return@onMain
        }
        // QEMU has returned, but Android can still bind to its dying service.
        // Publish Stopped only after onServiceDisconnected.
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

    private fun lost(current: ServiceConnection) = onMain {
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
            begin(value.copy(runId = java.util.UUID.randomUUID().toString()), true)
            return@onMain
        }
        if (value != null && runCatching { org.json.JSONObject(value.configuration).optBoolean("network") }.getOrDefault(false)) {
            VMNetwork(slot).recover()
        }
        restarting = false
        state = if (stopped) VMRunState.Stopped else VMRunState.Failed
        failureMessage = if (stopped) null else "QEMU process exited unexpectedly"
        if (!stopped) {
            Log.error("VM", failureMessage.orEmpty())
        }
    }

    private fun release(current: ServiceConnection?) {
        if (current == null || connection !== current) {
            return
        }
        launch?.let { vm ->
            val files = ALSApplication.instance.filesDir
            clipboard?.close()
            clipboard = null
            files.resolve("${vm.runId}.qmp").delete()
            val result = failureMessage ?: when {
                restarting -> "Restarting"
                cleanExit || state == VMRunState.Stopping -> "Stopped"
                else -> "QEMU process exited unexpectedly"
            }
            runCatching {
                RunFiles.forVM(vm).finish(result)
                if(ALSApplication.instance.getSharedPreferences("journal",0).getBoolean("auto",false))
                    kotlin.concurrent.thread { runCatching { sui.k.als.tool("logs","prune") }.onFailure { Log.error("Manager","Log cleanup failed",it) } }
            }.onFailure { Log.error("VM", "Cannot record run result", it) }
        }
        if (!restarting) console?.session?.finishIfRunning()
        connection = null
        qemu = null
        if (bound) {
            bound = false
            runCatching { ALSApplication.instance.unbindService(current) }
        }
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
            receiveRunning(token, pid)
        }

        override fun exited(token: Long, status: Int) {
            receiveExited(token, status)
        }

        override fun failed(token: Long, error: String) {
            receiveFailed(token, error)
        }
    }
}
