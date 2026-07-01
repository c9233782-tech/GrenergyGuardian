package com.guardian.grenergy

import android.content.Context

/** Tiny wrapper over SharedPreferences for the few settings we persist. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("guardian", Context.MODE_PRIVATE)

    var bmsMac: String?
        get() = sp.getString("bms_mac", null)
        set(v) = sp.edit().putString("bms_mac", v).apply()

    var bmsName: String?
        get() = sp.getString("bms_name", null)
        set(v) = sp.edit().putString("bms_name", v).apply()

    /** Optional phone number that receives an SMS alert when a shutdown is detected. */
    var alertPhone: String?
        get() = sp.getString("alert_phone", null)
        set(v) = sp.edit().putString("alert_phone", v).apply()

    var smsEnabled: Boolean
        get() = sp.getBoolean("sms_enabled", false)
        set(v) = sp.edit().putBoolean("sms_enabled", v).apply()

    /** Connection-occupation defense: hold the BLE slot so an attacker can't connect. */
    var defenseMode: Boolean
        get() = sp.getBoolean("defense_mode", true)
        set(v) = sp.edit().putBoolean("defense_mode", v).apply()

    /** UI language: "en" or "hi". Null until the user picks on first launch. */
    var language: String?
        get() = sp.getString("language", null)
        set(v) = sp.edit().putString("language", v).apply()

    /** True once the user has picked a language at least once. */
    val languageChosen: Boolean get() = sp.contains("language")
}
