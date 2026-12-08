package com.Lilith.FMusic.dango.music

import com.Lilith.FMusic.dango.FancyLogger

internal data class CatalogSearchResult(val tracks: List<NeteaseTrack>, val error: String = "")

/** Shared catalog searches. The caller owns the selected source, query and result state. */
internal object CatalogSearch {
    fun find(source: MusicSource, query: String, authenticated: Boolean): CatalogSearchResult = try {
        when (source) {
            MusicSource.NETEASE -> NeteaseApi.searchCatalog(query, authenticated = authenticated)
            MusicSource.QQ -> CatalogSearchResult(QqMusicSource.searchCatalog(query, authenticated))
            else -> CatalogSearchResult(MusicSources.api(source).search(query))
        }
    } catch (e: Exception) {
        FancyLogger.warn("{} search failed: {}", source.key, e.javaClass.simpleName)
        CatalogSearchResult(emptyList(), if (e is SourceAccessException) e.message.orEmpty() else "Source unavailable. Please retry.")
    }
}
