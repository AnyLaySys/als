package sui.k.als.qemu.vm

import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import org.json.JSONArray
import org.json.JSONObject
import sui.k.als.*
import sui.k.als.qemu.gzvm.NetworkUplink
import sui.k.als.qemu.gzvm.QemuGzvmConfig
import java.io.File
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Root manager owns one root switch per network, shared by both VM slots. */
internal object UserSwitch {
    private val executor = Executors.newSingleThreadExecutor()
    private val slots = ConcurrentHashMap<Int, Session>()

    fun socket(prefix: String, slot: Int) = File(AppPaths.socketsDir(), "sw-$prefix-$slot")

    private data class Spec(val id: String, val prefix: String, val start: Int, val end: Int,
                            val mtu: Int, val dns: List<String>, val ports: Map<Int, Int>, val uplink: NetworkUplink)

    private class Session(val spec: Spec, val owner: Int) {
        val paths = List(2) { socket(spec.prefix, it) }
        lateinit var process: Process
        @Volatile var stats = JSONObject()
        @Volatile var stopping = false
        @Volatile private var started = false

        private val cm = ALSApplication.instance.getSystemService(ConnectivityManager::class.java)
        @Volatile var egress: HostNetworkInfo.ResolvedEgress? = null
            private set
        private var callback: ConnectivityManager.NetworkCallback? = null

        // 0 leaves Android's default route intact. Explicit choices fail closed.
        private fun handle() = if (spec.uplink == NetworkUplink.AUTO) 0L else egress?.handle ?: -1L

        private fun resolve() = runCatching { HostNetworkInfo.resolve(cm, spec.uplink).first }
            .onFailure { fault("Uplink lookup failed: ${it.javaClass.simpleName}") }.getOrNull()

        private fun reportRoute() {
            val route = if (spec.uplink == NetworkUplink.AUTO) "system" else egress?.device ?: "offline"
            journals.values.forEach { Log.switchEvent(it, "Uplink ${spec.uplink} via $route handle=${handle()}") }
        }

        private fun watchUplink() {
            if (spec.uplink == NetworkUplink.AUTO) return
            val observer = object : ConnectivityManager.NetworkCallback() {
                // Serialize updates with attach/detach and never block the Binder thread.
                fun refresh() {
                    executor.execute {
                        if (stopping || !process.isAlive) return@execute
                        val next = resolve()
                        if (next?.handle == egress?.handle) return@execute
                        egress = next
                        try {
                            process.outputStream.apply { write("${handle()}\n".toByteArray()); flush() }
                            reportRoute()
                        } catch (e: Exception) {
                            fault("Uplink update failed: ${e.javaClass.simpleName}")
                            process.destroy()
                        }
                    }
                }
                override fun onAvailable(network: Network) = refresh()
                override fun onLost(network: Network) = refresh()
                override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) = refresh()
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = refresh()
            }
            val request = NetworkRequest.Builder().removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
            cm.registerNetworkCallback(request, observer)
            callback = observer
            observer.refresh()
        }

        private val journals = ConcurrentHashMap<Int, RunFiles>()
        private val drops = mutableMapOf<Int, Long>()

        fun join(slot: Int, files: RunFiles) {
            journals[slot] = files
            val dns = if (spec.dns.isEmpty()) "Android" else "custom"
            Log.switchEvent(files, "vm$slot gVisor uid=0 ${spec.prefix}.0/24 DHCP ${spec.start}-${spec.end} MTU ${spec.mtu} DNS=$dns uplink=${spec.uplink}")
        }

        fun leave(slot: Int) {
            val files = journals.remove(slot) ?: return
            val port = stats.optJSONObject("ports")?.optJSONObject("vm$slot")
            Log.switchEvent(files, "vm$slot detached, last port counters: ${port ?: "unavailable"}")
        }

