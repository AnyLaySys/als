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

/**
 * Pure-Kotlin RFC 2131 DHCPv4 server bound directly to a single TAP interface via SO_BINDTODEVICE.
 * Uses blocking socket I/O (0% idle CPU) and avoids Android's legacy /system/bin/dnsmasq binary.
 */
internal class VMDhcpServer(
    private val iface: String,
    private val serverIp: String,
    private val clientIp: String,
    private val mtu: Int,
    private val withRouterAndDns: Boolean,
) {
    @Volatile
    private var running = false
    private var fd: FileDescriptor? = null
    private var worker: Thread? = null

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
            "DHCPv4 server active on $iface (lease=$clientIp/24 mtu=$mtu gw=${if (withRouterAndDns) serverIp else "none"})"
        )
    }

    private fun loop(sock: FileDescriptor) {
        val buf = ByteArray(1500)
        val serverBytes = InetAddress.getByName(serverIp).address
        val clientBytes = InetAddress.getByName(clientIp).address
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
            val msgType = parseMessageType(buf, n) ?: continue
            val replyType = when (msgType) {
                1 -> 2 // DISCOVER -> OFFER
                3 -> 5 // REQUEST -> ACK
                8 -> 5 // INFORM -> ACK
                else -> continue
            }
            val reply = buildReply(
                req = buf,
                type = replyType,
                server = serverBytes,
                client = if (msgType == 8) ByteArray(4) else clientBytes,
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
                Log.info("DHCP", "$iface ACK -> $clientIp/24 (gw/dns=${if (withRouterAndDns) serverIp else "none"})")
            }
        }
    }

    private fun parseMessageType(pkt: ByteArray, len: Int): Int? {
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
            if (opt == 53 && olen == 1) return pkt[i + 2].toInt() and 0xFF
            i += 2 + olen
        }
        return null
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
        opt(51, intBytes(3600)) // Lease time: 1h
        opt(58, intBytes(1800)) // Renewal T1
        opt(59, intBytes(3150)) // Rebinding T2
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
    }
}
