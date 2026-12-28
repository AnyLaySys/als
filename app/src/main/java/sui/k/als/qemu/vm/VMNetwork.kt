package sui.k.als.qemu.vm

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.system.Os
import org.json.JSONArray
import org.json.JSONObject
import sui.k.als.ALSApplication
import sui.k.als.AppConfig
import sui.k.als.AppPaths
import sui.k.als.AppSettings
import sui.k.als.qemu.gzvm.NetworkUplink
import sui.k.als.qemu.gzvm.QemuGzvmConfig
import sui.k.als.qemu.gzvm.prefix
import sui.k.als.Log
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

internal enum class HostTransport {
    None,
    Vpn,
    Ethernet,
    Wifi,
    Cellular,
    Other,
}

internal data class HostUplinkSnapshot(
    val connected: Boolean,
    val transport: HostTransport,
    val interfaceName: String?,
    val hostIpv4: String?,
    val gatewayIpv4: String?,
    val dnsServers: List<String>,
    val vpnActive: Boolean,
    val vpnInterface: String?,
    val usingVpn: Boolean,
)

internal data class LiveNicState(
    val index: Int,
    val mode: String,
    val device: String,
    val prefix: String,
    val gateway: String,
    val mtu: Int,
    val dhcpStart: Int,
    val dhcpEnd: Int,
    val leases: List<DhcpLease>,
    val rxBytes: Long,
    val txBytes: Long,
)

internal data class LiveVmNetState(
    val slot: Int,
    val updatedAtMs: Long,
    val egressInterface: String?,
    val egressGateway: String?,
    val egressIsVpn: Boolean,
    val activeDns: List<String>,
    val nics: List<LiveNicState>,
)

internal object HostNetworkInfo {
    internal data class ResolvedEgress(
        val network: Network,
        val handle: Long,
        val device: String,
        val gateway: String?,
        val hostIpv4: String?,
        val dnsServers: List<InetAddress>,
        val isVpn: Boolean,
        val transport: HostTransport,
    )

    private fun extractEgress(
        network: Network,
        caps: NetworkCapabilities,
        lp: LinkProperties,
    ): ResolvedEgress? {
        val iface = lp.interfaceName?.takeIf { it.isNotBlank() } ?: return null
        val isVpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        val ipv4Addr = lp.linkAddresses.firstOrNull { it.address is Inet4Address }?.address?.hostAddress
        val v4Default = lp.routes.firstOrNull { route ->
            route.isDefaultRoute && (route.destination.address is Inet4Address || route.gateway is Inet4Address)
        }
        val hasV4Route = v4Default != null ||
            ipv4Addr != null ||
            lp.routes.any { it.destination.address is Inet4Address }
        if (!hasV4Route) return null

        val gateway = if (isVpn) {
            null
        } else {
            (v4Default?.gateway as? Inet4Address)?.takeUnless { it.isAnyLocalAddress }?.hostAddress
        }
        val transport = when {
            isVpn -> HostTransport.Vpn
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> HostTransport.Ethernet
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> HostTransport.Wifi
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> HostTransport.Cellular
            else -> HostTransport.Other
        }
        return ResolvedEgress(
            network = network,
            handle = network.networkHandle,
            device = iface,
            gateway = gateway,
            hostIpv4 = ipv4Addr,
            dnsServers = lp.dnsServers,
            isVpn = isVpn,
            transport = transport,
        )
    }

