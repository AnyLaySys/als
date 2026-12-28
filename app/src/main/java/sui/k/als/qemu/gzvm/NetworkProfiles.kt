package sui.k.als.qemu.gzvm

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import sui.k.als.AppConfig
import sui.k.als.AppPaths
import sui.k.als.AppSettings
import sui.k.als.R
import java.io.File

internal const val DEFAULT_LINK = "default"

internal fun validDns(raw: String): Boolean {
    val servers = AppConfig.parseDnsList(raw)
    return (raw.isBlank() || servers.isNotEmpty()) && servers.size <= 3 && servers.all { ip ->
        val parts = ip.split('.')
        parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 && it.toInt().toString() == it } &&
            parts.first().toInt() in 1..223 && parts.first() != "127"
    }
}

internal fun shiftedPrefix(base: String, offset: Int) =
    base.substringBeforeLast('.') + "." + (base.substringAfterLast('.').toInt() + offset)

internal data class NetworkProfile(
    val id: String, val name: String, val modes: List<String>, val mtu: Int,
    val subnet: String, val start: Int, val end: Int, val dns: String,
    val forwards: Map<Int, Int>? = null, val userSwitch: Boolean = true,
    val uplink: NetworkUplink = NetworkUplink.AUTO
) {
    init {
        require(name.isNotBlank() && name.length <= 48 && mtu in 1280..1500)
        require(modes.isNotEmpty() && modes.distinct() == modes && modes.all { it in listOf("nat", "host", "isolated") })
        require(AppConfig.isValidSubnetBase(subnet) && subnet == AppConfig.normalizeSubnetBase(subnet))
        require(start in 2..250 && end in start..254 && validDns(dns))
        require(forwards.orEmpty().all { (h, g) -> h in 1024..65535 && g in 1..65535 })
    }
    val ranges get() = modes.indices.map { shiftedPrefix(subnet, it) }

    fun bind(cfg: QemuGzvmConfig) = cfg.copy(
        userSwitch = userSwitch, networkId = id, uplink = uplink, networks = modes, networkMtu = mtu,
        netPrefix = subnet, poolStart = start, poolEnd = end, dnsServers = dns,
        tcpForwards = if (modes.first() == "nat") forwards ?: cfg.tcpForwards else emptyMap()
    )
}

internal object NetworkProfiles {
    private fun file(ctx: Context) = AtomicFile(File(AppPaths.configDir(ctx), "networks.json"))

    fun available(rows: List<NetworkProfile>): String {
        val used = rows.flatMap { it.ranges }.toSet()
        return sequence {
            for (n in (100..249).plus(0..99)) yield("192.168.$n")
            for (b in 0..255) for (c in 0..249) yield("10.$b.$c")
        }.first { it !in used }
    }

    fun read(ctx: Context): List<NetworkProfile> = synchronized(profileRevision) {
        readWithProfiles(ctx, rawProfiles(ctx))
    }

