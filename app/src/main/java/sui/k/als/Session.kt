package sui.k.als

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import org.json.*
import sui.k.als.qemu.vm.*
import sui.k.als.ui.*

import androidx.compose.foundation.gestures.*
import android.provider.MediaStore
import android.view.PixelCopy
import android.graphics.Bitmap
import android.widget.Toast
import android.content.pm.ActivityInfo
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset

internal class DisplayControls {
    var full by mutableStateOf(true)
    var capture by mutableStateOf(true)
    var fit by mutableStateOf(true)
    var relative by mutableStateOf(false)
}

private fun VMView.saveFrame(scope: CoroutineScope) {
    val image = Bitmap.createBitmap(holder.surfaceFrame.width(), holder.surfaceFrame.height(), Bitmap.Config.ARGB_8888)
    PixelCopy.request(this, image, { result ->
        scope.launch {
            val message = withContext(Dispatchers.IO) {
                runCatching {
                    check(result == PixelCopy.SUCCESS)
                    val values = android.content.ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, "ALS-" + System.currentTimeMillis() + ".png")
                        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ALS")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                    val resolver = context.contentResolver
                    val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
                    try {
                        checkNotNull(resolver.openOutputStream(uri)).use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                        values.clear()
                        values.put(MediaStore.Images.Media.IS_PENDING, 0)
                        check(resolver.update(uri, values, null, null) == 1)
                    } catch (e: Exception) {
                        resolver.delete(uri, null, null); throw e
                    }
                    context.getString(R.string.ses_screenshot_ok)
                }.getOrElse { context.getString(R.string.ses_screenshot_fail) }
            }
            image.recycle()
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }, handler)
}

