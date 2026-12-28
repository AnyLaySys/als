package sui.k.als

import android.content.Context
import androidx.compose.ui.text.style.TextOverflow
import com.patrykandpatrick.vico.compose.cartesian.*
import com.patrykandpatrick.vico.compose.cartesian.data.*
import com.patrykandpatrick.vico.compose.cartesian.layer.*
import com.patrykandpatrick.vico.compose.common.Fill
import androidx.activity.compose.BackHandler
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import org.json.*
import sui.k.als.qemu.gzvm.*
import sui.k.als.qemu.vm.*
import sui.k.als.ui.*
import java.io.File

internal fun stamp(t: Long, pattern: String = "MM/dd  HH:mm:ss") = android.text.format.DateFormat.format(pattern, t).toString()
internal fun bytes(n: Long): String = when {
    n >= 1073741824 -> "%.1f GiB".format(n / 1073741824.0)
    n >= 1048576 -> "%.1f MiB".format(n / 1048576.0)
    n >= 1024 -> "%.1f KiB".format(n / 1024.0)
    else -> "$n B"
}
internal fun JSONArray.rows() = List(length()) { getJSONObject(it) }

@Composable
internal fun Strip(names: List<String>, index: Int, change: (Int) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        names.forEachIndexed { i, label ->
            SegmentedButton(selected = index == i, onClick = { change(i) }, icon = {},
                shape = SegmentedButtonDefaults.itemShape(i, names.size, RoundedCornerShape(8.dp)),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)) {
                Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun Action(label: String, go: () -> Unit) {
    FilledTonalButton(onClick = go, contentPadding = PaddingValues(horizontal = 14.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun Blank(icon: Int, title: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Glyph(icon)
        Text(title, Modifier.padding(top = 14.dp), fontWeight = FontWeight.Bold)
    }
}

private data class Reading(val time: Long, val cpu: Long, val total: Long, val memory: Long, val limit: Long, val uptime: Long, val sent: Long, val received: Long)
private data class Point(val cpu: Float?, val rss: Long, val uptime: Long, val sent: Long?, val received: Long?)
private class Sampler : java.io.Closeable {
    private val process = ProcessBuilder(su, "-c", "exec sh 2>/dev/null").start()
    private val input = process.inputStream.bufferedReader()
    private val output = process.outputStream.bufferedWriter()
    override fun close() { process.destroy(); output.close(); input.close() }
    fun sample(pid: Int, taps: List<String>): Reading {
        val script = if (pid == 0) "head -1 /proc/stat; head -3 /proc/meminfo" else
            "cat /proc/$pid/stat" + taps.joinToString("") { "; cat /sys/class/net/$it/statistics/rx_bytes /sys/class/net/$it/statistics/tx_bytes" }
        output.write("$script; echo END\n")
        output.flush()
        val lines = buildList<String> {
            while (true) {
                val line = input.readLine() ?: error(appStr(R.string.mon_sampler_exited))
                if (line == "END") break
                add(line)
            }
        }
        val now = android.os.SystemClock.elapsedRealtime()
        if (pid == 0) {
            val ticks = lines.first().trim().split(Regex(" +")).drop(1).take(8).map { it.toLong() }
            fun kib(i: Int) = lines[i].filter(Char::isDigit).toLong() * 1024
            return Reading(
                now, ticks.sum() - ticks[3] - ticks[4], ticks.sum(), kib(1) - kib(3), kib(1), now,
                android.net.TrafficStats.getTotalTxBytes(), android.net.TrafficStats.getTotalRxBytes()
            )
        }
        val f = lines.first().substringAfterLast(") ").split(' ')
        val counters = lines.drop(1).map { it.toLong() }.chunked(2)
        check(counters.size == taps.size)
        return Reading(
            now, f[11].toLong() + f[12].toLong(), 0, f[21].toLong() * android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE), 0,
            now - f[19].toLong() * 1000 / android.system.Os.sysconf(android.system.OsConstants._SC_CLK_TCK),
            counters.sumOf { it[0] }, counters.sumOf { it[1] }
        )
    }
}

@Composable
private fun Plot(label: String, value: String, values: List<Float>, tint: Color, minimum: Float = 1f) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.padding(vertical = 10.dp)) {
        Text(label, color = c.onSurfaceVariant, fontSize = 13.sp)
        Text(value, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        if (values.size < 2) {
            Spacer(Modifier.height(52.dp))
            return@Column
        }
        // Defer Vico setup until there is a segment to draw.
        val model = remember(values) {
            CartesianChartModel(LineCartesianLayerModel.build {
                series((40 - values.size until 40).toList(), values)
            })
        }
        val line = LineCartesianLayer.rememberLine(LineCartesianLayer.LineFill.single(Fill(tint)))
        val upper = maxOf(minimum, values.maxOrNull() ?: 0f)
        val bounds = remember(upper) {
            CartesianLayerRangeProvider.fixed(0.0, 39.0, 0.0, upper.toDouble())
        }
        CartesianChartHost(
            chart = rememberCartesianChart(rememberLineCartesianLayer(
                lineProvider = LineCartesianLayer.LineProvider.series(line), rangeProvider = bounds)),
            model = model,
            modifier = Modifier.fillMaxWidth().height(52.dp).padding(vertical = 6.dp),
            scrollState = rememberVicoScrollState(scrollEnabled = false)
        )
    }
}

@Composable
private fun Performance(names: Map<String, String?>, target: String, select: (String) -> Unit, exec: (Array<String>) -> Unit) {
    val ctx = LocalContext.current
    val workers = VMRuntime.workers.filter { it.busy && it.currentLaunch?.profileId != null }
    val ids = workers.map { it.currentLaunch!!.profileId!! } + ""
    val index = ids.indexOf(target).coerceAtLeast(0)
    val w = workers.getOrNull(index)
    val pid = w?.pid ?: 0
    val launch = w?.currentLaunch
    val network = remember(launch) {
        launch?.takeIf { it.backend == VMBackend.Gzvm }?.let { parseQemuGzvmConfigJson(it.configuration) }
            ?.takeIf { it.network }
    }
    val switch = network?.usesSwitch == true
    val taps = remember(launch, network, w) {
        when {
            switch || w == null -> emptyList()
            launch?.backend == VMBackend.Gunyah ->
                if (JSONObject(launch.configuration).optBoolean("network", true)) listOf("tap0") else emptyList()
            else -> network?.networks.orEmpty().map { "tap" + VMNetwork.index(w.slot, it) }
        }
    }
    val activity = ctx as androidx.activity.ComponentActivity
    var pause by rememberSaveable { mutableStateOf(false) }
    var points by remember(launch, pid) { mutableStateOf(listOf<Point>()) }
    var note by remember(launch, pid) { mutableStateOf("") }
    LaunchedEffect(launch, pid, pause, w?.state) {
        if (pause || w != null && (pid <= 0 || w.state != VMRunState.Running)) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            activity.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
                val sampler = runCatching { Sampler() }.getOrNull() ?: run { note = ctx.getString(R.string.mon_perf_read_fail); return@repeatOnLifecycle }
                sampler.use {
                    var prev: Reading? = null
                    var next = android.os.SystemClock.elapsedRealtime()
                    while (isActive) {
                        val r = runCatching { sampler.sample(pid, taps).let { reading ->
                            val nic = if (switch && w != null) UserSwitch.live(w.slot)?.nics?.firstOrNull() else null
                            if (nic != null) reading.copy(sent = nic.txBytes, received = nic.rxBytes) else reading
                        } }.getOrNull()
                        val old = prev
                        if (r == null) {
                            note = ctx.getString(R.string.mon_perf_temp_fail)
                        } else {
                            val ms = (r.time - (old?.time ?: 0)).coerceAtLeast(1)
                            val cpu = old?.let {
                                100f * (r.cpu - it.cpu) / if (pid == 0) (r.total - it.total).coerceAtLeast(1).toFloat()
                                else (ms * android.system.Os.sysconf(android.system.OsConstants._SC_CLK_TCK) / 1000f).coerceAtLeast(1f)
                            }
                            fun rate(n: Long) = (1000 * n.coerceAtLeast(0) / ms)
                            points = (points + Point(
                                cpu, r.memory, r.uptime,
                                old?.takeIf { it.sent >= 0 && r.sent >= it.sent }?.let { rate(r.sent - it.sent) },
                                old?.takeIf { it.received >= 0 && r.received >= it.received }?.let { rate(r.received - it.received) }
                            )).takeLast(40)
                            note = stamp(System.currentTimeMillis(), "HH:mm:ss") + "   ·   " +
                                if (pid == 0) ctx.getString(R.string.mon_phys_mem, bytes(r.limit)) else ctx.getString(R.string.mon_pid, pid)
                        }
                        prev = r
                        next += 1000
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (next < now) next = now + 1000
                        delay(next - now)
                    }
                }
            }
        }
    }
    val last = points.lastOrNull()
    val hostLabel = stringResource(R.string.mon_host)
    Column(Modifier.verticalScroll(rememberScrollState())) {
        if (workers.isNotEmpty()) Strip(ids.map { if (it.isEmpty()) hostLabel else names[it] ?: it.take(6) }, index) { select(ids[it]) }
        val c = MaterialTheme.colorScheme
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(if (w == null) R.string.mon_host_uptime else R.string.mon_vm_uptime), fontSize = 12.sp, color = c.onSurfaceVariant)
                    Text(
                        last?.let { android.text.format.DateUtils.formatElapsedTime(it.uptime.coerceAtLeast(0) / 1000) } ?: "—",
                        fontSize = 24.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold
                    )
                }
                Action(stringResource(if (pause) R.string.mon_resume else R.string.mon_pause)) { pause = !pause }
            }
            Text(if (pause) stringResource(R.string.mon_paused_prefix, note) else note, color = c.onSurfaceVariant, fontSize = 12.sp)
            HorizontalDivider(Modifier.padding(top = 10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Column(Modifier.weight(1f)) {
                    Plot(stringResource(if (w == null) R.string.mon_cpu_host else R.string.mon_cpu_vm), last?.cpu?.let { "%.1f %%".format(it) } ?: "—", points.mapNotNull { it.cpu }, c.primary, 100f)
                }
                Column(Modifier.weight(1f)) {
                    Plot(stringResource(if (w == null) R.string.mon_mem_host else R.string.mon_mem_vm), last?.let { bytes(it.rss) } ?: "—", points.map { it.rss.toFloat() }, if (isSystemInDarkTheme()) Color(0xff37ada1) else c.tertiary)
                }
            }
        }
        if (w == null || switch || taps.isNotEmpty()) Panel {
            Text(
                if (w == null) stringResource(R.string.mon_net_host) else stringResource(R.string.mon_net_vm, if (switch) "gVisor" else taps.joinToString(" + ")),
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Column(Modifier.weight(1f)) { Plot(stringResource(R.string.mon_net_rx), last?.received?.let { bytes(it) + "/s" } ?: "—", points.mapNotNull { it.received?.toFloat() }, c.primary) }
                Column(Modifier.weight(1f)) { Plot(stringResource(R.string.mon_net_tx), last?.sent?.let { bytes(it) + "/s" } ?: "—", points.mapNotNull { it.sent?.toFloat() }, c.pendingColor) }
            }
        } else Caption(stringResource(R.string.mon_no_net_iface))
        if (w != null) Action(stringResource(R.string.mon_collect_diag)) { exec(arrayOf("diagnose", ids[index])) }
    }
}

