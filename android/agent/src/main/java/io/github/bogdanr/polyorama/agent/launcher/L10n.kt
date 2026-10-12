package io.github.bogdanr.polyorama.agent.launcher

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import io.github.bogdanr.polyorama.agent.R
import java.util.Locale

/**
 * Launcher languages. Texts live in `res/values` (English, the fallback for any other system
 * language) and `res/values-ro`. [AUTO] follows the system locale; the units ship with en-US,
 * so a wall that should speak Romanian is set to [RO] (Settings or `POST /api/launcher?lang=ro`).
 */
enum class Lang(val tag: String?) {
    AUTO(null), EN("en"), RO("ro");

    /** The language actually shown: [AUTO] resolved against the system locale. */
    fun resolved(): Lang = if (this != AUTO) this
        else if (Resources.getSystem().configuration.locales[0].language == "ro") RO else EN
}

object L10n {
    @Volatile private var cache: Pair<Lang, Context>? = null

    /** [base] with the launcher's language applied: for an activity's `attachBaseContext`. */
    fun wrap(base: Context, lang: Lang = LauncherPrefs(base).lang): Context {
        val tag = lang.tag ?: return base
        val cfg = Configuration(base.resources.configuration)
        cfg.setLocale(Locale.forLanguageTag(tag))
        return base.createConfigurationContext(cfg)
    }

    /** A context in [lang] for code outside the activities (prefs, API), cached per language. */
    fun of(ctx: Context, lang: Lang): Context {
        cache?.let { (l, c) -> if (l == lang) return c }
        return wrap(ctx.applicationContext ?: ctx, lang).also { cache = lang to it }
    }

    /** The locale [ctx]'s resources are in (dates, day and month names). */
    fun locale(ctx: Context): Locale = ctx.resources.configuration.locales[0]

    /** A language's own name, e.g. for the Settings row. */
    fun name(ctx: Context, lang: Lang): String = when (lang) {
        Lang.AUTO -> ctx.getString(R.string.lang_auto, name(ctx, lang.resolved()))
        Lang.EN -> ctx.getString(R.string.lang_name_en)
        Lang.RO -> ctx.getString(R.string.lang_name_ro)
    }
}
