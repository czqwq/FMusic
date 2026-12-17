package com.Lilith.FMusic.client.pointsong

import com.Lilith.FMusic.dango.music.MusicSource
import com.Lilith.FMusic.dango.music.NeteaseTrack
import com.Lilith.FMusic.network.PointSongChannel

object PointSongState {
  @Volatile
  var requests = false
    private set

  @Volatile
  var panel = false
    private set

  @Volatile
  internal var snapshot = Snapshot()
    private set

  @Volatile private var notice: Notice? = null

  internal data class Snapshot(
      val current: PointSongChannel.Item? = null,
      val queue: List<PointSongChannel.Item> = emptyList(),
      val vote: PointSongChannel.Vote? = null,
      val lyrics: List<PointSongChannel.LyricLine> = emptyList(),
      val lyricRevision: Long = 0L,
      val positionMs: Long = 0L,
      val durationMs: Long = 0L,
      val receivedAt: Long = 0L,
  ) {
    val position: Long
      get() =
          if (current == null) 0L
          else
              (positionMs + ((System.nanoTime() - receivedAt) / 1_000_000L).coerceIn(0L, 1_200L))
                  .coerceIn(0L, durationMs.coerceAtLeast(0L))
  }

  private data class Notice(val text: String, val at: Long = System.nanoTime())

  internal val status: String
    get() = notice?.takeIf { System.nanoTime() - it.at < 5_000_000_000L }?.text.orEmpty()

  @JvmStatic
  fun feature(canRequest: Boolean, hasPanel: Boolean) {
    requests = canRequest
    panel = canRequest && hasPanel
    if (!panel) snapshot = Snapshot()
    if (!requests) notice = null
  }

  @JvmStatic
  fun onState(message: PointSongChannel.Message) {
    val previous = snapshot
    snapshot =
        Snapshot(
            message.current,
            message.queue.orEmpty(),
            message.vote,
            message.lyrics
                ?: previous.lyrics
                    .takeIf { previous.lyricRevision == message.lyricRevision }
                    .orEmpty(),
            message.lyricRevision,
            message.positionMs,
            message.durationMs,
            System.nanoTime(),
        )
  }

  @JvmStatic
  fun onResult(status: String, song: String, author: String) {
    notice = Notice(PointSongText.requestResult(status, song, author))
  }

  @JvmStatic
  fun onAction(message: PointSongChannel.Message) {
    notice =
        Notice(
            PointSongText.text(
                when (message.status) {
                  "SUCCESS" -> "Vote updated"
                  "PERMISSION_DENIED" -> "You don't have permission to vote"
                  "DUPLICATE" -> "You already voted or queued this vote"
                  "INVALID_ID" -> "This vote or song is no longer available"
                  else -> "Vote could not be updated"
                }
            )
        )
  }

  internal fun refresh() {
    if (panel) PointSongChannel.requestState(snapshot.lyricRevision)
  }

  internal fun api(source: MusicSource): String? =
      when (source) {
        MusicSource.NETEASE -> "netapi"
        MusicSource.QQ -> "qqmusic"
        MusicSource.KUGOU -> "kugou"
        MusicSource.APPLE,
        MusicSource.FANQIE -> null
      }

  internal fun request(track: NeteaseTrack) {
    val id = api(track.source) ?: return
    if (!requests || track.nativeId.isBlank()) return
    notice = Notice(PointSongText.text("Requesting song?"))
    PointSongChannel.sendRequest(id, track.nativeId)
  }

  internal fun action(action: Byte, item: PointSongChannel.Item? = null) {
    if (panel) PointSongChannel.requestAction(action, item?.api.orEmpty(), item?.id.orEmpty())
  }
}
