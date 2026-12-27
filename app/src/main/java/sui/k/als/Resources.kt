package sui.k.als

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.ui.res.stringResource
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

private fun modeShortLabel(ctx: Context, mode: String) = when (mode) {
    "nat" -> ctx.getString(R.string.net_mode_nat_short)
    "host" -> ctx.getString(R.string.net_mode_host_short)
    else -> ctx.getString(R.string.net_mode_isolated_short)
}

private fun networkHint(ctx: Context, mode: String) = when (mode) {
    "nat" -> ctx.getString(R.string.net_hint_nat)
    "host" -> ctx.getString(R.string.net_hint_host)
    else -> ctx.getString(R.string.net_hint_isolated)
}

private fun transportName(ctx: Context, t: HostTransport) = when (t) {
    HostTransport.None -> ctx.getString(R.string.net_transport_none)
    HostTransport.Vpn -> ctx.getString(R.string.net_transport_vpn)
    HostTransport.Ethernet -> ctx.getString(R.string.net_transport_eth)
    HostTransport.Wifi -> ctx.getString(R.string.net_transport_wifi)
    HostTransport.Cellular -> ctx.getString(R.string.net_transport_cell)
    HostTransport.Other -> ctx.getString(R.string.net_transport_other)
}

private fun modeIcon(mode: String) = when (mode) {
    "nat" -> R.drawable.globe_vm
    "host" -> R.drawable.topology
    else -> R.drawable.lock_vm
}