    fun resolve(cm: ConnectivityManager, uplink: NetworkUplink): Pair<ResolvedEgress?, ResolvedEgress?> {
        val active = cm.activeNetwork
        val candidates = buildList {
            active?.let { add(it) }
            @Suppress("DEPRECATION")
            cm.allNetworks.forEach { if (it !in this) add(it) }
        }

        var vpn: ResolvedEgress? = null
        val physicals = mutableListOf<Pair<Int, ResolvedEgress>>()

        for (net in candidates) {
            val caps = cm.getNetworkCapabilities(net) ?: continue
            val lp = cm.getLinkProperties(net) ?: continue
            val egress = extractEgress(net, caps, lp) ?: continue
            if (egress.isVpn) {
                if (vpn == null || net == active) vpn = egress
            } else if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) {
                var score = 0
                if (net == active) score += 100
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) score += 50
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) score += 30
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) score += 20
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) score += 10
                physicals += score to egress
            }
        }
        val physical = physicals.maxByOrNull { it.first }?.second
        val chosen = when (uplink) {
            NetworkUplink.AUTO -> vpn ?: physical
            NetworkUplink.VPN -> vpn
            NetworkUplink.DIRECT -> physical
        }
        return chosen to vpn
    }

    fun probe(context: Context, followVpn: Boolean): HostUplinkSnapshot {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val (chosen, vpn) = resolve(cm, if (followVpn) NetworkUplink.AUTO else NetworkUplink.DIRECT)
        return if (chosen == null) {
            HostUplinkSnapshot(
                connected = false,
                transport = HostTransport.None,
                interfaceName = null,
                hostIpv4 = null,
                gatewayIpv4 = null,
                dnsServers = emptyList(),
                vpnActive = vpn != null,
                vpnInterface = vpn?.device,
                usingVpn = false,
            )
        } else {
            HostUplinkSnapshot(
                connected = true,
                transport = chosen.transport,
                interfaceName = chosen.device,
                hostIpv4 = chosen.hostIpv4,
                gatewayIpv4 = chosen.gateway,
                dnsServers = chosen.dnsServers.mapNotNull { it.hostAddress },
                vpnActive = vpn != null,
                vpnInterface = vpn?.device,
                usingVpn = chosen.isVpn,
            )
        }
    }

    private fun readSysfsLong(path: String): Long =
        runCatching { File(path).readText().trim().toLong() }.getOrDefault(0L)

    fun readLiveState(context: Context, slot: Int): LiveVmNetState? {
        UserSwitch.live(slot)?.let { return it }
        val file = AppPaths.netStateFile(slot, context)
        if (!file.isFile) return null
        return runCatching {
            val obj = JSONObject(file.readText())
            val dns = buildList {
                val arr = obj.optJSONArray("activeDns") ?: JSONArray()
                for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let(::add)
            }
            val nics = buildList {
                val arr = obj.optJSONArray("nics") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val n = arr.getJSONObject(i)
                    val dev = n.getString("device")
                    val leases = buildList {
                        val la = n.optJSONArray("leases") ?: JSONArray()
                        for (j in 0 until la.length()) {
                            val l = la.getJSONObject(j)
                            add(
                                DhcpLease(
                                    mac = l.optString("mac"),
                                    ip = l.optString("ip"),
                                    hostname = l.optString("hostname"),
                                    leasedAtMs = l.optLong("leasedAtMs"),
                                    expiresAtMs = l.optLong("expiresAtMs"),
                                )
                            )
                        }
                    }
                    add(
                        LiveNicState(
                            index = n.optInt("index"),
                            mode = n.optString("mode"),
                            device = dev,
                            prefix = n.optString("prefix"),
                            gateway = n.optString("gateway"),
                            mtu = n.optInt("mtu", 1500),
                            dhcpStart = n.optInt("dhcpStart", AppConfig.DEFAULT_NET_DHCP_START),
                            dhcpEnd = n.optInt("dhcpEnd", AppConfig.DEFAULT_NET_DHCP_END),
                            leases = leases,
                            // From guest's perspective, host tap TX is guest RX and host tap RX is guest TX.
                            rxBytes = readSysfsLong("/sys/class/net/$dev/statistics/tx_bytes"),
                            txBytes = readSysfsLong("/sys/class/net/$dev/statistics/rx_bytes"),
                        )
                    )
                }
            }
            LiveVmNetState(
                slot = obj.optInt("slot", slot),
                updatedAtMs = obj.optLong("updatedAtMs"),
                egressInterface = obj.optString("egressInterface").ifBlank { null },
                egressGateway = obj.optString("egressGateway").ifBlank { null },
                egressIsVpn = obj.optBoolean("egressIsVpn", false),
                activeDns = dns,
                nics = nics,
            )
        }.getOrNull()
    }
}

