package com.etherscope.wear

import android.content.Context
import android.content.ContextWrapper
import android.content.res.AssetManager
import android.content.res.Configuration
import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.util.Locale

enum class WatchLanguageMode(val code: String) {
    SYSTEM("system"),
    RU("ru"),
    EN("en");

    fun next(): WatchLanguageMode = when (this) {
        SYSTEM -> RU
        RU -> EN
        EN -> SYSTEM
    }

    companion object {
        fun fromCode(raw: String?): WatchLanguageMode = when (raw?.lowercase(Locale.ROOT)) {
            "ru" -> RU
            "en" -> EN
            else -> SYSTEM
        }
    }
}

private class WearLocalizedContextWrapper(
    base: Context,
    private val localizedDelegate: Context
) : ContextWrapper(base) {
    override fun getResources(): Resources = localizedDelegate.resources
    override fun getAssets(): AssetManager = localizedDelegate.assets
    override fun createConfigurationContext(overrideConfiguration: Configuration): Context =
        localizedDelegate.createConfigurationContext(overrideConfiguration)
}

fun resolveEffectiveWearLocale(mode: WatchLanguageMode, systemConfig: Configuration? = null): Locale {
    return when (mode) {
        WatchLanguageMode.RU -> Locale("ru")
        WatchLanguageMode.EN -> Locale.ENGLISH
        WatchLanguageMode.SYSTEM -> {
            val sysLocale = systemConfig?.locales?.takeIf { !it.isEmpty }?.get(0) ?: Locale.getDefault()
            if (sysLocale.language.lowercase(Locale.ROOT).startsWith("ru")) {
                Locale("ru")
            } else {
                Locale.ENGLISH
            }
        }
    }
}

fun Context.withWearLanguage(mode: WatchLanguageMode): Context {
    val targetLocale = resolveEffectiveWearLocale(mode, resources.configuration)
    val cfg = Configuration(resources.configuration).apply {
        setLocale(targetLocale)
        setLayoutDirection(targetLocale)
    }
    return createConfigurationContext(cfg)
}

@Composable
fun ProvideWearLocale(
    languageMode: WatchLanguageMode,
    content: @Composable () -> Unit
) {
    val baseContext = LocalContext.current
    val baseConfig = LocalConfiguration.current

    val targetLocale = remember(languageMode, baseConfig) {
        resolveEffectiveWearLocale(languageMode, baseConfig)
    }

    val (wrappedContext, localizedConfig) = remember(baseContext, baseConfig, targetLocale) {
        val cfg = Configuration(baseConfig).apply {
            setLocale(targetLocale)
            setLayoutDirection(targetLocale)
        }
        val delegate = baseContext.createConfigurationContext(cfg)
        WearLocalizedContextWrapper(baseContext, delegate) to delegate.resources.configuration
    }

    CompositionLocalProvider(
        LocalConfiguration provides localizedConfig,
        LocalContext provides wrappedContext
    ) {
        content()
    }
}