private val prefix = Regex("""^(\d{10}(?:\.\d+|\d{3})) ([VDIWEF])/([^ :]+)(?: \[[^]]+])?: ?""")
private data class Event(val time: String, val level: String, val source: String, val message: String, val ms: Long = 0) {
    val error get() = level == "E" || level == "F"
    override fun toString() = "$time $level/$source $message"
}
private fun event(line: String): Event {
    val m = prefix.find(line) ?: return Event("", "", "", line)
    val (raw, level, source) = m.destructured
    val t = if ('.' in raw) (raw.toDouble() * 1000).toLong() else raw.toLong()
    return Event(stamp(t, "HH:mm:ss"), level, source, line.drop(m.value.length), t)
}
private fun records(lines: List<String>): List<Event> = buildList {
    var header: Event? = null
    val message = StringBuilder()
    fun flush() {
        header?.let { add(it.copy(message = message.toString())) }
        message.clear()
    }
    for (line in lines) {
        val row = event(line)
        if (row.level.isNotEmpty() || header == null || message.length > 8192) {
            flush()
            header = row
        } else message.appendLine()
        message.append(row.message)
    }
    flush()
}
private fun tail(file: File, limit: Int): List<String> {
    return java.io.RandomAccessFile(file, "r").use { f ->
        val length = f.length()
        val offset = (length - limit).coerceAtLeast(0)
        f.seek(offset)
        val data = ByteArray((length - offset).toInt())
        f.readFully(data)
        data.decodeToString().lines().drop(if (offset > 0) 1 else 0).filter { it.isNotBlank() }
    }
}
@Composable
private fun EventLine(e: Event, wrap: Boolean) {
    val c = MaterialTheme.colorScheme
    val tint = when {
        e.error -> c.error
        e.level == "W" -> c.pendingColor
        else -> c.primary
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        if (e.source.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(e.level + "  " + e.source, Modifier.weight(1f), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = tint)
            Text(e.time, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = c.onSurfaceVariant)
        }
        Text(e.message, if (wrap) Modifier else Modifier.horizontalScroll(rememberScrollState()), fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp, color = if (e.error) tint else c.onSurface)
    }
    HorizontalDivider(color = c.outlineVariant)
}

