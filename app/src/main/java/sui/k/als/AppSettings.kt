package sui.k.als

import android.content.Context
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.util.AtomicFile
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

internal data class AppConfig(
    val su: String = "su",
    val autoPruneLogs: Boolean = true,
    val followVpn: Boolean = true,
    val netSubnetBase: String = DEFAULT_NET_SUBNET_BASE,
    val netDhcpStart: Int = DEFAULT_NET_DHCP_START,
    val netDhcpEnd: Int = DEFAULT_NET_DHCP_END,
    val netCustomDns: String = "",
    val mediaDisk: Set<String> = emptySet(),
    val mediaIso: Set<String> = emptySet(),
) {
    companion object {
        const val DEFAULT_NET_SUBNET_BASE = "192.168.100"
        const val DEFAULT_NET_DHCP_START = 10
        const val DEFAULT_NET_DHCP_END = 200

        /**
         * Validate a 3-octet private IPv4 /24 base prefix (e.g. "192.168.100", "10.0.2", "172.16.10").
         * The 3rd octet must be <= 249 so slot/mode offsets (+0..+5) stay within 0..254.
         */
        fun normalizeSubnetBase(raw: String?): String {
            val cleaned = raw?.trim()?.removeSuffix(".0/24")?.removeSuffix(".")?.let { if (it.count { c -> c == '.' } == 3) it.removeSuffix(".0") else it } ?: return DEFAULT_NET_SUBNET_BASE
            val parts = cleaned.split('.')
            if (parts.size != 3) return DEFAULT_NET_SUBNET_BASE
            val nums = parts.map { it.toIntOrNull() ?: return DEFAULT_NET_SUBNET_BASE }
            val (a, b, c) = nums
            val validPrivate = (a == 192 && b == 168 && c in 0..249) ||
                (a == 10 && b in 0..255 && c in 0..249) ||
                (a == 172 && b in 16..31 && c in 0..249)
            return if (validPrivate) "$a.$b.$c" else DEFAULT_NET_SUBNET_BASE
        }

        fun isValidSubnetBase(raw: String): Boolean {
            val cleaned = raw.trim().removeSuffix(".0/24").removeSuffix(".").let { if (it.count { c -> c == '.' } == 3) it.removeSuffix(".0") else it }
            val parts = cleaned.split('.')
            if (parts.size != 3) return false
            val nums = parts.map { it.toIntOrNull() ?: return false }
            val (a, b, c) = nums
            return (a == 192 && b == 168 && c in 0..249) ||
                (a == 10 && b in 0..255 && c in 0..249) ||
                (a == 172 && b in 16..31 && c in 0..249)
        }

        fun parseDnsList(raw: String): List<String> =
            raw.split(',', ' ', '\n', ';')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
    }
}

/**
 * Unified persistent app settings stored at files/config/app.json.
 * Replaces fragmented shared_prefs XML files (su, journal, media, connections).
 */
internal object AppSettings {
    private val lock = Any()
    val revision = MutableStateFlow(0L)

    fun load(context: Context? = runCatching { ALSApplication.instance }.getOrNull()): AppConfig =
        synchronized(lock) {
            val file = AppPaths.appSettingsFile(context)
            if (!file.isFile) return AppConfig()
            runCatching {
                val obj = JSONObject(AtomicFile(file).readFully().decodeToString())
                val media = obj.optJSONObject("media") ?: JSONObject()
                val net = obj.optJSONObject("network") ?: JSONObject()
                fun readSet(key: String): Set<String> {
                    val arr = media.optJSONArray(key) ?: return emptySet()
                    return buildSet {
                        for (i in 0 until arr.length()) {
                            arr.optString(i).takeIf { it.isNotBlank() }?.let(::add)
                        }
                    }
                }
                val start = net.optInt("dhcpStart", AppConfig.DEFAULT_NET_DHCP_START).coerceIn(2, 250)
                val end = net.optInt("dhcpEnd", AppConfig.DEFAULT_NET_DHCP_END).coerceIn(start, 254)
                AppConfig(
                    su = obj.optString("su", "su").ifBlank { "su" },
                    autoPruneLogs = obj.optBoolean("autoPruneLogs", true),
                    followVpn = obj.optBoolean("followVpn", true),
                    netSubnetBase = AppConfig.normalizeSubnetBase(net.optString("subnetBase", AppConfig.DEFAULT_NET_SUBNET_BASE)),
                    netDhcpStart = start,
                    netDhcpEnd = end,
                    netCustomDns = net.optString("customDns", "").trim(),
                    mediaDisk = readSet("disk"),
                    mediaIso = readSet("iso"),
                )
            }.getOrDefault(AppConfig())
        }

    fun update(
        context: Context? = runCatching { ALSApplication.instance }.getOrNull(),
        transform: (AppConfig) -> AppConfig,
    ): AppConfig = synchronized(lock) {
        val prev = load(context)
        val raw = transform(prev)
        val start = raw.netDhcpStart.coerceIn(2, 250)
        val end = raw.netDhcpEnd.coerceIn(start, 254)
        val next = raw.copy(
            netSubnetBase = AppConfig.normalizeSubnetBase(raw.netSubnetBase),
            netDhcpStart = start,
            netDhcpEnd = end,
            netCustomDns = raw.netCustomDns.trim(),
        )
        val file = AppPaths.appSettingsFile(context)
        file.parentFile?.mkdirs()
        val media = JSONObject()
            .put("disk", JSONArray(next.mediaDisk.sorted()))
            .put("iso", JSONArray(next.mediaIso.sorted()))
        val net = JSONObject()
            .put("subnetBase", next.netSubnetBase)
            .put("dhcpStart", next.netDhcpStart)
            .put("dhcpEnd", next.netDhcpEnd)
            .put("customDns", next.netCustomDns)
        val json = JSONObject()
            .put("version", 2)
            .put("su", next.su)
            .put("autoPruneLogs", next.autoPruneLogs)
            .put("followVpn", next.followVpn)
            .put("network", net)
            .put("media", media)
        val target = AtomicFile(file)
        val out = target.startWrite()
        try {
            out.write(json.toString(2).encodeToByteArray())
            target.finishWrite(out)
        } catch (e: Exception) {
            target.failWrite(out)
            throw e
        }
        revision.value++
        next
    }
}

internal suspend fun updateSettings(ctx: Context, transform: (AppConfig) -> AppConfig) {
    val result = withContext(Dispatchers.IO) { runCatching { AppSettings.update(ctx, transform) } }
    result.onFailure { Toast.makeText(ctx, it.message ?: ctx.getString(R.string.action_failed), Toast.LENGTH_LONG).show() }
}
