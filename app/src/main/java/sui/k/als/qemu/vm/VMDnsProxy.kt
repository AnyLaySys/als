package sui.k.als.qemu.vm

import android.net.Network
import sui.k.als.Log
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * Lightweight UDP + TCP DNS forwarder bound to the tap gateway IP (e.g. 192.168.100.1:53).
 *
 * The guest DHCP lease always points to the tap gateway as its DNS server so
 * Wi-Fi <-> Cellular <-> VPN switches on Android work transparently without
 * renewing guest DHCP leases or leaving stale DNS entries in /etc/resolv.conf.
 */
internal class VMDnsProxy(private val bindAddress: String) {
    private data class Upstream(
        val network: Network?,
        val servers: List<InetAddress>,
    )

    private val fallbackServers = listOf("223.5.5.5", "119.29.29.29", "8.8.8.8", "1.1.1.1")
        .mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() }

    private val upstream = AtomicReference(Upstream(null, fallbackServers))
    private val pool = Executors.newCachedThreadPool { r ->
        Thread(r, "vm-dns-$bindAddress").apply { isDaemon = true }
    }

    @Volatile
    private var running = false
    private var udpServer: DatagramSocket? = null
    private var tcpServer: ServerSocket? = null

    fun setUpstream(network: Network?, servers: List<InetAddress>, customServers: List<InetAddress> = emptyList()) {
        // Prefer user-configured DNS servers (if set), then upstream network DNS (IPv4 first, then IPv6), then public fallbacks.
        val ordered = buildList {
            customServers.filterNot { it.isLoopbackAddress }.forEach { if (it !in this) add(it) }
            servers.filterIsInstance<Inet4Address>().filterNot { it.isLoopbackAddress }.forEach { if (it !in this) add(it) }
            servers.filterNot { it is Inet4Address || it.isLoopbackAddress }.forEach { if (it !in this) add(it) }
            fallbackServers.forEach { if (it !in this) add(it) }
        }
        upstream.set(Upstream(network, ordered))
    }

    fun activeServers(): List<String> = upstream.get().servers.take(3).mapNotNull { it.hostAddress }

    fun start() {
        if (running) return
        running = true
        val addr = InetAddress.getByName(bindAddress)
        val udp = DatagramSocket(null).apply {
            reuseAddress = true
            bind(InetSocketAddress(addr, 53))
        }
        udpServer = udp
        pool.execute { serveUdp(udp) }

        runCatching {
            val tcp = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(addr, 53))
            }
            tcpServer = tcp
            pool.execute { serveTcp(tcp) }
        }.onFailure {
            Log.error("DNS", "TCP bind on $bindAddress:53 failed (UDP still active): ${it.message}")
        }
        Log.info("DNS", "Proxy listening on $bindAddress:53")
    }

    private fun serveUdp(server: DatagramSocket) {
        val buf = ByteArray(4096)
        while (running && !server.isClosed) {
            val pkt = DatagramPacket(buf, buf.size)
            try {
                server.receive(pkt)
            } catch (_: Exception) {
                break
            }
            val query = pkt.data.copyOf(pkt.length)
            val clientAddr = pkt.address
            val clientPort = pkt.port
            pool.execute {
                val reply = forwardUdp(query)
                if (reply != null && running && !server.isClosed) {
                    runCatching {
                        server.send(DatagramPacket(reply, reply.size, clientAddr, clientPort))
                    }
                }
            }
        }
    }

    private fun serveTcp(server: ServerSocket) {
        while (running && !server.isClosed) {
            val client = try {
                server.accept()
            } catch (_: Exception) {
                break
            }
            pool.execute {
                runCatching {
                    client.use { sock ->
                        sock.soTimeout = 5000
                        val input = DataInputStream(sock.getInputStream())
                        val output = DataOutputStream(sock.getOutputStream())
                        val len = input.readUnsignedShort()
                        if (len in 12..65535) {
                            val query = ByteArray(len)
                            input.readFully(query)
                            val reply = forwardTcp(query) ?: forwardUdp(query)
                            if (reply != null) {
                                output.writeShort(reply.size)
                                output.write(reply)
                                output.flush()
                            }
                        }
                    }
                }
            }
        }
    }

    private fun forwardUdp(query: ByteArray): ByteArray? {
        val target = upstream.get()
        val replyBuf = ByteArray(4096)
        // Try bound to Android's active Network first, then unbound fallback for root sockets.
        for (bindNet in listOf(true, false)) {
            if (bindNet && target.network == null) continue
            for (server in target.servers.take(3)) {
                val result = runCatching {
                    DatagramSocket().use { sock ->
                        sock.soTimeout = 1500
                        if (bindNet) target.network?.let { net -> runCatching { net.bindSocket(sock) } }
                        sock.send(DatagramPacket(query, query.size, server, 53))
                        val reply = DatagramPacket(replyBuf, replyBuf.size)
                        sock.receive(reply)
                        reply.data.copyOf(reply.length)
                    }
                }.getOrNull()
                if (result != null && result.size >= 12) return result
            }
        }
        return null
    }

    private fun forwardTcp(query: ByteArray): ByteArray? {
        val target = upstream.get()
        for (server in target.servers.take(3)) {
            val result = runCatching {
                Socket().use { sock ->
                    target.network?.let { net -> runCatching { net.bindSocket(sock) } }
                    sock.connect(InetSocketAddress(server, 53), 2000)
                    sock.soTimeout = 2500
                    val out = DataOutputStream(sock.getOutputStream())
                    val inp = DataInputStream(sock.getInputStream())
                    out.writeShort(query.size)
                    out.write(query)
                    out.flush()
                    val len = inp.readUnsignedShort()
                    if (len in 12..65535) {
                        ByteArray(len).also { inp.readFully(it) }
                    } else null
                }
            }.getOrNull()
            if (result != null) return result
        }
        return null
    }

    fun close() {
        running = false
        runCatching { udpServer?.close() }
        runCatching { tcpServer?.close() }
        udpServer = null
        tcpServer = null
        pool.shutdownNow()
    }
}
