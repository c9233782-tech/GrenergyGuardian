package com.guardian.grenergy

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/** Applies the user's chosen language (independent of the phone's system language). */
object LocaleHelper {

    /** Wrap a base context with the saved locale. Call from attachBaseContext(). */
    fun wrap(context: Context): Context {
        val lang = Prefs(context).language ?: "en"
        val locale = Locale(lang)
        Locale.setDefault(locale)
        val config = Configuration(context.resources.configuration)
        config.setLocale(locale)
        return context.createConfigurationContext(config)
    }
}