internal class VMNetwork(
    val slot: Int,
    private val subnetBase: String = AppSettings.load().netSubnetBase,
    private val dhcpStart: Int = AppSettings.load().netDhcpStart,
    private val dhcpEnd: Int = AppSettings.load().netDhcpEnd,
    private val modeName: String = if (slot < 2) "nat" else if (slot < 4) "host" else "isolated",
    private val onStateChange: (() -> Unit)? = null,
) {
    companion object {
        fun index(slot: Int, mode: String) = slot + when (mode) {
            "host" -> 2
            "isolated" -> 4
            else -> 0
        }

        fun prefixFor(index: Int, settings: AppConfig = AppSettings.load()): String {
            val base = AppConfig.normalizeSubnetBase(settings.netSubnetBase)
            val parts = base.split('.')
            val a = parts[0].toInt()
            val b = parts[1].toInt()
            val c = (parts[2].toInt() + index).coerceAtMost(254)
            return "$a.$b.$c"
        }

        fun gatewayFor(index: Int, settings: AppConfig = AppSettings.load()) =
            "${prefixFor(index, settings)}.1"

        fun defaultGuestIpFor(index: Int, settings: AppConfig = AppSettings.load()) =
            "${prefixFor(index, settings)}.${settings.netDhcpStart.coerceIn(2, 250)}"

        val current by lazy {
            VMNetwork(sui.k.als.RootHost.slot.coerceAtLeast(0))
        }
    }

    private val secondary = mutableListOf<VMNetwork>()
    private var mtu = 1500
    private var fixedPrefix: String? = null
    private var uplinkOverride: NetworkUplink? = null
    private var customDnsOverride: String? = null
    private var activeSubnetBase = subnetBase
    private var activeDhcpStart = dhcpStart
    private var activeDhcpEnd = dhcpEnd
    private var hasPrimaryNat = false
    private var lastEgress: Egress? = null

    private fun currentPrefix(): String {
        fixedPrefix?.let { return it }
        val base = AppConfig.normalizeSubnetBase(activeSubnetBase)
        val parts = base.split('.')
        val a = parts[0].toInt()
        val b = parts[1].toInt()
        val c = (parts[2].toInt() + slot).coerceAtMost(254)
        return "$a.$b.$c"
    }

    private fun currentGatewayIp() = "${currentPrefix()}.1"
    private fun currentGatewayCidr() = "${currentGatewayIp()}/24"
    private fun currentSubnetCidr() = "${currentPrefix()}.0/24"

    fun configureNetworks(config: QemuGzvmConfig) {
        val names = config.networks
        val cfg = AppSettings.load()
        val linked = config.netPrefix.isNotEmpty()
        fixedPrefix = if (linked) config.prefix("nat", slot) else null
        uplinkOverride = if (linked) config.uplink else null
        customDnsOverride = if (linked) config.dnsServers else null
        activeSubnetBase = cfg.netSubnetBase
        activeDhcpStart = if (linked) config.poolStart else cfg.netDhcpStart
        activeDhcpEnd = if (linked) config.poolEnd else cfg.netDhcpEnd
        hasPrimaryNat = "nat" in names
        for (name in names) {
            if (name == "nat") {
                mtu = config.networkMtu
                configure(VMBackend.Gzvm, config.tcpForwards)
            } else {
                VMNetwork(
                    slot = index(slot, name),
                    subnetBase = cfg.netSubnetBase,
                    dhcpStart = activeDhcpStart,
                    dhcpEnd = activeDhcpEnd,
                    modeName = name,
                    onStateChange = { publishLiveState() },
                ).also {
                    if (linked) it.fixedPrefix = config.prefix(name, it.slot)
                    it.mtu = config.networkMtu
                    secondary.add(it)
                    it.acquire()
                }
            }
        }
        publishLiveState()
    }

    val device = "tap$slot"
    // Keep ALS tables away from Android's per-interface tables. Tag routes we own.
    private val egressTable = 71000 + slot
    private val interfaceName = Regex("[A-Za-z0-9_.:-]+")
    private val triggers = LinkedBlockingQueue<Boolean>()
    private val listeners = mutableListOf<java.net.ServerSocket>()
    private var guard: Process? = null
    private var dnsProxy: VMDnsProxy? = null
    private var dhcpServer: VMDhcpServer? = null
    private var defaultCallback: ConnectivityManager.NetworkCallback? = null
    private var allNetsCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile
    private var following = false

    private fun toNicJson(): JSONObject {
        val leasesArr = JSONArray()
        dhcpServer?.activeLeases().orEmpty().forEach { lease ->
            leasesArr.put(
                JSONObject()
                    .put("mac", lease.mac)
                    .put("ip", lease.ip)
                    .put("hostname", lease.hostname)
                    .put("leasedAtMs", lease.leasedAtMs)
                    .put("expiresAtMs", lease.expiresAtMs)
            )
        }
        return JSONObject()
            .put("index", slot)
            .put("mode", modeName)
            .put("device", device)
            .put("prefix", currentPrefix())
            .put("gateway", currentGatewayIp())
            .put("mtu", mtu)
            .put("dhcpStart", activeDhcpStart)
            .put("dhcpEnd", activeDhcpEnd)
            .put("leases", leasesArr)
    }

    @Synchronized
    private fun publishLiveState() {
        if (slot >= 2) return
        val nics = JSONArray()
        if (hasPrimaryNat && guard != null) nics.put(toNicJson())
        secondary.forEach { if (it.guard != null) nics.put(it.toNicJson()) }
        val egress = lastEgress
        val json = JSONObject()
            .put("slot", slot)
            .put("updatedAtMs", System.currentTimeMillis())
            .put("egressInterface", egress?.device.orEmpty())
            .put("egressGateway", egress?.gateway.orEmpty())
            .put("egressIsVpn", egress?.isVpn == true)
            .put("activeDns", JSONArray(dnsProxy?.activeServers().orEmpty()))
            .put("nics", nics)
        runCatching {
            val file = AppPaths.netStateFile(slot)
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json.toString())
            runCatching { Os.chmod(tmp.path, 0b110100100) } // 0644 so non-root UI process can read
            tmp.renameTo(file)
        }
    }

    private fun removeLiveState() {
        if (slot >= 2) return
        runCatching { AppPaths.netStateFile(slot).delete() }
    }

    // The shell owns the TAP until EOF, including native crashes that skip finally.
    private fun acquire() {
        val proc = ProcessBuilder("/system/bin/sh", "-c", setupCommand)
            .redirectErrorStream(true).start()
        guard = proc
        val reader = proc.inputStream.bufferedReader()
        val status = reader.readLine()
        Log.info("Network", "$device gateway=${currentGatewayCidr()} mtu=$mtu status=$status")
        check(status == "READY") {
            val more = runCatching { reader.readLine() }.getOrNull().orEmpty()
            "Network setup failed: ${status ?: "shell exited"}${if (more.isBlank()) "" else " ($more)"}"
        }
        if (slot < 4) {
            runCatching {
                dhcpServer = VMDhcpServer(
                    iface = device,
                    prefix = currentPrefix(),
                    serverIp = currentGatewayIp(),
                    poolStart = activeDhcpStart,
                    poolEnd = activeDhcpEnd,
                    mtu = mtu,
                    withRouterAndDns = slot < 2,
                    onLeasesChanged = {
                        onStateChange?.invoke() ?: publishLiveState()
                    },
                ).also { it.start() }
            }.onFailure {
                throw IllegalStateException("DHCP on $device failed: ${it.message}", it)
            }
        }
    }

    @Synchronized
    fun close() {
        secondary.forEach { it.close() }
        secondary.clear()
        listeners.forEach { runCatching { it.close() } }
        listeners.clear()
        runCatching { dnsProxy?.close() }
        dnsProxy = null
        runCatching { dhcpServer?.close() }
        dhcpServer = null
        following = false
        hasPrimaryNat = false
        lastEgress = null
        removeLiveState()
        val app = ALSApplication.instance
        val cm = app.getSystemService(ConnectivityManager::class.java)
        defaultCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        allNetsCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        defaultCallback = null
        allNetsCallback = null
        val proc = guard ?: return
        Log.info("Network", "Releasing $device")
        guard = null
        runCatching { proc.outputStream.close() }
        if (!proc.waitFor(8, TimeUnit.SECONDS) || proc.exitValue() != 0) {
            Log.error("Network", "Network helper did not exit cleanly")
        }
    }

    private fun forward(host: Int, guest: Int) {
        val server = java.net.ServerSocket()
        try {
            server.reuseAddress = true
            server.bind(java.net.InetSocketAddress("127.0.0.1", host))
        } catch (e: java.io.IOException) {
            server.close()
            error("TCP 127.0.0.1:$host unavailable: ${e.message}")
        }
        listeners.add(server)
        kotlin.concurrent.thread(isDaemon = true, name = "tcp-$host") {
            while (!server.isClosed) {
                val client = try {
                    server.accept()
                } catch (_: java.io.IOException) {
                    break
                }
                kotlin.concurrent.thread(isDaemon = true, name = "to-$guest") {
                    runCatching {
                        val targetIp = dhcpServer?.primaryLeaseIp() ?: "${currentPrefix()}.$activeDhcpStart"
                        client.use {
                            java.net.Socket().use { target ->
                                target.connect(java.net.InetSocketAddress(targetIp, guest), 5000)
                                kotlin.concurrent.thread(isDaemon = true) {
                                    runCatching {
                                        client.getInputStream().copyTo(target.getOutputStream())
                                        target.shutdownOutput()
                                    }.onFailure { target.close() }
                                }
                                target.getInputStream().copyTo(client.getOutputStream())
                            }
                        }
                    }.onFailure { Log.error("TCP", "$host to $guest: ${it.message}") }
                }
            }
        }
    }

    fun configure(backend: VMBackend, forwards: Map<Int, Int> = emptyMap()) {
        if (backend != VMBackend.Gzvm) {
            fixedPrefix = null
            uplinkOverride = null
            customDnsOverride = null
            val cfg = AppSettings.load()
            activeSubnetBase = cfg.netSubnetBase
            activeDhcpStart = cfg.netDhcpStart
            activeDhcpEnd = cfg.netDhcpEnd
        }
        hasPrimaryNat = true
        forwards.forEach { (host, guest) -> forward(host, guest) }
        acquire()
        if (slot < 2) {
            runCatching {
                dnsProxy = VMDnsProxy(currentGatewayIp()).also {
                    it.setUpstream(null, emptyList(), parseCustomDns(customDnsOverride ?: AppSettings.load().netCustomDns))
                    it.start()
                }
            }.onFailure {
                throw IllegalStateException("DNS on ${currentGatewayIp()}:53 failed: ${it.message}", it)
            }
        }
        val app = ALSApplication.instance
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val initial = resolveCurrent(cm)
        update(initial, backend)
        if (following) return
        following = true

        Thread({ follow(cm, backend, initial) }, "vm-net").apply { isDaemon = true }.start()

        val triggerCallback = {
            if (triggers.isEmpty()) triggers.offer(true)
        }
        runCatching {
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = triggerCallback()
                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = triggerCallback()
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = triggerCallback()
                override fun onLost(network: Network) = triggerCallback()
            }
            cm.registerDefaultNetworkCallback(cb)
            defaultCallback = cb
        }.onFailure { Log.error("Network", "Default network callback failed", it) }

        runCatching {
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = triggerCallback()
                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = triggerCallback()
                override fun onLost(network: Network) = triggerCallback()
            }
            cm.registerNetworkCallback(req, cb)
            allNetsCallback = cb
        }.onFailure { Log.error("Network", "Internet/VPN callback failed", it) }
    }

    private fun parseCustomDns(raw: String): List<InetAddress> =
        AppConfig.parseDnsList(raw).mapNotNull { host ->
            runCatching { InetAddress.getByName(host) }.getOrNull()
        }

    private fun resolveCurrent(cm: ConnectivityManager): Egress? {
        val settings = AppSettings.load()
        val uplink = uplinkOverride ?: if (settings.followVpn) NetworkUplink.AUTO else NetworkUplink.DIRECT
        val (chosen, _) = HostNetworkInfo.resolve(cm, uplink)
        val customDns = parseCustomDns(customDnsOverride ?: settings.netCustomDns)
        return chosen?.let {
            Egress(
                network = it.network,
                handle = it.handle,
                device = it.device,
                gateway = it.gateway,
                dnsServers = it.dnsServers,
                customDns = customDns,
                isVpn = it.isVpn,
            )
        }
    }

    private fun follow(cm: ConnectivityManager, backend: VMBackend, initial: Egress?) {
        var current = initial
        var retry = false
        var lastSettingsMtime = AppPaths.appSettingsFile().lastModified()
        while (following) {
            val triggered = triggers.poll(1, TimeUnit.SECONDS) != null
            triggers.clear()
            val mtime = AppPaths.appSettingsFile().lastModified()
            if (!triggered && !retry && mtime == lastSettingsMtime) continue
            lastSettingsMtime = mtime
            val next = runCatching { resolveCurrent(cm) }.getOrNull()
            if (!retry && next == current) continue
            runCatching { update(next, backend) }
                .onSuccess {
                    retry = false
                    current = next
                    if (next == null) {
                        Log.info("Network", "Egress offline")
                    } else {
                        Log.info(
                            "Network",
                            "Egress via ${next.device}${if (next.isVpn) " (VPN)" else ""}" +
                                (next.gateway?.let { " gw=$it" } ?: " (direct)") +
                                " dns=${(next.customDns + next.dnsServers).joinToString(",") { it.hostAddress.orEmpty() }}"
                        )
                    }
                }
                .onFailure {
                    if (!retry) Log.error("Network", "Egress switch failed, retrying", it)
                    retry = true
                    Thread.sleep(3000)
                }
        }
    }

    @Synchronized
    private fun update(value: Egress?, backend: VMBackend) {
        if (guard == null) return
        lastEgress = value
        if (value == null) {
            dnsProxy?.setUpstream(null, emptyList(), parseCustomDns(customDnsOverride ?: AppSettings.load().netCustomDns))
            run(clearEgressCommand)
            if (backend == VMBackend.Gunyah) {
                VMNative.setNetworkHandle(0)
            }
            publishLiveState()
            return
        }
        check(interfaceName.matches(value.device)) { "Invalid egress interface ${value.device}" }
        dnsProxy?.setUpstream(value.network, value.dnsServers, value.customDns)
        run(egressCommand(value.device, value.gateway))
        if (backend == VMBackend.Gunyah) {
            VMNative.setNetworkHandle(value.handle)
        }
        publishLiveState()
    }

    private fun run(command: String) {
        val process = ProcessBuilder("/system/bin/sh", "-c", "set -e; $command")
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
        check(process.waitFor() == 0) {
            "Failed to configure $device${if (output.isBlank()) "" else ": $output"}"
        }
    }

    private val clearEgressCommand get() =
        "while ip rule del pref 100 from ${currentSubnetCidr()} iif $device lookup $egressTable 2>/dev/null; do :; done; while ip route del table $egressTable default proto 99 2>/dev/null; do :; done"

    private val cleanupFunction get() = """
        mkdir -p /data/local/als/tmp
        exec 9</data/local/als/tmp
        flock 9 9>&9 || exit 1
        subnet=${currentSubnetCidr()}
        cleanup() {
            flock 9 9>&9 || exit 1
            set +e
            if [ $slot -lt 2 ]; then
                while ip rule del pref 101 from ${'$'}subnet iif $device unreachable 2>/dev/null; do :; done
                while ip rule del pref 100 from ${'$'}subnet iif $device lookup $egressTable 2>/dev/null; do :; done
                while ip route del table $egressTable default proto 99 2>/dev/null; do :; done
            fi
            ip rule del pref 98 oif $device lookup main 2>/dev/null
            ip rule del pref 99 to ${'$'}subnet lookup main 2>/dev/null
            iptables -w 5 -D INPUT -i $device -j ACCEPT 2>/dev/null
            iptables -w 5 -D INPUT -i $device -j DROP 2>/dev/null
            iptables -w 5 -D FORWARD -i $device -p tcp --tcp-flags SYN,RST SYN -j TCPMSS --clamp-mss-to-pmtu 2>/dev/null
            iptables -w 5 -D FORWARD -i $device ! -s ${'$'}subnet -j DROP 2>/dev/null
            iptables -w 5 -D FORWARD -i $device -o tap+ -j DROP 2>/dev/null
            iptables -w 5 -D FORWARD -i $device -j ACCEPT 2>/dev/null
            iptables -w 5 -D FORWARD -o $device -m state --state ESTABLISHED,RELATED -j ACCEPT 2>/dev/null
            iptables -w 5 -t nat -D POSTROUTING -s ${'$'}subnet ! -o $device -j MASQUERADE 2>/dev/null
            iptables -w 5 -D FORWARD -i $device -j DROP 2>/dev/null
            iptables -w 5 -D FORWARD -o $device -j DROP 2>/dev/null
            ip tuntap del dev $device mode tap 2>/dev/null
            if [ "${'$'}forward" = 0 ] && ! ip link show up | grep -qE ': (rndis|usb|ap[0-9]|swlan|bt-pan|tap[0-9])'; then
                echo 0 >/proc/sys/net/ipv4/ip_forward
            fi
        }
    """.trimIndent()

    // Android can kill child shells together with the service. Only reclaim
    // a tagged TAP if its owning QEMU process has actually disappeared.
    private val recoverCommand get() = """
        $cleanupFunction
        alias=$(cat /sys/class/net/$device/ifalias 2>/dev/null || :)
        if echo "${'$'}alias" | grep -Eq '^als-qemu-[0-9]+-[01]$'; then
            pid=$(echo "${'$'}alias" | cut -d- -f3)
            if [ ! -d "/proc/${'$'}pid" ]; then
                forward=$(echo "${'$'}alias" | cut -d- -f4)
                # A named network may differ from the current global defaults.
                old=$(ip -4 route show dev $device scope link | awk '/^[0-9.]+[.]0\/24 / { print $1; exit }')
                if [ -n "${'$'}old" ]; then
                    subnet=${'$'}old
                    # Before tagged routes, ALS used tables 1000 and 1001.
                    if [ $slot -lt 2 ] && ip rule del pref 100 from ${'$'}subnet lookup ${1000 + slot} 2>/dev/null; then
                        ip route del table ${1000 + slot} default 2>/dev/null || :
                    fi
                fi
                cleanup 2>/dev/null
                subnet=${currentSubnetCidr()}
            fi
        fi
    """.trimIndent()

    fun recover() {
        if (slot < 2) listOf("host", "isolated").forEach { VMNetwork(index(slot, it)).recover() }
        val su = sui.k.als.ui.suDir
        Thread({
            runCatching {
                Thread.sleep(400)
                val proc = ProcessBuilder(su, "-c", recoverCommand).redirectErrorStream(true).start()
                val output = proc.inputStream.bufferedReader().use { it.readText() }
                check(proc.waitFor() == 0) { output }
            }.onFailure { Log.error("Network", "Network recovery failed", it) }
        }, "vm-net-recovery").start()
    }

    private val owner = android.os.Process.myPid()

    private val setupCommand get() = """
        $recoverCommand
        set -e
        # Check both supernets and more specific routes under the setup lock.
        if [ $slot -lt 4 ]; then
            covering=$(ip -4 route show table main match ${currentSubnetCidr()})
            inside=$(ip -4 route show table main root ${currentSubnetCidr()})
            if printf '%s\n' "${'$'}covering" "${'$'}inside" | grep -qE '^[0-9]+[.]'; then
                echo 'Subnet ${currentSubnetCidr()} overlaps an active host or VM route'
                exit 1
            fi
        fi
        if ip link show $device >/dev/null 2>&1 ||
           ip rule | grep -q "to ${currentSubnetCidr()} lookup main" ||
           ( [ $slot -lt 2 ] && (ip rule | grep -qE "lookup $egressTable *$" || ip route show table $egressTable 2>/dev/null | grep -q .) ) ||
           iptables-save | grep -qE ' ($device|${currentSubnetCidr()}) '; then
            echo 'ALS network resources are already in use'
            exit 1
        fi
        forward=$(cat /proc/sys/net/ipv4/ip_forward)
        for peer in /sys/class/net/tap*/ifalias; do
            if grep -qE '^als-qemu-[0-9]+-0$' "${'$'}peer" 2>/dev/null; then forward=0; fi
        done
        ip tuntap add dev $device mode tap
        trap cleanup EXIT
        ip link set dev $device mtu $mtu
        ip link set dev $device alias "als-qemu-$owner-${'$'}forward"
        if [ $slot -ge 2 ]; then echo 1 >/proc/sys/net/ipv6/conf/$device/disable_ipv6; fi
        if [ $slot -ge 4 ]; then iptables -w 5 -I INPUT 1 -i $device -j DROP; fi
        if [ $slot -ge 2 ]; then
            iptables -w 5 -I FORWARD 1 -i $device -j DROP
            iptables -w 5 -I FORWARD 1 -o $device -j DROP
        fi
        ip link set $device up
        if [ $slot -lt 4 ]; then
            ip addr add ${currentGatewayCidr()} dev $device
            ip rule add pref 98 oif $device lookup main
            ip rule add pref 99 to ${currentSubnetCidr()} lookup main
            iptables -w 5 -I INPUT 1 -i $device -j ACCEPT
            if [ $slot -lt 2 ]; then
                # Guard the gap while the chosen interface is absent or being replaced.
                ip rule add pref 101 from ${currentSubnetCidr()} iif $device unreachable
                echo 1 >/proc/sys/net/ipv4/ip_forward
                iptables -w 5 -I FORWARD 1 -i $device -j ACCEPT
                iptables -w 5 -I FORWARD 1 -i $device -o tap+ -j DROP
                iptables -w 5 -I FORWARD 1 -i $device ! -s ${currentSubnetCidr()} -j DROP
                iptables -w 5 -I FORWARD 1 -o $device -m state --state ESTABLISHED,RELATED -j ACCEPT
                iptables -w 5 -I FORWARD 1 -i $device -p tcp --tcp-flags SYN,RST SYN -j TCPMSS --clamp-mss-to-pmtu 2>/dev/null || true
                iptables -w 5 -t nat -I POSTROUTING 1 -s ${currentSubnetCidr()} ! -o $device -j MASQUERADE
            fi
        fi
        flock -u 9 9>&9
        echo READY
        read -r request || :
    """.trimIndent()

    private fun egressCommand(value: String, gateway: String?): String =
        "$clearEgressCommand; ip route add table $egressTable default proto 99 ${gateway?.let { "via $it " }.orEmpty()}dev $value; ip rule add pref 100 from ${currentSubnetCidr()} iif $device lookup $egressTable"

    private data class Egress(
        val network: Network,
        val handle: Long,
        val device: String,
        val gateway: String?,
        val dnsServers: List<InetAddress>,
        val customDns: List<InetAddress>,
        val isVpn: Boolean,
    )
}
