package com.Lilith.FMusic.dango.musicui

import com.Lilith.FMusic.dango.ui.Theme
import com.Lilith.FMusic.dango.utils.Color

internal class PlayerPalette(
    val text: Color,
    val secondary: Color,
    val tertiary: Color,
    val card: Color,
    val hover: Color,
    val line: Color,
    val track: Color,
    val disabled: Color,
    val panel: Color,
    val background: Color,
) {
    companion object {
        val CLASSIC = PlayerPalette(
            Theme.TEXT_PRIMARY, Theme.TEXT_SECONDARY, Theme.TEXT_TERTIARY,
            Theme.CARD, Theme.CARD_HOVER, Theme.SEPARATOR, Theme.TRACK,
            Theme.ICON_DISABLED, Theme.SOLID_WINDOW, Theme.SOLID_BACKGROUND,
        )
        val LIGHT = PlayerPalette(
            Color.fromHex("#202A40"), Color.fromHex("#525E73"), Color.fromHex("#687387"),
            Color.fromHex("#0B202A40"), Color.fromHex("#14202A40"), Color.fromHex("#18202A40"),
            Color.fromHex("#27202A40"), Color.fromHex("#7F8897"), Color.WHITE, Color.fromHex("#F5F7FA"),
        )
        val DARK = PlayerPalette(
            Color.fromHex("#F6F7F8"), Color.fromHex("#C3CBD0"), Color.fromHex("#9CA8AD"),
            Color.fromHex("#13FFFFFF"), Color.fromHex("#24FFFFFF"), Color.fromHex("#24FFFFFF"),
            Color.fromHex("#39FFFFFF"), Color.fromHex("#879299"), Color.fromHex("#30373B"),
            Color.fromHex("#22272A"),
        )
    }
}
