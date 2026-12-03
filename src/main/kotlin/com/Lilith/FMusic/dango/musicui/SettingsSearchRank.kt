package com.Lilith.FMusic.dango.musicui

import java.text.Normalizer
import java.util.Locale

/** 按设置名、所属分组和说明排序。每个查询词都必须匹配。 */
internal class SettingsSearchRank(query: String) {
    private val terms = normalize(query).split(Regex("\\s+")).map(::fold).filter(String::isNotEmpty)

    fun score(labels: List<String>, groups: List<String>, details: List<String>): Int {
        if (terms.isEmpty()) return -1
        val names = labels.map(::fold)
        val fields = names.map { it to 80 } + groups.map { fold(it) to 24 } + details.map { fold(it) to 18 }
        var score = 0
        for (term in terms) {
            val best = fields.maxOf { (field, weight) ->
                when {
                    field == term -> weight + 26
                    term in field -> weight + 17
                    term.length >= 2 && orderedMatch(term, field) -> weight
                    else -> -1
                }
            }
            if (best < 0) return -1
            score += best
        }
        return score + if (terms.joinToString("") in names) 40 else 0
    }

    private fun normalize(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)

    private fun fold(text: String) = normalize(text).filter(Char::isLetterOrDigit)

    private fun orderedMatch(term: String, field: String): Boolean {
        var at = 0
        for (char in field) {
            if (char == term[at] && ++at == term.length) return true
        }
        return false
    }
}