    // The caller holds profileRevision for the complete library snapshot.
    fun readWithProfiles(ctx: Context, raw: List<Pair<GzvmProfile, QemuGzvmConfig?>>): List<NetworkProfile> {
        val source = file(ctx)
        val legacy = AppSettings.load(ctx)
        val persisted = source.baseFile.exists() || File(source.baseFile.path + ".bak").exists()
        val array = if (persisted)
            JSONArray(source.readFully().decodeToString()) else JSONArray()
        val rows = mutableListOf<NetworkProfile>()
        val dns = legacy.netCustomDns.takeIf(::validDns).orEmpty()
        if (!persisted) {
            rows.add(NetworkProfile(DEFAULT_LINK, "ALS NAT", listOf("nat"), 1500, legacy.netSubnetBase,
                legacy.netDhcpStart, legacy.netDhcpEnd, dns))
        }
        for (i in 0 until array.length()) {
            val row = array.getJSONObject(i)
            val modes = row.getJSONArray("modes")
            val routes = row.optJSONObject("ports")?.let { obj ->
                obj.keys().asSequence().associate { it.toInt() to obj.getInt(it) }
            }
            val prefix = if (row.has("subnet")) row.getString("subnet") else available(rows)
            val userSwitch = row.optBoolean("userSwitch", true)
            val wasTap = !userSwitch || modes.length() != 1 || modes.getString(0) != "nat"
            val defaultUplink = if (wasTap && !legacy.followVpn) NetworkUplink.DIRECT else NetworkUplink.AUTO
            rows.add(NetworkProfile(row.getString("id"), row.getString("name"),
                List(modes.length()) { modes.getString(it) }, row.getInt("mtu"), prefix,
                row.optInt("start", legacy.netDhcpStart), row.optInt("end", legacy.netDhcpEnd),
                row.optString("dns", dns), routes, userSwitch,
                NetworkUplink.valueOf(row.optString("uplink", defaultUplink.name))))
        }
        // Expose old per-machine NAT rules as editable networks. Reading never rewrites VM files.
        for ((profile, cfg) in raw) {
            val id = "legacy-" + profile.id
            if (rows.any { it.id == id }) continue
            if (cfg == null || cfg.networkId.isNotBlank() || !cfg.customNat) continue
            val base = cfg.name.take(32) + " NAT"
            val name = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }
                .first { candidate -> rows.none { it.name.equals(candidate, true) } }
            rows += NetworkProfile(id, name, cfg.networks, cfg.networkMtu, available(rows),
                legacy.netDhcpStart, legacy.netDhcpEnd, dns, cfg.tcpForwards)
        }
        require(rows.map { it.id }.distinct().size == rows.size) { "Duplicate network ID" }
        return rows
    }

    // Keep the derived network when the last file containing its old inline rules is replaced.
    fun pinLegacy(ctx: Context, networkId: String) {
        if (!networkId.startsWith("legacy-")) return
        val rows = read(ctx)
        check(rows.any { it.id == networkId }) { "Missing network: $networkId" }
        write(ctx, rows)
    }

    private val QemuGzvmConfig.customNat: Boolean
        get() = networks == listOf("nat") && (networkMtu != 1500 || tcpForwards.isNotEmpty())

    fun resolve(ctx: Context, cfg: QemuGzvmConfig, profileId: String? = null) =
        bind(read(ctx), cfg, profileId)

    fun bind(rows: List<NetworkProfile>, cfg: QemuGzvmConfig, profileId: String?): QemuGzvmConfig {
        if (!cfg.network && cfg.networkId.isEmpty()) return cfg
        val id = cfg.networkId.ifEmpty {
            if (cfg.networks != listOf("nat")) return cfg
            if (cfg.customNat) "legacy-$profileId" else rows.firstOrNull { it.id == DEFAULT_LINK }?.id ?: rows.firstOrNull()?.id ?: return disconnected(cfg)
        }
        // Never boot from cached DHCP/forwarding rules after a named network was removed.
        return rows.find { it.id == id }?.bind(cfg) ?: disconnected(cfg)
    }

    fun save(ctx: Context, item: NetworkProfile) = synchronized(profileRevision) {
        val rows = read(ctx)
        require(rows.none { it.id != item.id && (it.name.equals(item.name, true) || it.ranges.any(item.ranges::contains)) })
        write(ctx, if (rows.any { it.id == item.id }) rows.map { if (it.id == item.id) item else it } else rows + item)
    }

    fun disconnected(cfg: QemuGzvmConfig) = cfg.copy(
        network = false, networkId = "", uplink = NetworkUplink.AUTO, networks = listOf("nat"), networkMtu = 1500,
        netPrefix = "", poolStart = 10, poolEnd = 200, dnsServers = "", tcpForwards = emptyMap(), userSwitch = true
    )

    fun without(rows: List<NetworkProfile>, target: NetworkProfile): List<NetworkProfile> {
        require(target in rows)
        return rows.filterNot { it.id == target.id }
    }

    fun remove(ctx: Context, target: NetworkProfile, confirmed: Set<String>) = synchronized(profileRevision) {
        val raw = rawProfiles(ctx)
        val rows = readWithProfiles(ctx, raw)
        val affected = raw.mapNotNull { (profile, cfg) ->
            if (cfg != null && bind(rows, cfg, profile.id).networkId == target.id) profile to cfg else null
        }
        check(target in rows && affected.map { it.first.id }.toSet() == confirmed) {
            ctx.getString(R.string.link_changed)
        }
        // Running guests retain their launch snapshot until exit. Only edit saved profiles.
        check(raw.none { it.second == null }) { ctx.getString(R.string.link_changed) }

        // Detach before removing the row, including derived legacy networks. Never touch disks.
        val changed = mutableListOf<Pair<GzvmProfile, QemuGzvmConfig>>()
        try {
            for ((profile, cfg) in affected) {
                profile.save(ctx, disconnected(cfg))
                changed += profile to cfg
            }
            write(ctx, without(rows, target))
        } catch (failure: Exception) {
            for ((profile, cfg) in changed.asReversed()) {
                runCatching { profile.save(ctx, cfg) }.onFailure(failure::addSuppressed)
            }
            throw failure
        }
    }

    private fun write(ctx: Context, rows: List<NetworkProfile>) {
        val array = JSONArray()
        for (entry in rows) {
            array.put(JSONObject().put("id", entry.id).put("name", entry.name)
                .put("uplink", entry.uplink.name)
                .put("userSwitch", entry.userSwitch).put("subnet", entry.subnet).put("start", entry.start).put("end", entry.end)
                .put("dns", entry.dns).put("ports", entry.forwards?.let { JSONObject(it.mapKeys { p -> p.key.toString() }) })
                .put("modes", JSONArray(entry.modes)).put("mtu", entry.mtu))
        }
        val target = file(ctx)
        val stream = target.startWrite()
        try {
            stream.write(array.toString().encodeToByteArray())
            target.finishWrite(stream)
        } catch (e: Exception) {
            target.failWrite(stream)
            throw e
        }
        profileRevision.value++
    }
}