        // Bound repetitive upstream errors on the stats reader thread.
        private var nextWarning = 0L
        private var suppressed = 0
        private var nextOfflineNotice = 0L
        private fun warn(message: String) {
            if (message.startsWith("dnsproxy:") && message.contains("network is unreachable", true)) {
                val time = android.os.SystemClock.elapsedRealtime()
                if (time >= nextOfflineNotice) {
                    nextOfflineNotice = time + 60000
                    journals.values.forEach { Log.switchEvent(it, message) }
                }
                return
            }
            val now = android.os.SystemClock.elapsedRealtime()
            if (now < nextWarning) {
                suppressed++
                return
            }
            nextWarning = now + 1000
            fault(if (suppressed == 0) message else "$message ($suppressed earlier warnings suppressed)")
            suppressed = 0
        }

        private fun fault(message: String) {
            journals.values.forEach { Log.switchEvent(it, "Switch ${spec.prefix}.0/24: $message", true) }
        }

        private fun update(line: String) {
            val next = try { JSONObject(line.substringAfter(' ')) }
            catch (_: org.json.JSONException) {
                warn("Invalid statistics, retaining last sample")
                return
            }
            stats = next
            val ports = next.optJSONObject("ports") ?: return
            for ((slot, files) in journals) {
                val port = ports.optJSONObject("vm$slot") ?: continue
                val count = port.optLong("rx_dropped") + port.optLong("tx_dropped") + port.optLong("storm_dropped")
                if (count > (drops.put(slot, count) ?: 0L)) Log.switchEvent(files, "vm$slot port drops: $port", true)
            }
        }

        fun start() {
            AppPaths.socketsDir().mkdirs()
            paths.forEach { it.delete() }
            val exe = File(ALSApplication.instance.applicationInfo.nativeLibraryDir, "libalswitch.so")
            RootHost.requireRoot()
            process = ProcessBuilder(exe.path).redirectErrorStream(true).start()
            try {
                val ready = CountDownLatch(1)
                thread(name = "als-switch-${spec.prefix}", isDaemon = true) {
                    try {
                        process.inputStream.bufferedReader().useLines { lines ->
                            for (line in lines) when {
                                line == "ALS_READY 2" -> {
                                    started = true
                                    ready.countDown()
                                }
                                line.startsWith("ALS_STATS ") -> update(line)
                                line.startsWith("dnsproxy:") || line.startsWith("uplink:") -> warn(line.take(256))
                                line.startsWith("r.CreateEndpoint()") -> warn("TCP endpoint creation failed")
                                else -> if (!started) fault("Startup: ${line.take(256)}")
                            }
                        }
                    } catch (e: Exception) {
                        if (!stopping) fault("Status stream failed: ${e.javaClass.simpleName}")
                    } finally {
                        if (!stopping) fault("Switch status stream closed unexpectedly")
                        ready.countDown()
                    }
                }
                if (spec.uplink != NetworkUplink.AUTO) egress = resolve()
                val json = JSONObject().put("handle", handle()).put("prefix", spec.prefix).put("start", spec.start).put("end", spec.end)
                    .put("owner", owner).put("forwards", JSONObject(spec.ports.mapKeys { it.key.toString() }))
                    .put("mtu", spec.mtu).put("dns", JSONArray(spec.dns)).put("paths", JSONArray(paths.map { it.path }))
                process.outputStream.apply { write("$json\n".toByteArray()); flush() }
                check(ready.await(6, TimeUnit.SECONDS) && started && process.isAlive && paths.all { it.exists() }) {
                    "Root gVisor switch could not start for ${spec.prefix}.0/24"
                }
                reportRoute()
                watchUplink()
                journals[owner]?.let { Log.switchEvent(it, "Switch ready") }
            } catch (e: Exception) {
                close()
                throw e
            }
        }