private fun copyText(ctx: Context, label: String, text: String) {
    ctx.getSystemService(ClipboardManager::class.java)
        ?.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(ctx, ctx.getString(R.string.action_copied, text), Toast.LENGTH_SHORT).show()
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
    val ctx = LocalContext.current
    val primary = cfg.networks.firstOrNull() ?: "nat"
    val extras = cfg.networks.drop(1)
    val scheme = MaterialTheme.colorScheme
    val appCfg = remember { AppSettings.load(ctx) }
    val labels = remember(ctx) { modes.map { modeShortLabel(ctx, it) } }

    Caption(stringResource(R.string.net_editor_primary))
    Strip(labels, modes.indexOf(primary).coerceAtLeast(0)) { idx ->
        val chosen = modes[idx]
        if (chosen != primary) {
            val next = listOf(chosen) + extras.filterNot { it == chosen }
            if (chosen != "nat" && ports.isNotBlank()) setPorts("")
            change(cfg.copy(networks = next))
        }
    }

    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .background(scheme.surfaceContainerHigh, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            networkName(primary, ctx),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = scheme.primary
        )
        Text(
            networkHint(ctx, primary),
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant
        )
        if (primary == "nat") {
            Text(
                stringResource(
                    R.string.net_editor_subnet_ref,
                    appCfg.netSubnetBase,
                    appCfg.netDhcpStart,
                    appCfg.netDhcpEnd
                ),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = scheme.onSurfaceVariant
            )
        }
    }

    val availableExtras = modes.filterNot { it in cfg.networks }
    if (extras.isNotEmpty() || availableExtras.isNotEmpty()) {
        Caption(stringResource(R.string.net_editor_extra_nics))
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
                    Text(stringResource(R.string.net_editor_nic_n, idx + 2, networkName(mode, ctx)), fontWeight = FontWeight.SemiBold)
                    Text(networkHint(ctx, mode), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                TextButton({ change(cfg.copy(networks = cfg.networks - mode)) }) { Text(stringResource(R.string.action_remove)) }
            }
        }
        if (availableExtras.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                availableExtras.forEach { mode ->
                    TextButton({ change(cfg.copy(networks = cfg.networks + mode)) }) {
                        Text(stringResource(R.string.net_editor_add_nic, modeShortLabel(ctx, mode)))
                    }
                }
            }
        }
    }

    ALSTextField(
        stringResource(R.string.net_editor_mtu),
        mtu,
        numeric = true,
        supporting = stringResource(R.string.net_editor_mtu_hint)
    ) { setMtu(it) }

    if (primary == "nat") {
        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = scheme.outlineVariant)
        val rows = if (ports.isBlank()) emptyList() else ports.split(",").filter { it.isNotBlank() }
        val usedHostPorts = rows.mapNotNull { it.substringBefore(":").trim().toIntOrNull() }.toSet()
        val has22 = rows.any { it.substringAfter(":", "").trim() == "22" }
        val has80 = rows.any { it.substringAfter(":", "").trim() == "80" }
        Caption(stringResource(R.string.net_editor_fwd_title))
        Text(
            stringResource(R.string.net_editor_fwd_hint),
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
                ALSTextField(stringResource(R.string.net_editor_fwd_host), h, Modifier.weight(1f), numeric = true) { update("$it:$g") }
                Text("→")
                ALSTextField(stringResource(R.string.net_editor_fwd_guest), g, Modifier.weight(1f), numeric = true) { update("$h:$it") }
                IconButton({ setPorts(rows.filterIndexed { j, _ -> i != j }.joinToString(",")) }) {
                    Icon(painterResource(R.drawable.delete), stringResource(R.string.net_editor_fwd_delete))
                }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton({ setPorts((rows + ":").joinToString(",")) }) { Text(stringResource(R.string.net_editor_fwd_add)) }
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
    var settings by remember { mutableStateOf(AppSettings.load(ctx)) }
    var editNetSettings by rememberSaveable { mutableStateOf(false) }
    var subnetInput by remember(settings.netSubnetBase) { mutableStateOf(settings.netSubnetBase) }
    var dhcpStartInput by remember(settings.netDhcpStart) { mutableStateOf(settings.netDhcpStart.toString()) }
    var dhcpEndInput by remember(settings.netDhcpEnd) { mutableStateOf(settings.netDhcpEnd.toString()) }
    var dnsInput by remember(settings.netCustomDns) { mutableStateOf(settings.netCustomDns) }
    var settingsError by remember { mutableStateOf("") }

    val runtime = VMRuntime.workers.filter { it.busy }.mapNotNull { w ->
        w.currentLaunch?.takeIf { it.backend == VMBackend.Gzvm }?.let {
            it.profileId to (w.slot to parseQemuGzvmConfigJson(it.configuration))
        }
    }.toMap()

    // Auto-refresh live VM DHCP leases & traffic counters every 2s while any VM is running.
    LaunchedEffect(runtime.size) {
        if (runtime.isEmpty()) return@LaunchedEffect
        while (true) {
            delay(2000)
            refreshTick++
        }
    }

    val uplink by produceState<HostUplinkSnapshot?>(null, refreshTick, settings.followVpn) {
        value = withContext(Dispatchers.IO) {
            runCatching { HostNetworkInfo.probe(ctx, settings.followVpn) }.getOrNull()
        }
    }

    val liveStates by produceState<Map<Int, LiveVmNetState>>(emptyMap(), refreshTick, runtime.keys) {
        value = withContext(Dispatchers.IO) {
            runtime.values.map { it.first }.distinct().mapNotNull { slot ->
                HostNetworkInfo.readLiveState(ctx, slot)?.let { slot to it }
            }.toMap()
        }
    }

    Head(stringResource(R.string.net_title), stringResource(R.string.net_subtitle)) {
        IconButton({ refreshTick++ }) { Icon(painterResource(R.drawable.refresh_vm), stringResource(R.string.action_refresh)) }
    }

    // 1. Host Uplink & Customizable Network Settings
    Caption(stringResource(R.string.net_section_host))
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
                            u == null -> stringResource(R.string.net_detecting)
                            !u.connected -> stringResource(R.string.net_host_offline)
                            u.usingVpn -> stringResource(R.string.net_host_connected_vpn, u.interfaceName.orEmpty())
                            else -> stringResource(R.string.net_host_connected, transportName(ctx, u.transport), u.interfaceName.orEmpty())
                        },
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                }
                if (u != null && u.connected) {
                    val info = buildList {
                        u.hostIpv4?.let { add(ctx.getString(R.string.net_host_ip, it)) }
                        u.gatewayIpv4?.let { add(ctx.getString(R.string.net_host_gw, it)) }
                        val shownDns = AppConfig.parseDnsList(settings.netCustomDns).ifEmpty { u.dnsServers }.take(2)
                        if (shownDns.isNotEmpty()) add(ctx.getString(R.string.net_host_dns, shownDns.joinToString(", ")))
                    }.joinToString(" · ")
                    if (info.isNotEmpty()) {
                        Text(info, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    }
                } else if (u != null) {
                    Text(stringResource(R.string.net_host_offline_hint), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
        }
        HorizontalDivider(color = scheme.outlineVariant)
        ALSSwitchRow(
            stringResource(R.string.net_follow_vpn),
            when {
                u?.vpnActive == true && settings.followVpn -> stringResource(R.string.net_follow_vpn_active_on, u.vpnInterface.orEmpty())
                u?.vpnActive == true -> stringResource(R.string.net_follow_vpn_active_off, u.vpnInterface.orEmpty())
                settings.followVpn -> stringResource(R.string.net_follow_vpn_idle_on)
                else -> stringResource(R.string.net_follow_vpn_idle_off)
            },
            checked = settings.followVpn
        ) { enabled ->
            settings = AppSettings.update(ctx) { it.copy(followVpn = enabled) }
            refreshTick++
        }
        HorizontalDivider(color = scheme.outlineVariant)
        Line(
            title = stringResource(R.string.net_settings_toggle),
            note = stringResource(
                R.string.net_settings_summary,
                settings.netSubnetBase,
                settings.netDhcpStart,
                settings.netDhcpEnd,
                settings.netCustomDns.ifBlank { stringResource(R.string.net_dns_auto) }
            ),
            click = {
                editNetSettings = !editNetSettings
                settingsError = ""
            }
        ) {
            Icon(painterResource(R.drawable.expand_more), null)
        }
        if (editNetSettings) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("192.168.100", "192.168.122", "10.0.2", "172.16.10").forEach { preset ->
                        val active = subnetInput.trim() == preset
                        FilterChip(
                            selected = active,
                            onClick = { subnetInput = preset; settingsError = "" },
                            label = { Text("$preset.0/24", fontFamily = FontFamily.Monospace) }
                        )
                    }
                }
                ALSTextField(
                    stringResource(R.string.net_subnet_label),
                    subnetInput,
                    supporting = stringResource(R.string.net_subnet_hint)
                ) { subnetInput = it; settingsError = "" }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ALSTextField(stringResource(R.string.net_dhcp_start), dhcpStartInput, Modifier.weight(1f), numeric = true) {
                        dhcpStartInput = it; settingsError = ""
                    }
                    ALSTextField(stringResource(R.string.net_dhcp_end), dhcpEndInput, Modifier.weight(1f), numeric = true) {
                        dhcpEndInput = it; settingsError = ""
                    }
                }
                ALSTextField(
                    stringResource(R.string.net_custom_dns),
                    dnsInput,
                    supporting = stringResource(R.string.net_custom_dns_hint),
                    placeholder = "223.5.5.5, 1.1.1.1"
                ) { dnsInput = it; settingsError = "" }
                if (settingsError.isNotEmpty()) {
                    Text(settingsError, style = MaterialTheme.typography.bodySmall, color = scheme.error)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({
                        val start = dhcpStartInput.trim().toIntOrNull()
                        val end = dhcpEndInput.trim().toIntOrNull()
                        when {
                            !AppConfig.isValidSubnetBase(subnetInput) -> settingsError = ctx.getString(R.string.net_subnet_invalid)
                            start == null || end == null || start !in 2..250 || end !in start..254 ->
                                settingsError = ctx.getString(R.string.net_dhcp_invalid)
                            else -> {
                                settings = AppSettings.update(ctx) {
                                    it.copy(
                                        netSubnetBase = AppConfig.normalizeSubnetBase(subnetInput),
                                        netDhcpStart = start,
                                        netDhcpEnd = end,
                                        netCustomDns = dnsInput.trim(),
                                    )
                                }
                                editNetSettings = false
                                settingsError = ""
                                refreshTick++
                                Toast.makeText(ctx, ctx.getString(R.string.net_settings_saved), Toast.LENGTH_LONG).show()
                            }
                        }
                    }) { Text(stringResource(R.string.action_save)) }
                    TextButton({
                        subnetInput = AppConfig.DEFAULT_NET_SUBNET_BASE
                        dhcpStartInput = AppConfig.DEFAULT_NET_DHCP_START.toString()
                        dhcpEndInput = AppConfig.DEFAULT_NET_DHCP_END.toString()
                        dnsInput = ""
                        settingsError = ""
                    }) { Text(stringResource(R.string.action_reset)) }
                }
            }
        }
    }

    // 2. Active VM Connections (live DHCP leases, MAC, traffic counters)
    if (runtime.isNotEmpty()) {
        Caption(stringResource(R.string.net_section_live))
        runtime.forEach { (_, pair) ->
            val (slot, conf) = pair
            if (!conf.network) return@forEach
            val liveState = liveStates[slot]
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
                            stringResource(R.string.net_slot_meta, slot + 1, conf.networkMtu, conf.networks.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant
                        )
                    }
                    Text(stringResource(R.string.net_online_badge), style = MaterialTheme.typography.labelMedium, color = scheme.primary, fontWeight = FontWeight.SemiBold)
                }
                HorizontalDivider(color = scheme.outlineVariant)
                val now = System.currentTimeMillis()
                conf.networks.forEach { mode ->
                    val idx = VMNetwork.index(slot, mode)
                    val tap = "tap$idx"
                    val nic = liveState?.nics?.firstOrNull { it.device == tap }
                    val gw = nic?.gateway ?: VMNetwork.gatewayFor(idx, settings)
                    val lease = nic?.leases?.firstOrNull()
                    val leasedIp = lease?.ip
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                "${networkName(mode, ctx)}  ·  $tap",
                                fontWeight = FontWeight.SemiBold,
                                style = MaterialTheme.typography.bodyMedium
                            )
                            if (mode == "isolated") {
                                Text(
                                    stringResource(R.string.net_isolated_line),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onSurfaceVariant
                                )
                            } else {
                                if (lease != null) {
                                    Text(
                                        stringResource(R.string.net_lease_line, lease.ip, lease.mac),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = scheme.onSurface
                                    )
                                    val ttlMin = ((lease.expiresAtMs - now) / 60000L).coerceAtLeast(1L).toInt()
                                    Text(
                                        if (lease.hostname.isNotBlank()) stringResource(R.string.net_lease_host_ttl, lease.hostname, ttlMin)
                                        else stringResource(R.string.net_lease_ttl, ttlMin),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = scheme.onSurfaceVariant
                                    )
                                } else {
                                    Text(
                                        stringResource(R.string.net_waiting_dhcp),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = scheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    if (mode == "nat") stringResource(R.string.net_gw_dns_line, gw, gw)
                                    else stringResource(R.string.net_gw_only_line, gw),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = scheme.onSurfaceVariant
                                )
                                if (nic != null) {
                                    Text(
                                        stringResource(R.string.net_traffic_line, bytes(nic.rxBytes), bytes(nic.txBytes)),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = scheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        if (leasedIp != null) {
                            TextButton({ copyText(ctx, "VM IP", leasedIp) }) { Text(stringResource(R.string.net_copy_ip)) }
                        }
                    }
                }
                if (conf.networks.firstOrNull() == "nat" && conf.tcpForwards.isNotEmpty()) {
                    HorizontalDivider(color = scheme.outlineVariant)
                    val targetIp = liveState?.nics?.firstOrNull { it.mode == "nat" }?.leases?.firstOrNull()?.ip
                        ?: VMNetwork.defaultGuestIpFor(slot, settings)
                    Column(Modifier.padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        conf.tcpForwards.forEach { (h, g) ->
                            Text(
                                stringResource(R.string.net_tcp_fwd_line, h, targetIp, g),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = scheme.onSurfaceVariant
                            )
                        }
                    }
                }
                if (conf.networks.any { it != "isolated" }) {
                    val primaryIdx = VMNetwork.index(slot, conf.networks.first())
                    val primaryNic = liveState?.nics?.firstOrNull { it.index == primaryIdx }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton({ showManual = !showManual }) {
                            Text(stringResource(if (showManual) R.string.net_manual_hide else R.string.net_manual_show))
                        }
                    }
                    if (showManual) {
                        val ip = primaryNic?.leases?.firstOrNull()?.ip ?: VMNetwork.defaultGuestIpFor(primaryIdx, settings)
                        val gw = primaryNic?.gateway ?: VMNetwork.gatewayFor(primaryIdx, settings)
                        val summary = stringResource(R.string.net_manual_template, ip, gw)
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
                            TextButton({ copyText(ctx, "IP", summary) }) { Text(stringResource(R.string.net_manual_copy)) }
                        }
                    }
                }
            }
        }
    }

    // 3. All VMs Network Overview
    Caption(stringResource(R.string.net_section_vms))
    Panel {
        if (profiles.isEmpty()) {
            Caption(stringResource(R.string.net_no_vms))
        }
        profiles.forEach { (p, c) ->
            val live = runtime[p.id]
            val conf = live?.second ?: c ?: return@forEach
            val modeText = if (!conf.network) {
                stringResource(R.string.net_vm_disabled)
            } else {
                conf.networks.joinToString(" + ") { modeShortLabel(ctx, it) } +
                    " · MTU ${conf.networkMtu}" +
                    if (conf.tcpForwards.isNotEmpty()) " · " + stringResource(R.string.net_vm_forwards_count, conf.tcpForwards.size) else ""
            }
            val liveIp = live?.let { (slot, _) ->
                liveStates[slot]?.nics?.firstOrNull { it.mode != "isolated" }?.leases?.firstOrNull()?.ip
            }
            Line(
                title = conf.name,
                note = when {
                    liveIp != null -> "${stringResource(R.string.net_online_badge)} · $liveIp · $modeText"
                    live != null -> "${stringResource(R.string.net_online_badge)} · $modeText"
                    else -> modeText
                },
                click = { edit(p.id) }
            ) {
                if (liveIp != null) {
                    TextButton({ copyText(ctx, "VM IP", liveIp) }) { Text(stringResource(R.string.net_copy_ip)) }
                }
                Icon(painterResource(R.drawable.next_vm), null)
            }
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
    val ctx = LocalContext.current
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
                feedback = ctx.getString(if (op == "add") R.string.disk_ref_added_msg else R.string.disk_ref_removed_msg)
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
        Head(stringResource(R.string.disk_detail_title), File(selected).name) { Action(stringResource(R.string.action_back)) { selected = "" } }
        Panel {
            SelectionContainer { Caption(selected) }
            Caption(stringResource(R.string.disk_detail_refs, owners[selected]?.joinToString() ?: stringResource(R.string.disk_detail_none)))
            Caption(stringResource(R.string.disk_detail_actual, sizes[selected]?.let(::bytes) ?: stringResource(R.string.disk_size_unknown)))
            if (selected in refs) TextButton({ register("remove", selected) }) { Text(stringResource(R.string.disk_ref_remove_btn)) }
            if (selected !in local) TextButton({ register("add", selected) }) { Text(stringResource(R.string.disk_ref_add_btn)) }
            if (feedback.isNotBlank()) Caption(feedback)
            if (!active && !iso) Action(stringResource(R.string.disk_convert_branch_btn)) { tools(selected) }
        }
        if (active) { Caption(stringResource(R.string.disk_stop_vms_inspect)); return }
        var page by remember(selected) { mutableIntStateOf(0) }
        var version by remember(selected) { mutableIntStateOf(0) }
        if (!iso) Strip(
            listOf(
                stringResource(R.string.disk_subtab_info),
                stringResource(R.string.disk_subtab_snapshots),
                stringResource(R.string.disk_subtab_tree)
            ),
            page
        ) { page = it }
        if (page == 2) { DependencyTree(selected, paths, owners) { selected = it }; return }
        val chain by produceState("", selected, version) {
            value = withContext(Dispatchers.IO) { runCatching { tool("disk", "info", selected) }.getOrElse { it.toString() } }
        }
        if (chain.isEmpty()) SlowProgress()
        else if (page == 1 && chain.startsWith("[")) Snapshots(selected, JSONArray(chain).getJSONObject(0)) { version++; revision++ }
        else if (chain.startsWith("[")) JSONArray(chain).rows().forEachIndexed { i, node ->
            Panel {
                Caption(if (i == 0) stringResource(R.string.disk_chain_current) else stringResource(R.string.disk_chain_parent, i))
                Text(File(node.getString("filename")).name, fontWeight = FontWeight.Bold)
                Text(diskSummary(node, ctx), style = MaterialTheme.typography.bodyMedium)
            }
        } else Text(chain)
        if (!iso && page == 0 && chain.startsWith("[")) OfflineDisk(selected, JSONArray(chain))
        return
    }
    Head(stringResource(R.string.disk_shelf_title), stringResource(R.string.disk_shelf_sub)) {
        if (!active) Action("＋ " + stringResource(R.string.action_new)) { tools("") }
    }
    Strip(listOf(stringResource(R.string.disk_tab_virtual), stringResource(R.string.disk_tab_iso)), tab) { tab = it }
    TextButton({ adding = !adding }) { Text(if (adding) stringResource(R.string.action_cancel) else stringResource(R.string.disk_ref_add_toggle)) }
    if (adding) Panel {
        ALSTextField(stringResource(R.string.disk_ref_path), pathInput, path = true, trailing = { ImagePicker(iso, pathInput) { pathInput = it } }) { pathInput = it }
        Caption(stringResource(R.string.disk_ref_keep_hint))
        TextButton({ register("add", pathInput) }, enabled = pathInput.startsWith("/")) { Text(stringResource(R.string.disk_ref_add_btn)) }
    }
    if (feedback.isNotBlank()) Caption(feedback)
    Caption(
        stringResource(R.string.disk_count_summary, paths.size, bytes(sizes.values.sum())) +
            if (sizes.size < paths.size) stringResource(R.string.disk_count_partial) else ""
    )
    if (paths.isEmpty()) Blank(
        R.drawable.disc_vm,
        stringResource(R.string.disk_empty_title),
        if (iso) stringResource(R.string.disk_empty_iso, "$alsDir/iso") else stringResource(R.string.disk_empty_disk)
    )
    paths.forEach { path ->
        Panel {
            Entry(
                if (iso) R.drawable.disc_vm else R.drawable.storage, File(path).name,
                (if (path in local && path !in refs) stringResource(R.string.disk_source_local) else stringResource(R.string.disk_source_ext)) +
                    "    ·    " + (sizes[path]?.let(::bytes) ?: stringResource(R.string.disk_size_unknown))
            ) { selected = path }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Caption(owners[path]?.joinToString("   /   ") ?: stringResource(R.string.disk_unused))
        }
    }
}

