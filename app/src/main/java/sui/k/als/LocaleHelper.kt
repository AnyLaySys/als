package sui.k.als

import android.app.LocaleManager
import android.content.Context
import android.os.LocaleList
import androidx.annotation.StringRes

internal enum class AppLanguage(val tag: String?, val nativeName: String) {
    System(null, ""),
    ZhHans("zh-Hans-CN", "简体中文"),
    ZhHant("zh-Hant-TW", "繁體中文"),
    En("en-US", "English"),
}

internal object LocaleHelper {
    fun current(context: Context): AppLanguage {
        val locales = context.getSystemService(LocaleManager::class.java)?.applicationLocales
            ?: return AppLanguage.System
        if (locales.isEmpty) return AppLanguage.System
        val tag = locales[0].toLanguageTag()
        return when {
            tag.startsWith("zh-Hant", ignoreCase = true) ||
                tag.equals("zh-TW", ignoreCase = true) ||
                tag.equals("zh-HK", ignoreCase = true) ||
                tag.equals("zh-MO", ignoreCase = true) -> AppLanguage.ZhHant
            tag.startsWith("zh", ignoreCase = true) -> AppLanguage.ZhHans
            tag.startsWith("en", ignoreCase = true) -> AppLanguage.En
            else -> AppLanguage.System
        }
    }

    fun apply(context: Context, language: AppLanguage) {
        val mgr = context.getSystemService(LocaleManager::class.java) ?: return
        val list = if (language.tag == null) {
            LocaleList.getEmptyLocaleList()
        } else {
            LocaleList.forLanguageTags(language.tag)
        }
        mgr.applicationLocales = list
    }

    fun cliGuideAsset(context: Context): String {
        val loc = context.resources.configuration.locales[0]
        val tag = loc.toLanguageTag()
        return when {
            tag.startsWith("zh-Hant", ignoreCase = true) ||
                loc.country.equals("TW", ignoreCase = true) ||
                loc.country.equals("HK", ignoreCase = true) ||
                loc.country.equals("MO", ignoreCase = true) -> "cli-guide-zh-Hant.txt"
            loc.language.equals("zh", ignoreCase = true) -> "cli-guide-zh-Hans.txt"
            else -> "cli-guide-en.txt"
        }
    }
}

internal fun appStr(@StringRes id: Int, vararg args: Any): String =
    if (args.isEmpty()) ALSApplication.instance.getString(id)
    else ALSApplication.instance.getString(id, *args)
