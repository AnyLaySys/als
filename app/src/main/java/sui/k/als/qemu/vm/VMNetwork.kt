package sui.k.als.qemu.vm

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import sui.k.als.ALSApplication
import sui.k.als.AppPaths
import sui.k.als.AppSettings
import sui.k.als.Log
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

internal data class HostUplinkSnapshot(
    val connected: Boolean,
    val transportLabel: String,
    val interfaceName: String?,
    val hostIpv4: String?,
    val gatewayIpv4: String?,
    val dnsServers: List<String>,
    val vpnActive: Boolean,
    val vpnInterface: String?,
    val usingVpn: Boolean,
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
        val transportLabel: String,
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
        val label = when {
            isVpn -> "VPN"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "以太网"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "移动数据"
            else -> "其他网络"
        }
        return ResolvedEgress(
            network = network,
            handle = network.networkHandle,
            device = iface,
            gateway = gateway,
            hostIpv4 = ipv4Addr,
            dnsServers = lp.dnsServers,
            isVpn = isVpn,
            transportLabel = label,
        )
    }

    fun resolve(cm: ConnectivityManager, followVpn: Boolean): Pair<ResolvedEgress?, ResolvedEgress?> {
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
            } else if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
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
        val chosen = when {
            followVpn && vpn != null -> vpn
            physical != null -> physical
            vpn != null -> vpn
            else -> null
        }
        return chosen to vpn
    }

    fun probe(context: Context, followVpn: Boolean): HostUplinkSnapshot {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val (chosen, vpn) = resolve(cm, followVpn)
        return if (chosen == null) {
            HostUplinkSnapshot(
                connected = false,
                transportLabel = "未连接",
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
                transportLabel = chosen.transportLabel,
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
}

internal class VMNetwork(val slot: Int) {
    companion object {
        fun index(slot: Int, mode: String) = slot + when (mode) {
            "host" -> 2
            "isolated" -> 4
            else -> 0
        }

        fun prefixFor(index: Int) = "100.99.${99 + index}"
        fun gatewayFor(index: Int) = "${prefixFor(index)}.1"
        fun guestIpFor(index: Int) = "${prefixFor(index)}.10"

        val current by lazy {
            VMNetwork(if (android.app.Application.getProcessName().endsWith(":qemu2")) 1 else 0)
        }
    }

    private val secondary = mutableListOf<VMNetwork>()
    private var mtu = 1500

    fun configureNetworks(names: List<String>, forwards: Map<Int, Int>, sizes: Map<String, Int>) {
        for (name in names) {
            if (name == "nat") {
                mtu = sizes[name] ?: 1500
                configure(VMBackend.Gzvm, forwards)
            } else {
                VMNetwork(index(slot, name)).also {
                    it.mtu = sizes[name] ?: 1500
                    secondary.add(it)
                    it.acquire()
                }
            }
        }
    }

    val device = "tap$slot"
    private val prefix = prefixFor(slot)
    private val gatewayIp = "$prefix.1"
    private val gateway = "$gatewayIp/24"
    private val subnet = "$prefix.0/24"
    private val egressTable = 1000 + slot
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

    // The shell owns the TAP until EOF, including native crashes that skip finally.
    private fun acquire() {
        val proc = ProcessBuilder("/system/bin/sh", "-c", setupCommand)
            .redirectErrorStream(true).start()
        guard = proc
        val reader = proc.inputStream.bufferedReader()
        val status = reader.readLine()
        Log.info("Network", "$device gateway=$gateway mtu=$mtu status=$status")
        check(status == "READY") {
            val more = runCatching { reader.readLine() }.getOrNull().orEmpty()
            "Network setup failed: ${status ?: "shell exited"}${if (more.isBlank()) "" else " ($more)"}"
        }
        if (slot < 4) {
            runCatching {
                dhcpServer = VMDhcpServer(
                    iface = device,
                    serverIp = gatewayIp,
                    clientIp = "$prefix.10",
                    mtu = mtu,
                    withRouterAndDns = slot < 2,
                ).also { it.start() }
            }.onFailure {
                Log.error("DHCP", "DHCPv4 server failed on $device", it)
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
                        client.use {
                            java.net.Socket().use { target ->
                                target.connect(java.net.InetSocketAddress("$prefix.10", guest), 5000)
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
        forwards.forEach { (host, guest) -> forward(host, guest) }
        acquire()
        if (slot < 2) {
            runCatching {
                dnsProxy = VMDnsProxy(gatewayIp).also { it.start() }
            }.onFailure {
                Log.error("DNS", "Failed to start local DNS proxy on $gatewayIp:53", it)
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

    private fun resolveCurrent(cm: ConnectivityManager): Egress? {
        val followVpn = AppSettings.load().followVpn
        val (chosen, _) = HostNetworkInfo.resolve(cm, followVpn)
        return chosen?.let {
            Egress(
                network = it.network,
                handle = it.handle,
                device = it.device,
                gateway = it.gateway,
                dnsServers = it.dnsServers,
                isVpn = it.isVpn,
            )
        }
    }

    private fun follow(cm: ConnectivityManager, backend: VMBackend, initial: Egress?) {
        var current = initial
        var lastSettingsMtime = AppPaths.appSettingsFile().lastModified()
        while (following) {
            val triggered = triggers.poll(1, TimeUnit.SECONDS) != null
            triggers.clear()
            val mtime = AppPaths.appSettingsFile().lastModified()
            if (!triggered && mtime == lastSettingsMtime) continue
            lastSettingsMtime = mtime
            val next = runCatching { resolveCurrent(cm) }.getOrNull()
            if (next == current) continue
            runCatching { update(next, backend) }
                .onSuccess {
                    current = next
                    if (next == null) {
                        Log.info("Network", "Egress offline")
                    } else {
                        Log.info(
                            "Network",
                            "Egress via ${next.device}${if (next.isVpn) " (VPN)" else ""}" +
                                (next.gateway?.let { " gw=$it" } ?: " (direct)") +
                                " dns=${next.dnsServers.joinToString(",") { it.hostAddress.orEmpty() }}"
                        )
                    }
                }
                .onFailure { Log.error("Network", "Egress switch failed", it) }
        }
    }

    @Synchronized
    private fun update(value: Egress?, backend: VMBackend) {
        if (guard == null) return
        if (value == null) {
            dnsProxy?.setUpstream(null, emptyList())
            run(clearEgressCommand)
            if (backend == VMBackend.Gunyah) {
                VMNative.setNetworkHandle(0)
            }
            return
        }
        check(interfaceName.matches(value.device)) { "Invalid egress interface ${value.device}" }
        dnsProxy?.setUpstream(value.network, value.dnsServers)
        run(egressCommand(value.device, value.gateway))
        if (backend == VMBackend.Gunyah) {
            VMNative.setNetworkHandle(value.handle)
        }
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

    private val clearEgressCommand =
        "while ip rule del pref 100 from $subnet lookup $egressTable 2>/dev/null; do :; done; while ip route del table $egressTable default 2>/dev/null; do :; done"

    private val cleanupFunction = """
        mkdir -p /data/local/als/tmp
        exec 9</data/local/als/tmp
        flock 9 9>&9 || exit 1
        cleanup() {
            flock 9 9>&9 || exit 1
            set +e
            if [ $slot -lt 2 ]; then $clearEgressCommand; fi
            ip rule del pref 98 oif $device lookup main 2>/dev/null
            ip rule del pref 99 to $subnet lookup main 2>/dev/null
            iptables -w 5 -D INPUT -i $device -j ACCEPT
            iptables -w 5 -D INPUT -i $device -j DROP
            iptables -w 5 -D FORWARD -i $device -p tcp --tcp-flags SYN,RST SYN -j TCPMSS --clamp-mss-to-pmtu 2>/dev/null
            iptables -w 5 -D FORWARD -i $device ! -s $subnet -j DROP
            iptables -w 5 -D FORWARD -i $device -d 100.99.0.0/16 -j DROP
            iptables -w 5 -D FORWARD -i $device -j ACCEPT
            iptables -w 5 -D FORWARD -o $device -m state --state ESTABLISHED,RELATED -j ACCEPT
            iptables -w 5 -t nat -D POSTROUTING -s $subnet ! -o $device -j MASQUERADE
            iptables -w 5 -D FORWARD -i $device -j DROP
            iptables -w 5 -D FORWARD -o $device -j DROP
            ip tuntap del dev $device mode tap
            if [ "${'$'}forward" = 0 ] && ! ip link show up | grep -qE ': (rndis|usb|ap[0-9]|swlan|bt-pan|tap[0-9])'; then
                echo 0 >/proc/sys/net/ipv4/ip_forward
            fi
        }
    """.trimIndent()

    // Android can kill child shells together with the service. Only reclaim
    // a tagged TAP if its owning QEMU process has actually disappeared.
    private val recoverCommand = """
        $cleanupFunction
        alias=$(cat /sys/class/net/$device/ifalias 2>/dev/null || :)
        if echo "${'$'}alias" | grep -Eq '^als-qemu-[0-9]+-[01]$'; then
            pid=$(echo "${'$'}alias" | cut -d- -f3)
            if [ ! -d "/proc/${'$'}pid" ]; then
                forward=$(echo "${'$'}alias" | cut -d- -f4)
                cleanup 2>/dev/null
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
        if ip link show $device >/dev/null 2>&1 ||
           ip rule | grep -q "to $subnet lookup main" ||
           ( [ $slot -lt 2 ] && (ip rule | grep -qE "lookup $egressTable *$" || ip route show table $egressTable 2>/dev/null | grep -q .) ) ||
           iptables-save | grep -qE ' ($device|$subnet) '; then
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
            ip addr add $gateway dev $device
            ip rule add pref 98 oif $device lookup main
            ip rule add pref 99 to $subnet lookup main
            iptables -w 5 -I INPUT 1 -i $device -j ACCEPT
            if [ $slot -lt 2 ]; then
                echo 1 >/proc/sys/net/ipv4/ip_forward
                iptables -w 5 -I FORWARD 1 -i $device -j ACCEPT
                iptables -w 5 -I FORWARD 1 -i $device -d 100.99.0.0/16 -j DROP
                iptables -w 5 -I FORWARD 1 -i $device ! -s $subnet -j DROP
                iptables -w 5 -I FORWARD 1 -o $device -m state --state ESTABLISHED,RELATED -j ACCEPT
                iptables -w 5 -I FORWARD 1 -i $device -p tcp --tcp-flags SYN,RST SYN -j TCPMSS --clamp-mss-to-pmtu 2>/dev/null || true
                iptables -w 5 -t nat -I POSTROUTING 1 -s $subnet ! -o $device -j MASQUERADE
            fi
        fi
        flock -u 9 9>&9
        echo READY
        read -r request || :
    """.trimIndent()

    private fun egressCommand(value: String, gateway: String?): String =
        "$clearEgressCommand; ip route replace table $egressTable default ${gateway?.let { "via $it " }.orEmpty()}dev $value; ip rule add pref 100 from $subnet lookup $egressTable"

    private data class Egress(
        val network: Network,
        val handle: Long,
        val device: String,
        val gateway: String?,
        val dnsServers: List<InetAddress>,
        val isVpn: Boolean,
    )
}