@Composable
private fun DependencyTree(selected: String, paths: List<String>, owners: Map<String, List<String>>, open: (String) -> Unit) {
    val graph by produceState("", paths, selected) {
        value = withContext(Dispatchers.IO) { runCatching { tool("disk", "graph", *(paths + selected).distinct().toTypedArray()) }.getOrElse { it.toString() } }
    }
    Caption(stringResource(R.string.disk_tree_caption))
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
                Line(
                    (if (depth > 0) "↳ " else "") + File(path).name,
                    nodes.getValue(path).getString("format") + " · " + (owners[path]?.joinToString() ?: stringResource(R.string.disk_tree_unreferenced)),
                    { open(path) }
                )
                Caption((if (path == selected) stringResource(R.string.disk_tree_current) else "") + path)
            }
        }
    }
    val errors = data.getJSONObject("errors")
    errors.keys().forEach { Caption(it + " · " + errors.getString(it)) }
}

@Composable
private fun Snapshots(path: String, head: JSONObject, refresh: () -> Unit) {
    val ctx = LocalContext.current
    if (head.getString("format") != "qcow2") { Caption(stringResource(R.string.disk_snap_need_qcow2)); return }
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
                    if (op == "extract") tool("tasks", "submit", "disk", op, path, key, "$images/recovered-${System.currentTimeMillis()}.qcow2")
                        .let { ctx.getString(R.string.disk_snap_extract_submitted) }
                    else { tool("disk", op, path, key); ctx.getString(R.string.action_done) }
                }.getOrElse { it.message.orEmpty() }
            }
            busy = false
            refresh()
        }
    }
    Panel {
        Caption(stringResource(R.string.disk_snap_caption))
        ALSTextField(stringResource(R.string.disk_snap_name), name) { name = it }
        TextButton({ runOp("snapshot", name) }, enabled = !busy && name.isNotBlank()) { Text(stringResource(R.string.disk_snap_create)) }
        if (busy) SlowProgress()
        if (message.isNotEmpty()) Caption(message)
    }
    val entries = head.optJSONArray("snapshots")?.rows().orEmpty()
    if (entries.isEmpty()) Caption(stringResource(R.string.disk_snap_none))
    entries.reversed().forEach { entry ->
        val key = entry.getString("name")
        Panel {
            Text(key, fontWeight = FontWeight.Bold)
            Caption(java.util.Date(entry.optLong("date-sec") * 1000).toString())
            Row {
                TextButton({ runOp("extract", key) }, enabled = !busy) { Text(stringResource(R.string.disk_snap_extract)) }
                TextButton({ remove = key }, enabled = !busy) { Text(stringResource(R.string.action_delete)) }
            }
        }
    }
    if (remove.isNotEmpty()) AlertDialog(
        { remove = "" },
        title = { Text(stringResource(R.string.disk_snap_delete_title, remove)) },
        text = { Text(stringResource(R.string.disk_snap_delete_msg)) },
        confirmButton = { TextButton({ runOp("drop-snapshot", remove); remove = "" }) { Text(stringResource(R.string.action_delete)) } },
        dismissButton = { TextButton({ remove = "" }) { Text(stringResource(R.string.action_cancel)) } }
    )
}