        fun close() {
            stopping = true
            callback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
            runCatching { process.outputStream.close() }
            if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly().waitFor()
            paths.forEach { it.delete() }
        }
    }

    fun attach(slot: Int, cfg: QemuGzvmConfig, files: RunFiles, callback: (Result<Unit>) -> Unit) {
        executor.execute {
            callback(runCatching {
                val spec = Spec(cfg.networkId, cfg.netPrefix, cfg.poolStart, cfg.poolEnd, cfg.networkMtu,
                    AppConfig.parseDnsList(cfg.dnsServers), cfg.tcpForwards, cfg.uplink)
                val existing = slots.values.find { it.spec.id == spec.id || it.spec.prefix == spec.prefix }
                check(existing == null || existing.spec == spec && existing.process.isAlive) {
                    "Network changed or disconnected. Stop other VMs on this network before restarting."
                }
                check(existing == null || spec.ports.isEmpty()) {
                    "A network with port forwarding can only serve one running VM."
                }
                val session = existing ?: Session(spec, slot)
                session.join(slot, files)
                if (existing == null) session.start()
                slots[slot] = session
            })
        }
    }

    fun afterCleanup(action: () -> Unit) { executor.execute { action() } }

    fun detach(slot: Int) {
        executor.execute {
            val session = slots.remove(slot) ?: return@execute
            session.leave(slot)
            if (!slots.containsValue(session)) session.close()
        }
    }

    fun snapshot(slot: Int): String {
        val session = slots[slot]?.takeIf { it.process.isAlive } ?: return ""
        val spec = session.spec
        return JSONObject().put("prefix", spec.prefix).put("mtu", spec.mtu)
            .put("start", spec.start).put("end", spec.end).put("dns", JSONArray(spec.dns))
            .put("uplink", spec.uplink.name).put("egress", session.egress?.device.orEmpty())
            .put("stats", session.stats).toString()
    }

    // The CLI reports port-side counters, matching its existing TAP convention.
    fun counters(slot: Int): JSONObject {
        val data = checkNotNull(ManagerService.switchStats(slot)) { "Switch disconnected" }
        val port = data.getJSONObject("stats").optJSONObject("ports")?.optJSONObject("vm$slot")
        return JSONObject()
            .put("rx_bytes", port?.optLong("rx_bytes") ?: 0L)
            .put("tx_bytes", port?.optLong("tx_bytes") ?: 0L)
            .put("rx_packets", port?.optLong("rx_frames") ?: 0L)
            .put("tx_packets", port?.optLong("tx_frames") ?: 0L)
    }

    fun live(slot: Int): LiveVmNetState? {
        val data = ManagerService.switchStats(slot) ?: return null
        val dns = data.getJSONArray("dns")
        val spec = Spec("", data.getString("prefix"), data.getInt("start"), data.getInt("end"),
            data.getInt("mtu"), List(dns.length()) { dns.getString(it) }, emptyMap(), NetworkUplink.valueOf(data.getString("uplink")))
        val snapshot = data.getJSONObject("stats")
        val stats = snapshot.optJSONObject("ports")?.optJSONObject("vm$slot")
        val leases = snapshot.optJSONArray("leases") ?: JSONArray()
        val gateway = spec.prefix + ".1"
        val active = (0 until leases.length()).mapNotNull { i ->
            val row = leases.getJSONObject(i)
            if (row.optString("port_identifier") != "vm$slot") return@mapNotNull null
            val expiry = Instant.parse(row.getString("expires_at")).toEpochMilli()
            DhcpLease(row.optString("mac"), row.getString("ip"), "", expiry - 3600000L, expiry)
        }
        val nic = LiveNicState(slot, "nat", "vm$slot", spec.prefix, gateway, spec.mtu, spec.start, spec.end,
            active, stats?.optLong("tx_bytes") ?: 0, stats?.optLong("rx_bytes") ?: 0)
        return LiveVmNetState(slot, System.currentTimeMillis(), data.optString("egress").ifBlank { null }, null, spec.uplink == NetworkUplink.VPN,
            spec.dns.ifEmpty { listOf(gateway) }, listOf(nic))
    }
}
