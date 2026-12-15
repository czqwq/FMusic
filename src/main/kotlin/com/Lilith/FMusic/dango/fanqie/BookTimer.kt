package com.Lilith.FMusic.dango.fanqie

internal class BookTimer {
    private val choices = intArrayOf(0, -1, -3, -5, 15, 30, 45, 60, 90)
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

    fun label(now: Long): String = when {
        index == 0 -> ""
        chapters == 1 -> "本章结束暂停"
        chapters > 1 -> "再听 $chapters 章"
        else -> {
            val seconds = ((deadline - now + 999) / 1000).coerceAtLeast(0)
            "定时 ${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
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
