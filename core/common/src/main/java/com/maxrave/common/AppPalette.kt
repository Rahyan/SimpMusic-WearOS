package com.maxrave.common

/** Accent colours shared by both apps. Watch surfaces remain black. */
enum class AppPalette(val wire: String, val label: String, val primary: Int, val secondary: Int, val tertiary: Int) {
    SIMPMUSIC("original", "SimpMusic colours", 0xffccf36b.toInt(), 0xff8dbbff.toInt(), 0xffd0bcff.toInt()),
    OCEAN("ocean", "Ocean blue", 0xff5ea2ff.toInt(), 0xff6db5ff.toInt(), 0xff7bc8ff.toInt()),
    FOREST("forest", "Forest green", 0xff5cbd72.toInt(), 0xff77c98b.toInt(), 0xff8ed39c.toInt()),
    SUNSET("sunset", "Sunset orange", 0xffff9c52.toInt(), 0xffffb06a.toInt(), 0xffffbc7d.toInt()),
    ORCHID("orchid", "Orchid purple", 0xffc68bff.toInt(), 0xffd09aff.toInt(), 0xffddb2ff.toInt()),
    MONO("mono", "Monochrome", 0xffe2e2e2.toInt(), 0xffd0d0d0.toInt(), 0xffc7c7c7.toInt());

    companion object {
        fun fromWire(value: String?) = entries.firstOrNull { it.wire == value } ?: SIMPMUSIC
    }
}
