package sui.k.als

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import org.json.*
import sui.k.als.qemu.gzvm.*
import sui.k.als.qemu.vm.*
import sui.k.als.ui.*
import java.io.File

private val modes = listOf("nat", "host", "isolated")
private val modeLabels = listOf("共享上网", "仅主机", "隔离")

private fun networkHint(mode: String) = when (mode) {
    "nat" -> "插上即用 · DHCP 自动分配 IP 与动态 DNS，跟随手机 Wi-Fi / 5G / VPN"
    "host" -> "仅与手机通信 · DHCP 自动分配内网 IP，不提供外网路由"
    else -> "纯二层隔离 · 无 DHCP，不连接宿主或外网"
}

private fun modeIcon(mode: String) = when (mode) {
    "nat" -> R.drawable.globe_vm
    "host" -> R.drawable.topology
    else -> R.drawable.lock_vm
}

private fun copyText(ctx: android.content.Context, label: String, text: String) {
    ctx.getSystemService(ClipboardManager::class.java)
        ?.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(ctx, "已复制：$text", Toast.LENGTH_SHORT).show()
}

@Composable
internal fun NetworkFields(
    cfg: QemuGzvmConfig,
    change: (QemuGzvmConfig) -> Unit,
    mtu: String,
    setMtu: (String) -> Unit,
    ports: String,
    setPorts: (String) -> Unit,
) {
    val primary = cfg.networks.firstOrNull() ?: "nat"
    val extras = cfg.networks.drop(1)
    val scheme = MaterialTheme.colorScheme

    Caption("主网卡模式")
    Strip(modeLabels, modes.indexOf(primary).coerceAtLeast(0)) { idx ->
        val chosen = modes[idx]
        if (chosen != primary) {
            val next = listOf(chosen) + extras.filterNot { it == chosen }
            if (chosen != "nat" && ports.isNotBlank()) setPorts("")
            change(cfg.copy(networks = next))
        }
    }

    // Plug-and-play summary card (clear IP/Gateway/DNS reference)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .background(scheme.surfaceContainerHigh, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            when (primary) {
                "nat" -> "自动联网（推荐 · 无需手配 IP）"
                "host" -> "仅主机内网（自动 DHCP）"
                else -> "隔离网络（无外网与宿主连接）"
            },
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = scheme.primary
        )
        Text(
            networkHint(primary),
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant
        )
        if (primary == "nat") {
            Text(
                "默认网段 100.99.99.0/24 · 客户机 100.99.99.10 · 网关 / DNS 100.99.99.1",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = scheme.onSurfaceVariant
            )
        }
    }

    // Optional secondary NICs
    val availableExtras = modes.filterNot { it in cfg.networks }
    if (extras.isNotEmpty() || availableExtras.isNotEmpty()) {
        Caption("附加网卡（可选）")
        extras.forEachIndexed { idx, mode ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Glyph(modeIcon(mode))
                Column(Modifier.weight(1f)) {
                    Text("网卡 ${idx + 2} · ${networkName(mode)}", fontWeight = FontWeight.SemiBold)
                    Text(networkHint(mode), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                TextButton({ change(cfg.copy(networks = cfg.networks - mode)) }) { Text("移除") }
            }
        }
        if (availableExtras.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                availableExtras.forEach { mode ->
                    TextButton({ change(cfg.copy(networks = cfg.networks + mode)) }) {
                        Text("＋ 添加${modeLabels[modes.indexOf(mode)]}网卡")
                    }
                }
            }
        }
    }

    ALSTextField("MTU（字节）", mtu, numeric = true, supporting = "1280–1500，默认 1500") { setMtu(it) }

    if (primary == "nat") {
        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = scheme.outlineVariant)
        val rows = if (ports.isBlank()) emptyList() else ports.split(",").filter { it.isNotBlank() }
        val usedHostPorts = rows.mapNotNull { it.substringBefore(":").trim().toIntOrNull() }.toSet()
        val has22 = rows.any { it.substringAfter(":", "").trim() == "22" }
        val has80 = rows.any { it.substringAfter(":", "").trim() == "80" }
        Caption("端口转发 · 手机 127.0.0.1 → 虚拟机（TCP）")
        Text(
            "本机可直接访问 100.99.99.10；需要从 127.0.0.1 转发时再添加规则。",
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 6.dp)
        )
        rows.forEachIndexed { i, pair ->
            val h = pair.substringBefore(":")
            val g = pair.substringAfter(":", "")
            fun update(v: String) {
                setPorts(rows.toMutableList().apply { set(i, v) }.joinToString(","))
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ALSTextField("本机", h, Modifier.weight(1f), numeric = true) { update("$it:$g") }
                Text("→")
                ALSTextField("客户机", g, Modifier.weight(1f), numeric = true) { update("$h:$it") }
                IconButton({ setPorts(rows.filterIndexed { j, _ -> i != j }.joinToString(",")) }) {
                    Icon(painterResource(R.drawable.delete), "删除转发")
                }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton({ setPorts((rows + ":").joinToString(",")) }) { Text("＋ 添加转发") }
            if (!has22) {
                TextButton({
                    val free = (2222..2299).firstOrNull { it !in usedHostPorts } ?: 2222
                    setPorts((rows + "$free:22").joinToString(","))
                }) { Text("＋ SSH (2222→22)") }
            }
            if (!has80) {
                TextButton({
                    val free = (8080..8099).firstOrNull { it !in usedHostPorts } ?: 8080
                    setPorts((rows + "$free:80").joinToString(","))
                }) { Text("＋ HTTP (8080→80)") }
            }
        }
    }
}

