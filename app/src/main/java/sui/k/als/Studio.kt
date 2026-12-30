package sui.k.als

import android.content.Context
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import sui.k.als.ui.*
import sui.k.als.qemu.gzvm.*
import kotlinx.coroutines.*

@Composable
internal fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(bottom = 8.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 4.dp),
        content = content
    )
}

@Composable
internal fun Caption(label: String) {
    Text(
        label,
        Modifier.padding(top = 6.dp, bottom = 6.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.Medium
    )
}

@Composable
internal fun Glyph(icon: Int, tint: Color = MaterialTheme.colorScheme.primary) {
    Icon(painterResource(icon), null, Modifier.size(21.dp), tint = tint)
}

@Composable
internal fun Entry(icon: Int, title: String, detail: String = "", go: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = go).heightIn(min = 54.dp).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Glyph(icon, MaterialTheme.colorScheme.onSurfaceVariant)
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        if (detail.isNotBlank()) Text(
            detail, Modifier.widthIn(max = 130.dp), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis
        )
        Icon(painterResource(R.drawable.next_vm), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun PageTitle(label: String, action: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(bottom = 12.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
        action()
    }
}

@Composable
internal fun NewButton(enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick, enabled = enabled, contentPadding = PaddingValues(horizontal = 16.dp)) {
        Icon(painterResource(R.drawable.lu_plus), null, Modifier.size(18.dp))
        Spacer(Modifier.width(5.dp))
        Text(stringResource(R.string.action_new))
    }
}

@Composable
internal fun Machine(
    name: String,
    status: String,
    c: QemuGzvmConfig?,
    networkLabel: String?,
    files: List<String>,
    running: Boolean,
    failed: Boolean,
    transitioning: Boolean,
    open: () -> Unit,
    shortcuts: @Composable () -> Unit,
    launch: @Composable () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val os by produceState("", c) {
        value = if (c == null) "" else withContext(Dispatchers.IO) { runCatching { guestSystem(c) }.getOrDefault("") }
    }
    val dark = isSystemInDarkTheme()
    val signal = when {
        failed -> scheme.error
        transitioning -> scheme.pendingColor
        running -> scheme.runningColor
        else -> scheme.onSurfaceVariant
    }
    val color by animateColorAsState(signal, label = "power")
    val badge = systemBadges[os]
    Surface(
        Modifier.fillMaxWidth().padding(bottom = 16.dp),
        color = scheme.surfaceContainerLow, shape = RoundedCornerShape(14.dp),
        border = if (dark) null else BorderStroke(1.dp, scheme.outlineVariant),
        tonalElevation = 0.dp
    ) {
        Column {
            Column(Modifier.fillMaxWidth().background(if (dark) Color(0xFF1C222B) else scheme.surfaceContainerLow).clickable(onClick = open)
                .padding(horizontal = 18.dp, vertical = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(badge?.first ?: R.drawable.lu_server), os.ifBlank { null }, Modifier.size(32.dp),
                        tint = badge?.second?.let { if (dark && it.luminance() < .18f) lerp(it, Color.White, .5f) else it } ?: scheme.onSurface)
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(name, color = scheme.onSurface, fontSize = 23.sp, lineHeight = 29.sp,
                            fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (os.isNotBlank() && !name.contains(os, ignoreCase = true))
                            Text(os, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    }
                    Box(Modifier.size(8.dp).background(color, CircleShape))
                    Spacer(Modifier.width(6.dp))
                    AnimatedContent(status, label = "power state") { state ->
                        Text(state, color = color, style = MaterialTheme.typography.labelMedium)
                    }
                }
                if (c != null) {
                    val ram = if (c.memMiB % 1024 == 0) "${c.memMiB / 1024} GiB" else "${c.memMiB} MiB"
                    val gpu = when (c.launchDisplay) {
                        "virtio-gpu-kbase-pci" -> if (c.kbaseVramMiB <= 0) "Mali" else "Mali ${c.kbaseVramMiB}M"
                        "virtio-gpu-gl-pci" -> "VirGL"
                        "ramfb" -> "ramfb"
                        "off" -> "—"
                        else -> "VirtIO"
                    }
                    HorizontalDivider(Modifier.padding(vertical = 14.dp), color = scheme.outlineVariant)
                    Row(Modifier.fillMaxWidth()) {
                        listOf("vCPU" to c.cpuCores.toString(), "RAM" to ram, "GPU" to gpu).forEach { (label, value) ->
                            Column(Modifier.weight(1f)) {
                                Text(label, color = scheme.onSurfaceVariant, fontSize = 12.sp, lineHeight = 16.sp)
                                Text(value, color = scheme.onSurface, fontFamily = FontFamily.Monospace, fontSize = 16.sp,
                                    lineHeight = 24.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
            }
            @Composable fun detail(icon: Int, value: String, extra: String? = null) {
                Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(icon), null, Modifier.size(18.dp), tint = scheme.onSurfaceVariant)
                    Text(value, Modifier.padding(start = 10.dp).weight(1f), style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (extra != null) Text(extra, Modifier.padding(start = 6.dp), color = scheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                }
            }
            Column(Modifier.fillMaxWidth().clickable(onClick = open).padding(horizontal = 18.dp, vertical = 10.dp)) {
                detail(R.drawable.lu_hard_drive, files.joinToString(" · ") { it.substringAfterLast('/') }.ifEmpty {
                    stringResource(if (c?.extraArgs?.contains("-kernel") == true) R.string.ed_linux_kernel else R.string.machine_no_boot_media)
                })
                if (c != null) detail(R.drawable.lu_network, when {
                    !c.network -> stringResource(R.string.ed_net_disconnected)
                    else -> networkLabel ?: c.networks.joinToString(" / ") { it.uppercase() }
                }, c.netPrefix.takeIf { c.network && it.isNotBlank() }?.plus(".0/24"))
            }
            HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = scheme.outlineVariant)
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row { shortcuts() }
                launch()
            }
        }
    }
}

@Composable
internal fun Shortcut(icon: Int, label: Int, go: () -> Unit) {
    TextButton(go, contentPadding = PaddingValues(horizontal = 9.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)) {
        Icon(painterResource(icon), null, Modifier.size(17.dp))
        Spacer(Modifier.width(6.dp))
        Text(stringResource(label), style = MaterialTheme.typography.labelMedium)
    }
}

internal fun networkName(k: String, ctx: Context = ALSApplication.instance) = when (k) {
    "nat" -> ctx.getString(R.string.net_mode_nat_full)
    "host" -> ctx.getString(R.string.net_mode_host_full)
    else -> ctx.getString(R.string.net_mode_isolated_full)
}

@Composable
internal fun DaemonStatusCard(
    liveWorkers: List<sui.k.als.qemu.vm.VMInstance>,
    onStopManager: () -> Unit,
    onStartManager: () -> Unit
) {
    val state by ManagerService.status.collectAsState()
    val scheme = MaterialTheme.colorScheme
    val starting = state == ManagerService.Status.Starting
    val pid by ManagerService.pid.collectAsState()
    val failure by ManagerService.lastFailure.collectAsState()
    val ready = state == ManagerService.Status.Ready
    Surface(color = if (isSystemInDarkTheme()) Color(0xFF192128) else scheme.surfaceContainerLow,
        contentColor = scheme.onSurface, shape = RoundedCornerShape(14.dp),
        border = if (isSystemInDarkTheme()) null else BorderStroke(1.dp, scheme.outlineVariant)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Glyph(R.drawable.lu_server, scheme.onSurfaceVariant)
                Text(stringResource(R.string.daemon_manager_title), Modifier.weight(1f), fontWeight = FontWeight.Bold)
                if (state == ManagerService.Status.Stopping) Text(stringResource(R.string.service_stopping))
                else if (ready || starting) {
                    val tint = if (ready) scheme.runningColor else scheme.pendingColor
                    Box(Modifier.size(8.dp).background(tint, CircleShape))
                    Text(if (ready) "root · UID 0" else stringResource(R.string.vm_status_starting),
                        color = tint, style = MaterialTheme.typography.labelLarge)
                    TextButton(onStopManager, enabled = ready) {
                        Text(stringResource(R.string.daemon_stop), color = scheme.error)
                    }
                } else FilledTonalButton(onStartManager) { Text(stringResource(R.string.start)) }
            }
            HorizontalDivider(Modifier.padding(vertical = 13.dp), color = scheme.outlineVariant)
            Row {
                @Composable fun RowScope.cell(key: String, value: String, tint: Color = scheme.onSurface) {
                    Column(Modifier.weight(1f)) {
                        Text(key, color = scheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                        Text(value, style = MaterialTheme.typography.titleSmall, color = tint, modifier = Modifier.padding(top = 3.dp))
                    }
                }
                cell("PID", if (ready && pid > 0) pid.toString() else "—")
                cell("RPC", stringResource(when (state) {
                    ManagerService.Status.Stopped -> R.string.daemon_not_running
                    ManagerService.Status.Stopping -> R.string.service_stopping
                    ManagerService.Status.Disconnected -> R.string.service_disconnected
                    ManagerService.Status.Ready -> R.string.manage_ready
                    else -> R.string.manage_pending
                }),
                    if (ready) scheme.runningColor else if (starting) scheme.pendingColor else scheme.error)
                cell(stringResource(R.string.manage_workers), "${liveWorkers.size} / 2")
            }
            if (state == ManagerService.Status.Stopped && ManagerService.paused(androidx.compose.ui.platform.LocalContext.current)) {
                Text(stringResource(R.string.manager_paused), color = scheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
            }
            if (state == ManagerService.Status.Disconnected) {
                failure?.let { Text(it, color = scheme.error, style = MaterialTheme.typography.bodySmall) }
            }
            liveWorkers.forEach { worker ->
                val uid = worker.verifiedUid
                if (uid != null && worker.pid > 0) {
                    Text(stringResource(R.string.daemon_worker_item, worker.slot + 1, worker.pid) + " · UID $uid",
                        style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
    }
    Spacer(Modifier.height(12.dp))
}

@Composable
internal fun Driver(status: String, enabled: Boolean, details: () -> Unit, change: (String) -> Unit, importFile: (String) -> Unit) {
    val fields = status.split(" ").associate { it.substringBefore("=") to it.substringAfter("=") }
    val choices = mapOf(
        "auto" to stringResource(R.string.driver_policy_auto),
        "system" to stringResource(R.string.driver_policy_system),
        "builtin" to stringResource(R.string.driver_policy_builtin),
        "imported" to stringResource(R.string.driver_policy_imported)
    )
    var path by rememberSaveable { mutableStateOf("") }
    Panel {
        Entry(R.drawable.lu_cpu, stringResource(R.string.driver_title), go = details)
        if ("source" !in fields) Text(stringResource(R.string.driver_read_error), color = MaterialTheme.colorScheme.error)
        if (fields["blocked"] == "yes") Text(stringResource(R.string.driver_auto_blocked), color = MaterialTheme.colorScheme.error)
        if (enabled) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            DisclosureRow(R.drawable.lu_sliders_horizontal, stringResource(R.string.driver_policy),
                choices[fields["policy"]] ?: stringResource(R.string.action_select)) { close ->
                choices.forEach { (key, title) ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable {
                        close()
                        if (key != fields["policy"]) change(key)
                    }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(fields["policy"] == key, null, Modifier.padding(horizontal = 12.dp))
                        Text(title)
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            DisclosureRow(R.drawable.lu_plus, stringResource(R.string.driver_import_open)) {
                ALSTextField(
                    stringResource(R.string.driver_module_path),
                    path,
                    path = true,
                    trailing = { ImagePicker(path = path, module = true) { path = it } },
                    supporting = null
                ) { path = it }
                Button({ importFile(path) }, enabled = path.startsWith("/") && path.endsWith(".ko")) {
                    Text(stringResource(R.string.driver_import_btn))
                }
            }
        } else Text(stringResource(R.string.driver_stop_vms_hint), Modifier.padding(bottom = 8.dp))
    }
}

internal fun moduleSummary(status: String, ctx: Context = ALSApplication.instance): String {
    val fields = status.trim().split(Regex("\\s+")).associate { it.substringBefore("=") to it.substringAfter("=") }
    fun label(key: String) = when (fields[key]) {
        "auto" -> ctx.getString(R.string.driver_src_auto)
        "builtin" -> ctx.getString(R.string.driver_src_builtin)
        "builtin_prev" -> ctx.getString(R.string.driver_src_builtin_prev)
        "system" -> ctx.getString(R.string.driver_src_system)
        "imported" -> ctx.getString(R.string.driver_src_imported)
        else -> ctx.getString(R.string.driver_src_unknown)
    }
    return buildString {
        appendLine(
            if (fields["refs"] == "missing") ctx.getString(R.string.driver_not_loaded)
            else label("source") + " · " + ctx.getString(if (fields["refs"] == "0") R.string.res_port_idle else R.string.driver_in_use)
        )
        appendLine("${ctx.getString(R.string.driver_summary_policy)}    ${label("policy")}")
        appendLine("${ctx.getString(R.string.driver_summary_autoload)}    ${ctx.getString(if (fields["blocked"] == "yes") R.string.driver_summary_paused else R.string.driver_summary_allowed)}")
        appendLine("${ctx.getString(R.string.driver_summary_file)}    gzvm.ko")
        fields["build"]?.takeIf { it.length >= 8 }?.let { append("${ctx.getString(R.string.driver_summary_build)}    ${it.take(8)}") }
    }.trim()
}

// Simple Icons 13.21.0, CC0-1.0. See docs/guest-icons.md.
private val systemBadges = mapOf(
    "Windows" to (R.drawable.os_windows to Color(0xFF0078D4)),
    "Linux" to (R.drawable.os_linux to Color(0xFF3B4252)),
    "EndeavourOS" to (R.drawable.os_endeavouros to Color(0xFF7952B3)),
    "PopOS" to (R.drawable.os_popos to Color(0xFF48B9C7)),
    "Armbian" to (R.drawable.os_armbian to Color(0xFFD00000)),
    "OpenWrt" to (R.drawable.os_openwrt to Color(0xFF00B5E2)),
    "PostmarketOS" to (R.drawable.os_postmarketos to Color(0xFF009900)),
    "Oracle" to (R.drawable.os_oracle to Color(0xFFC74634)),
    "Deepin" to (R.drawable.os_deepin to Color(0xFF0081FF)),
    "Zorin" to (R.drawable.os_zorin to Color(0xFF15A6F0)),
    "Raspbian" to (R.drawable.os_raspbian to Color(0xFFA22846)),
    "ChromeOS" to (R.drawable.os_chromeos to Color(0xFF4285F4)),
    "Ubuntu" to (R.drawable.os_ubuntu to Color(0xFFE95420)),
    "Alpine" to (R.drawable.os_alpinelinux to Color(0xFF0D597F)),
    "Debian" to (R.drawable.os_debian to Color(0xFFA81D33)),
    "Fedora" to (R.drawable.os_fedora to Color(0xFF294172)),
    "Arch" to (R.drawable.os_archlinux to Color(0xFF1793D1)),
    "Manjaro" to (R.drawable.os_manjaro to Color(0xFF20775B)),
    "CentOS" to (R.drawable.os_centos to Color(0xFF932279)),
    "Rocky" to (R.drawable.os_rockylinux to Color(0xFF08795D)),
    "AlmaLinux" to (R.drawable.os_almalinux to Color(0xFF196B88)),
    "RedHat" to (R.drawable.os_redhat to Color(0xFFB80000)),
    "openSUSE" to (R.drawable.os_opensuse to Color(0xFF387A24)),
    "Kali" to (R.drawable.os_kalilinux to Color(0xFF3672A0)),
    "Mint" to (R.drawable.os_linuxmint to Color(0xFF488735)),
    "Gentoo" to (R.drawable.os_gentoo to Color(0xFF54487A)),
    "FreeBSD" to (R.drawable.os_freebsd to Color(0xFFA01810)),
    "OpenBSD" to (R.drawable.os_openbsd to Color(0xFF946900)),
    "NetBSD" to (R.drawable.os_netbsd to Color(0xFF97491D)),
    "Android" to (R.drawable.os_android to Color(0xFF188347)),
    "NixOS" to (R.drawable.os_nixos to Color(0xFF486CAD)),
    "Void" to (R.drawable.os_voidlinux to Color(0xFF465F39)),
    "Artix" to (R.drawable.os_artixlinux to Color(0xFF297AA0))
)
