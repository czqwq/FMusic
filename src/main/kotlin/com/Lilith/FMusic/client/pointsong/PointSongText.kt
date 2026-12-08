package com.Lilith.FMusic.client.pointsong

import com.Lilith.FMusic.dango.i18n.I18n
import net.minecraft.client.Minecraft
import java.util.Locale

internal object PointSongText {
    fun text(key: String): String {
        val language = Minecraft.getMinecraft().gameSettings?.language.orEmpty()
        return I18n.text(I18n.defaultLanguage(language), key)
    }

    fun format(key: String, vararg values: Any): String = String.format(Locale.ROOT, text(key), *values)

    fun requestResult(status: String, song: String, author: String, translate: (String) -> String = ::text): String {
        val label = when (status) {
            "SUCCESS" -> "Song request sent: %s"
            "LIST_FULL" -> "The request queue is full"
            "DUPLICATE" -> "This song is already in the queue"
            "SONG_BANNED" -> "This song is banned on this server"
            "PLAYER_LIMIT" -> "You have reached the request limit"
            "PLAYER_BANNED" -> "You are banned from requesting songs"
            "NO_PLAYER" -> "No player can receive music right now"
            "INVALID_ID", "BAD_REQUEST" -> "Invalid song ID"
            "PARSE_FAILED", "NO_PLAY_URL" -> "The server could not fetch this song"
            "API_MISSING" -> "The server does not have this music source"
            "EVENT_CANCELLED" -> "The server cancelled this request"
            "NOT_RUNNING" -> "The music system is not running"
            "PERMISSION_DENIED" -> "You don't have permission to request songs"
            "NO_MONEY" -> "Not enough money to request a song"
            else -> "Song request failed: %s"
        }
        val text = translate(label)
        return when (label) {
            "Song request sent: %s" -> String.format(Locale.ROOT, text, if (author.isBlank()) song else "$song - $author")
            "Song request failed: %s" -> String.format(Locale.ROOT, text, status)
            else -> text
        }
    }
}