private data class LogVersion(val file: File, val inode: Long, val size: Long, val seconds: Long, val nanos: Long)

private fun version(file: File) = android.system.Os.stat(file.path).run {
    LogVersion(file, st_ino, st_size, st_mtim.tv_sec, st_mtim.tv_nsec)
}

private data class SearchResult(val events: List<Event>, val firstError: Int, val truncated: Boolean)

private fun filterLog(data: List<Event>, query: String, level: Int, from: String, until: String, cleared: Long): SearchResult {
    var first = -1
    var length = -1L
    val events = buildList {
        for (e in data) {
            if ((cleared != 0L && e.ms <= cleared) || (from.isNotEmpty() && e.time < from) ||
                (until.isNotEmpty() && e.time.take(until.length) > until) ||
                (level != 0 && !eLevel(e, level)) || (query.isNotEmpty() && !e.toString().contains(query, true))) continue
            if (first < 0 && e.error) first = size
            length += e.time.length + e.level.length + e.source.length + e.message.length + 5L
            add(e)
        }
    }
    return SearchResult(events, first, length > 200000)
}

private fun copyLog(lines: List<Event>) = buildString {
    for (line in lines) {
        if (isNotEmpty()) appendLine()
        val text = line.toString()
        append(text, 0, minOf(text.length, 200000 - length))
        if (length >= 200000) break
    }
}

