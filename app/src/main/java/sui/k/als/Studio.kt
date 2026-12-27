package sui.k.als

import android.content.Context
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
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
        Modifier.fillMaxWidth().padding(bottom = 12.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(20.dp))
            .padding(horizontal = 16.dp, vertical = 6.dp),
        content = content
    )
}

@Composable
internal fun Caption(label: String) {
    Text(
        label,
        Modifier.padding(top = 8.dp, bottom = 12.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.Medium
    )
}

@Composable
internal fun Glyph(icon: Int, tint: Color = MaterialTheme.colorScheme.primary) {
    Box(Modifier.size(40.dp).background(tint.copy(alpha = .13f), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), null, Modifier.size(22.dp), tint = tint)
    }
}

@Composable
internal fun Entry(icon: Int, title: String, detail: String, go: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = go).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Glyph(icon)
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(painterResource(R.drawable.next_vm), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun Machine(
    name: String,
    status: String,
    c: QemuGzvmConfig?,
    files: List<String>,
    running: Boolean,
    failed: Boolean,
    open: () -> Unit,
    menu: @Composable () -> Unit,
    launch: @Composable () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val os by produceState("", c) {
        value = if (c == null) "" else withContext(Dispatchers.IO) { runCatching { guestSystem(c) }.getOrDefault("") }
    }
    val badge = systemBadges[os]
    Panel {
        Row(Modifier.fillMaxWidth().clickable(onClick = open).padding(top = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            if (badge != null) Box(Modifier.size(44.dp).background(badge.second, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
                Icon(painterResource(badge.first), os, Modifier.size(28.dp), tint = Color.White)
            } else if (os.isNotEmpty()) Box(Modifier.size(44.dp).background(scheme.primaryContainer, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
                if (os == "Windows") Canvas(Modifier.size(24.dp)) {
                    val cell = size.width / 2
                    for (i in 0..3) drawRect(
                        scheme.primary,
                        androidx.compose.ui.geometry.Offset(i % 2 * cell, i / 2 * cell),
                        androidx.compose.ui.geometry.Size(cell - 2.dp.toPx(), cell - 2.dp.toPx())
                    )
                } else Text(os.take(2), fontSize = 18.sp, fontWeight = FontWeight.Bold, color = scheme.onPrimaryContainer)
            } else Glyph(R.drawable.machines)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(name, fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "●  " + status + if (os.isBlank()) "" else "  ·  $os",
                    style = MaterialTheme.typography.bodySmall,
                    color = when {
                        running -> scheme.primary
                        failed -> scheme.error
                        else -> scheme.onSurfaceVariant
                    }
                )
            }
            menu()
        }
        Text(
            files.joinToString(" · ") { it.substringAfterLast('/') }.ifEmpty {
                if (c?.extraArgs?.contains("-kernel") == true) stringResource(R.string.ed_linux_kernel)
                else stringResource(R.string.machine_no_boot_media)
            },
            Modifier.fillMaxWidth().clickable(onClick = open).padding(vertical = 12.dp),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = scheme.onSurfaceVariant
        )
        HorizontalDivider(color = scheme.outlineVariant)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 58.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (c != null) {
                Icon(painterResource(R.drawable.chip_vm), null, Modifier.size(17.dp), tint = scheme.onSurfaceVariant)
                Text(stringResource(R.string.machine_cores, c.cpuCores), style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.width(6.dp))
                Icon(painterResource(R.drawable.memory_vm), null, Modifier.size(17.dp), tint = scheme.onSurfaceVariant)
                Text(if (c.memMiB % 1024 == 0) "${c.memMiB / 1024} GiB" else "${c.memMiB} MiB", style = MaterialTheme.typography.labelLarge)
                val gpuTag = when (c.displayDevice) {
                    "virtio-gpu-kbase-pci" -> if (c.kbaseVramMiB <= 0) "Mali" else if (c.kbaseVramMiB % 1024 == 0) "Mali ${c.kbaseVramMiB / 1024}G" else "Mali ${c.kbaseVramMiB}M"
                    "virtio-gpu-gl-pci" -> "VirGL"
                    "ramfb" -> "ramfb"
                    else -> ""
                }
                if (gpuTag.isNotEmpty()) {
                    Spacer(Modifier.width(6.dp))
                    Text(gpuTag, style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.weight(1f))
            launch()
        }
    }
}

internal fun networkName(k: String, ctx: Context = ALSApplication.instance) = when (k) {
    "nat" -> ctx.getString(R.string.net_mode_nat_full)
    "host" -> ctx.getString(R.string.net_mode_host_full)
    else -> ctx.getString(R.string.net_mode_isolated_full)
}

internal data class DaemonSnapshot(
    val managerRunning: Boolean = false,
    val managerPid: Int = 0,
    val socketReady: Boolean = false,
    val powerdPid: Int = 0,
    val gpuFreqMhz: Int = 0,
    val gpuOpp: Int = -1,
    val haltPollNs: Int = -1
)

internal fun probeDaemonSnapshot(): DaemonSnapshot {
    val managerUp = ManagerService.running
    val managerPid = android.os.Process.myPid()
    val script = """
        echo "SOCK=$(grep -q 'sui.k.als.manager.v1' /proc/net/unix 2>/dev/null && echo 1 || echo 0)"
        PPID_VAL=$(pidof panvk-kbase-powerd 2>/dev/null | awk '{print $1}')
        if [ -z "${'$'}PPID_VAL" ]; then
            PPID_VAL=$(ps -ef 2>/dev/null | awk '/panvk-kbase-powerd/ && !/awk/ {print $2; exit}')
        fi
        echo "POWERD=${'$'}{PPID_VAL:-0}"
        if [ -r /sys/kernel/gzvm/halt_poll_ns ]; then
            echo "HALT_POLL=$(cat /sys/kernel/gzvm/halt_poll_ns 2>/dev/null || echo -1)"
        fi
        if [ -r /proc/gpufreqv2/gpufreq_status ]; then
            grep -m1 '\[GPU   OPP\]' /proc/gpufreqv2/gpufreq_status 2>/dev/null || true
        fi
    """.trimIndent()
    var sockReady = false
    var powerdPid = 0
    var freqMhz = 0
    var opp = -1
    var haltPollNs = -1
    runCatching {
        val out = rootRead(script)
        for (line in out.lines()) {
            when {
                line.startsWith("SOCK=") -> sockReady = line.removePrefix("SOCK=").trim() == "1"
                line.startsWith("POWERD=") -> powerdPid = line.removePrefix("POWERD=").trim().toIntOrNull() ?: 0
                line.startsWith("HALT_POLL=") -> haltPollNs = line.removePrefix("HALT_POLL=").trim().toIntOrNull() ?: -1
                line.contains("Freq:") -> {
                    Regex("""Index:\s*(\d+)""").find(line)?.groupValues?.get(1)?.toIntOrNull()?.let { opp = it }
                    Regex("""Freq:\s*(\d+)""").find(line)?.groupValues?.get(1)?.toIntOrNull()?.let { freqMhz = it / 1000 }
                }
            }
        }
    }
    return DaemonSnapshot(managerUp, managerPid, sockReady || managerUp, powerdPid, freqMhz, opp, haltPollNs)
}

@Composable
internal fun DaemonStatusCard(
    snapshot: DaemonSnapshot?,
    liveWorkers: List<Pair<Int, Int>>,
    showGzvm: Boolean,
    onStartManager: () -> Unit
) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    Caption(stringResource(R.string.daemon_section))
    Panel {
        if (snapshot == null) {
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.daemon_probing), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
            return@Panel
        }
        val workerDetail = if (liveWorkers.isEmpty()) {
            stringResource(R.string.daemon_workers_idle)
        } else {
            val items = liveWorkers.joinToString(", ") { (slot, pid) ->
                ctx.getString(R.string.daemon_worker_item, slot + 1, pid)
            }
            stringResource(R.string.daemon_workers_active, liveWorkers.size, items)
        }
        Line(
            title = stringResource(R.string.daemon_manager_title),
            note = (if (snapshot.managerRunning) stringResource(R.string.daemon_running_pid, snapshot.managerPid) else stringResource(R.string.daemon_not_running)) +
                (if (snapshot.socketReady) stringResource(R.string.daemon_rpc_ready) else "") +
                "\n$workerDetail"
        ) {
            if (!snapshot.managerRunning) {
                TextButton(onStartManager) { Text(stringResource(R.string.start)) }
            } else {
                Text(stringResource(R.string.vm_status_running), style = MaterialTheme.typography.labelMedium, color = scheme.primary, fontWeight = FontWeight.SemiBold)
            }
        }
        if (showGzvm && snapshot.haltPollNs >= 0) {
            Line(
                title = stringResource(R.string.daemon_gzvm_poll),
                note = if (snapshot.haltPollNs > 0) stringResource(R.string.daemon_gzvm_poll_on, snapshot.haltPollNs / 1000) else stringResource(R.string.daemon_off)
            ) {
                Text(
                    if (snapshot.haltPollNs > 0) "${snapshot.haltPollNs / 1000} µs" else stringResource(R.string.daemon_off_short),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (snapshot.haltPollNs > 0) scheme.primary else scheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
        if (snapshot.powerdPid > 0) {
            val powerdNote = buildString {
                append("PID ${snapshot.powerdPid}")
                if (snapshot.gpuFreqMhz > 0) {
                    append(" · ${snapshot.gpuFreqMhz} MHz")
                    if (snapshot.gpuOpp >= 0) append(" (OPP ${snapshot.gpuOpp})")
                }
            }
            Line(
                title = stringResource(R.string.daemon_powerd_title),
                note = powerdNote
            ) {
                Text(stringResource(R.string.vm_status_running), style = MaterialTheme.typography.labelMedium, color = scheme.primary, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
internal fun Driver(status: String, enabled: Boolean, details: () -> Unit, change: (String) -> Unit, importFile: (String) -> Unit) {
    val ctx = LocalContext.current
    val fields = status.split(" ").associate { it.substringBefore("=") to it.substringAfter("=") }
    val choices = mapOf(
        "auto" to stringResource(R.string.driver_policy_auto),
        "system" to stringResource(R.string.driver_policy_system),
        "builtin" to stringResource(R.string.driver_policy_builtin),
        "imported" to stringResource(R.string.driver_policy_imported)
    )
    var choosing by rememberSaveable { mutableStateOf(false) }
    var importing by rememberSaveable { mutableStateOf(false) }
    var path by rememberSaveable { mutableStateOf("") }
    Caption(stringResource(R.string.driver_section))
    Panel {
        Entry(
            R.drawable.chip_vm,
            stringResource(R.string.driver_title),
            if ("source" in fields) moduleSummary(status, ctx).substringBefore("\n") else stringResource(R.string.driver_read_error),
            details
        )
        if (fields["blocked"] == "yes") Text(stringResource(R.string.driver_auto_blocked), color = MaterialTheme.colorScheme.error)
        if (enabled) {
            Line(stringResource(R.string.driver_policy), click = { choosing = !choosing }) {
                Text(choices[fields["policy"]] ?: stringResource(R.string.action_select), color = MaterialTheme.colorScheme.primary)
                Icon(painterResource(R.drawable.expand_more), null)
            }
            if (choosing) choices.forEach { (key, title) ->
                Row(Modifier.fillMaxWidth().clickable { choosing = false; if (key != fields["policy"]) change(key) }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(fields["policy"] == key, { choosing = false; if (key != fields["policy"]) change(key) })
                    Text(title)
                }
            }
            TextButton({ importing = !importing }) { Text(stringResource(if (importing) R.string.driver_import_cancel else R.string.driver_import_open)) }
            if (importing) {
                ALSTextField(
                    stringResource(R.string.driver_module_path),
                    path,
                    path = true,
                    trailing = { ImagePicker(path = path, module = true) { path = it } },
                    supporting = stringResource(R.string.driver_module_hint)
                ) { path = it }
                Button({ importFile(path) }, enabled = path.startsWith("/") && path.endsWith(".ko")) {
                    Text(stringResource(R.string.driver_import_btn))
                }
            }
        } else Text(stringResource(R.string.driver_stop_vms_hint), Modifier.padding(bottom = 12.dp))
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
