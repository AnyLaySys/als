package sui.k.als.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.*
import android.content.Context
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import sui.k.als.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ALSScaffold(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    floatingAction: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background, topBar = {
            TopAppBar(
                title = {
                Column {
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    subtitle?.let {
                        Text(
                            it,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }, navigationIcon = {
                onBack?.let {
                    IconButton(onClick = it) {
                        Icon(
                            painterResource(R.drawable.arrow_back),
                            stringResource(R.string.action_back),
                            Modifier.size(24.dp)
                        )
                    }
                }
            }, actions = actions, colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background
            )
            )
        }, floatingActionButton = floatingAction, content = content
    )
}

@Composable
fun ALSSection(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            title,
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 3.dp)
        )
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                Modifier.padding(9.dp), verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                content()
            }
        }
    }
}

@Composable
fun ALSTextField(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    numeric: Boolean = false,
    path: Boolean = false,
    supporting: String? = null,
    placeholder: String? = null,
    trailing: @Composable (() -> Unit)? = null,
    onValueChange: (String) -> Unit
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        colors = OutlinedTextFieldDefaults.colors(
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
        ),
        label = { Text(label) },
        supportingText = supporting?.let { { Text(it) } },
        placeholder = placeholder?.let { { Text(it) } },
        singleLine = singleLine,
        keyboardOptions = when {
            numeric -> KeyboardOptions(keyboardType = KeyboardType.Number)
            path -> KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false)
            else -> KeyboardOptions.Default
        },
        trailingIcon = trailing,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.fillMaxWidth()
    )
}

@Composable
fun ALSSwitchRow(
    label: String, supporting: String? = null, checked: Boolean, onChange: (Boolean) -> Unit
) {
    Row(Modifier
        .fillMaxWidth()
        .defaultMinSize(minHeight = 54.dp)
        .clickable { onChange(!checked) }
        .padding(horizontal = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(9.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            supporting?.let {
                Text(
                    it,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
fun ALSChoiceField(
    label: String, value: String, options: List<String>, onSelected: (String) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(
        onClick = { open = true },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp)
    ) {
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.Start) {
            Text(
                label,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall
            )
            Text(choiceTitle(value, LocalContext.current), style = MaterialTheme.typography.bodyLarge)
        }
        Icon(
            painterResource(R.drawable.expand_more),
            stringResource(R.string.action_expand),
            Modifier.size(24.dp)
        )
    }
    if (open) {
        AlertDialog(onDismissRequest = { open = false }, title = { Text(label) }, text = {
            Column {
                options.forEachIndexed { index, option ->
                    Text(
                        choiceTitle(option, LocalContext.current),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onSelected(option)
                                open = false
                            }
                            .padding(vertical = 9.dp),
                        color = if (option == value) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.bodyMedium)
                    if (index != options.lastIndex) HorizontalDivider()
                }
            }
        }, confirmButton = {
            TextButton(onClick = {
                open = false
            }) { Text(stringResource(R.string.action_close)) }
        })
    }
}

@Composable
fun ALSPathField(
    label: String, value: String, modifier: Modifier = Modifier, onValueChange: (String) -> Unit
) {
    ALSTextField(
        label = label,
        value = value,
        modifier = modifier,
        path = true,
        supporting = if (value.isNotBlank() && !value.startsWith("/")) stringResource(R.string.absolute_path) else null,
        placeholder = stringResource(R.string.absolute_path),
        onValueChange = onValueChange
    )
}

@Composable
fun ALSIconAction(
    icon: Int,
    description: String,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit
) {
    IconButton(onClick = onClick) {
        Icon(painterResource(icon), description, Modifier.size(24.dp), tint = tint)
    }
}

internal fun choiceTitle(value: String, ctx: Context = sui.k.als.ALSApplication.instance) = when (value) {
    "auto" -> ctx.getString(R.string.choice_auto)
    "threads" -> ctx.getString(R.string.choice_threads)
    "io_uring" -> ctx.getString(R.string.choice_io_uring)
    "writeback" -> ctx.getString(R.string.choice_writeback)
    "writethrough" -> ctx.getString(R.string.choice_writethrough)
    "none" -> ctx.getString(R.string.choice_none)
    "directsync" -> ctx.getString(R.string.choice_directsync)
    "ignore" -> ctx.getString(R.string.choice_ignore)
    "unmap" -> ctx.getString(R.string.choice_unmap)
    "virtio-gpu-kbase-pci" -> ctx.getString(R.string.choice_gpu_kbase)
    "virtio-gpu-gl-pci" -> ctx.getString(R.string.choice_gpu_virgl)
    "ramfb" -> ctx.getString(R.string.choice_gpu_ramfb)
    "off" -> ctx.getString(R.string.choice_off)
    "reset" -> ctx.getString(R.string.choice_reset)
    "shutdown" -> ctx.getString(R.string.choice_shutdown)
    "poweroff" -> ctx.getString(R.string.choice_poweroff)
    "pause" -> ctx.getString(R.string.choice_pause)
    "debug" -> ctx.getString(R.string.choice_debug)
    "qcow2" -> ctx.getString(R.string.choice_fmt_qcow2)
    "raw" -> ctx.getString(R.string.choice_fmt_raw)
    "qcow" -> ctx.getString(R.string.choice_fmt_qcow)
    "vpc" -> ctx.getString(R.string.choice_fmt_vpc)
    "vhdx" -> ctx.getString(R.string.choice_fmt_vhdx)
    "vdi" -> ctx.getString(R.string.choice_fmt_vdi)
    "vmdk" -> ctx.getString(R.string.choice_fmt_vmdk)
    "qed" -> ctx.getString(R.string.choice_fmt_qed)
    "parallels" -> ctx.getString(R.string.choice_fmt_parallels)
    else -> value
}