@Composable
internal fun Networks(
    profiles: List<Pair<GzvmProfile, QemuGzvmConfig?>>,
    edit: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    var refreshTick by remember { mutableIntStateOf(0) }
    var followVpn by remember { mutableStateOf(AppSettings.load(ctx).followVpn) }
    val uplink by produceState<HostUplinkSnapshot?>(null, refreshTick, followVpn) {
        value = withContext(Dispatchers.IO) {
            runCatching { HostNetworkInfo.probe(ctx, followVpn) }.getOrNull()
        }
    }
    val runtime = VMRuntime.workers.filter { it.busy }.mapNotNull { w ->
        w.currentLaunch?.takeIf { it.backend == VMBackend.Gzvm }?.let {
            it.profileId to (w.slot to parseQemuGzvmConfigJson(it.configuration))
        }
    }.toMap()

    Head("网络", "自动共享宿主网络（DHCP + 动态 DNS）") {
        IconButton({ refreshTick++ }) { Icon(painterResource(R.drawable.refresh_vm), "刷新") }
    }

    // 1. Host Uplink & Sharing Card
    Caption("宿主上行与共享")
    Panel {
        val u = uplink
        Row(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Glyph(
                R.drawable.globe_vm,
                tint = if (u?.connected == true) scheme.primary else scheme.onSurfaceVariant
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (u?.connected == true) Color(0xFF2E9D57) else scheme.outline)
                    )
                    Text(
                        when {
                            u == null -> "检测宿主网络…"
                            !u.connected -> "宿主未联网"
                            u.usingVpn -> "已连接 · VPN (${u.interfaceName})"
                            else -> "已连接 · ${u.transportLabel} (${u.interfaceName})"
                        },
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                }
                if (u != null && u.connected) {
                    val info = buildList {
                        u.hostIpv4?.let { add("本机 $it") }
                        u.gatewayIpv4?.let { add("网关 $it") }
                        if (u.dnsServers.isNotEmpty()) add("上游 DNS ${u.dnsServers.take(2).joinToString(", ")}")
                    }.joinToString(" · ")
                    if (info.isNotEmpty()) {
                        Text(info, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    }
                } else if (u != null) {
                    Text("开启 Wi-Fi 或移动数据后虚拟机将自动恢复联网", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
        }
        HorizontalDivider(color = scheme.outlineVariant)
        ALSSwitchRow(
            "跟随手机 VPN",
            when {
                u?.vpnActive == true && followVpn -> "已检测到 VPN（${u.vpnInterface}），虚拟机流量与 DNS 自动走 VPN"
                u?.vpnActive == true -> "已绕过 VPN（${u.vpnInterface}），虚拟机直连物理网络"
                followVpn -> "开启 VPN 时虚拟机自动跟随，无需单独配置代理"
                else -> "始终使用手机物理 Wi-Fi / 移动数据"
            },
            checked = followVpn
        ) { enabled ->
            followVpn = enabled
            AppSettings.update(ctx) { it.copy(followVpn = enabled) }
            refreshTick++
        }
        Text(
            "虚拟机默认通过 DHCP 自动获取 IP 与动态 DNS（100.99.x.1），装系统或切换 Wi-Fi / 5G / VPN 时无需手动填写地址。",
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 10.dp)
        )
    }

    // 2. Active VM Connections (live details + one-tap copy)
    if (runtime.isNotEmpty()) {
        Caption("在线虚拟机连接")
        runtime.forEach { (_, pair) ->
            val (slot, conf) = pair
            if (!conf.network) return@forEach
            var showManual by remember(slot, conf.name) { mutableStateOf(false) }
            Panel {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Glyph(R.drawable.machines)
                    Column(Modifier.weight(1f)) {
                        Text(conf.name, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Text(
                            "实例 ${slot + 1} · MTU ${conf.networkMtu} · ${conf.networks.size} 张网卡",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant
                        )
                    }
                    Text("在线", style = MaterialTheme.typography.labelMedium, color = scheme.primary, fontWeight = FontWeight.SemiBold)
                }
                HorizontalDivider(color = scheme.outlineVariant)
                conf.networks.forEach { mode ->
                    val idx = VMNetwork.index(slot, mode)
                    val tap = "tap$idx"
                    val ip = VMNetwork.guestIpFor(idx)
                    val gw = VMNetwork.gatewayFor(idx)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "${networkName(mode)}  ·  $tap",
                                fontWeight = FontWeight.SemiBold,
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                if (mode == "isolated") "无子网 / 隔离二层网卡"
                                else "客户机 $ip/24 · 网关 $gw" + if (mode == "nat") " · DNS $gw" else "",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = scheme.onSurfaceVariant
                            )
                        }
                        if (mode != "isolated") {
                            TextButton({ copyText(ctx, "VM IP", ip) }) { Text("复制 IP") }
                        }
                    }
                }
                if (conf.networks.firstOrNull() == "nat" && conf.tcpForwards.isNotEmpty()) {
                    HorizontalDivider(color = scheme.outlineVariant)
                    Column(Modifier.padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        conf.tcpForwards.forEach { (h, g) ->
                            Text(
                                "TCP 转发：127.0.0.1:$h → ${VMNetwork.guestIpFor(slot)}:$g",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = scheme.onSurfaceVariant
                            )
                        }
                    }
                }
                if (conf.networks.any { it != "isolated" }) {
                    val primaryIdx = VMNetwork.index(slot, conf.networks.first())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton({ showManual = !showManual }) {
                            Text(if (showManual) "收起静态参数" else "查看静态备查参数")
                        }
                    }
                    if (showManual) {
                        val ip = VMNetwork.guestIpFor(primaryIdx)
                        val gw = VMNetwork.gatewayFor(primaryIdx)
                        val summary = "IP: $ip/24\n子网掩码: 255.255.255.0\n网关: $gw\nDNS: $gw"
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(bottom = 10.dp)
                                .background(scheme.surfaceContainerHigh, RoundedCornerShape(12.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            SelectionContainer {
                                Text(summary, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                            }
                            TextButton({ copyText(ctx, "静态网络参数", summary) }) { Text("复制全部参数") }
                        }
                    }
                }
            }
        }
    }

    // 3. All VMs Network Overview
    Caption("虚拟机网络配置")
    Panel {
        if (profiles.isEmpty()) {
            Caption("暂无虚拟机配置")
        }
        profiles.forEach { (p, c) ->
            val live = runtime[p.id]
            val conf = live?.second ?: c ?: return@forEach
            val modeText = if (!conf.network) {
                "已关闭网络"
            } else {
                conf.networks.joinToString(" + ") { modeLabels[modes.indexOf(it).coerceAtLeast(0)] } +
                    " · MTU ${conf.networkMtu}" +
                    if (conf.tcpForwards.isNotEmpty()) " · ${conf.tcpForwards.size} 条转发" else ""
            }
            val liveIp = live?.takeIf { conf.network && conf.networks.firstOrNull() != "isolated" }
                ?.let { VMNetwork.guestIpFor(VMNetwork.index(it.first, conf.networks.first())) }
            Line(
                title = conf.name,
                note = if (liveIp != null) "在线 · $liveIp · $modeText" else modeText,
                click = { edit(p.id) }
            ) {
                if (liveIp != null) {
                    TextButton({ copyText(ctx, "VM IP", liveIp) }) { Text("复制 IP") }
                }
                Icon(painterResource(R.drawable.next_vm), null)
            }
        }
    }

    // 4. Mode Guide
    Caption("连接模式说明")
    Panel {
        modes.forEach { mode ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Glyph(modeIcon(mode))
                Column(Modifier.weight(1f)) {
                    Text(networkName(mode), fontWeight = FontWeight.SemiBold)
                    Text(networkHint(mode), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
            if (mode != modes.last()) HorizontalDivider(color = scheme.outlineVariant)
        }
    }
}

@Composable
internal fun catalog(iso: Boolean, revision: Int = 0): List<String> {
    val dir = if (iso) "$alsDir/iso" else images
    val paths by produceState(emptyList<String>(), dir, revision) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                rootRead("find $dir -maxdepth 1 -type f -print0")
                    .split('\u0000')
                    .filter { it.isNotBlank() && !it.contains('\n') }
                    .sorted()
            }.getOrDefault(emptyList())
        }
    }
    val refs = remember(iso, revision) {
        AppSettings.load().let { if (iso) it.mediaIso else it.mediaDisk }
    }
    return (paths + refs).distinct()
}

