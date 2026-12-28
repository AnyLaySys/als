package sui.k.als

import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.composeunstyled.DisclosedContent
import com.composeunstyled.DisclosureButton
import com.composeunstyled.UnstyledDisclosure

@Composable
internal fun DisclosureRow(icon: Int, title: String, value: String = "", content: @Composable (() -> Unit) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    UnstyledDisclosure(expanded = open, onExpandedChange = { open = it }) {
        Column(Modifier.fillMaxWidth()) {
            DisclosureButton(modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().heightIn(min = 54.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Glyph(icon, scheme.onSurfaceVariant)
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    if (value.isNotBlank()) Text(value, color = scheme.primary, style = MaterialTheme.typography.labelMedium)
                    Icon(painterResource(R.drawable.expand_more), null,
                        Modifier.size(20.dp).graphicsLayer { rotationZ = if (open) 180f else 0f })
                }
            }
            DisclosedContent(enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) { content { open = false } }
            }
        }
    }
}
