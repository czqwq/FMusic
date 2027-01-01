package com.Lilith.FMusic.fancy.music

import com.Lilith.FMusic.server.bili.json.JsonValue
import java.nio.Buffer
import java.nio.ByteBuffer
import java.util.Base64

/** Identity supplied by the live room. A guard subscription alone does not grant moderator status. */
internal data class LiveIdentity(
    val uid: Long,
    val name: String,
    val avatar: String,
    val admin: Boolean,
    val anchor: Boolean,
    val level: Int,
) {
    companion object {
        fun chat(body: JsonValue, anchorUid: Long = 0): LiveIdentity {
            val info = body.get("info")
            val sender = info.get(2)
            val user = info.get(0).get(15).get("user")
            val base = user.get("base")
            val uid = sender.get(0).asLong(0).takeIf { it > 0 } ?: user.get("uid").asLong(0)
            val name = sender.get(1).asString("").ifBlank { base.get("name").asString("") }
            val level = info.get(3).get(0).asInt(user.get("medal").get("level").asInt(0))
            return identity(uid, name, base.get("face").asString(""), sender.get(2).flag(), anchorUid, level)
        }

        fun join(body: JsonValue, anchorUid: Long = 0): LiveIdentity? {
            val data = body.get("data")
            val result = when (body.get("cmd").asString("").substringBefore(':')) {
                "INTERACT_WORD" -> {
                    if (data.get("msg_type").asInt(0) != 1) return null
                    val user = data.get("uinfo")
                    val base = user.get("base")
                    val uid = data.get("uid").asLong(0).takeIf { it > 0 } ?: user.get("uid").asLong(0)
                    val name = data.get("uname").asString("").ifBlank { base.get("name").asString("") }
                    val face = base.get("face").asString("").ifBlank { data.get("face").asString("") }
                    val level = data.get("fans_medal").get("medal_level").asInt(user.get("medal").get("level").asInt(0))
                    identity(uid, name, face, data.get("is_admin").flag() || data.get("isadmin").flag(), anchorUid, level)
                }
                "INTERACT_WORD_V2" -> try {
                    val encoded = data.get("pb").asString("")
                    if (encoded.length !in 1..65536) return null
                    val entry = Proto(ByteBuffer.wrap(Base64.getDecoder().decode(encoded)))
                    // Field 5 distinguishes room entry from follows, shares, likes, etc.
                    if (entry.number(5) != 1L) return null
                    val user = entry.message(22)
                    val base = user?.message(2)
                    val uid = entry.number(1).takeIf { it > 0 } ?: user?.number(1) ?: 0L
                    val name = entry.text(2).ifBlank { base?.text(1).orEmpty() }
                    val level = entry.message(9)?.number(2) ?: user?.message(3)?.number(2) ?: 0L
                    identity(uid, name, base?.text(2).orEmpty(), false, anchorUid, level.coerceIn(0, 999).toInt())
                } catch (_: IllegalArgumentException) {
                    // A malformed Base64 or protobuf record must not interrupt subsequent messages.
                    return null
                }
                else -> return null
            }
            return result.takeIf { it.name.isNotEmpty() }
        }

        private fun JsonValue.flag() = asBoolean(false) || asInt(0) == 1

        private fun identity(uid: Long, name: String, avatar: String, admin: Boolean, anchorUid: Long, level: Int) =
            LiveIdentity(uid, LiveDanmaku.clean(name, 40), avatar.takeIf { it.length <= 2048 }.orEmpty(),
                admin, anchorUid > 0 && uid == anchorUid, level.coerceIn(0, 999))
    }

    /** Bounded reader for INTERACT_WORD_V2.data.pb. Only descend into known nested messages. */
    private class Proto(input: ByteBuffer) {
        private val numbers = mutableMapOf<Int, Long>()
        private val bytes = mutableMapOf<Int, ByteBuffer>()

        init {
            var count = 0
            while (input.hasRemaining()) {
                require(++count <= 512)
                val tag = input.varint()
                require(tag in 8..0xffffffffL)
                val field = (tag ushr 3).toInt()
                when (tag.toInt() and 7) {
                    0 -> numbers[field] = input.varint()
                    1 -> input.skip(8)
                    2 -> {
                        val size = input.varint()
                        require(size in 0..input.remaining().toLong())
                        val value = input.slice()
                        // Buffer's setters retain the Java 8 method descriptors when targeting a newer JDK.
                        (value as Buffer).limit(size.toInt())
                        bytes[field] = value
                        input.skip(size.toInt())
                    }
                    5 -> input.skip(4)
                    else -> throw IllegalArgumentException("Invalid wire type")
                }
            }
        }

        fun number(field: Int) = numbers[field] ?: 0L
        fun message(field: Int) = bytes[field]?.let { Proto(it.duplicate()) }
        fun text(field: Int) = bytes[field]?.let { Charsets.UTF_8.decode(it.duplicate()).toString() }.orEmpty()

        private fun ByteBuffer.skip(size: Int) {
            require(size <= remaining())
            (this as Buffer).position(position() + size)
        }

        private fun ByteBuffer.varint(): Long {
            var result = 0L
            for (shift in 0..63 step 7) {
                require(hasRemaining())
                val byte = get().toInt() and 0xff
                require(shift < 63 || byte <= 1)
                result = result or ((byte and 127).toLong() shl shift)
                if (byte < 128) return result
            }
            throw IllegalArgumentException("Invalid varint")
        }
    }
}
