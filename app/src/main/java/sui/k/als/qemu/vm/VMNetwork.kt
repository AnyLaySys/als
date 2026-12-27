package sui.k.als.qemu.vm

import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import sui.k.als.ALSApplication
import sui.k.als.Log
import java.net.Inet4Address
import java.util.concurrent.LinkedBlockingQueue

internal class VMNetwork(val slot: Int) {
    companion object {
        fun index(slot: Int, mode: String) = slot + when (mode) {
            "host" -> 2
            "isolated" -> 4
            else -> 0
        }
        val current by lazy { VMNetwork(if (android.app.Application.getProcessName().endsWith(":qemu2")) 1 else 0) }
    }
    private val secondary = mutableListOf<VMNetwork>()
    private var mtu = 1500
    fun configureNetworks(names: List<String>, forwards: Map<Int, Int>, sizes: Map<String, Int>) {
        for (name in names) {
            if (name == "nat") { mtu = sizes[name] ?: 1500; configure(VMBackend.Gzvm, forwards) }
            else VMNetwork(index(slot, name)).also {
                it.mtu = sizes[name] ?: 1500
                secondary.add(it)
                it.acquire()
            }
        }
    }
    val device = "tap$slot"
    private val prefix = "100.99.${99 + slot}"
    private val gateway = "$prefix.1/24"
    private val subnet = "$prefix.0/24"
    private val egressTable = 1000 + slot
    private val interfaceName = Regex("[A-Za-z0-9_.:-]+")
    private val queue = LinkedBlockingQueue<Egress>()
    private val listeners = mutableListOf<java.net.ServerSocket>()
    private var guard: Process? = null
    private var callback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var following = false

    // The shell owns the TAP until EOF, including native crashes that skip finally.
    private fun acquire() {
        val proc = ProcessBuilder("/system/bin/sh", "-c", setupCommand)
            .redirectErrorStream(true).start()
        guard = proc
        val reader = proc.inputStream.bufferedReader()
        val status = reader.readLine()
        Log.info("Network","$device gateway=$gateway mtu=$mtu status=$status")
        check(status == "READY") { "Network setup failed: ${status ?: "shell exited"}" }
    }

    @Synchronized
    fun close() {
        secondary.forEach { it.close() }
        secondary.clear()
        listeners.forEach { it.close() }
        listeners.clear()
        following = false
        callback?.let {
            runCatching {
                ALSApplication.instance.getSystemService(ConnectivityManager::class.java)
                    .unregisterNetworkCallback(it)
            }
        }
        callback = null
        val proc = guard ?: return
        Log.info("Network","Releasing $device")
        guard = null
        proc.outputStream.close()
        if (!proc.waitFor(8, java.util.concurrent.TimeUnit.SECONDS) || proc.exitValue() != 0) {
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
                val client = try { server.accept() } catch (_: java.io.IOException) { break }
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
        val manager = ALSApplication.instance.getSystemService(ConnectivityManager::class.java)
        val initial = manager.activeNetwork?.let { network ->
            manager.getLinkProperties(network)?.let { egress(network, it) }
        }
        update(initial, backend)
        if (following) {
            return
        }
        following = true
        Thread({ follow(backend, initial) }, "vm-net").apply { isDaemon = true }.start()
        runCatching {
            val listener = object : ConnectivityManager.NetworkCallback() {
                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                    queue.offer(egress(network, linkProperties) ?: Egress(network.networkHandle, null, null))
                }

                override fun onLost(network: Network) {
                    queue.offer(Egress(network.networkHandle, null, null, true))
                }
            }
            manager.registerDefaultNetworkCallback(listener)
            callback = listener
        }.onFailure { Log.error("Network", "Default network callback failed", it) }
    }

    private fun follow(backend: VMBackend, initial: Egress?) {
        var current = initial
        while (following) {
            val value = queue.poll(1, java.util.concurrent.TimeUnit.SECONDS) ?: continue
            if (value.device == null) {
                if (value.lost && current?.handle != value.handle) {
                    continue
                }
                runCatching { update(null, backend) }
                    .onSuccess { current = null }
                    .onFailure { Log.error("Network", "Egress reset failed", it) }
                continue
            }
            if (value == current) {
                continue
            }
            runCatching { update(value, backend) }
                .onSuccess {
                    current = value
                    Log.info("Network", "Egress via ${value.device}")
                }
                .onFailure { Log.error("Network", "Egress via ${value.device} failed", it) }
        }
    }