@Composable
internal fun DiskShelf(profiles: List<Pair<GzvmProfile, QemuGzvmConfig?>>, active: Boolean, tools: (String) -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var selected by rememberSaveable { mutableStateOf("") }
    val iso = tab == 1
    var revision by remember { mutableIntStateOf(0) }
    val kind = if (iso) "iso" else "disk"
    val local = catalog(iso, revision)
    val scope = rememberCoroutineScope()
    var feedback by remember(tab) { mutableStateOf("") }
    var pathInput by rememberSaveable(tab) { mutableStateOf("") }
    var adding by rememberSaveable(tab) { mutableStateOf(false) }
    val refs = remember(iso, revision) {
        AppSettings.load().let { if (iso) it.mediaIso else it.mediaDisk }
    }
    fun register(op: String, path: String) {
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { tool("media", op, kind, path) } }.onSuccess {
                revision++; adding = false; selected = ""; pathInput = ""
                feedback = if (op == "add") "已加入资源库" else "已移除引用，原文件和虚拟机配置保持不变"
            }.onFailure { feedback = it.message.orEmpty() }
        }
    }
    val owners = profiles.flatMap { (_, c) ->
        if (c == null) emptyList()
        else (if (iso) c.isoPaths else c.diskPaths).filter { it.isNotBlank() }.map { it to c.name }
    }.groupBy({ it.first }, { it.second })
    val paths = (local + owners.keys).distinct()
    val sizes by produceState(emptyMap<String, Long>(), paths) {
        value = withContext(Dispatchers.IO) {
            paths.mapNotNull { path ->
                runCatching { path to rootRead("stat -c %b " + quote(path)).trim().toLong() * 512 }.getOrNull()
            }.toMap()
        }
    }
    if (!active && !iso && selected.isEmpty()) PendingDisks(owners) { revision++ }
    if (selected.isNotEmpty()) {
        BackHandler { selected = "" }
        Head("介质详情", File(selected).name) { Action("返回") { selected = "" } }
        Panel {
            SelectionContainer { Caption(selected) }
            Caption("引用   ·   " + (owners[selected]?.joinToString() ?: "无"))
            Caption("实际占用   ·   " + (sizes[selected]?.let(::bytes) ?: "未采集"))
            if (selected in refs) TextButton({ register("remove", selected) }) { Text("移除资源库引用") }
            if (selected !in local) TextButton({ register("add", selected) }) { Text("加入资源库") }
            if (feedback.isNotBlank()) Caption(feedback)
            if (!active && !iso) Action("转换或创建差分盘") { tools(selected) }
        }
        if (active) { Caption("所有实例关机后可检查磁盘链"); return }
        var page by remember(selected) { mutableIntStateOf(0) }
        var version by remember(selected) { mutableIntStateOf(0) }
        if (!iso) Strip(listOf("详情", "快照", "依赖树"), page) { page = it }
        if (page == 2) { DependencyTree(selected, paths, owners) { selected = it }; return }
        val chain by produceState("", selected, version) {
            value = withContext(Dispatchers.IO) { runCatching { tool("disk", "info", selected) }.getOrElse { it.toString() } }
        }
        if (chain.isEmpty()) SlowProgress()
        else if (page == 1 && chain.startsWith("[")) Snapshots(selected, JSONArray(chain).getJSONObject(0)) { version++; revision++ }
        else if (chain.startsWith("[")) JSONArray(chain).rows().forEachIndexed { i, node ->
            Panel {
                Caption(if (i == 0) "当前文件" else "↳  上级 $i")
                Text(File(node.getString("filename")).name, fontWeight = FontWeight.Bold)
                Text(diskSummary(node), style = MaterialTheme.typography.bodyMedium)
            }
        } else Text(chain)
        if (!iso && page == 0 && chain.startsWith("[")) OfflineDisk(selected, JSONArray(chain))
        return
    }
    Head("磁盘", "资源库与外部引用") { if (!active) Action("＋ 新建") { tools("") } }
    Strip(listOf("虚拟磁盘", "ISO 介质"), tab) { tab = it }
    TextButton({ adding = !adding }) { Text(if (adding) "取消" else "＋ 引用已有文件") }
    if (adding) Panel {
        ALSTextField("外部路径", pathInput, path = true, trailing = { ImagePicker(iso, pathInput) { pathInput = it } }) { pathInput = it }
        Caption("保留原位置。移除引用不会删除文件。")
        TextButton({ register("add", pathInput) }, enabled = pathInput.startsWith("/")) { Text("加入资源库") }
    }
    if (feedback.isNotBlank()) Caption(feedback)
    Caption(paths.size.toString() + " 个文件    /    实际占用 " + bytes(sizes.values.sum()) + if (sizes.size < paths.size) "  ·  部分未采集" else "")
    if (paths.isEmpty()) Blank(R.drawable.disc_vm, "暂无介质", if (iso) "将 ISO 放入 $alsDir/iso" else "创建磁盘后可在硬件设置中引用")
    paths.forEach { path ->
        Panel {
            Entry(
                if (iso) R.drawable.disc_vm else R.drawable.storage, File(path).name,
                (if (path in local && path !in refs) "资源库" else "外部引用") + "    ·    " + (sizes[path]?.let(::bytes) ?: "未采集")
            ) { selected = path }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Caption(owners[path]?.joinToString("   /   ") ?: "未引用")
        }
    }
}