@Composable
internal fun BoxScope.Session(
    launch: VMLaunch,
    hidden: Boolean,
    toggle: () -> Unit,
    console: () -> Unit,
    mode: DisplayControls,
    view: VMDisplay,
    displayWidth: Int,
    displayHeight: Int,
    pip: Boolean
) {
    val profile = launch.profileId
    val name = remember(launch) { JSONObject(launch.configuration).optString("name") }
    val activity = LocalContext.current as android.app.Activity
    val c = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var expanded by rememberSaveable { mutableStateOf(false) }
    var log by rememberSaveable { mutableStateOf(false) }
    var request by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var side by rememberSaveable { mutableStateOf(false) }
    val height = with(LocalDensity.current) { LocalConfiguration.current.screenHeightDp.dp.toPx() }
    var fraction by rememberSaveable { mutableFloatStateOf(-.18f) }
    var page by remember { mutableIntStateOf(0) }
    fun openTools() { view.hideIme(); page = 0; expanded = true }
    fun ime() { expanded = false; view.showIme() }
    var tucked by rememberSaveable { mutableStateOf(false) }
    BackHandler(expanded) { expanded = false; request = "" }
    var paste by remember { mutableStateOf<String?>(null) }
    VmWindowPolicy(activity, launch, displayWidth, displayHeight, expanded || log || paste != null)
    if (pip) return
    val channel = VMRuntime.selected.clipboard
    val serial = JSONObject(launch.configuration).optBoolean("serial", true)
    val terminal = VMRuntime.selected.console?.session?.emulator
    paste?.let { preview ->
        AlertDialog(
            { paste = null },
            title = { Text(stringResource(R.string.ses_paste_title)) },
            text = {
                OutlinedTextField(preview, { paste = it }, maxLines = 7, label = { Text(stringResource(R.string.ses_paste_label)) })
            },
            confirmButton = {
                if (serial && terminal != null) TextButton({
                    terminal.paste(preview)
                    paste = null
                    expanded = false
                    console()
                }, enabled = preview.isNotEmpty()) { Text(stringResource(R.string.ses_paste_serial)) }
                TextButton({
                    paste = null
                    expanded = false
                    view.screen.postDelayed({ view.screen.requestFocus(); view.screen.sendText(preview, channel?.ready == true) }, 180)
                }, enabled = preview.isNotEmpty()) {
                    Text(stringResource(if (channel?.ready == true) R.string.ses_paste_desktop else R.string.ses_paste_type))
                }
            },
            dismissButton = { TextButton({ paste = null }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }
    if (log) Reader(VMRuntime.selected.currentLaunch?.runId ?: launch.runId, name) { log = false }
    if (!expanded) {
        if (tucked) {
            Box(
                Modifier.align(if (side) Alignment.CenterStart else Alignment.CenterEnd)
                    .offset { IntOffset(0, (height * fraction).toInt()) }.size(16.dp, 112.dp)
                    .pointerInput(side) {
                        detectHorizontalDragGestures { change, dx ->
                            if (if (side) dx > 0 else dx < 0) {
                                change.consume(); tucked = false; openTools()
                            }
                        }
                    }
            )
            BackHandler { tucked = false; openTools() }
            return
        }
        Box(
            Modifier.align(if (side) Alignment.CenterStart else Alignment.CenterEnd)
                .offset { IntOffset(0, (height * fraction).toInt()) }
                .pointerInput(height) { detectVerticalDragGestures { change, dy -> change.consume(); fraction = (fraction + dy / height).coerceIn(-.39f, .39f) } }
                .combinedClickable(
                    onClickLabel = stringResource(R.string.ses_handle_tools),
                    onLongClickLabel = stringResource(R.string.soft_keyboard),
                    onLongClick = { ime() },
                    onClick = { openTools() }
                )
                .size(28.dp, 72.dp),
            contentAlignment = if (side) Alignment.CenterStart else Alignment.CenterEnd
        ) {
            Box(
                Modifier.padding(horizontal = 5.dp).size(5.dp, 44.dp)
                    .background(Color.Black.copy(alpha = .42f), RoundedCornerShape(4.dp))
                    .padding(1.dp).fillMaxSize().background(Color.White.copy(alpha = .68f), RoundedCornerShape(3.dp))
            )
        }
        return
    }
    val portrait = LocalConfiguration.current.screenHeightDp > LocalConfiguration.current.screenWidthDp
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .18f)).clickable { expanded = false; request = "" })
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color.White, onPrimary = Color.Black,
            surface = Color(0xff191a1c), onSurface = Color.White, onSurfaceVariant = Color(0xffb3b5ba),
            primaryContainer = Color(0xff393b40), onPrimaryContainer = Color.White
        )
    ) {
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            Column(
                Modifier.align(if (portrait) Alignment.BottomCenter else if (side) Alignment.CenterStart else Alignment.CenterEnd)
                    .safeDrawingPadding().padding(10.dp).widthIn(max = if (portrait) 420.dp else 302.dp).fillMaxWidth()
                    .background(Color(0xfa191a1c), RoundedCornerShape(18.dp)).clickable(enabled = false) {}
                    .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                val cfgJson = remember(launch) { runCatching { JSONObject(launch.configuration) }.getOrNull() }
                val gpuBadge = when (cfgJson?.optString("displayDevice")) {
                    "virtio-gpu-kbase-pci" -> stringResource(R.string.ses_gpu_mali)
                    "virtio-gpu-gl-pci" -> "VirGL"
                    "ramfb" -> "ramfb"
                    else -> ""
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium, fontSize = 16.sp)
                        Text(
                            buildString {
                                append("$displayWidth × $displayHeight")
                                if (gpuBadge.isNotEmpty()) append("  ·  $gpuBadge")
                            },
                            fontSize = 12.sp,
                            color = Color.LightGray
                        )
                    }
                    IconButton({ expanded = false; request = "" }) { Icon(painterResource(R.drawable.expand_more), stringResource(R.string.ses_collapse)) }
                }
                Row(Modifier.fillMaxWidth()) {
                    listOf(R.string.ses_tab_quick, R.string.ses_tab_display, R.string.ses_tab_input, R.string.ses_tab_power).forEachIndexed { index, resId ->
                        Column(Modifier.weight(1f).clickable { page = index; request = "" }, horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(stringResource(resId), Modifier.padding(vertical = 10.dp), fontSize = 14.sp, color = if (page == index) Color.White else Color.LightGray)
                            Box(Modifier.fillMaxWidth().height(2.dp).background(if (page == index) Color.White else Color(0xff343538)))
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                when (page) {
                    0 -> {
                        Row(Modifier.fillMaxWidth()) {
                            Shortcut(R.drawable.keyboard_alt_24, stringResource(R.string.soft_keyboard)) { ime() }
                            Shortcut(R.drawable.paste_vm, stringResource(R.string.ses_btn_paste)) {
                                paste = activity.getSystemService(android.content.ClipboardManager::class.java)
                                    .primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                            }
                            Shortcut(R.drawable.preview, stringResource(R.string.ses_btn_shot)) { expanded = false; if (view.screen.holder.surface.isValid) view.screen.saveFrame(scope) }
                            Shortcut(R.drawable.logs_vm, stringResource(R.string.ses_btn_logs)) { log = true }
                        }
                        Row(Modifier.fillMaxWidth()) {
                            Shortcut(R.drawable.keyboard_alt_24, stringResource(if (hidden) R.string.ses_btn_show_keys else R.string.ses_btn_hide_keys)) { toggle(); expanded = false }
                            Shortcut(R.drawable.chip_vm, stringResource(R.string.ses_btn_host_term)) {
                                expanded = false
                                activity.startActivity(android.content.Intent(activity, MainActivity::class.java).putExtra("destination", Destination.Sessions.name))
                            }
                            if (serial) Shortcut(R.drawable.terminal, stringResource(R.string.ses_btn_serial)) { expanded = false; console() }
                            Shortcut(R.drawable.machines, stringResource(R.string.ses_btn_bg)) { activity.finish() }
                        }
                        if (channel != null) Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(enabled = channel.ready && channel.available, onClick = {
                                channel.copy { value ->
                                    if (activity.hasWindowFocus() && VMRuntime.selected.clipboard === channel) {
                                        if (!value.isNullOrEmpty()) activity.getSystemService(android.content.ClipboardManager::class.java)
                                            .setPrimaryClip(android.content.ClipData.newPlainText(activity.getString(R.string.ses_clip_label), value))
                                        else Toast.makeText(activity, activity.getString(R.string.ses_clip_empty), Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }) { Text(stringResource(R.string.ses_clip_copy)) }
                            Caption(
                                stringResource(
                                    when {
                                        !channel.ready -> R.string.ses_clip_waiting
                                        !channel.available -> R.string.ses_clip_copy_first
                                        else -> R.string.ses_clip_ready
                                    }
                                )
                            )
                        }
                        VMRuntime.workers.filter { it.busy && it != VMRuntime.selected }.forEach { w ->
                            val other = w.currentLaunch ?: return@forEach
                            Entry(R.drawable.machines, JSONObject(other.configuration).optString("name"), stringResource(R.string.ses_switch_slot, w.slot + 1)) {
                                view.releaseInput(); expanded = false; VMRuntime.select(w)
                            }
                        }
                    }
                    1 -> {
                        Caption(stringResource(R.string.ses_scale_caption))
                        Strip(listOf(stringResource(R.string.ses_scale_fit), stringResource(R.string.ses_scale_native)), if (mode.fit) 0 else 1) { mode.fit = it == 0 }
                        Row {
                            TextButton({ mode.full = !mode.full }) { Text(stringResource(if (mode.full) R.string.ses_exit_full else R.string.ses_enter_full)) }
                            TextButton({
                                activity.requestedOrientation = if (portrait) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                            }) { Text(stringResource(R.string.ses_rotate)) }
                        }
                        Row {
                            TextButton({ side = !side; expanded = false }) { Text(stringResource(R.string.ses_swap_side)) }
                            TextButton({
                                tucked = true; expanded = false
                                Toast.makeText(activity, activity.getString(R.string.ses_hide_handle_toast), Toast.LENGTH_LONG).show()
                            }) { Text(stringResource(R.string.ses_hide_handle)) }
                        }
                    }
                    2 -> {
                        Row(verticalAlignment = Alignment.CenterVertically) { Text(stringResource(R.string.ses_onscreen_keys), Modifier.weight(1f)); Switch(!hidden, { toggle() }) }
                        Caption(stringResource(R.string.ses_pointer_caption))
                        Strip(listOf(stringResource(R.string.ses_pointer_touch), stringResource(R.string.ses_pointer_trackpad)), if (mode.relative) 1 else 0) {
                            view.releaseInput(); mode.relative = it == 1
                        }
                        Text(
                            stringResource(if (mode.relative) R.string.ses_trackpad_hint else R.string.ses_touch_hint),
                            style = MaterialTheme.typography.bodySmall, color = Color.LightGray,
                            modifier = Modifier.padding(vertical = 6.dp)
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.ses_capture_kbd), Modifier.weight(1f))
                            Switch(mode.capture, { view.releaseInput(); mode.capture = it })
                        }
                        Row {
                            TextButton({ view.releaseInput(); expanded = false }) { Text(stringResource(R.string.ses_release_input)) }
                        }
                        if (serial && terminal != null) TextButton({
                            val output = terminal.screen.transcriptText.takeLast(32768)
                            if (output.isNotBlank()) activity.getSystemService(android.content.ClipboardManager::class.java)
                                .setPrimaryClip(android.content.ClipData.newPlainText(activity.getString(R.string.ses_serial_label), output))
                            else Toast.makeText(activity, activity.getString(R.string.ses_serial_empty), Toast.LENGTH_SHORT).show()
                        }) { Text(stringResource(R.string.ses_copy_serial)) }
                    }
                }
                if (page != 3) return@Column
                if (profile == null) { Text(stringResource(R.string.ses_power_guest_only)); return@Column }
                if (error.isNotEmpty()) Text(error, color = c.error)
                if (busy) SlowProgress()
                else if (request == "") Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    TextButton({ request = "restart" }) { Text(stringResource(R.string.ses_power_restart)) }
                    TextButton({ request = "shutdown" }) { Text(stringResource(R.string.ses_power_shutdown), color = c.error) }
                } else Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(if (request == "shutdown") R.string.ses_power_confirm_sd else R.string.ses_power_confirm_rs), Modifier.weight(1f))
                    TextButton({ request = "" }) { Text(stringResource(R.string.action_cancel)) }
                    Action(stringResource(R.string.action_confirm)) {
                        val op = request
                        busy = true
                        scope.launch {
                            val result = withContext(Dispatchers.IO) { runCatching { tool(op, profile) } }
                            busy = false; request = ""
                            error = result.exceptionOrNull()?.message.orEmpty()
                            if (result.isSuccess) expanded = false
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.Shortcut(icon: Int, title: String, action: () -> Unit) {
    Column(
        Modifier.weight(1f).clickable(onClick = action).padding(vertical = 11.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(painterResource(icon), null, Modifier.size(22.dp))
        Spacer(Modifier.height(6.dp))
        Text(title, fontSize = 12.sp, maxLines = 1)
    }
}
