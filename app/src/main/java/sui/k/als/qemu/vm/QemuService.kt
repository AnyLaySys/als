package sui.k.als.qemu.vm

import android.content.*
import android.os.*
import android.system.*
import android.view.*
import sui.k.als.*
import java.io.*

internal class QemuService(context: Context, private val ownerUid: Int) : ContextWrapper(context) {
    private val lock = Any()
    private val main = Handler(Looper.getMainLooper())
    private var request: Request? = null
    private var pendingSurface: SurfaceState? = null
    private var callback: QemuCallback? = null
    private var token = 0L
    private var started = false
    private var loaded = false
    private var nativeRunning = false
    private var usbKeyboard = false
    private var nextUsbKey = 0L
    private var stopping = false
    private var finished = false
    private lateinit var vm: VMLaunch
    private var consolePid = -1
    private var consoleReady = false
    private var announced = false
    private val journal get() = RunFiles.forVM(vm)

    fun launch(value: VMLaunch) {
        vm = value
        val config = org.json.JSONObject(value.configuration)
            .put("_run", value.runId).put("_profile", value.profileId ?: "local")
        request = Request(value.backend, value.workDir, config.toString())
        startWhenReady()
    }

    fun requestStop() { main.post { stop() } }

    private fun connectTerminal(pid: Int) {
        Thread({
            runCatching {
                awaitConsole(pid)
                synchronized(lock) {
                    if (pid == consolePid && !finished && consoleReady) {
                        val error = VMNative.attachConsole(pid, ownerUid)
                        check(error == 0) { Os.strerror(error) }
                    }
                }
            }.onFailure { Log.error("VM", "Serial attachment failed", it) }
        }, "als-serial-attach").start()
    }

