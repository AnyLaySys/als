package sui.k.als.qemu.vm

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import sui.k.als.Log
import java.io.ByteArrayOutputStream
import java.io.FileDescriptor
import java.net.Inet4Address
import java.net.InetAddress
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

internal data class DhcpLease(
    val mac: String,
    val ip: String,
    val hostname: String,
    val leasedAtMs: Long,
    val expiresAtMs: Long,
)

/**
 * Pure-Kotlin RFC 2131 DHCPv4 server bound directly to a single TAP interface via SO_BINDTODEVICE.
 * Supports a configurable IPv4 address pool, MAC-pinned leases, hostname capture (option 12),
 * DHCPRELEASE, and live lease-change notifications for the UI.
 */
internal class VMDhcpServer(
    private val iface: String,
    private val prefix: String,
    private val serverIp: String,
    private val poolStart: Int,
    private val poolEnd: Int,
    private val mtu: Int,
    private val withRouterAndDns: Boolean,
    private val onLeasesChanged: (List<DhcpLease>) -> Unit = {},
) {
    private val leaseSeconds = 3600
    private val leases = ConcurrentHashMap<String, DhcpLease>()

    @Volatile
    private var running = false
    private var fd: FileDescriptor? = null
    private var worker: Thread? = null

    fun activeLeases(): List<DhcpLease> {
        val now = System.currentTimeMillis()
        return leases.values.filter { it.expiresAtMs > now }.sortedBy { it.leasedAtMs }
    }

    fun primaryLeaseIp(): String? = activeLeases().firstOrNull()?.ip

    fun start() {
        if (running) return
        val sock = Os.socket(OsConstants.AF_INET, OsConstants.SOCK_DGRAM, OsConstants.IPPROTO_UDP)
        try {
            Os.setsockoptInt(sock, OsConstants.SOL_SOCKET, OsConstants.SO_REUSEADDR, 1)
            Os.setsockoptInt(sock, OsConstants.SOL_SOCKET, OsConstants.SO_BROADCAST, 1)
            val err = ParcelFileDescriptor.dup(sock).use { pfd ->
                VMNative.bindSocketToDevice(pfd.fd, iface)
            }
            check(err == 0) { "SO_BINDTODEVICE($iface) failed: ${Os.strerror(err)} ($err)" }
            Os.bind(sock, InetAddress.getByAddress(byteArrayOf(0, 0, 0, 0)), 67)
        } catch (e: Exception) {
            runCatching { Os.close(sock) }
            throw e
        }
        fd = sock
        running = true
        worker = Thread({ loop(sock) }, "vm-dhcp-$iface").apply {
            isDaemon = true
            start()
        }
        Log.info(
            "DHCP",
            "DHCPv4 server active on $iface (pool=$prefix.$poolStart-$poolEnd/24 mtu=$mtu gw=${if (withRouterAndDns) serverIp else "none"})"
        )
    }

    private fun allocateIp(mac: String, requestedIp: String?): String {
        val now = System.currentTimeMillis()
        leases[mac]?.let { existing ->
            if (existing.expiresAtMs > now) return existing.ip
        }
        val used = leases.values.filter { it.expiresAtMs > now && it.mac != mac }.map { it.ip }.toSet()
        if (requestedIp != null && requestedIp.startsWith("$prefix.")) {
            val host = requestedIp.substringAfterLast('.').toIntOrNull()
            if (host != null && host in poolStart..poolEnd && requestedIp !in used) {
                return requestedIp
            }
        }
        for (host in poolStart..poolEnd) {
            val cand = "$prefix.$host"
            if (cand !in used) return cand
        }
        // Fallback: reuse oldest expired or first pool address
        return "$prefix.$poolStart"
    }

    private fun loop(sock: FileDescriptor) {
        val buf = ByteArray(1500)
        val serverBytes = InetAddress.getByName(serverIp).address
        val broadcastBytes = serverBytes.copyOf().also { it[3] = 255.toByte() }
        val broadcastAddr = InetAddress.getByAddress(byteArrayOf(-1, -1, -1, -1))
        while (running) {
            val n = try {
                Os.read(sock, buf, 0, buf.size)
            } catch (_: Exception) {
                break
            }
            if (n < 240) continue
            // BOOTREQUEST (1), Ethernet (1), hlen=6, magic cookie 99.130.83.99
            if (buf[0].toInt() != 1 || buf[1].toInt() != 1 || buf[2].toInt() != 6) continue
            if (buf[236] != 99.toByte() || buf[237] != 130.toByte() || buf[238] != 83.toByte() || buf[239] != 99.toByte()) continue
            val parsed = parseOptions(buf, n)
            val msgType = parsed.msgType ?: continue
            val mac = (0 until 6).joinToString(":") { "%02x".format(buf[28 + it].toInt() and 0xFF) }

            if (msgType == 7) { // DHCPRELEASE
                if (leases.remove(mac) != null) {
                    Log.info("DHCP", "$iface RELEASE from $mac")
                    runCatching { onLeasesChanged(activeLeases()) }
                }
                continue
            }

            val replyType = when (msgType) {
                1 -> 2 // DISCOVER -> OFFER
                3 -> 5 // REQUEST -> ACK
                8 -> 5 // INFORM -> ACK
                else -> continue
            }

            val assignedIp = if (msgType == 8) {
                "0.0.0.0"
            } else {
                allocateIp(mac, parsed.requestedIp)
            }
            val clientBytes = if (msgType == 8) ByteArray(4) else InetAddress.getByName(assignedIp).address

            val reply = buildReply(
                req = buf,
                type = replyType,
                server = serverBytes,
                client = clientBytes,
                subnetBroadcast = broadcastBytes,
            )
            val ciaddr = ByteArray(4) { buf[12 + it] }
            val hasClientIp = ciaddr.any { it.toInt() != 0 }
            val flags = ((buf[10].toInt() and 0xFF) shl 8) or (buf[11].toInt() and 0xFF)
            val dest = if ((flags and 0x8000) == 0 && hasClientIp) {
                Inet4Address.getByAddress(ciaddr)
            } else {
                broadcastAddr
            }
            runCatching {
                Os.sendto(sock, reply, 0, reply.size, 0, dest, 68)
            }.onFailure {
                runCatching { Os.sendto(sock, reply, 0, reply.size, 0, broadcastAddr, 68) }
            }
            if (msgType == 3) {
                val now = System.currentTimeMillis()
                leases[mac] = DhcpLease(
                    mac = mac,
                    ip = assignedIp,
                    hostname = parsed.hostname.orEmpty(),
                    leasedAtMs = now,
                    expiresAtMs = now + leaseSeconds * 1000L,
                )
                Log.info(
                    "DHCP",
                    "$iface ACK $mac -> $assignedIp/24" +
                        (parsed.hostname?.takeIf { it.isNotBlank() }?.let { " host=$it" } ?: "") +
                        " (gw/dns=${if (withRouterAndDns) serverIp else "none"})"
                )
                runCatching { onLeasesChanged(activeLeases()) }
            }
        }
    }

    private data class ParsedOptions(
        val msgType: Int? = null,
        val requestedIp: String? = null,
        val hostname: String? = null,
    )

    private fun parseOptions(pkt: ByteArray, len: Int): ParsedOptions {
        var msgType: Int? = null
        var requestedIp: String? = null
        var hostname: String? = null
        var i = 240
        while (i < len) {
            val opt = pkt[i].toInt() and 0xFF
            if (opt == 0) {
                i++
                continue
            }
            if (opt == 255) break
            if (i + 1 >= len) break
            val olen = pkt[i + 1].toInt() and 0xFF
            if (i + 2 + olen > len) break
            when (opt) {
                53 -> if (olen == 1) msgType = pkt[i + 2].toInt() and 0xFF
                50 -> if (olen == 4) {
                    requestedIp = (0 until 4).joinToString(".") { (pkt[i + 2 + it].toInt() and 0xFF).toString() }
                }
                12 -> if (olen in 1..64) {
                    hostname = String(pkt, i + 2, olen, Charsets.UTF_8)
                        .filter { it.code in 32..126 }
                        .trim()
                }
            }
            i += 2 + olen
        }
        return ParsedOptions(msgType, requestedIp, hostname)
    }

    private fun buildReply(
        req: ByteArray,
        type: Int,
        server: ByteArray,
        client: ByteArray,
        subnetBroadcast: ByteArray,
    ): ByteArray {
        val out = ByteArrayOutputStream(320)
        val header = ByteArray(236)
        header[0] = 2 // BOOTREPLY
        header[1] = 1 // Ethernet
        header[2] = 6 // MAC length
        System.arraycopy(req, 4, header, 4, 4)     // xid
        System.arraycopy(req, 10, header, 10, 2)   // flags
        System.arraycopy(client, 0, header, 16, 4) // yiaddr
        System.arraycopy(server, 0, header, 20, 4) // siaddr
        System.arraycopy(req, 28, header, 28, 16)  // chaddr
        out.write(header)
        out.write(byteArrayOf(99, 130.toByte(), 83, 99)) // DHCP magic cookie

        fun opt(code: Int, data: ByteArray) {
            out.write(code)
            out.write(data.size)
            out.write(data)
        }
        fun intBytes(v: Int) = ByteBuffer.allocate(4).putInt(v).array()
        fun shortBytes(v: Int) = ByteBuffer.allocate(2).putShort(v.toShort()).array()

        opt(53, byteArrayOf(type.toByte())) // DHCP Message Type
        opt(54, server) // Server Identifier
        opt(51, intBytes(leaseSeconds)) // Lease time: 1h
        opt(58, intBytes(leaseSeconds / 2)) // Renewal T1
        opt(59, intBytes((leaseSeconds * 7) / 8)) // Rebinding T2
        opt(1, byteArrayOf(255.toByte(), 255.toByte(), 255.toByte(), 0)) // Subnet mask /24
        opt(28, subnetBroadcast) // Broadcast address
        opt(26, shortBytes(mtu)) // Interface MTU
        if (withRouterAndDns) {
            opt(3, server) // Default Router
            opt(6, server) // DNS Server (VMDnsProxy)
        }
        out.write(255) // End option
        return out.toByteArray()
    }

    fun close() {
        running = false
        fd?.let { runCatching { Os.close(it) } }
        fd = null
        worker?.interrupt()
        worker = null
        leases.clear()
    }
}
