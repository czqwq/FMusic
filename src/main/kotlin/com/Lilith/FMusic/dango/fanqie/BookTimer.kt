package com.Lilith.FMusic.dango.fanqie

import com.Lilith.FMusic.dango.i18n.I18n

internal class BookTimer {
    companion object {
        private val choices = intArrayOf(0, -1, -3, -5, 15, 30, 45, 60, 90)

        fun labels() = choices.map {
            when {
                it == 0 -> I18n.text("Off")
                it == -1 -> I18n.text("Chapter end")
                it < 0 -> I18n.format("%s more", -it)
                else -> I18n.format("%s min", it)
            }
        }
    }

    private var index = 0
    private var chapters = 0
    private var deadline = 0L
    private var book = ""

    fun select(id: String, now: Long, choice: Int) {
        require(choice in choices.indices)
        book = id
        index = choice
        chapters = -choices[index]
        deadline = now + choices[index] * 60000L
    }

    fun retain(id: String) {
        if (book != id) index = 0
    }

    fun label(now: Long): String =
        when {
            index == 0 -> ""
            chapters == 1 -> I18n.text("Pause at chapter end")
            chapters > 1 -> I18n.format("%s chapters left", chapters)
            else -> {
                val seconds = ((deadline - now + 999) / 1000).coerceAtLeast(0)
                I18n.format("Timer %s:%s", seconds / 60, (seconds % 60).toString().padStart(2, '0'))
            }
        }

    fun due(now: Long, finished: Boolean): Boolean {
        if (index == 0) return false
        if (chapters > 0) {
            if (!finished) return false
            chapters--
            if (chapters > 0) return false
        } else if (now < deadline) return false
        index = 0
        return true
    }
}
