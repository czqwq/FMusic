package com.Lilith.FMusic.dango.music

import com.google.gson.JsonObject
import com.Lilith.FMusic.dango.i18n.I18n
import com.Lilith.FMusic.dango.lyrics.Lyrics
import java.util.concurrent.ConcurrentHashMap

/** Catalog/library calls execute in the signed-in player. Only filtered metadata returns. */
object AppleMusicSource : MusicSourceApi {
    override val source = MusicSource.APPLE
    private val ids = ConcurrentHashMap<Long, String>()
    private val cardRefs = ConcurrentHashMap<Long, JsonObject>()
    private val libraryId = MusicSources.stableId(source, "library:songs")
    private val chartId = MusicSources.stableId(source, "catalog:charts")
    fun libraryEntry() = NeteasePlaylist(libraryId, I18n.text("Library songs"), 0, "", true)
    private val favoritesId = MusicSources.stableId(source, "library:favorites")
    fun favoritesEntry() = NeteasePlaylist(favoritesId, I18n.text("Favorite songs"), 0, "", true, favorite = true)
    private fun cards(op: String): List<NeteasePlaylist> =
        rows(op, pages = 1).mapNotNull { row ->
            val type = str(row, "kind")
            val providerId = str(row, "id")
            if (providerId.isBlank() || type !in CARD_KINDS) return@mapNotNull null
            val id = MusicSources.stableId(source, "$type:$providerId")
            cardRefs[id] = row
            NeteasePlaylist(id, str(row, "title"), 0, str(row, "cover"), type.startsWith("library-"))
        }

    private val CARD_KINDS = setOf("albums", "playlists", "library-albums", "library-playlists", "stations")

    fun favorite(track: NeteaseTrack, desired: Boolean? = null): Boolean {
        val id = track.mediaId.removePrefix("library:")
        val op = when (desired) {
            null -> "favoriteState"
            true -> "favoriteAdd"
            false -> "favoriteRemove"
        }
        val response = AppleWebPlayer.request(op, id, 0)
        val error = str(response, "error")
        if (error.isNotEmpty()) throw SourceAccessException(error)
        return response.get("favorite")?.asBoolean ?: throw SourceAccessException("Apple Music did not return favorite status")
    }
    fun chartEntry() = NeteasePlaylist(chartId, I18n.text("Apple Music popular songs"), 0, "", false)
    fun shortcuts() = listOf(chartEntry(), libraryEntry(), favoritesEntry())

    override fun recommend(): List<NeteasePlaylist> {
        val operations = if (AppleWebPlayer.authorized) listOf("recommend", "recent", "discover", "liveRadio")
            else listOf("discover", "liveRadio")
        return shortcuts() + operations.flatMap { op ->
            try { cards(op) } catch (_: SourceAccessException) { emptyList() }
        }.distinctBy { it.id }
    }
    override fun charts() = listOf(chartEntry())
    fun clear() { ids.clear(); cardRefs.clear() }
    override val libraryWarning get() = AppleWebPlayer.message

    override fun songUrl(track: NeteaseTrack, quality: AudioQuality, active: () -> Boolean): NeteaseApi.SongUrl? = null
    override fun lyrics(track: NeteaseTrack): Lyrics? = AppleLyrics.load(track)
    private fun rows(op: String, value: String = "", pages: Int = 20): List<JsonObject> {
        val result = ArrayList<JsonObject>()
        var offset = 0
        repeat(pages) {
            val response = AppleWebPlayer.request(op, value, offset)
            val error = response.get("error")?.asString.orEmpty()
            if (error.isNotEmpty()) throw SourceAccessException(error)
            val itemsArray = response.getAsJsonArray("items")
                ?: throw SourceAccessException("Apple Music returned an invalid response")
            val batch = itemsArray.mapNotNull { el -> el.takeIf { it.isJsonObject }?.asJsonObject }
            result.addAll(batch)
            if (response.get("hasMore")?.asBoolean != true) return result
            val next = response.get("nextOffset")?.asInt ?: (offset + batch.size)
            if (next <= offset || next > 10000) return result
            offset = next
        }
        return result
    }
    private fun str(o: JsonObject, k: String) = o.get(k)?.asString.orEmpty()
    private fun track(o: JsonObject): NeteaseTrack {
        val id = str(o, "id")
        val playId = str(o, "playId").ifEmpty { id }
        val media = if (o.get("library")?.asBoolean == true) "library:$playId" else playId
        return NeteaseTrack(MusicSources.stableId(source, id), str(o, "title"), listOf(str(o, "artist")),
            o.get("durationMs")?.asLong ?: 0L, str(o, "cover"), source, id, media).apply { albumName = str(o, "album") }
    }
    override fun search(query: String) = rows("search", query, 4).map(::track)
    override fun playlists(): List<NeteasePlaylist> {
        val lists = rows("playlists").map { o ->
            val id = str(o, "id")
            val local = MusicSources.stableId(source, "playlist:$id")
            ids[local] = id
            NeteasePlaylist(local, str(o, "title"), 0, str(o, "cover"), o.get("editable")?.asBoolean == true)
        }
        return listOf(favoritesEntry(), libraryEntry()) + lists
    }
    override val canLike get() = AppleWebPlayer.authorized
    override fun likedState(track: NeteaseTrack) = favorite(track)
    override fun setLiked(track: NeteaseTrack, like: Boolean) { favorite(track, like) }
    override val canAddToPlaylist get() = AppleWebPlayer.authorized
    override fun editablePlaylists() = playlists().filter { it.owned && ids.containsKey(it.id) }

    override fun addToPlaylist(playlist: NeteasePlaylist, track: NeteaseTrack): Boolean {
        val id = ids[playlist.id] ?: throw SourceAccessException("This playlist cannot be edited")
        require(track.source == source)
        val kind = if (track.mediaId.startsWith("library:")) "library-songs" else "songs"
        val songId = track.mediaId.removePrefix("library:")
        val response = AppleWebPlayer.request("playlistAdd", "$id:$kind:$songId", 0)
        val error = str(response, "error")
        if (error.isNotEmpty()) throw SourceAccessException(error)
        return when (str(response, "result")) {
            "added" -> true
            "duplicate" -> false
            else -> throw SourceAccessException("Could not add to playlist. Please retry.")
        }
    }

    override fun playlistTracks(id: Long): List<NeteaseTrack> {
        stationTrack(id)?.let { return listOf(it) }
        if (id == favoritesId) {
            val favoriteList = rows("playlists").firstOrNull { it.get("favoriteList")?.asBoolean == true }
            return (if (favoriteList != null) rows("playlistTracks", str(favoriteList, "id")) else rows("favoriteSongs")).map(::track)
        }
        val card = cardRefs[id]
        if (card != null) {
            return rows("resourceTracks", "${str(card,"kind")}:${str(card,"id")}").map(::track)
        }
        return if (id == chartId) rows("charts", pages = 1).map(::track)
        else if (id == libraryId) rows("songs").map(::track)
        else rows("playlistTracks", ids[id] ?: throw SourceAccessException("Refresh your Apple Music library")).map(::track)
    }

    fun stationTrack(id: Long): NeteaseTrack? = cardRefs[id]?.takeIf { str(it, "kind") == "stations" }?.let {
        val item = track(it)
        NeteaseTrack(item.id, item.name, item.artists, item.durationMs, item.coverUrl, source,
            item.nativeId, "station:${item.nativeId}")
    }
}
