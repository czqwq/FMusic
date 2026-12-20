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
    val sidebar: Color = background,
    val brightness: Float = 1f,
) {
    companion object {
        val CLASSIC = PlayerPalette(
            Theme.TEXT_PRIMARY, Theme.TEXT_SECONDARY, Theme.TEXT_TERTIARY,
            Theme.CARD, Theme.CARD_HOVER, Theme.SEPARATOR, Theme.TRACK,
            Theme.ICON_DISABLED, Theme.SOLID_WINDOW, Theme.SOLID_BACKGROUND,
        )
        private val LIGHT = PlayerPalette(
            Color.fromHex("#202A40"), Color.fromHex("#525E73"), Color.fromHex("#687387"),
            Color.fromHex("#0B202A40"), Color.fromHex("#14202A40"), Color.fromHex("#18202A40"),
            Color.fromHex("#27202A40"), Color.fromHex("#7F8897"), Color.WHITE, Color.fromHex("#F5F7FA"),
            Color.fromHex("#EDF0F3"),
        )
        val DARK = PlayerPalette(
            Color.fromHex("#F6F7F8"), Color.fromHex("#C3CBD0"), Color.fromHex("#9CA8AD"),
            Color.fromHex("#13FFFFFF"), Color.fromHex("#24FFFFFF"), Color.fromHex("#24FFFFFF"),
            Color.fromHex("#39FFFFFF"), Color.fromHex("#879299"), Color.fromHex("#30373B"),
            Color.fromHex("#22272A"), Color.fromHex("#1F2427"),
        )

        private var cachedLight = LIGHT

        /** 统一调整亮色界面的底色和控件，亮度变化时才从原始配色重新计算。 */
        fun light(brightness: Float): PlayerPalette {
            if (brightness == 1f) return LIGHT
            if (cachedLight.brightness == brightness) return cachedLight
            // 底色变暗后，说明文字也要加深，否则灰字会融入灰底。
            val ink = brightness * brightness
            cachedLight = PlayerPalette(
                LIGHT.text.brighter(ink), LIGHT.secondary.brighter(ink), LIGHT.tertiary.brighter(ink),
                LIGHT.card.brighter(brightness), LIGHT.hover.brighter(brightness), LIGHT.line.brighter(brightness),
                LIGHT.track.brighter(brightness), LIGHT.disabled.brighter(brightness),
                LIGHT.panel.brighter(brightness), LIGHT.background.brighter(brightness),
                LIGHT.sidebar.brighter(brightness), brightness,
            )
            return cachedLight
        }
    }
}