@Composable
private fun DependencyTree(selected: String, paths: List<String>, owners: Map<String, List<String>>, open: (String) -> Unit) {
    val graph by produceState("", paths, selected) {
        value = withContext(Dispatchers.IO) { runCatching { tool("disk", "graph", *(paths + selected).distinct().toTypedArray()) }.getOrElse { it.toString() } }
    }
    Caption("资源库与已挂载路径   ·   从底盘到差分盘")
    if (graph.isEmpty()) { SlowProgress(); return }
    if (!graph.startsWith("{")) { Text(graph); return }
    val data = JSONObject(graph)
    val all = data.getJSONObject("nodes")
    val nodes = all.keys().asSequence().map { all.getJSONObject(it) }.associateBy { it.getString("path") }
    val ordered = mutableListOf<Pair<String, Int>>()
    fun visit(path: String, depth: Int) {
        ordered.add(path to depth)
        val children = nodes.getValue(path).getJSONArray("children")
        for (i in 0 until children.length()) visit(children.getString(i), depth + 1)
    }
    nodes.filterValues { !it.has("parent") }.keys.forEach { visit(it, 0) }
    ordered.forEach { (path, depth) ->
        Box(Modifier.padding(start = (depth.coerceAtMost(5) * 12).dp)) {
            Panel {
                Line((if (depth > 0) "↳ " else "") + File(path).name, nodes.getValue(path).getString("format") + " · " + (owners[path]?.joinToString() ?: "未直接引用"), { open(path) })
                Caption((if (path == selected) "当前   " else "") + path)
            }
        }
    }
    val errors = data.getJSONObject("errors")
    errors.keys().forEach { Caption(it + " · " + errors.getString(it)) }
}