@Composable
internal fun Reader(id: String, title: String, close: () -> Unit) {
    val ctx = LocalContext.current
    val lifecycle = (ctx as androidx.activity.ComponentActivity).lifecycle
    val log by produceState<RunFiles?>(null, id) {
        value = withContext(Dispatchers.IO) { if (id == "system") RunFiles.forSystem() else RunFiles.all().find { it.run == id } }
    }
    val run = log
    var file by rememberSaveable(id) { mutableStateOf("") }
    if (file.isEmpty()) {
        androidx.compose.ui.window.Dialog(close, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            val live = VMRuntime.workers.any { it.busy && it.currentLaunch?.runId == id }
            val files by produceState(emptyList<Pair<File, Long>>(), run, live) {
                lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
                    do {
                        value = withContext(Dispatchers.IO) { run?.channels().orEmpty().map { it to (it.length() + File(it.path + ".1").length()) } }
                        if (live) delay(2000)
                    } while (live && isActive)
                }
            }
            val meta by produceState<JSONObject?>(null, run, live) {
                value = withContext(Dispatchers.IO) { runCatching { run?.metadata() }.getOrNull() }
            }
            ALSScaffold(
                title,
                close
            ) { p ->
                LazyColumn(Modifier.padding(p), contentPadding = PaddingValues(18.dp)) {
                    if (id != "system") item {
                        Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(stringResource(R.string.log_run_id, id.take(8)), style = MaterialTheme.typography.labelMedium)
                            meta?.optLong("started")?.takeIf { it > 0 }?.let {
                                Text(stamp(it, "yyyy/MM/dd  HH:mm:ss"), style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                    items(files) { (f, size) ->
                        val label = if (id == "system") RunFiles.systemLabel(ctx, f.nameWithoutExtension)
                        else RunFiles.channelLabel(ctx, f.nameWithoutExtension)
                        Panel { Entry(R.drawable.logs_vm, label, bytes(size)) { file = f.name } }
                    }
                    if (files.size > 1) item { TextButton({ file = "*" }) { Text(stringResource(R.string.log_merged_timeline)) } }
                    if (files.isEmpty()) item { Caption(stringResource(R.string.log_empty)) }
                    if (run != null && !run.legacy && !run.system) item {
                        val info = meta ?: JSONObject()
                        val status = when (info.optString("state")) {
                            "running" -> stringResource(if (live) R.string.vm_status_running else R.string.log_state_unrecorded)
                            "starting" -> stringResource(R.string.vm_status_starting)
                            "failed" -> stringResource(R.string.vm_status_failed)
                            "restart" -> stringResource(R.string.log_state_restart)
                            "stopped" -> stringResource(R.string.vm_status_stopped)
                            else -> stringResource(R.string.log_state_unknown)
                        }
                        Caption(stringResource(R.string.log_boot_meta, status, info.optInt("width"), info.optInt("height")))
                        TextButton({ file = "run.json" }) { Text(stringResource(R.string.log_view_run_json)) }
                    }
                }
            }
        }
        return
    }
    if (run == null) return
    val back: () -> Unit = { file = "" }
    var wrap by rememberSaveable { mutableStateOf(true) }
    var query by rememberSaveable { mutableStateOf("") }
    var level by rememberSaveable { mutableIntStateOf(0) }
    var follow by rememberSaveable { mutableStateOf(VMRuntime.workers.any { it.busy && it.currentLaunch?.runId == id }) }
    var refresh by remember { mutableIntStateOf(0) }
    val data by produceState(listOf<Event>(), id, file, refresh, follow) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            var previous: List<LogVersion>? = null
            do {
                val update = withContext(Dispatchers.IO) {
                    runCatching {
                        val files = if (file == "run.json") listOf(run.meta)
                            else run.parts().filter { file == "*" || it.name.removeSuffix(".1") == file }
                        val versions = files.map(::version)
                        if (previous == versions) return@runCatching null
                        val events = if (file == "run.json") listOf(Event("", "", "", run.meta.readText()))
                            else files.flatMap { part ->
                                records(tail(part, 524288)).map { if (file == "*") it.copy(source = part.nameWithoutExtension + " · " + it.source) else it }
                            }.sortedBy { it.ms }
                        previous = versions
                        events
                    }.getOrElse {
                        previous = null
                        listOf(Event("", "E", "ALS", it.toString()))
                    }
                }
                if (update != null) value = update
                if (follow) delay(1800)
            } while (follow && isActive)
        }
    }
    var from by rememberSaveable { mutableStateOf("") }
    var until by rememberSaveable { mutableStateOf("") }
    var ranges by rememberSaveable { mutableStateOf(false) }
    var cleared by remember { mutableLongStateOf(0L) }
    var saved by remember { mutableStateOf("") }
    val search by produceState(SearchResult(emptyList(), -1, false), data, query, level, from, until, cleared) {
        value = withContext(Dispatchers.Default) { filterLog(data, query, level, from, until, cleared) }
    }
    val lines = search.events
    val state = rememberLazyListState()
    LaunchedEffect(query, level) { state.scrollToItem(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(lines, follow) { if (follow && lines.isNotEmpty()) state.scrollToItem(lines.lastIndex) }
    androidx.compose.ui.window.Dialog(back, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        ALSScaffold(
            if (file == "*") stringResource(R.string.log_merged_timeline) else file,
            back,
            actions = {
                TextButton({ follow = !follow }) { Text(stringResource(if (follow) R.string.mon_pause else R.string.log_follow)) }
                IconButton({ refresh++ }) { Icon(painterResource(R.drawable.refresh_vm), stringResource(R.string.action_refresh)) }
            }
        ) { p ->
            Column(Modifier.padding(p).padding(horizontal = 16.dp).fillMaxSize()) {
                ALSTextField(stringResource(R.string.log_search_label), query) { query = it; follow = false }
                Spacer(Modifier.height(10.dp))
                Strip(
                    listOf(
                        stringResource(R.string.log_filter_all),
                        stringResource(R.string.log_filter_warn),
                        stringResource(R.string.log_filter_err)
                    ),
                    level
                ) { level = it; follow = false }
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton({ ranges = !ranges }) { Text(if (from + until == "") stringResource(R.string.log_time_range) else "$from – $until") }
                    TextButton({ cleared = if (cleared == 0L) System.currentTimeMillis() else 0L }) {
                        Text(stringResource(if (cleared == 0L) R.string.log_clear_view else R.string.log_restore_view))
                    }
                    TextButton(enabled = lines.isNotEmpty(), onClick = {
                        scope.launch {
                            saved = withContext(Dispatchers.IO) {
                                runCatching {
                                    val dst = "$alsDir/backups/diagnostics/$id-filter-${System.currentTimeMillis()}.log"
                                    val proc = ProcessBuilder(su, "-c", "umask 077; mkdir -p $alsDir/backups/diagnostics && cat > " + quote(dst)).start()
                                    proc.outputStream.bufferedWriter().use { out -> lines.forEach { out.appendLine(it.toString()) } }
                                    check(proc.waitFor() == 0)
                                    dst
                                }.getOrElse { it.message.orEmpty() }
                            }
                        }
                    }) { Text(stringResource(R.string.log_save_filtered)) }
                }
                if (saved.isNotBlank()) SelectionContainer { Caption(saved) }
                if (ranges) Row {
                    Box(Modifier.weight(1f)) { ALSTextField(stringResource(R.string.log_from_time), from) { from = it; follow = false } }
                    Box(Modifier.weight(1f)) { ALSTextField(stringResource(R.string.log_until_time), until) { until = it; follow = false } }
                }
                val first = search.firstError
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (first >= 0) TextButton({ follow = false; scope.launch { state.scrollToItem(first) } }) { Text(stringResource(R.string.log_first_err)) }
                    Spacer(Modifier.weight(1f))
                    TextButton({ wrap = !wrap }) { Text(stringResource(if (wrap) R.string.log_nowrap else R.string.log_wrap)) }
                    val clipboard = LocalClipboardManager.current
                    TextButton({ clipboard.setText(androidx.compose.ui.text.AnnotatedString(copyLog(lines))) }) {
                        Text(stringResource(if (search.truncated) R.string.log_copy_200k else R.string.log_copy_filtered))
                    }
                }
                SelectionContainer { LazyColumn(state = state) { items(lines) { EventLine(it, wrap) } } }
            }
        }
    }
}
private fun eLevel(e: Event, i: Int) = when (i) {
    1 -> e.level == "W"
    2 -> e.error
    else -> e.source in listOf("VM", "ALS", "GZVM-module", "QEMU-GZVM")
}

