package com.Lilith.FMusic.dango.music


/** 与正式播放共用解码器探测，不能仅凭 URL 后缀或服务器成功状态判断格式。 */
internal object Mp3Probe {
    fun decodable(bytes: ByteArray): Boolean {
        return try { AudioDecoder.open(bytes).use { it.read()?.length?.let { length -> length > 0 } == true } } catch (_: Exception) { false }
    }

    fun kind(bytes: ByteArray): String {
        fun tag(offset: Int, text: String) = bytes.size >= offset + text.length && text.indices.all { bytes[offset + it].toInt() and 255 == text[it].code }
        return when {
            tag(0, "fLaC") -> "flac"
            tag(0, "OggS") -> {
                // 第一个 Ogg 页的段表之后才是识别包，不能只凭 OggS 推断编码。
                val packet = if (bytes.size > 26) 27 + (bytes[26].toInt() and 255) else bytes.size
                when {
                    tag(packet, "\u0001vorbis") -> "ogg-vorbis"
                    tag(packet, "OpusHead") -> "ogg-opus"
                    else -> "ogg"
                }
            }
            tag(4, "ftyp") -> "mp4"
            tag(0, "RIFF") -> "riff"
            tag(0, "ID3") -> "id3"
            bytes.firstOrNull()?.toInt()?.and(255) == 255 -> "mpeg-like"
            else -> "unknown"
        }
    }

    /** Top-level moof boxes identify the fragmented MP4 layout used by DASH/fMP4. */
    fun isFragmentedMp4(bytes: ByteArray): Boolean {
        if (kind(bytes) != "mp4") return false
        var offset = 0
        val limit = bytes.size
        while (offset <= limit - 8) {
            val size32 = readU32(bytes, offset)
            val type = String(bytes, offset + 4, 4, Charsets.ISO_8859_1)
            if (type == "moof") return true
            val header = if (size32 == 1L) 16 else 8
            if (size32 == 1L && offset > limit - 16) break
            val size = if (size32 == 1L) readU64(bytes, offset + 8) else size32
            if (size == 0L) break
            if (size < header || size > limit - offset) break
            offset += size.toInt()
        }
        return false
    }

    private fun readU32(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 255L) shl 24) or
            ((bytes[offset + 1].toLong() and 255L) shl 16) or
            ((bytes[offset + 2].toLong() and 255L) shl 8) or
            (bytes[offset + 3].toLong() and 255L)

    private fun readU64(bytes: ByteArray, offset: Int): Long =
        (readU32(bytes, offset) shl 32) or readU32(bytes, offset + 4)
}
