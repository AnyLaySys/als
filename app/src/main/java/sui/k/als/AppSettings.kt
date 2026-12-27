package sui.k.als

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

internal data class AppConfig(
    val su: String = "su",
    val autoPruneLogs: Boolean = true,
    val followVpn: Boolean = true,
    val mediaDisk: Set<String> = emptySet(),
    val mediaIso: Set<String> = emptySet(),
)

/**
 * Unified persistent app settings stored at files/config/app.json.
 * Replaces fragmented shared_prefs XML files (su, journal, media, connections).
 */
internal object AppSettings {
    private val lock = Any()
    val revision = MutableStateFlow(0L)

    fun load(context: Context? = runCatching { ALSApplication.instance }.getOrNull()): AppConfig =
        synchronized(lock) {
            val file = AppPaths.appSettingsFile(context)
            if (!file.isFile) return AppConfig()
            runCatching {
                val obj = JSONObject(AtomicFile(file).readFully().decodeToString())
                val media = obj.optJSONObject("media") ?: JSONObject()
                fun readSet(key: String): Set<String> {
                    val arr = media.optJSONArray(key) ?: return emptySet()
                    return buildSet {
                        for (i in 0 until arr.length()) {
                            arr.optString(i).takeIf { it.isNotBlank() }?.let(::add)
                        }
                    }
                }
                AppConfig(
                    su = obj.optString("su", "su").ifBlank { "su" },
                    autoPruneLogs = obj.optBoolean("autoPruneLogs", true),
                    followVpn = obj.optBoolean("followVpn", true),
                    mediaDisk = readSet("disk"),
                    mediaIso = readSet("iso"),
                )
            }.getOrDefault(AppConfig())
        }

    fun update(
        context: Context? = runCatching { ALSApplication.instance }.getOrNull(),
        transform: (AppConfig) -> AppConfig,
    ): AppConfig = synchronized(lock) {
        val prev = load(context)
        val next = transform(prev)
        val file = AppPaths.appSettingsFile(context)
        file.parentFile?.mkdirs()
        val media = JSONObject()
            .put("disk", JSONArray(next.mediaDisk.sorted()))
            .put("iso", JSONArray(next.mediaIso.sorted()))
        val json = JSONObject()
            .put("version", 1)
            .put("su", next.su)
            .put("autoPruneLogs", next.autoPruneLogs)
            .put("followVpn", next.followVpn)
            .put("media", media)
        val target = AtomicFile(file)
        val out = target.startWrite()
        try {
            out.write(json.toString(2).encodeToByteArray())
            target.finishWrite(out)
        } catch (e: Exception) {
            target.failWrite(out)
            throw e
        }
        revision.value++
        next
    }
}
