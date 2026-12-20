package com.Lilith.FMusic.dango.music

internal enum class PlayerAppearance(val label: String) {
    MODERN("Modern"),
    GLASS("Liquid glass"),
    GRAYSCALE("Grayscale"),
    DARK("Dark");

    val modernLayout: Boolean get() = this == MODERN || this == DARK
}