    @Synchronized
    private fun update(value: Egress?, backend: VMBackend) {
        if (guard == null) return
        if (value == null) {
            run(clearEgressCommand)
            if (backend == VMBackend.Gunyah) {
                VMNative.setNetworkHandle(0)
            }
            return
        }
        val device = checkNotNull(value.device)
        check(interfaceName.matches(device)) { "Invalid egress interface $device" }
        run(egressCommand(device, value.gateway))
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

    private val clearEgressCommand = "while ip rule del pref 100 from $subnet lookup $egressTable 2>/dev/null; do :; done; while ip route del table $egressTable default 2>/dev/null; do :; done"

    private val cleanupFunction = """
        exec 9</data/local/als/tmp
        flock 9 9>&9 || exit 1
        cleanup() {
            flock 9 9>&9 || exit 1
            set +e
            if [ -n "${'$'}dhcp" ]; then
                kill "${'$'}dhcp" 2>/dev/null
                wait "${'$'}dhcp" 2>/dev/null
            fi
            if [ $slot -lt 2 ]; then $clearEgressCommand; fi
            ip rule del pref 99 to $subnet lookup main 2>/dev/null
            iptables -w 5 -D INPUT -i $device -j ACCEPT
            iptables -w 5 -D INPUT -i $device -j DROP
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
    private val dnsOption get() = if (slot >= 2) "-O 3 -O 6" else ALSApplication.instance.getSystemService(ConnectivityManager::class.java).let { cm ->
        cm.activeNetwork?.let { cm.getLinkProperties(it) }?.dnsServers?.filterIsInstance<Inet4Address>()
            ?.firstOrNull()?.hostAddress?.let { "-O 6,$it" } ?: "-O 6"
    }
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
        ip rule add pref 99 to $subnet lookup main
        iptables -w 5 -I INPUT 1 -i $device -j ACCEPT
        if [ $slot -lt 2 ]; then
        echo 1 >/proc/sys/net/ipv4/ip_forward
        iptables -w 5 -I FORWARD 1 -i $device -j ACCEPT
        iptables -w 5 -I FORWARD 1 -i $device -d 100.99.0.0/16 -j DROP
        iptables -w 5 -I FORWARD 1 -i $device ! -s $subnet -j DROP
        iptables -w 5 -I FORWARD 1 -o $device -m state --state ESTABLISHED,RELATED -j ACCEPT
        iptables -w 5 -t nat -I POSTROUTING 1 -s $subnet ! -o $device -j MASQUERADE
        fi
        if [ -x /system/bin/dnsmasq ]; then
            /system/bin/dnsmasq -d -C /dev/null -p 0 -z -i $device -I lo -9 -K -F $prefix.10,$prefix.10,1h -O 26,$mtu $dnsOption </dev/null >/dev/null 2>&1 9>&- &
            dhcp=$!
            for _ in 1 2 3 4 5 6 7 8 9 10; do
                if ! kill -0 "${'$'}dhcp" 2>/dev/null; then break; fi
                if grep -q ':0043 ' /proc/net/udp 2>/dev/null; then break; fi
                sleep 0.05
            done
        fi
        fi
        flock -u 9 9>&9
        echo READY
        read -r request || :
    """.trimIndent()

    private fun egress(network: Network, linkProperties: LinkProperties): Egress? {
        val route = linkProperties.routes.firstOrNull {
            it.isDefaultRoute && it.gateway is Inet4Address
        } ?: return null
        val value = linkProperties.interfaceName ?: return null
        val address = route.gateway as Inet4Address
        return Egress(network.networkHandle, value, address.takeUnless { it.isAnyLocalAddress }?.hostAddress)
    }

    private fun egressCommand(value: String, gateway: String?): String =
        "$clearEgressCommand; ip route add table $egressTable default ${gateway?.let { "via $it " }.orEmpty()}dev $value; ip rule add pref 100 from $subnet lookup $egressTable"

    private data class Egress(
        val handle: Long,
        val device: String?,
        val gateway: String?,
        val lost: Boolean = false,
    )
}
