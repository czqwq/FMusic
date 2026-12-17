package com.Lilith.FMusic.dango.rooms

import com.Lilith.FMusic.dango.music.MusicSource
import com.Lilith.FMusic.dango.music.NeteaseTrack
import com.google.gson.Gson
import cpw.mods.fml.common.network.FMLEventChannel
import cpw.mods.fml.common.network.NetworkRegistry
import cpw.mods.fml.common.network.internal.FMLProxyPacket
import cpw.mods.fml.relauncher.Side
import io.netty.buffer.Unpooled
import net.minecraft.entity.player.EntityPlayerMP

internal data class ListenSong(
    val source: String, val id: String, val media: String, val album: String, val version: String,
    val title: String, val artist: String, val duration: Long,
) {
    fun clean(): ListenSong? {
        val type = MusicSource.values().find { it.key == source } ?: return null
        if (type == MusicSource.APPLE || type == MusicSource.FANQIE) return null
        if (!identifier.matches(id)) return null
        if (type == MusicSource.NETEASE && (id.toLongOrNull() ?: 0) <= 0) return null
        if (type == MusicSource.KUGOU && !kugouHash.matches(id)) return null
        return ListenSong(type.key, id, media.takeIf(identifier::matches) ?: id,
            album.takeIf(identifier::matches).orEmpty(), version.takeIf(identifier::matches).orEmpty(),
            cleanText(title, 96), cleanText(artist, 96), duration.coerceIn(0L, MAX_POSITION))
    }

    fun track(): NeteaseTrack {
        val type = MusicSource.values().first { it.key == source }
        return NeteaseTrack(id.toLongOrNull() ?: 0L, title, listOf(artist), duration, "",
            type, id, media, album).also { it.albumAudioId = version }
    }

    companion object {
        const val MAX_POSITION = 24 * 60 * 60 * 1000L
        private val identifier = Regex("[A-Za-z0-9_-]{1,80}")
        private val kugouHash = Regex("[A-Fa-f0-9]{32}")

        fun from(track: NeteaseTrack): ListenSong? = if (track.cloud) null else ListenSong(
            track.source.key, track.nativeId, track.mediaId, track.albumId, track.albumAudioId,
            track.name, track.artists.joinToString(" / "), track.durationMs,
        ).clean()
    }
}

internal fun cleanText(text: String, limit: Int): String =
    text.filter { it >= ' ' && it != '§' && it != '\u007f' }.trim().take(limit)

internal data class ListenState(
    val song: ListenSong,
    val position: Long,
    val playing: Boolean,
    val speed: Float = 1f,
) {
    fun positionAfter(ms: Long): Long {
        val end = if (song.duration > 0) song.duration else ListenSong.MAX_POSITION
        return (position + if (playing) (ms.coerceIn(0, 8_000) * speed).toLong() else 0L).coerceIn(0, end)
    }
}

internal data class ListenPeer(val id: String, val name: String)
internal data class ListenRoom(val id: String, val name: String, val host: String, val members: Int)
internal data class ListenRoomMembers(
    val hostId: String,
    val viewerId: String,
    val members: List<ListenPeer>,
    val sharing: Boolean,
)
internal data class ListenInvite(val room: ListenRoom, val from: String)
internal data class ListenTarget(val peer: ListenPeer, val state: ListenState, val gain: Float, val room: Boolean)
internal data class ListenView(
    val rooms: List<ListenRoom> = emptyList(),
    val joined: String = "",
    val invites: List<ListenInvite> = emptyList(),
    val peers: List<ListenPeer> = emptyList(),
    val target: ListenTarget? = null,
    val radius: Int = 32,
    val joinedMembers: ListenRoomMembers? = null,
)

internal data class ListenPacket(
    val type: String,
    val value: String? = null,
    val state: ListenState? = null,
    val shareNearby: Boolean = false,
    val hearNearby: Boolean = false,
    val shareRoom: Boolean = false,
    val hearRoom: Boolean = false,
    val view: ListenView? = null,
)

internal object ListeningChannel {
    const val NAME = "fmusic:listen"
    private const val PROTOCOL: Byte = 1
    private const val MAX_BYTES = 24 * 1024
    private val gson = Gson()
    private lateinit var channel: FMLEventChannel

    fun register(listener: Any) {
        if (!::channel.isInitialized) channel = NetworkRegistry.INSTANCE.newEventDrivenChannel(NAME)
        channel.register(listener)
    }

    fun read(packet: FMLProxyPacket): ListenPacket? {
        val buf = packet.payload()
        val length = buf.readableBytes()
        val offset = buf.readerIndex()
        if (length !in 2..MAX_BYTES || buf.getByte(offset) != PROTOCOL) return null
        val bytes = ByteArray(length - 1)
        buf.getBytes(offset + 1, bytes)
        return runCatching { gson.fromJson(String(bytes, Charsets.UTF_8), ListenPacket::class.java) }.getOrNull()
    }

    fun toServer(data: ListenPacket) {
        packet(data, Side.SERVER)?.let { channel.sendToServer(it) }
    }

    fun toClient(player: EntityPlayerMP, data: ListenPacket) {
        packet(data, Side.CLIENT)?.let { channel.sendTo(it, player) }
    }

    private fun packet(data: ListenPacket, side: Side): FMLProxyPacket? {
        var json = gson.toJson(data).toByteArray(Charsets.UTF_8)
        val view = data.view
        var peerLimit = view?.peers?.size ?: 0
        while (json.size >= MAX_BYTES && peerLimit > 0 && view != null) {
            peerLimit /= 2
            json = gson.toJson(data.copy(view = view.copy(peers = view.peers.take(peerLimit)))).toByteArray(Charsets.UTF_8)
        }
        if (json.size >= MAX_BYTES) return null
        return FMLProxyPacket(Unpooled.wrappedBuffer(byteArrayOf(PROTOCOL) + json), NAME).apply { setTarget(side) }
    }
}
