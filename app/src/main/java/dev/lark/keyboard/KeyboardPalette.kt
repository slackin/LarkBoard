package dev.lark.keyboard

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import androidx.core.graphics.ColorUtils

/**
 * Keyboard colors, light or dark as the user chose in settings (by default, as the phone is).
 * On Android 12+ they come from the wallpaper-based ("Material You") palette, so Lark matches
 * the rest of the phone.
 */
class KeyboardPalette(context: Context, theme: ThemeMode) {

    val dark = theme.isDark(
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES,
    )

    val background: Int
    val key: Int
    val keySpecial: Int
    val text: Int
    val textDim: Int
    val accent: Int
    val onAccent: Int
    val accentContainer: Int
    val onAccentContainer: Int
    val recording: Int = if (dark) Color.parseColor("#F2564B") else Color.parseColor("#D93025")

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            fun c(id: Int) = context.getColor(id)
            if (dark) {
                background = c(android.R.color.system_neutral1_900)
                key = c(android.R.color.system_neutral1_800)
                keySpecial = c(android.R.color.system_neutral2_700)
                text = c(android.R.color.system_neutral1_50)
                textDim = c(android.R.color.system_neutral2_200)
                accent = c(android.R.color.system_accent1_200)
                onAccent = c(android.R.color.system_accent1_800)
                accentContainer = c(android.R.color.system_accent1_700)
                onAccentContainer = c(android.R.color.system_accent1_100)
            } else {
                background = c(android.R.color.system_neutral1_100)
                key = c(android.R.color.system_neutral1_0)
                keySpecial = c(android.R.color.system_neutral2_200)
                text = c(android.R.color.system_neutral1_900)
                textDim = c(android.R.color.system_neutral2_600)
                accent = c(android.R.color.system_accent1_600)
                onAccent = c(android.R.color.system_accent1_0)
                accentContainer = c(android.R.color.system_accent1_100)
                onAccentContainer = c(android.R.color.system_accent1_900)
            }
        } else if (dark) {
            background = Color.parseColor("#1B1C20")
            key = Color.parseColor("#2F3036")
            keySpecial = Color.parseColor("#44464F")
            text = Color.parseColor("#E4E2E6")
            textDim = Color.parseColor("#C5C6D0")
            accent = Color.parseColor("#B0C6FF")
            onAccent = Color.parseColor("#002D6E")
            accentContainer = Color.parseColor("#00429B")
            onAccentContainer = Color.parseColor("#D9E2FF")
        } else {
            background = Color.parseColor("#EEEDF1")
            key = Color.WHITE
            keySpecial = Color.parseColor("#DAE2F9")
            text = Color.parseColor("#1B1B1F")
            textDim = Color.parseColor("#44474F")
            accent = Color.parseColor("#3B66D6")
            onAccent = Color.WHITE
            accentContainer = Color.parseColor("#D9E2FF")
            onAccentContainer = Color.parseColor("#001A43")
        }
    }

    /** Ripple color for pressed keys and buttons. */
    val ripple: Int get() = ColorUtils.setAlphaComponent(text, 0x33)
}
