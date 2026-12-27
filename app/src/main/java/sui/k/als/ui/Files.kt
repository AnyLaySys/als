package sui.k.als.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import sui.k.als.R
import sui.k.als.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.runtime.saveable.rememberSaveable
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
internal fun ImagePicker(iso: Boolean? = null, path: String = "", json: Boolean = false, module: Boolean = false, select: (String) -> Unit) {
    val ctx = LocalContext.current
    var open by rememberSaveable { mutableStateOf(false) }
    TextButton({ open = true }) { Text(stringResource(if (json) R.string.import_vm else R.string.action_select)) }
    if (!open) return
    val media = iso != null
    val title = stringResource(
        when {
            json -> R.string.picker_title_json
            module -> R.string.picker_title_module
            iso == true -> R.string.picker_title_iso
            iso == false -> R.string.picker_title_disk
            else -> R.string.picker_title_file
        }
    )
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableIntStateOf(if (media) 0 else 1) }
    var dir by rememberSaveable {
        mutableStateOf(
            File(path).parent?.takeIf { it.startsWith("/") } ?: when (iso) {
                true -> "$alsDir/iso"
                false -> images
                null -> alsDir
            }
        )
    }
    var input by rememberSaveable { mutableStateOf(path) }
    var error by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    fun allowed(name: String) = when {
        json -> name.endsWith(".json", true)
        module -> name.endsWith(".ko", true)
        iso == true -> name.endsWith(".iso", true)
        iso == false -> name.substringAfterLast('.').lowercase() in diskSuffixes
        else -> true
    }
    fun choose(file: String) {
        if (checking) return
        error = when {
            !file.startsWith("/") || '\n' in file || '\u0000' in file -> ctx.getString(R.string.picker_err_abs)
            !allowed(file) -> ctx.getString(R.string.picker_err_ext)
            else -> ""
        }
        if (error.isNotEmpty()) return
        checking = true
        scope.launch {
            val f = quote(file)
            val valid = withContext(Dispatchers.IO) { runCatching { rootRead("test -f $f && test -r $f") }.isSuccess }
            checking = false
            if (valid) {
                open = false; select(file)
            } else error = ctx.getString(R.string.picker_err_unreadable)
        }
    }
    Dialog({ open = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.padding(12.dp).widthIn(max = 540.dp).fillMaxWidth().fillMaxHeight(.86f),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp)
        ) {
            Column(Modifier.imePadding().padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton({ open = false }) { Text(stringResource(R.string.action_cancel)) }
                }
                val offset = if (media) 0 else 1
                Strip(
                    listOf(
                        stringResource(R.string.picker_tab_library),
                        stringResource(R.string.picker_tab_browse),
                        stringResource(R.string.picker_tab_path)
                    ).drop(offset),
                    tab - offset
                ) { tab = it + offset; error = "" }
                if (checking) SlowProgress()
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                when (tab) {
                    0 -> {
                        val files = catalog(iso == true).filter(::allowed)
                        Caption(stringResource(R.string.picker_in_place_hint))
                        if (files.isEmpty()) Text(stringResource(R.string.picker_no_matching))
                        LazyColumn {
                            items(files) { file ->
                                Entry(R.drawable.disc_vm, File(file).name, File(file).parent.orEmpty()) { choose(file) }
                            }
                        }
                    }
                    1 -> {
                        fun visit(next: String) { dir = next; error = "" }
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            TextButton({ visit(alsDir) }) { Text("ALS") }
                            TextButton({ visit("/storage/emulated/0") }) { Text(stringResource(R.string.picker_phone_storage)) }
                            TextButton({ visit("/data") }) { Text("/data") }
                        }
                        Text(dir, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        if (dir != "/") TextButton({ visit(File(dir).parent ?: "/") }) { Text(stringResource(R.string.picker_parent_dir)) }
                        key(dir) {
                            val listing by produceState<Result<List<String>>?>(null) {
                                val d = quote(dir)
                                value = withContext(Dispatchers.IO) {
                                    runCatching {
                                        val parts = rootRead("cd $d || exit 1; find . -mindepth 1 -maxdepth 1 -type d -print0 && printf '\\0' && find . -maxdepth 1 -type f -print0")
                                            .split('\u0000')
                                        val folders = parts.takeWhile { it.isNotEmpty() }.sorted().map { it.drop(2) + "/" }
                                        folders + parts.drop(folders.size + 1).filter { it.isNotEmpty() && allowed(it) }.sorted().map { it.drop(2) }
                                    }
                                }
                            }
                            val entries = listing?.getOrNull()
                            when {
                                listing == null -> SlowProgress()
                                entries == null -> Text(stringResource(R.string.picker_dir_denied))
                                entries.isEmpty() -> Caption(stringResource(R.string.picker_dir_empty))
                                else -> LazyColumn {
                                    items(entries) { name ->
                                        val folder = name.endsWith("/")
                                        Row(
                                            Modifier.fillMaxWidth().clickable {
                                                val next = File(dir, name).path
                                                if (folder) visit(next) else choose(next)
                                            }.padding(vertical = 14.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(name.removeSuffix("/"), Modifier.weight(1f), color = if (folder) MaterialTheme.colorScheme.primary else LocalContentColor.current)
                                            if (folder) Text("›")
                                        }
                                    }
                                }
                            }
                        }
                    }
                    else -> Column(Modifier.verticalScroll(rememberScrollState())) {
                        ALSTextField(stringResource(R.string.picker_abs_path), input, path = true, singleLine = false) { input = it; error = "" }
                        Caption(stringResource(R.string.picker_root_hint))
                        Action(stringResource(R.string.picker_use_file)) { choose(input) }
                    }
                }
            }
        }
    }
}

private val diskSuffixes = setOf("raw", "img", "qcow", "qcow2", "vdi", "vmdk", "vhd", "vhdx", "vpc", "qed", "dmg", "bochs", "cloop", "parallels")
