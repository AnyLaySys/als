package sui.k.als.ui

import android.content.Context
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import sui.k.als.R

private fun diskOperation(context: Context, mode: Int, source: String, name: String, size: String, format: String): String {
    val output = quote("$images/$name.$format")
    val input = quote(source)
    val action = when (mode) {
        0 -> "create -f $format disk ${size.toInt()}G"
        1 -> "info $input"
        2 -> "convert -O $format $input disk"
        else -> "create -f qcow2 -F \"\$fmt\" -b $input disk"
    }
    val script = """
        set -e
        umask 077
        mkdir -p $images
        cd $images
        tmp=${'$'}(mktemp -d .work.XXXXXXXX)
        trap 'rm -rf "${'$'}tmp"' EXIT
        (cd "${'$'}tmp"
        tar xf -
        export LD_LIBRARY_PATH=${'$'}PWD/qemu-gzvm/lib
        tool=./qemu-gzvm/qemu-img
        chmod 700 "${'$'}tool"
    """.trimIndent() + "\n" +
        (if (mode == 3) "fmt=\$(\$tool info $input | sed -n 's/^file format: //p'); test -n \"\$fmt\"\n" else "") +
        "\$tool $action\n" +
        (if (mode == 1) "" else "ln -T disk $output\necho $output\n") + ")"
    val p = ProcessBuilder(su, "-c", script).redirectErrorStream(true).start()
    p.outputStream.use { out -> context.assets.open("disk-tools.tar").use { it.copyTo(out) } }
    val result = p.inputStream.bufferedReader().use { it.readText() }
    check(p.waitFor() == 0) { result }
    return result
}

@Composable
internal fun DiskTools(back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val modes = listOf(R.string.disk_new, R.string.disk_info, R.string.disk_copy, R.string.disk_overlay)
    var mode by remember { mutableIntStateOf(0) }
    var name by remember { mutableStateOf("") }
    var source by remember { mutableStateOf("") }
    var size by remember { mutableStateOf("32") }
    var raw by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    val fmt = if (raw && mode != 3) "raw" else "qcow2"
    androidx.activity.compose.BackHandler { if (!running) back() }
    ALSScaffold(stringResource(R.string.tools), onBack = { if (!running) back() }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!running) {
                modes.indices.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        pair.forEach { i ->
                            FilterChip(mode == i, { mode = i; result = "" }, { Text(stringResource(modes[i])) }, Modifier.weight(1f))
                        }
                    }
                }
                if (mode != 0) {
                    ALSPathField(stringResource(R.string.disk_source), source) { source = it }
                    ImagePicker(path = source) { source = it }
                }
                if (mode != 1) {
                    ALSTextField(stringResource(R.string.disk_target), name) { name = it }
                    if (mode == 0) ALSTextField(stringResource(R.string.disk_size), size, numeric = true) { size = it }
                    if (mode != 3) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!raw, { raw = false }, { Text("QCOW2") })
                        FilterChip(raw, { raw = true }, { Text("RAW") })
                    }
                    Text("$images/$name.$fmt", style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.disk_help), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val done = stringResource(R.string.disk_done)
                Button(onClick = {
                    running = true
                    result = ""
                    scope.launch {
                        result = withContext(Dispatchers.IO) {
                            runCatching { diskOperation(context, mode, source, name, size, fmt) }
                                .fold({ "$done\n$it" }, { it.message ?: it.toString() })
                        }
                        running = false
                    }
                }, enabled = (mode == 1 || (name.isNotBlank() && '/' !in name && '\n' !in name)) &&
                    (mode == 0 || source.startsWith("/")) && (mode != 0 || (size.toIntOrNull() ?: 0) > 0),
                    modifier = Modifier.fillMaxWidth()) { Text(stringResource(modes[mode])) }
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(stringResource(R.string.disk_wait))
            }
            if (result.isNotEmpty()) Text(result)
        }
    }
}