private fun taskCmdLabel(ctx: Context, cmd: String) = when (cmd) {
    "backup" -> ctx.getString(R.string.task_backup)
    "restore" -> ctx.getString(R.string.task_restore)
    "disk" -> ctx.getString(R.string.task_disk)
    else -> cmd
}

private fun taskStateLabel(ctx: Context, state: String) = when (state) {
    "running" -> ctx.getString(R.string.task_state_running)
    "failed" -> ctx.getString(R.string.task_state_failed)
    "queued" -> ctx.getString(R.string.task_state_queued)
    "succeeded" -> ctx.getString(R.string.task_state_succeeded)
    "interrupted" -> ctx.getString(R.string.task_state_interrupted)
    else -> state
}

private fun taskDiskOpLabel(ctx: Context, op: String) = when (op) {
    "check" -> ctx.getString(R.string.task_op_check)
    "convert" -> ctx.getString(R.string.task_op_convert)
    "grow" -> ctx.getString(R.string.task_op_grow)
    "clone" -> ctx.getString(R.string.task_op_clone)
    "branch" -> ctx.getString(R.string.task_op_branch)
    "create" -> ctx.getString(R.string.task_op_create)
    "flatten" -> ctx.getString(R.string.task_op_flatten)
    "extract" -> ctx.getString(R.string.task_op_extract)
    "map" -> ctx.getString(R.string.task_op_map)
    "info" -> ctx.getString(R.string.task_op_info)
    else -> ctx.getString(R.string.task_disk)
}

