package sui.k.als.qemu.vm

import android.app.*
import android.content.*
import android.os.*
import android.system.*
import android.view.*
import sui.k.als.*
import java.io.*

class SecondQemuService : QemuService()

open class QemuService : Service() {
    private val lock = Any()
    private val main = Handler(Looper.getMainLooper())
    private var request: Request? = null
    private var surface: Surface? = null
    private var refreshRate = 0f
    private var callback: QemuCallback? = null
    private var token = 0L
    private var started = false
    private var loaded = false
    private var nativeRunning = false
    private var usbKeyboard = false
    private var nextUsbKey = 0L
    private var stopping = false
    private var finished = false
    private var restartPending = false

    private val binder = object : Qemu.Stub() {
        override fun start(
            token: Long,
            backend: String,
            workDir: String,
            configuration: String,
            consolePid: Int,
            surface: Surface?,
            refreshRate: Float,
            callback: QemuCallback?,
        ) {
            val value = runCatching {
                Request(VMBackend.valueOf(backend), workDir, configuration, consolePid)
            }.getOrElse {
                replyFailure(callback, token, it)
                return
            }
            val accepted = synchronized(lock) {
                if (request != null || finished) {
                    false
                } else {
                    request = value
                    this@QemuService.surface = surface?.takeIf(Surface::isValid)
                    this@QemuService.refreshRate = refreshRate
                    this@QemuService.callback = callback
                    this@QemuService.token = token
                    true
                }
            }
            if (!accepted) {
                replyFailure(
                    callback, token, IllegalStateException("QEMU process is already in use")
                )
                return
            }
            startWhenReady()
        }

        override fun setSurface(token: Long, surface: Surface?, refreshRate: Float) {
            val update = synchronized(lock) {
                if (token != this@QemuService.token || finished) {
                    null
                } else {
                    this@QemuService.surface = surface?.takeIf(Surface::isValid)
                    this@QemuService.refreshRate = refreshRate
                    if (loaded && !stopping) {
                        SurfaceState(this@QemuService.surface, refreshRate)
                    } else {
                        null
                    }
                }
            }
            update?.let { AGL.setSurface(it.surface, it.refreshRate); Log.info("Display","surface=${it.surface != null} refresh=${it.refreshRate}") }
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

        override fun restart(token: Long) {
            if (synchronized(lock) {
                    token == this@QemuService.token && restartPending
                }) {
                end()
            }
        }
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onUnbind(intent: Intent): Boolean {
        if (synchronized(lock) { finished }) {
            end()
        } else {
            stop()
        }
        return false
    }

    override fun onDestroy() {
        stop()
        super.onDestroy()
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
            val initialSurface = synchronized(lock) {
                loaded = true
                if (stopping || finished) null else SurfaceState(surface, refreshRate)
            }
            initialSurface?.let { AGL.setSurface(it.surface, it.refreshRate); Log.info("Display","surface=${it.surface != null} refresh=${it.refreshRate}") }
            if (!stopped()) {
                if (prepared.capture) {
                    audioInput = runCatching {
                        check(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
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
                awaitConsole(value.consolePid)
                val redirectError = VMNative.redirectStdio(value.consolePid)
                check(redirectError == 0) {
                    "QEMU console connection failed: ${Os.strerror(redirectError)}"
                }
                binder = Thread({
                    val deadline = SystemClock.uptimeMillis() + 270
                    while (!Thread.currentThread().isInterrupted && SystemClock.uptimeMillis() < deadline) {
                        VMNative.rebindOutput(value.consolePid)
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
                Log.info("VM","Starting QEMU")
                replyRunning()
                status = VMNative.run(value.workDir, prepared.args, audioInput?.readFd ?: -1)
                if (status == qemuRestartStatus && "-no-reboot" in prepared.args) status = 0
            }
        } catch (value: Throwable) {
            error = value
        } finally {
            synchronized(lock) {
                nativeRunning = false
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
            if (finished || stopping) null else Finish(callback, request, token)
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
            value.request?.let { writeConsole(it, "QEMU exited with status $status") }
        }
        if (restart) {
            synchronized(lock) { restartPending = true }
        }
        runCatching { value.callback?.exited(value.token, status) }
        if (!restart) {
            end()
        }
    }

    private fun finishFailure(error: Throwable) {
        val value = takeFinish() ?: return
        val message = error.message ?: error.javaClass.simpleName
        Log.error("VM", "QEMU launch failed", error)
        value.request?.let { writeConsole(it, "QEMU launch failed: $message") }
        runCatching { value.callback?.failed(value.token, message) }
        end()
    }

    private fun replyFailure(callback: QemuCallback?, token: Long, error: Throwable) {
        runCatching { callback?.failed(token, error.message ?: error.javaClass.simpleName) }
    }

    private fun takeFinish(): Finish? = synchronized(lock) {
        if (finished) {
            null
        } else {
            finished = true
            Finish(callback, request, token)
        }
    }

    private fun end() {
        main.postDelayed({ Process.killProcess(Process.myPid()) }, 100)
    }

    private fun writeConsole(value: Request, message: String) {
        if (value.consolePid <= 0) {
            return
        }
        runCatching {
            FileOutputStream("/proc/${value.consolePid}/fd/0").use {
                it.write("\r\n$message\r\n".toByteArray())
            }
        }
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
        val consolePid: Int,
    )

    private data class SurfaceState(val surface: Surface?, val refreshRate: Float)

    private data class Finish(
        val callback: QemuCallback?,
        val request: Request?,
        val token: Long,
    )
}