    val binder: Qemu.Stub = object : Qemu.Stub() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            check(Binder.getCallingUid() == ownerUid) { "Unexpected QEMU controller" }
            return super.onTransact(code, data, reply, flags)
        }

        override fun bindConsole(token: Long, run: String, consolePid: Int, surface: Surface?,
                                 refreshRate: Float, callback: QemuCallback) {
            val running = synchronized(lock) {
                if (vm.runId != run || stopping || finished) {
                    surface?.release()
                    callback.failed(token, "VM run changed or stopped")
                    return
                }
                this@QemuService.callback = callback
                this@QemuService.token = token
                this@QemuService.consolePid = consolePid
                replaceSurfaceLocked(surface, refreshRate)
                if (consoleReady) connectTerminal(consolePid)
                if (loaded) publishSurfaceLocked()
                announced
            }
            if (running) replyRunning()
        }

        override fun setSurface(token: Long, surface: Surface?, refreshRate: Float) {
            synchronized(lock) {
                if (callback == null || token != this@QemuService.token || stopping || finished) {
                    surface?.release()
                    return
                }
                replaceSurfaceLocked(surface, refreshRate)
                if (loaded) publishSurfaceLocked()
            }
            startWhenReady()
        }

        override fun pointer(token: Long, x: Float, y: Float, buttons: Int) {
            if (active(token)) {
                VMNative.pointer(x, y, buttons)
            }
        }

        override fun scroll(token: Long, x: Float, y: Float) {
            if (active(token)) {
                VMNative.scroll(x, y)
            }
        }

        override fun key(token: Long, scanCode: Int, down: Boolean) {
            val at = synchronized(lock) {
                if (!active(token)) return
                if (!usbKeyboard) 0L else {
                    // QEMU HID buffers 16 scancodes. Pace bursts at the USB poll interval.
                    val due = maxOf(SystemClock.uptimeMillis(), nextUsbKey)
                    nextUsbKey = due + 10
                    due
                }
            }
            if (at == 0L) VMNative.key(scanCode, down)
            else main.postAtTime({
                if (active(token)) VMNative.key(scanCode, down)
            }, at)
        }

        override fun stop(token: Long) {
            if (token == this@QemuService.token) {
                stop()
            }
        }

    }

    // Losing the Android controller only detaches its display and terminal.
    fun disconnect() = synchronized(lock) {
        callback = null
        consolePid = -1
        if (consoleReady) VMNative.attachConsole(-1, ownerUid)
        if (!finished) {
            replaceSurfaceLocked(null, 0f)
            if (loaded) publishSurfaceLocked()
        }
    }

    // Both workers receive their own parcelled Surface in a separate process.
    private fun replaceSurfaceLocked(surface: Surface?, refreshRate: Float) {
        pendingSurface?.surface?.release()
        val valid = surface?.takeIf { it.isValid }
        if (valid == null) surface?.release()
        pendingSurface = SurfaceState(valid, refreshRate)
    }

    private fun clearSurfaceLocked() {
        pendingSurface?.surface?.release()
        pendingSurface = null
    }

    private fun publishSurfaceLocked() {
        val update = pendingSurface ?: return
        try {
            // agl_set_window takes its own ANativeWindow reference before returning.
            AGL.setSurface(update.surface?.takeIf { it.isValid }, update.refreshRate)
        } finally {
            clearSurfaceLocked()
        }
        Log.info("Display", "surface=${update.surface != null} refresh=${update.refreshRate}")
    }

    private fun startWhenReady() {
        val value = synchronized(lock) {
            request?.takeIf {
                !started && !stopping && !finished
            }?.also { started = true }
        } ?: return
        runCatching { Thread({ run(value) }, "qemu").start() }.onFailure(::finishFailure)
    }

    private fun run(value: Request) {
        var audioInput: VMAudioInput? = null
        var binder: Thread? = null
        var status: Int? = null
        var error: Throwable? = null
        var wakeLock: PowerManager.WakeLock? = null
        var capture:RunCapture?=null
        var dtb: java.io.File? = null
        try {
            val run = java.util.UUID.fromString(org.json.JSONObject(value.configuration).getString("_run"))
            val profile = org.json.JSONObject(value.configuration).optString("_profile","local")
            val journal = RunFiles(AppPaths.vmRunLogDir(profile, run.toString(), this))
            Log.install(this, journal)
            Log.info("VM", "run=$run backend=${value.backend}")
            VMNative.load(value.backend)
            var prepared = value.backend.prepare(value.configuration)
            synchronized(lock) {
                if (!stopping && !finished) {
                    loaded = true
                    publishSurfaceLocked()
                }
            }
            if (!stopped()) {
                if (prepared.capture) {
                    audioInput = runCatching {
                        check(packageManager.checkPermission(android.Manifest.permission.RECORD_AUDIO, packageName) ==
                            android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            "Microphone permission unavailable"
                        }
                        VMAudioInput.open()
                    }.onFailure {
                        Log.error("Audio", "Microphone unavailable, using playback only", it)
                        prepared = value.backend.prepare(value.configuration, allowCapture = false)
                    }.getOrNull()
                }
                if ("-audiodev" in prepared.args) Log.info("Audio","AAudio output requested, capture=${audioInput!=null}")
                val trace = prepared.args.indexOf("-D")
                if (trace>=0 && prepared.args[trace+1].startsWith(cacheDir.path+"/gzvm-trace-"))
                    prepared.args[trace+1]=journal.base.resolve("trace.log").path
                if(value.backend==VMBackend.Gzvm){
                    val recorder=RunCapture(journal)
                    capture=recorder
                    prepared=prepared.copy(args=recorder.configure(prepared.args))
                }
                journal.update { put("args", org.json.JSONArray(prepared.args.toList())) }
                Log.info("VM", "Preflight started")
                prepared.preflight()
                if (value.backend == VMBackend.Gzvm) {
                    dtb = sui.k.als.qemu.gzvm.QemuGzvmPreflight.prepareDtb(prepared.args, cacheDir)
                }
                Log.info("VM", "Preflight passed")
            }
            if (!stopped()) {
                val redirectError = VMNative.redirectStdio(0)
                check(redirectError == 0) {
                    "QEMU console connection failed: ${Os.strerror(redirectError)}"
                }
                synchronized(lock) {
                    consoleReady = true
                    if (consolePid > 0) connectTerminal(consolePid)
                }
                binder = Thread({
                    val deadline = SystemClock.uptimeMillis() + 270
                    while (!Thread.currentThread().isInterrupted && SystemClock.uptimeMillis() < deadline) {
                        VMNative.rebindOutput(0)
                        try {
                            Thread.sleep(3)
                        } catch (_: InterruptedException) {
                            return@Thread
                        }
                    }
                }, "console")
                binder.start()
            }
            if (!stopped()) {
                synchronized(lock) {
                    usbKeyboard = "-usb" in prepared.args
                    nativeRunning = true
                }
                // One lock per worker. Normal exits, restart and JNI errors all pass
                // through finally. Android releases the Binder token on process death.
                wakeLock = runCatching {
                    getSystemService(PowerManager::class.java)
                        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ALS:VirtualMachine")
                        .apply { acquire() }
                }.onFailure { Log.error("VM", "CPU wake lock unavailable", it) }.getOrNull()
                RootHost.requireRoot()
                Log.info("VM", "Starting QEMU pid=${Os.getpid()} uid=${Os.getuid()} euid=${Os.geteuid()}")
                journal.update {
                    put("state", "running").put("pid", Os.getpid()).put("uid", Os.geteuid())
                }
                synchronized(lock) { announced = true }
                replyRunning()
                status = VMNative.run(value.workDir, prepared.args, audioInput?.readFd ?: -1)
                if (status == qemuRestartStatus && "-no-reboot" in prepared.args) status = 0
            }
        } catch (value: Throwable) {
            error = value
        } finally {
            runCatching { wakeLock?.release() }
                .onFailure { Log.error("VM", "Cannot release CPU wake lock", it) }
            synchronized(lock) {
                consoleReady = false
                nativeRunning = false
                loaded = false
                clearSurfaceLocked()
            }
            runCatching { VMNetwork.current.close() }.onFailure { Log.error("Network", "Network cleanup failed", it) }
            binder?.interrupt()
            binder?.join()
            runCatching { VMNative.restoreStdio() }
            runCatching{capture?.close()}.onFailure{ Log.error("VM","Capture failed",it) }
            dtb?.delete()
            audioInput?.close()
        }
        if (stopped()) {
            finishExited(0)
        } else if (error != null) {
            finishFailure(error)
        } else {
            finishExited(checkNotNull(status))
        }
    }

    private fun active(token: Long): Boolean = synchronized(lock) {
        token == this.token && nativeRunning && !stopping && !finished
    }

    private fun stop() {
        val action = synchronized(lock) {
            if (finished || stopping) {
                0
            } else {
                stopping = true
                clearSurfaceLocked()
                if (loaded) AGL.setSurface(null, 0f)
                when {
                    nativeRunning -> 1
                    started -> 2
                    else -> 3
                }
            }
        }
        if (action == 1) {
            VMNative.stop()
        }
        if (action == 3) {
            finishExited(0)
        } else if (action != 0) {
            main.postDelayed({
                if (stopped()) {
                    finishExited(0)
                }
            }, 3000)
        }
    }

    private fun stopped(): Boolean = synchronized(lock) { stopping }

    private fun replyRunning() {
        val value = synchronized(lock) {
            if (finished || stopping) null else Finish(callback, token)
        } ?: return
        runCatching { value.callback?.running(value.token, android.os.Process.myPid()) }
    }

    private fun finishExited(status: Int) {
        val value = takeFinish() ?: return
        val restart = status == qemuRestartStatus
        if (status == 0) {
            Log.info("VM", "QEMU returned 0")
        } else if (restart) {
            Log.info("VM", "QEMU restarting")
        } else {
            Log.info("VM", "QEMU returned $status")
        }
        val result = if (restart) "Restarting" else if (status == 0) "Stopped" else "QEMU exited with status $status"
        runCatching { journal.finish(result) }
        runCatching { value.callback?.exited(value.token, status) }
        end()
    }

    private fun finishFailure(error: Throwable) {
        val value = takeFinish() ?: return
        val message = error.message ?: error.javaClass.simpleName
        Log.error("VM", "QEMU launch failed", error)
        runCatching { journal.finish(message) }
        runCatching { value.callback?.failed(value.token, message) }
        end()
    }

    private fun takeFinish(): Finish? = synchronized(lock) {
        if (finished) {
            null
        } else {
            finished = true
            clearSurfaceLocked()
            Finish(callback, token)
        }
    }

    private fun end() {
        main.postDelayed({ Process.killProcess(Process.myPid()) }, 100)
    }

    private fun awaitConsole(pid: Int) {
        check(pid > 0) { "QEMU console is unavailable" }
        val processName = File("/proc/$pid/comm")
        val deadline = SystemClock.uptimeMillis() + 3000
        while (SystemClock.uptimeMillis() < deadline) {
            if (runCatching { processName.readText().trim() }.getOrNull() == "tail") {
                return
            }
            Thread.sleep(9)
        }
        error("QEMU console did not become ready")
    }

    private data class Request(
        val backend: VMBackend,
        val workDir: String,
        val configuration: String,
    )

    private data class SurfaceState(val surface: Surface?, val refreshRate: Float)

    private data class Finish(
        val callback: QemuCallback?,
        val token: Long,
    )
}
