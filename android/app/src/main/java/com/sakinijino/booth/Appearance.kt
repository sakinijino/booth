package com.sakinijino.booth

import android.content.Context
import android.content.res.Configuration

internal enum class Appearance(val label: String) {
    SYSTEM("跟随系统"), LIGHT("浅色"), DARK("深色");

    fun palette(uiMode: Int): Ink = when (this) {
        SYSTEM -> if (uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES) Ink.DARK else Ink.LIGHT
        LIGHT -> Ink.LIGHT
        DARK -> Ink.DARK
    }

    fun save(context: Context) {
        context.getSharedPreferences("appearance", Context.MODE_PRIVATE).edit().putString("theme", name).apply()
    }

    companion object {
        fun load(context: Context): Appearance {
            val saved = context.getSharedPreferences("appearance", Context.MODE_PRIVATE).getString("theme", null)
            return entries.firstOrNull { it.name == saved } ?: SYSTEM
        }
    }
}

// A palette belongs to one activity. Recreating the UI never mutates an ongoing capture or overlay.
internal enum class Ink(
    val style: Int, val base: Int, val surface: Int, val text: Int, val secondary: Int,
    val line: Int, val soft: Int, val teal: Int, val onTeal: Int, val danger: Int, val blush: Int,
) {
    LIGHT(
        R.style.BoothLight, base = 0xfff3f6f5.toInt(), surface = 0xffffffff.toInt(),
        text = 0xff182d2a.toInt(), secondary = 0xff546c67.toInt(), line = 0xffdce8e4.toInt(),
        soft = 0xffe7f5f0.toInt(), teal = 0xff007961.toInt(), onTeal = 0xffffffff.toInt(),
        danger = 0xffb54131.toInt(), blush = 0xfffff0eb.toInt(),
    ),
    DARK(
        R.style.BoothDark, base = 0xff18221f.toInt(), surface = 0xff202e2a.toInt(),
        text = 0xffe0e5de.toInt(), secondary = 0xffb0beb9.toInt(), line = 0xff364943.toInt(),
        soft = 0xff293f3a.toInt(), teal = 0xff9bdbca.toInt(), onTeal = 0xff10382f.toInt(),
        danger = 0xffffb4a7.toInt(), blush = 0xff502e29.toInt(),
    );

    val ripple get() = if (this == DARK) 0x28c1f6eb else 0x20182d2a
    val badge get() = if (this == DARK) 0xffff8379.toInt() else 0xffba1a1a.toInt()
}
