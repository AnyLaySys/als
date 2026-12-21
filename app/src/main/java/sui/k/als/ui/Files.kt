package sui.k.als.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import sui.k.als.R
import java.io.File

internal const val images = "$alsDir/images"
internal fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"

internal fun rootRead(script: String): String {
    val p = ProcessBuilder(su, "-c", "exec 2>/dev/null; $script").start()
    val result = p.inputStream.bufferedReader().use { it.readText() }
    check(p.waitFor() == 0)
    return result
}

internal var backends by mutableStateOf(emptySet<String>())
internal suspend fun detect() {
    backends = withContext(Dispatchers.IO) {
        sui.k.als.qemu.gzvm.GzvmModule.stage()
        rootRead("mkdir -p $alsDir/{images,iso,shared,backups,tmp}")
        rootRead("id -u | grep -qx 0 || exit 1; for b in gzvm gunyah; do if [ -c /dev/\$b ]; then echo \$b; fi; done")
            .lines().filter(String::isNotBlank).toSet()
    }
}

@Composable
internal fun ImagePicker(iso: Boolean? = null, path: String = "", json: Boolean = false, module:Boolean=false, select: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text(stringResource(if (json) R.string.import_vm else R.string.browse)) }
    if (!open) return
    var dir by remember { mutableStateOf(File(path).parent?.takeIf { it.startsWith("/") } ?: if (json) alsDir else if (iso == true) "$alsDir/iso" else images) }
    val entries by produceState<List<String>?>(null, dir) {
        value = null
        val d = quote(dir)
        value = withContext(Dispatchers.IO) {
            runCatching {
                rootRead("cd $d || exit 1; find . -mindepth 1 -maxdepth 1 -type d -print0; printf '\\0'; find . -maxdepth 1 -type f -print0")
                    .split('\u0000').let { names ->
                        val folders = names.takeWhile { it.isNotEmpty() }.sorted().map { it.drop(2) + "/" }
                        folders + names.drop(folders.size + 1).filter { it.isNotBlank() && when {
                            json -> it.endsWith(".json", true)
                            module -> it.endsWith(".ko",true)
                            iso == false -> it.substringAfterLast('.').lowercase() in setOf("raw","img","qcow","qcow2","vdi","vmdk","vhd","vhdx","vpc","qed","dmg","bochs","cloop","parallels")
                            iso == true -> it.endsWith(".iso", true)
                            else -> true
                        } }.sorted().map { it.drop(2) }
                    }
            }.getOrDefault(emptyList())
        }
    }
    fun up() { dir = File(dir).parent ?: "/" }
    AlertDialog(onDismissRequest = { open = false },
        title = { Text(stringResource(if (json) R.string.disk_import else R.string.browse)) },
        text = {
            Column {
                Row {
                    TextButton({ dir = alsDir }) { Text("ALS") }
                    TextButton({ dir = "/storage/emulated/0" }) { Text(stringResource(R.string.phone_dir)) }
                    TextButton({ dir = "/data" }) { Text("/data") }
                }
                Text(dir, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                if (dir != "/") TextButton({ up() }) { Text("↑  " + stringResource(R.string.parent_dir)) }
                if (entries == null) LinearProgressIndicator()
                else if (entries.isNullOrEmpty()) Text(stringResource(R.string.library_empty))
                key(dir) {
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        items(entries.orEmpty()) { name ->
                            val folder = name.endsWith("/")
                            Text(name, Modifier.fillMaxWidth().clickable {
                                val next = File(dir, name).path
                                if (folder) dir = next else { open = false; select(next) }
                            }.padding(vertical = 14.dp), color = if (folder) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            }
        }, confirmButton = { TextButton({ open = false }) { Text(stringResource(android.R.string.cancel)) } })
}