@Composable
private fun Snapshots(path: String, head: JSONObject, refresh: () -> Unit) {
    if (head.getString("format") != "qcow2") { Caption("内部快照需要 QCOW2，可先转换或创建差分盘"); return }
    var name by remember { mutableStateOf("") }
    var remove by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun runOp(op: String, key: String) {
        busy = true
        scope.launch {
            message = withContext(Dispatchers.IO) {
                runCatching {
                    if (op == "extract") tool("tasks", "submit", "disk", op, path, key, "$images/recovered-${System.currentTimeMillis()}.qcow2").let { "已提交恢复任务" }
                    else { tool("disk", op, path, key); "已完成" }
                }.getOrElse { it.message.orEmpty() }
            }
            busy = false
            refresh()
        }
    }
    Panel {
        Caption("关机磁盘快照   ·   不保存内存和 CPU 状态")
        ALSTextField("快照名称", name) { name = it }
        TextButton({ runOp("snapshot", name) }, enabled = !busy && name.isNotBlank()) { Text("创建快照") }
        if (busy) SlowProgress()
        if (message.isNotEmpty()) Caption(message)
    }
    val entries = head.optJSONArray("snapshots")?.rows().orEmpty()
    if (entries.isEmpty()) Caption("尚无快照")
    entries.reversed().forEach { entry ->
        val key = entry.getString("name")
        Panel {
            Text(key, fontWeight = FontWeight.Bold)
            Caption(java.util.Date(entry.optLong("date-sec") * 1000).toString())
            Row {
                TextButton({ runOp("extract", key) }, enabled = !busy) { Text("恢复到新盘") }
                TextButton({ remove = key }, enabled = !busy) { Text("删除") }
            }
        }
    }
    if (remove.isNotEmpty()) AlertDialog(
        { remove = "" },
        title = { Text("删除快照 $remove？") },
        text = { Text("无法撤销。当前磁盘内容保持不变。") },
        confirmButton = { TextButton({ runOp("drop-snapshot", remove); remove = "" }) { Text("删除") } },
        dismissButton = { TextButton({ remove = "" }) { Text("取消") } }
    )
}