@Composable
private fun Feed(initialOwner: String, section: Int, names: Map<String, String?>, reload: Int, exec: (Array<String>) -> Unit) {
    val ctx = LocalContext.current
    val tasks = section == 2
    var error by remember { mutableStateOf("") }
    val activity = ctx as androidx.activity.ComponentActivity
    val busy = VMRuntime.workers.filter { it.busy }.mapNotNull { it.currentLaunch?.runId }.toSet()
    val rows by produceState<List<JSONObject>?>(null, reload, busy) {
        activity.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            do {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val data = if (tasks) JSONArray(tool("tasks", "list"))
                        else RunCli { error("local only") }.summaries(RunFiles.all(), busy)
                        data.rows()
                            .sortedWith(compareByDescending<JSONObject> { it.optBoolean("pinned") }.thenByDescending { it.optLong(if (tasks) "updated" else "modifiedMs") })
                    }
                }
                error = result.exceptionOrNull()?.message.orEmpty()
                value = result.getOrNull()
                if (!tasks || value?.none { it.optString("state") in listOf("running", "queued") } == true) break
                delay(3000)
            } while (isActive)
        }
    }
    if (error.isNotEmpty()) { Text(error); return }
    val list = rows ?: return
    var selected by rememberSaveable { mutableStateOf("") }
    var owner by rememberSaveable { mutableStateOf(initialOwner.takeIf { it in names }.orEmpty()) }
    fun title(r: JSONObject) = r.optString("name").ifBlank { names[r.optString("id")] ?: ctx.getString(R.string.log_historical_vm, r.optString("id").take(7)) }
    if (!tasks && owner.isEmpty()) {
        if (selected == "system") Reader("system", stringResource(R.string.log_app_service)) { selected = "" }
        val groups = list.groupBy { it.optString("id", "legacy") }
        LazyColumn(Modifier.fillMaxSize()) {
            item { LogTools(list, reload, exec) { selected = "system" } }
            items(groups.keys.toList()) { id ->
                val runs = groups.getValue(id)
                val last = runs.maxBy { it.optLong("modifiedMs") }
                Panel {
                    Entry(
                        R.drawable.logs_vm,
                        names[id] ?: title(last),
                        bytes(runs.sumOf { it.optLong("bytes") })
                    ) { owner = id }
                }
            }
        }
        return
    }
    val shown = list.filter { tasks || it.optString("id", "legacy") == owner }
    var batch by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf(setOf<String>()) }
    if (!tasks && owner.isNotEmpty()) {
        BackHandler { if (batch) { batch = false; picked = emptySet() } else owner = "" }
        if (owner in names) CaptureMenu(owner, reload, exec)
        if (batch) {
            Row {
                TextButton({ batch = false; picked = emptySet() }) { Text(stringResource(R.string.action_cancel)) }
                TextButton({ picked = shown.filterNot { it.optBoolean("active") || it.optBoolean("pinned") }.map { it.getString("run") }.toSet() }) {
                    Text(stringResource(R.string.log_select_deletable))
                }
                TextButton(enabled = picked.isNotEmpty(), onClick = { exec(arrayOf("logs", "delete", *picked.toTypedArray())); batch = false; picked = emptySet() }) {
                    Text(stringResource(R.string.log_delete_n, picked.size))
                }
            }
        } else Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton({ batch = true }) { Text(stringResource(R.string.log_batch)) }
            TextButton({ owner = "" }) {
                Text(stringResource(R.string.log_all_vms_crumb, names[owner] ?: shown.firstOrNull()?.let { title(it) }.orEmpty()))
            }
        }
        shown.find { it.optString("run") == selected }?.let { Reader(selected, title(it)) { selected = "" } }
    }
    if (shown.isEmpty()) Blank(
        if (tasks) R.drawable.controls else R.drawable.logs_vm,
        stringResource(if (tasks) R.string.log_no_tasks else R.string.res_no_records)
    )
    LazyColumn(Modifier.fillMaxSize()) {
        items(shown, key = { it.getString(if (tasks) "id" else "run") }) { r ->
            if (tasks) {
                val state = r.optString("state")
                val cmd = r.getJSONArray("command")
                val label = taskCmdLabel(ctx, cmd.optString(0))
                val status = taskStateLabel(ctx, state)
                var open by remember { mutableStateOf(false) }
                Panel {
                    val op = cmd.optString(1)
                    val name = if (cmd.optString(0) == "disk") taskDiskOpLabel(ctx, op) else label
                    val target = cmd.optString(2)
                    Entry(R.drawable.storage, "$name   ·   $status", stamp(r.optLong("updated"), "MM/dd HH:mm")) { open = !open }
                    if (state == "succeeded") {
                        val raw = r.optString("result")
                        val summary = when {
                            op == "check" -> runCatching {
                                val data = JSONObject(raw)
                                ctx.getString(R.string.task_check_summary, data.optInt("corruptions"), data.optInt("leaks"), data.optInt("check-errors"))
                            }.getOrDefault(ctx.getString(R.string.task_check_done))
                            raw.startsWith("/") -> raw
                            cmd.optString(0) == "restore" -> ctx.getString(R.string.task_restored, names[raw] ?: raw)
                            else -> ctx.getString(R.string.task_done)
                        }
                        Caption(summary)
                    }
                    if (state == "running") if (r.isNull("percent")) Caption(stringResource(R.string.task_processing))
                    else LinearProgressIndicator({ r.optInt("percent") / 100f }, Modifier.fillMaxWidth())
                    if (r.has("error")) Text(r.getString("error"), color = MaterialTheme.colorScheme.error)
                    if (open) SelectionContainer {
                        Text(
                            buildString {
                                if (target.isNotBlank()) appendLine(ctx.getString(R.string.task_detail_target, names[target] ?: target))
                                cmd.optString(3).takeIf { it.startsWith("/") }?.let { appendLine(ctx.getString(R.string.task_detail_output, it)) }
                                append(ctx.getString(R.string.task_detail_created, stamp(r.optLong("created", r.optLong("updated")))))
                            },
                            fontSize = 13.sp
                        )
                    }
                }
            } else {
                val id = r.getString("run")
                val pin = r.optBoolean("pinned")
                val live = r.optBoolean("active")
                val time = r.getLong("modifiedMs")
                var note by remember(r) { mutableStateOf(r.optString("note")) }
                var more by rememberSaveable { mutableStateOf(false) }
                Panel {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val result = when {
                            live -> stringResource(R.string.vm_status_running)
                            r.optString("state") == "stopped" -> stringResource(R.string.vm_status_stopped)
                            r.optString("state") == "failed" -> stringResource(R.string.vm_status_failed)
                            r.optString("state") == "restart" -> stringResource(R.string.log_state_restart)
                            r.optString("state") in listOf("starting", "running", "interrupted") -> stringResource(R.string.log_state_unrecorded)
                            else -> stringResource(R.string.log_state_legacy)
                        }
                        Box(Modifier.weight(1f)) {
                            Entry(
                                R.drawable.logs_vm,
                                (if (pin) "★ " else "") + stamp(time, "MM/dd  HH:mm:ss"),
                                result
                            ) { selected = id }
                        }
                        if (batch) {
                            if (!live && !pin) Checkbox(id in picked, { picked = if (it) picked + id else picked - id })
                        } else IconButton({ more = !more }) { Icon(painterResource(R.drawable.more_vm), stringResource(R.string.log_actions_cd)) }
                    }
                    if (!more && note.isNotBlank()) Caption(note)
                    if (more) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) { ALSTextField(stringResource(R.string.log_note_label), note) { note = it.take(200) } }
                            TextButton({ more = false; exec(arrayOf("logs", "note", id, note)) }) { Text(stringResource(R.string.action_save)) }
                        }
                        Caption(stringResource(R.string.log_run_id, id.take(8)))
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            fun op(k: String) {
                                more = false
                                exec(
                                    when (k) {
                                        "save", "export" -> arrayOf("logs", k, id, "$alsDir/backups/diagnostics/$id-$k-" + System.currentTimeMillis() + ".log")
                                        "diagnose" -> arrayOf("diagnose", "history", id)
                                        else -> arrayOf("logs", k, id)
                                    }
                                )
                            }
                            TextButton({ op(if (pin) "unpin" else "pin") }) { Text(stringResource(if (pin) R.string.log_unpin else R.string.log_pin)) }
                            var exporting by remember { mutableStateOf(false) }
                            TextButton({ exporting = true }) { Text(stringResource(R.string.log_export_btn)) }
                            if (exporting) {
                                val files = r.getJSONArray("files").let { f -> List(f.length()) { f.getString(it) } }
                                var chosen by remember { mutableStateOf(files.filter { it in listOf("startup.log", "qemu.log") }.ifEmpty { files.take(1) }) }
                                var raw by remember { mutableStateOf(false) }
                                AlertDialog(
                                    { exporting = false },
                                    title = { Text(stringResource(R.string.log_export_title)) },
                                    text = {
                                        Column(Modifier.verticalScroll(rememberScrollState())) {
                                            files.forEach { f ->
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Checkbox(f in chosen, { chosen = if (it) chosen + f else chosen - f })
                                                    Text(f)
                                                }
                                            }
                                            ALSSwitchRow(stringResource(R.string.log_export_raw), checked = raw) { raw = it }
                                            Caption(stringResource(if (raw) R.string.log_export_raw_warn else R.string.log_export_safe_note))
                                        }
                                    },
                                    confirmButton = {
                                        TextButton(enabled = chosen.isNotEmpty(), onClick = {
                                            val k = if (raw) "save" else "export"
                                            exec(arrayOf("logs", k, id, "$alsDir/backups/diagnostics/$id-$k-" + System.currentTimeMillis() + ".log", *chosen.toTypedArray()))
                                            exporting = false; more = false
                                        }) { Text(stringResource(R.string.action_export)) }
                                    },
                                    dismissButton = { TextButton({ exporting = false }) { Text(stringResource(R.string.action_cancel)) } }
                                )
                            }
                            if (!live) TextButton({ op("diagnose") }) { Text(stringResource(R.string.log_diagnose)) }
                            if (!live && !pin) TextButton({ op("delete") }) { Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun Monitor(
    names: Map<String, String?>,
    target: String,
    select: (String) -> Unit,
    section: Int,
    setSection: (Int) -> Unit,
    reload: Int,
    refresh: () -> Unit,
    exec: (Array<String>) -> Unit
) {
    val count = VMRuntime.workers.count { it.busy }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 20.dp)) {
        PageTitle(stringResource(R.string.mon_title)) {
            if (count > 0) Text(stringResource(R.string.mon_running_count, count), style = MaterialTheme.typography.bodySmall)
            if (section != 0) IconButton(refresh) { Icon(painterResource(R.drawable.refresh_vm), stringResource(R.string.action_refresh)) }
        }
        Strip(
            listOf(
                stringResource(R.string.mon_tab_perf),
                stringResource(R.string.mon_tab_logs),
                stringResource(R.string.mon_tab_tasks)
            ),
            section,
            setSection
        )
        key(section, count) {
            if (section == 0) Performance(names, target, select, exec)
            else Feed(target, section, names, reload, exec)
        }
    }
}

