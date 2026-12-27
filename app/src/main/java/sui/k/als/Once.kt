package sui.k.als

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.*
import org.json.*
import sui.k.als.qemu.gzvm.*
import sui.k.als.qemu.vm.*
import sui.k.als.ui.*
import java.io.File

@Composable
internal fun OnceDialog(id: String, c: QemuGzvmConfig, close: () -> Unit, start: (QemuGzvmConfig, String) -> Unit) {
    val scope = rememberCoroutineScope()
    var first by remember { mutableStateOf("") }
    var serial by remember { mutableStateOf(c.serial) }
    var background by remember { mutableStateOf(false) }
    var overlay by remember { mutableStateOf(false) }
    var extra by remember { mutableStateOf(JSONArray(c.extraArgs).toString()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember(first, serial, overlay, extra) { mutableStateOf("") }
    val paths = remember { c.diskPaths.map { if (it.isBlank()) it else "$alsDir/tmp/once-${java.util.UUID.randomUUID()}.qcow2" } }
    fun config(): QemuGzvmConfig {
        val args = JSONObject().put("extraArgs", JSONArray(extra)).extraArguments()
        return c.copy(
            serial = serial,
            extraArgs = args,
            diskPaths = if (overlay) paths else c.diskPaths,
            bootOrder = if (first.isEmpty()) c.bootOrder else listOf(first) + (c.priority() - first)
        )
    }
    AlertDialog(
        { if (!busy) close() },
        title = { Text(stringResource(R.string.once_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Caption(stringResource(R.string.once_not_saved, c.name))
                val defaultOrder = stringResource(R.string.once_default_order)
                Line(if (first == "") "✓ $defaultOrder" else defaultOrder, click = { first = "" })
                c.devices().forEach { (key, path) -> Line((if (first == key) "✓ " else "") + File(path).name, key, { first = key }) }
                Line(stringResource(R.string.once_bg)) { Switch(background, { background = it }) }
                Line(stringResource(R.string.serial)) { Switch(serial, { serial = it }) }
                if (c.disk && c.diskPaths.any { it.isNotBlank() }) {
                    Line(stringResource(R.string.once_temp_overlay), stringResource(R.string.once_temp_overlay_sub)) { Switch(overlay, { overlay = it }) }
                }
                ALSTextField(stringResource(R.string.once_extra_args), extra, singleLine = false) { extra = it }
                TextButton({
                    message = runCatching {
                        config().toQemuGzvmArgs(VMRuntime.find(id)?.slot ?: 0, id).joinToString(" ") { quote(it) }
                    }.getOrElse { it.toString() }
                }) { Text(stringResource(R.string.ed_preview_cmd)) }
                SelectionContainer { Caption(message) }
            }
        },
        dismissButton = { TextButton(close, enabled = !busy) { Text(stringResource(R.string.action_cancel)) } },
        confirmButton = {
            TextButton({
                busy = true
                scope.launch {
                    runCatching {
                        val cfg = config()
                        val bg = background
                        withContext(Dispatchers.IO) {
                            if (cfg.diskPaths != c.diskPaths) c.diskPaths.zip(paths).filter { it.first.isNotBlank() }.forEach { (src, dst) -> tool("disk", "branch", src, dst) }
                            if (bg) {
                                val patch = JSONObject(cfg.toQemuGzvmJson())
                                patch.remove("name"); patch.remove("schemaVersion")
                                val file = File.createTempFile("once-", ".json", ALSApplication.instance.cacheDir)
                                try {
                                    file.writeText(patch.toString()); tool("start", id, "--once", file.path)
                                } finally {
                                    file.delete()
                                }
                            }
                        }
                        if (!bg) start(cfg, id)
                        close()
                    }.onFailure { message = it.message.orEmpty(); busy = false }
                }
            }, enabled = !busy) { Text(stringResource(if (busy) R.string.once_preparing else R.string.start)) }
        }
    )
}

@Composable
internal fun PendingDisks(owners: Map<String, List<String>>, refresh: () -> Unit) {
    var rev by remember { mutableIntStateOf(0) }
    val pending by produceState(emptyList<String>(), rev) {
        value = withContext(Dispatchers.IO) {
            rootRead("find $alsDir/tmp -maxdepth 1 -type f -name 'once-*.qcow2'").lines()
                .filter { it.matches(Regex("$alsDir/tmp/once-[a-f0-9-]{36}[.]qcow2")) }
        }
    }
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    fun finish(path: String, keep: Boolean) {
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) { tool("disk", if (keep) "keep-once" else "discard-once", path) }
                rev++; refresh()
            }.onFailure { error = it.message.orEmpty() }
        }
    }
    pending.forEach { p ->
        Panel {
            Caption(stringResource(R.string.pending_overlay, File(p).name))
            if (p in owners) Caption(stringResource(R.string.pending_in_use)) else Row {
                TextButton({ finish(p, true) }) { Text(stringResource(R.string.pending_keep)) }
                TextButton({ confirm = p }) { Text(stringResource(R.string.pending_discard)) }
            }
        }
    }
    if (error.isNotEmpty()) Caption(error)
    if (confirm.isNotBlank()) AlertDialog(
        { confirm = "" },
        title = { Text(stringResource(R.string.pending_discard_title)) },
        text = { Text(confirm) },
        confirmButton = { TextButton({ finish(confirm, false); confirm = "" }) { Text(stringResource(R.string.pending_discard)) } },
        dismissButton = { TextButton({ confirm = "" }) { Text(stringResource(R.string.action_cancel)) } }
    )
}
