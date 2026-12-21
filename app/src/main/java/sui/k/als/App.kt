package sui.k.als

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import sui.k.als.qemu.gzvm.*
import sui.k.als.ui.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import sui.k.als.qemu.vm.validPaths
import java.util.UUID

@Composable
fun App(
    onQemuGunyah: () -> Unit,
    active: Boolean,
    onDisplay: () -> Unit,
    onConsole: () -> Unit,
    onStart: (QemuGzvmConfig) -> Unit,
    onEdit: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val revision by profileRevision.collectAsState()
    val machines by produceState(emptyList<Pair<GzvmProfile, QemuGzvmConfig?>>(), revision) {
        value = withContext(Dispatchers.IO) { profiles(context) }
    }
    var removing by remember { mutableStateOf<GzvmProfile?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun change(action: () -> Unit, done: () -> Unit = {}) {
        if (busy || active) return
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching(action) }
            busy = false
            result.onSuccess { done() }.onFailure {
                Toast.makeText(context, R.string.profile_error, Toast.LENGTH_LONG).show()
            }
        }
    }

    fun create(base: QemuGzvmConfig?) {
        val profile = GzvmProfile(UUID.randomUUID().toString())
        val cfg = base?.copy(name = context.getString(R.string.profile_copy, base.name))
            ?: QemuGzvmConfig(name = context.getString(R.string.profile_new) + " " + (machines.size + 1))
        change({ profile.save(context, cfg) }) { onEdit(profile.id) }
    }

    var stopping by remember(active) { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(enabled = active) {
        (context as? android.app.Activity)?.moveTaskToBack(true)
    }
    if (active && stopping) AlertDialog(onDismissRequest = { stopping = false },
        title = { Text(stringResource(R.string.vm_force)) },
        text = { Text(stringResource(R.string.vm_stop_warning)) },
        confirmButton = { TextButton(onClick = {
            stopping = false
            sui.k.als.qemu.vm.VMRuntime.stop()
        }) { Text(stringResource(R.string.vm_force)) } },
        dismissButton = { TextButton(onClick = { stopping = false }) {
            Text(stringResource(android.R.string.cancel))
        } })
    var tools by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    if (tools && !active) {
        DiskTools { tools = false }
        return
    }
    val gz = "gzvm" in backends
    Scaffold(floatingActionButton = {
        if (!active && gz && !busy) ExtendedFloatingActionButton(
            onClick = { create(null) },
            icon = { Icon(painterResource(R.drawable.add), null) },
            text = { Text(stringResource(R.string.profile_new)) },
            containerColor = MaterialTheme.colorScheme.primary)
    }) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(20.dp, 22.dp, 20.dp, 108.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item {
                Text("ALS   /   " + backends.joinToString("  ·  ") { it.uppercase() },
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.library), style = MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 8.dp))
                if (!active && !busy) Row(verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalButton(onClick = { tools = true }) { Text(stringResource(R.string.tools)) }
                    if (gz) ImagePicker(json = true) { path ->
                        val profile = GzvmProfile(UUID.randomUUID().toString())
                        change({
                            val text = rootRead("test -f ${quote(path)} && head -c 65537 ${quote(path)}")
                            require(text.toByteArray().size <= 65536 && org.json.JSONObject(text).getInt("schemaVersion") == 7)
                            val config = parseQemuGzvmConfigJson(text)
                            require(config.validPaths() && config.cpuCores > 0 && config.memMiB > 0)
                            profile.save(context, config)
                        }) { onEdit(profile.id) }
                    }
                }
            }
            if (backends.isEmpty()) item {
                Text(stringResource(R.string.unsupported))
                TextButton({ scope.launch { runCatching { detect() } } }) { Text(stringResource(R.string.backend_retry)) }
            }
            if (active) item {
                Button(onClick = onDisplay, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.vm_return))
                }
            }
            if (active) item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = onConsole) { Text(stringResource(R.string.terminal)) }
                    TextButton(onClick = { stopping = true }) {
                        Text(stringResource(R.string.vm_force), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            if (gz) items(machines, key = { it.first.id }) { (profile, cfg) ->
                var menu by remember { mutableStateOf(false) }
                Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                                Icon(painterResource(R.drawable.preview), null, Modifier.padding(12.dp).size(26.dp),
                                    tint = MaterialTheme.colorScheme.primary)
                            }
                            Column(Modifier.weight(1f)) {
                                Text(cfg?.name?.ifBlank { stringResource(R.string.profile_new) }
                                    ?: stringResource(R.string.profile_error), style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (profile == defaultProfile) Text(stringResource(R.string.vm_default),
                                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        HorizontalDivider(Modifier.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.outlineVariant)
                        val media = cfg?.let {
                            (if (it.disk) it.diskPaths else emptyList()) +
                                (if (it.cdrom) it.isoPaths else emptyList())
                        }.orEmpty().filter(String::isNotBlank)
                        if (cfg != null) {
                            Text("${cfg.cpuCores} vCPU    ·    ${cfg.memMiB} MiB    ·    ${cfg.width} × ${cfg.height}",
                                style = MaterialTheme.typography.bodyMedium)
                            Text(media.joinToString("  ·  ") { it.substringAfterLast('/') }
                                .ifEmpty { stringResource(R.string.vm_no_media) },
                                style = MaterialTheme.typography.bodySmall, maxLines = 2,
                                overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { cfg?.let(onStart) }, enabled = !active && !busy && media.isNotEmpty() && cfg?.validPaths() == true,
                                modifier = Modifier.weight(1f)) { Text(stringResource(R.string.start)) }
                            FilledTonalButton(onClick = { onEdit(profile.id) }, enabled = !active && !busy && cfg != null,
                                modifier = Modifier.weight(1f)) { Text(stringResource(R.string.vm_edit)) }
                            Box {
                                TextButton(onClick = { menu = true }, enabled = !active && !busy) {
                                    Text(stringResource(R.string.vm_more))
                                }
                                DropdownMenu(menu, { menu = false }) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.vm_duplicate)) },
                                        enabled = cfg != null, onClick = { menu = false; create(cfg) })
                                    if (profile != defaultProfile) DropdownMenuItem(
                                        text = { Text(stringResource(R.string.vm_remove)) },
                                        onClick = { menu = false; removing = profile })
                                }
                            }
                        }
                    }
                }
            }
            if ("gunyah" in backends) item {
                OutlinedButton(onClick = onQemuGunyah, enabled = !active && !busy, modifier = Modifier.fillMaxWidth()) {
                    Text("Gunyah  ·  " + stringResource(R.string.vm_edit))
                }
            }
        }
    }
    removing?.let { profile ->
        AlertDialog(onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.vm_remove)) },
            text = { Text(stringResource(R.string.vm_keep_disk)) },
            confirmButton = { TextButton(onClick = {
                removing = null
                change({ profile.remove(context) })
            }) { Text(stringResource(R.string.vm_remove)) } },
            dismissButton = { TextButton(onClick = { removing = null }) {
                Text(stringResource(android.R.string.cancel))
            } })
    }
}