@Composable
internal fun RestoreDialog(close: () -> Unit, restore: (String) -> Unit) {
    var path by rememberSaveable { mutableStateOf("") }
    val backups by produceState(emptyList<Pair<String, String>>()) {
        value = withContext(Dispatchers.IO) {
            rootRead("find $alsDir/backups -mindepth 2 -maxdepth 2 -name manifest.json -type f").lines().filter { it.startsWith("/") }.mapNotNull {
                runCatching {
                    val data = JSONObject(rootRead("cat " + quote(it)))
                    val config = data.getJSONObject("config")
                    File(it).parent.orEmpty() to (config.getString("name") + " · " + data.getJSONArray("media").length() + " 个介质")
                }.getOrNull()
            }
        }
    }
    AlertDialog(close, title = { Text("从备份恢复副本") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Caption("仅恢复可信备份。校验文件后新建虚拟机，磁盘副本放入 images，不覆盖原机。进度见监控 › 任务。")
            backups.forEach { (dir, title) -> Line(title, File(dir).name, { path = dir }) }
            ALSTextField("包含 manifest.json 的目录", path, path = true) { path = it }
        }
    }, confirmButton = { TextButton({ restore(path.trim()) }, enabled = path.startsWith("/")) { Text("恢复副本") } }, dismissButton = { TextButton(close) { Text("取消") } })
}