@Composable
private fun CaptureMenu(owner: String, reload: Int, exec: (Array<String>) -> Unit) {
    val ctx = LocalContext.current
    var open by remember(owner) { mutableStateOf(false) }
    val mode by produceState("off", owner, reload) { value = withContext(Dispatchers.IO) { runCatching { tool("logs", "capture", owner) }.getOrDefault("off") } }
    val modeKeys = RunFiles.modes.keys.toList()
    val modeLabels = remember(ctx) { modeKeys.map { RunFiles.modeLabel(ctx, it) } }
    TextButton({ open = !open }) { Text(stringResource(R.string.log_capture_btn, RunFiles.modeLabel(ctx, mode))) }
    if (open) {
        ALSChoiceField(stringResource(R.string.log_capture_label), RunFiles.modeLabel(ctx, mode), modeLabels) { v ->
            open = false
            val key = modeKeys.getOrElse(modeLabels.indexOf(v)) { "off" }
            exec(arrayOf("logs", "capture", owner, key))
        }
        Caption(stringResource(R.string.log_capture_hint))
    }
}

@Composable
private fun LogTools(list: List<JSONObject>, reload: Int, exec: (Array<String>) -> Unit, system: () -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val pinned = list.filter { it.optBoolean("pinned") }.sumOf { it.optLong("bytes") }
    val ordinary = list.sumOf { it.optLong("bytes") } - pinned
    val scope = rememberCoroutineScope()
    val version by AppSettings.revision.collectAsState()
    val auto by produceState<Boolean?>(null, version) {
        value = withContext(Dispatchers.IO) { AppSettings.load().autoPruneLogs }
    }
    val lowSpace by produceState(false, reload) {
        value = withContext(Dispatchers.IO) { ALSApplication.instance.filesDir.usableSpace < 268435456L }
    }
    Panel {
        Entry(
            R.drawable.storage,
            stringResource(R.string.log_mgmt_title),
            bytes(ordinary + pinned)
        ) { open = !open }
        if (ordinary > 268435456L || lowSpace) Caption(stringResource(R.string.log_low_space))
        if (open) {
            var date by rememberSaveable { mutableStateOf("") }
            var confirm by remember { mutableStateOf<Array<String>?>(null) }
            Caption(stringResource(R.string.log_mgmt_summary, bytes(ordinary), bytes(pinned)))
            auto?.let { current ->
                ALSSwitchRow(stringResource(R.string.log_auto_prune), checked = current) { enabled ->
                    scope.launch { updateSettings(ALSApplication.instance) { it.copy(autoPruneLogs = enabled) } }
                }
            }
            Caption(stringResource(R.string.log_retention_hint))
            TextButton({ confirm = arrayOf("prune") }) { Text(stringResource(R.string.log_prune_now)) }
            ALSTextField(stringResource(R.string.log_before_date), date) { date = it }
            TextButton(onClick = { confirm = arrayOf("before", date) }, enabled = runCatching { java.time.LocalDate.parse(date) }.isSuccess) {
                Text(stringResource(R.string.log_prune_by_date))
            }
            val saved by produceState(emptyList<JSONObject>(), reload) {
                value = withContext(Dispatchers.IO) { runCatching { JSONArray(tool("logs", "exports")).rows() }.getOrDefault(emptyList()) }
            }
            Caption(stringResource(R.string.log_exports_header, bytes(saved.sumOf { it.optLong("bytes") })))
            saved.forEach { r ->
                val file = r.getString("file")
                Line(stamp(r.getLong("time")) + "   " + bytes(r.getLong("bytes")), file) {
                    TextButton({ confirm = arrayOf("remove-export", file) }) { Text(stringResource(R.string.action_delete)) }
                }
            }
            confirm?.let { args ->
                AlertDialog(
                    onDismissRequest = { confirm = null },
                    title = { Text(stringResource(R.string.log_delete_confirm_title)) },
                    text = {
                        Text(
                            when (args[0]) {
                                "before" -> stringResource(R.string.log_delete_before_msg, args[1])
                                "prune" -> stringResource(R.string.log_delete_prune_msg)
                                else -> args[1]
                            }
                        )
                    },
                    confirmButton = { TextButton({ confirm = null; exec(arrayOf("logs", *args)) }) { Text(stringResource(R.string.action_delete)) } },
                    dismissButton = { TextButton({ confirm = null }) { Text(stringResource(R.string.action_cancel)) } }
                )
            }
        }
        TextButton(system) { Text(stringResource(R.string.log_app_service_btn)) }
    }
}
