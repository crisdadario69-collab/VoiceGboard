package com.voicegboard.tinyasr

import android.content.Context
import android.content.SharedPreferences

enum class LangMode(val key: String, val chipLabel: String, val badgeLabel: String) {
    MIXED_FA_EN("mixed", "FA+EN", "FA"),
    ENGLISH("en", "EN", "EN"),
    AUTO("auto", "AUTO", "AU");

    fun next(): LangMode = when (this) {
        MIXED_FA_EN -> ENGLISH
        ENGLISH -> AUTO
        AUTO -> MIXED_FA_EN
    }

    companion object {
        fun fromKey(key: String?): LangMode =
            entries.firstOrNull { it.key == key } ?: MIXED_FA_EN
    }
}

class Prefs(context: Context) {
    private val sp: SharedPreferences =
        context.getSharedPreferences("voicegboard_prefs", Context.MODE_PRIVATE)

    var langMode: LangMode
        get() = LangMode.fromKey(sp.getString("lang_mode", LangMode.MIXED_FA_EN.key))
        set(value) = sp.edit().putString("lang_mode", value.key).apply()

    var alwaysShowBubble: Boolean
        get() = sp.getBoolean("always_show_bubble", false)
        set(value) = sp.edit().putBoolean("always_show_bubble", value).apply()

    var autoStopOnSilence: Boolean
        get() = sp.getBoolean("auto_stop_silence", true)
        set(value) = sp.edit().putBoolean("auto_stop_silence", value).apply()

    var autoStopSilenceMs: Long
        get() = sp.getLong("auto_stop_silence_ms", DEFAULT_SILENCE_MS)
            .coerceIn(MIN_SILENCE_MS, MAX_SILENCE_MS)
        set(value) = sp.edit()
            .putLong("auto_stop_silence_ms", value.coerceIn(MIN_SILENCE_MS, MAX_SILENCE_MS))
            .apply()

    var bubbleX: Int
        get() = sp.getInt("bubble_x", Int.MIN_VALUE)
        set(value) = sp.edit().putInt("bubble_x", value).apply()

    var bubbleY: Int
        get() = sp.getInt("bubble_y", Int.MIN_VALUE)
        set(value) = sp.edit().putInt("bubble_y", value).apply()

    fun resetBubblePosition() {
        sp.edit().remove("bubble_x").remove("bubble_y").apply()
    }

    companion object {
        const val MIN_SILENCE_MS = 800L
        const val MAX_SILENCE_MS = 5000L
        const val DEFAULT_SILENCE_MS = 2200L
        const val SILENCE_STEP_MS = 200L
    }
}