@Composable
internal fun RestoreDialog(close: () -> Unit, restore: (String) -> Unit) {
    val ctx = LocalContext.current
    var path by rememberSaveable { mutableStateOf("") }
    val backups by produceState(emptyList<Pair<String, String>>()) {
        value = withContext(Dispatchers.IO) {
            rootRead("find $alsDir/backups -mindepth 2 -maxdepth 2 -name manifest.json -type f").lines().filter { it.startsWith("/") }.mapNotNull {
                runCatching {
                    val data = JSONObject(rootRead("cat " + quote(it)))
                    val config = data.getJSONObject("config")
                    File(it).parent.orEmpty() to ctx.getString(R.string.restore_media_count, config.getString("name"), data.getJSONArray("media").length())
                }.getOrNull()
            }
        }
    }
    AlertDialog(close, title = { Text(stringResource(R.string.restore_title)) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Caption(stringResource(R.string.restore_hint))
            backups.forEach { (dir, title) -> Line(title, File(dir).name, { path = dir }) }
            ALSTextField(stringResource(R.string.restore_dir_label), path, path = true) { path = it }
        }
    }, confirmButton = { TextButton({ restore(path.trim()) }, enabled = path.startsWith("/")) { Text(stringResource(R.string.restore_btn)) } },
        dismissButton = { TextButton(close) { Text(stringResource(R.string.action_cancel)) } })
}

