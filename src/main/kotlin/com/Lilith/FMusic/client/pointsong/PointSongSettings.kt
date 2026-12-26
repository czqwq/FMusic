package com.Lilith.FMusic.client.pointsong

import com.Lilith.FMusic.dango.music.AudioOutputMode
import com.Lilith.FMusic.dango.music.MusicSource
import com.Lilith.FMusic.network.PointSongQuality
import com.google.gson.GsonBuilder
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import org.apache.logging.log4j.LogManager

internal data class PointSongSettingsData(
    val volume: Int = 100,
    val outputMode: Int = AudioOutputMode.AUTO,
    val outputDevice: String = "",
    val quality: PointSongQuality = PointSongQuality.SERVER,
    val searchSource: MusicSource = MusicSource.NETEASE,
    val liquidGlass: Boolean = true,
    val fullMachineVolume: Boolean = false,
)

internal object PointSongSettings {
  private val log = LogManager.getLogger("FMusic Settings")
  private val gson = GsonBuilder().setPrettyPrinting().create()
  private var file: Path? = null
  @Volatile
  var values = PointSongSettingsData()
    private set

  @Synchronized
  fun load(directory: Path) {
    val path = directory.resolve("fmusic-pointsong.json")
    file = path
    if (!Files.isRegularFile(path)) return
    try {
      val json =
          Files.newBufferedReader(path, Charsets.UTF_8).use {
            com.google.gson.JsonParser().parse(it).asJsonObject
          }
      values =
          PointSongSettingsData(
              volume = runCatching { json.get("volume").asInt.coerceIn(0, 100) }.getOrDefault(100),
              outputMode =
                  runCatching {
                        json
                            .get("outputMode")
                            .asInt
                            .coerceIn(AudioOutputMode.AUTO, AudioOutputMode.NATIVE)
                      }
                      .getOrDefault(AudioOutputMode.AUTO),
              outputDevice = runCatching { json.get("outputDevice").asString }.getOrDefault(""),
              quality =
                  PointSongQuality.values().firstOrNull {
                    it.name == json.get("quality")?.takeIf { !it.isJsonNull }?.asString
                  } ?: PointSongQuality.SERVER,
              searchSource =
                  sources.firstOrNull {
                    it.name == json.get("searchSource")?.takeIf { !it.isJsonNull }?.asString
                  } ?: MusicSource.NETEASE,
              liquidGlass = runCatching { json.get("liquidGlass").asBoolean }.getOrDefault(true),
              fullMachineVolume =
                  runCatching { json.get("fullMachineVolume").asBoolean }.getOrDefault(false),
          )
    } catch (e: Exception) {
      log.warn("Could not read FMusic point-song preferences", e)
    }
  }

  @Synchronized
  fun update(save: Boolean = true, edit: (PointSongSettingsData) -> PointSongSettingsData) {
    values = edit(values)
    if (save) save()
  }

  @Synchronized
  fun save() {
    val path = file ?: return
    try {
      Files.createDirectories(path.parent)
      val pending = Files.createTempFile(path.parent, "fmusic-pointsong-", ".json")
      try {
        Files.newBufferedWriter(pending, Charsets.UTF_8).use { gson.toJson(values, it) }
        try {
          Files.move(pending, path, ATOMIC_MOVE, REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
          Files.move(pending, path, REPLACE_EXISTING)
        }
      } finally {
        Files.deleteIfExists(pending)
      }
    } catch (e: Exception) {
      log.warn("Could not save FMusic point-song preferences", e)
    }
  }

  val sources = listOf(MusicSource.NETEASE, MusicSource.QQ, MusicSource.KUGOU)
}
