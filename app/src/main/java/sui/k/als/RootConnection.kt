package sui.k.als

import android.content.*
import android.os.*
import sui.k.als.qemu.vm.VMLaunch
import java.util.UUID
import kotlinx.coroutines.*
import sui.k.als.ui.quote

/** App side. No exported service or persistent root token. All lifecycle changes run on main. */
internal class RootConnection(
    private val slot: Int,
    private val ready: (IBinder, Int) -> Unit,
    private val lost: (String) -> Unit,
    private val vm: VMLaunch? = null,
    private val reconnect: Boolean = false,
    private val dispatch: ((String) -> String)? = null
) : AutoCloseable {
    private val app = ALSApplication.instance
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ticket = UUID.randomUUID().toString()
    @Volatile var stage = "connecting"
        private set
    private var listening = false
    private var session: RootSession? = null
    private var closed = false
    private val timeout = Runnable { fail("Root process did not respond") }
    private val death = IBinder.DeathRecipient { main.post { fail("Root process exited") } }
    @Volatile var pid = 0
        private set

    private val callback = object : RootClient.Stub() {
        override fun ready(endpoint: IBinder) {
            check(Binder.getCallingUid() == 0) { "Root UID required" }
            val sender = Binder.getCallingPid()
            check(sender > 0)
            check(pid == 0)
            pid = sender
            main.post {
                if (closed) return@post
                main.removeCallbacks(timeout)
                Log.info("Manager", "Verified slot=$slot pid=$sender uid=0")
                this@RootConnection.ready(endpoint, sender)
            }
        }

        override fun execute(request: String): String {
            check(slot == RootHost.MANAGER && pid > 0 && Binder.getCallingPid() == pid && Binder.getCallingUid() == 0)
            val token = Binder.clearCallingIdentity()
            return try { checkNotNull(dispatch)(request) } finally { Binder.restoreCallingIdentity(token) }
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (closed || session != null || intent.action != RootHost.ACTION + ticket) return
            val binder = intent.extras?.getBinder("session") ?: return
            stopListening()
            val link = RootSession.Stub.asInterface(binder)
            session = link
            scope.launch {
                runCatching {
                    binder.linkToDeath(death, 0)
                    link.attach(callback)
                }.onFailure { error -> main.post { fail(error.toString()) } }
            }
        }
    }

    fun start() {
        main.postDelayed(timeout, 20000)
        runCatching {
            app.registerReceiver(receiver, IntentFilter(RootHost.ACTION + ticket), Context.RECEIVER_NOT_EXPORTED)
            listening = true
            scope.launch {
                runCatching {
                    if (slot == RootHost.MANAGER) startManager()
                    else withTimeout(16000) { ManagerService.connectWorker(slot, ticket, checkNotNull(vm), reconnect) }
                }.onFailure { error -> main.post { fail(error.toString()) } }
            }
        }.onFailure { fail(it.toString()) }
    }

    private fun startManager() {
        stage = "discovery"
        if (RootHost.bindExisting(ticket)) {
            stage = "rebind"
            return
        }
        stage = "su"
        val info = app.applicationInfo
        // The daemon has its own session and no pipe to the launching Android process.
        val command = "export CLASSPATH=" + quote(info.sourceDir) +
            "; /system/bin/setsid /system/bin/app_process / --nice-name=sui.k.als:manager " +
            RootHost::class.java.name + " " + info.uid + " " + RootHost.MANAGER + " " + quote(ticket) +
            " </dev/null >/dev/null 2>&1 &"
        val process = try {
            ProcessBuilder(AppSettings.load(app).su, "-c", command).redirectErrorStream(true).start()
        } catch (error: java.io.IOException) {
            stage = "su-unavailable"
            android.util.Log.e("ALS.Manager", "Cannot execute su")
            throw IllegalStateException(app.getString(R.string.manager_su_missing), error)
        }
        process.outputStream.close()
        process.inputStream.bufferedReader().useLines { lines ->
            lines.forEach { Log.info("Manager", it.take(512)) }
        }
        val exit = process.waitFor()
        stage = "awaiting-binder"
        if (exit != 0) {
            stage = "su-exit-$exit"
            android.util.Log.e("ALS.Manager", "su exited with code $exit")
            error(app.getString(R.string.manager_su_failed, exit))
        }
    }

    private fun stopListening() {
        if (listening) app.unregisterReceiver(receiver)
        listening = false
    }

    private fun fail(message: String) {
        if (closed) return
        close()
        lost(message)
    }

    override fun close() {
        if (closed) return
        closed = true
        main.removeCallbacks(timeout)
        stopListening()
        scope.cancel()
        session?.let {
            runCatching { it.asBinder().unlinkToDeath(death, 0) }
            runCatching { it.detach(callback) }
        }
        session = null
    }
}