@Composable
private fun OfflineDisk(path: String, chain: JSONArray) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val fmt = chain.getJSONObject(0).getString("format")
    val actions = remember(fmt, chain.length(), ctx) {
        buildList {
            add(ctx.getString(R.string.offline_op_map) to "map")
            if (fmt in listOf("qcow2", "qcow", "vdi", "vmdk", "vhdx", "qed")) add(ctx.getString(R.string.offline_op_check) to "check")
            if (fmt in listOf("raw", "qcow2", "qcow", "vdi", "vmdk", "vhdx", "qed", "vpc", "parallels")) add(ctx.getString(R.string.offline_op_clone) to "clone")
            add(ctx.getString(R.string.offline_op_flatten) to "flatten")
            add(ctx.getString(R.string.offline_op_grow) to "grow")
            if (chain.length() > 1) add(ctx.getString(R.string.offline_op_branch) to "branch")
        }
    }
    var op by remember(path, actions) { mutableStateOf(actions.first().first) }
    var name by remember(path) { mutableStateOf("") }
    var size by remember { mutableStateOf("") }
    var result by remember(path, op) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val code = actions.firstOrNull { it.first == op }?.second ?: actions.first().second
    val source = if (code == "branch") chain.getJSONObject(1).getString("filename") else path
    val target = "$images/$name." + (if (code == "clone") fmt else "qcow2")
    val copy = code != "map" && code != "check"
    Panel {
        ALSChoiceField(stringResource(R.string.offline_op_label), op, actions.map { it.first }) { op = it }
        if (copy) {
            ALSTextField(stringResource(R.string.offline_new_name), name) { name = it }
            if (code == "grow") ALSTextField(stringResource(R.string.offline_target_mib), size, numeric = true) { size = it }
            Caption("$source → $target")
            Caption(stringResource(R.string.offline_keep_hint))
        }
        TextButton({
            busy = true
            scope.launch {
                result = withContext(Dispatchers.IO) {
                    runCatching {
                        if (copy) {
                            val more = if (code == "grow") arrayOf(Math.multiplyExact(size.toLong(), 1048576L).toString()) else emptyArray()
                            tool("tasks", "submit", "disk", code, source, target, *more)
                            ctx.getString(R.string.offline_task_submitted)
                        } else if (code == "map") {
                            val rows = JSONArray(tool("disk", "map", source)).rows()
                            val dataLabel = ctx.getString(R.string.offline_map_data)
                            val zeroLabel = ctx.getString(R.string.offline_map_zero)
                            ctx.getString(R.string.offline_map_summary, rows.size, bytes(rows.filter { it.optBoolean("data") }.sumOf { it.getLong("length") })) +
                                rows.take(32).joinToString("") { "\n" + bytes(it.getLong("start")) + "  + " + bytes(it.getLong("length")) + " · " + if (it.optBoolean("data")) dataLabel else zeroLabel }
                        } else ctx.getString(R.string.offline_check_ok, JSONObject(tool("disk", "check", source)).optInt("check-errors"))
                    }.getOrElse { it.message.orEmpty() }
                }
                busy = false
            }
        }, enabled = !busy && (!copy || name.isNotBlank() && '/' !in name && '\n' !in name)) {
            Text(stringResource(if (copy) R.string.offline_btn_copy else R.string.offline_btn_analyze))
        }
        if (result.isNotBlank()) SelectionContainer { Caption(result) }
    }
}