@Composable
private fun OfflineDisk(path: String, chain: JSONArray) {
    val scope = rememberCoroutineScope()
    val fmt = chain.getJSONObject(0).getString("format")
    val actions = buildList {
        add("空间分布" to "map")
        if (fmt in listOf("qcow2", "qcow", "vdi", "vmdk", "vhdx", "qed")) add("一致性检查" to "check")
        if (fmt in listOf("raw", "qcow2", "qcow", "vdi", "vmdk", "vhdx", "qed", "vpc", "parallels")) add("完整克隆" to "clone")
        add("合并为独立盘" to "flatten")
        add("扩容副本" to "grow")
        if (chain.length() > 1) add("从父盘重置为新分支" to "branch")
    }
    var op by remember(path) { mutableStateOf(actions.first().first) }
    var name by remember(path) { mutableStateOf("") }
    var size by remember { mutableStateOf("") }
    var result by remember(path, op) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val code = actions.first { it.first == op }.second
    val source = if (code == "branch") chain.getJSONObject(1).getString("filename") else path
    val target = "$images/$name." + (if (code == "clone") fmt else "qcow2")
    val copy = code != "map" && code != "check"
    Panel {
        ALSChoiceField("离线操作", op, actions.map { it.first }) { op = it }
        if (copy) {
            ALSTextField("新文件名", name) { name = it }
            if (code == "grow") ALSTextField("目标容量 MiB", size, numeric = true) { size = it }
            Caption("$source → $target")
            Caption("保留源盘与其他分支。进度见监控 › 任务。")
        }
        TextButton({
            busy = true
            scope.launch {
                result = withContext(Dispatchers.IO) {
                    runCatching {
                        if (copy) {
                            val more = if (code == "grow") arrayOf(Math.multiplyExact(size.toLong(), 1048576L).toString()) else emptyArray()
                            tool("tasks", "submit", "disk", code, source, target, *more)
                            "已提交任务，可在监控中查看进度"
                        } else if (code == "map") {
                            val rows = JSONArray(tool("disk", "map", source)).rows()
                            "共 ${rows.size} 个区段，数据 " + bytes(rows.filter { it.optBoolean("data") }.sumOf { it.getLong("length") }) +
                                rows.take(32).joinToString("") { "\n" + bytes(it.getLong("start")) + "  + " + bytes(it.getLong("length")) + " · " + if (it.optBoolean("data")) "数据" else "空白" }
                        } else "检查通过 · " + JSONObject(tool("disk", "check", source)).optInt("check-errors") + " 个错误"
                    }.getOrElse { it.message.orEmpty() }
                }
                busy = false
            }
        }, enabled = !busy && (!copy || name.isNotBlank() && '/' !in name && '\n' !in name)) { Text(if (copy) "创建副本" else "开始分析") }
        if (result.isNotBlank()) SelectionContainer { Caption(result) }
    }
}
