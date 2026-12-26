package com.Lilith.FMusic.client.pointsong

import com.Lilith.FMusic.client.core.FMusicCore
import com.Lilith.FMusic.dango.mc1710.LegacyPlatform
import com.Lilith.FMusic.dango.music.AudioOutput
import com.Lilith.FMusic.dango.music.AudioOutputDevices
import com.Lilith.FMusic.dango.music.AudioOutputMode
import com.Lilith.FMusic.dango.music.JavaSoundOutput
import com.Lilith.FMusic.dango.music.JniAudioLibrary
import com.Lilith.FMusic.dango.music.NativeAudioDevices
import com.Lilith.FMusic.dango.music.openNativePcmOutput
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import net.minecraft.client.audio.ISound
import org.apache.logging.log4j.LogManager

/** Independent FMusic streams using the same PCM output implementations as Fancy Music. */
internal object PointSongAudio {
  data class Routing(val mode: Int, val device: String)

  data class Options(val entries: List<Device>, val status: String = "")

  data class Device(val key: String, val label: String)

  private val log = LogManager.getLogger("FMusic Audio")
  private val windows = System.getProperty("os.name", "").startsWith("Windows", ignoreCase = true)
  private val defaultDevice = Device("", "Default output device")
  @Volatile
  var activeOutput = ""
    private set

  @JvmStatic fun volume(): Float = PointSongSettings.values.volume / 100f

  @JvmStatic
  fun softenMachineLoop(sound: ISound): Boolean {
    val prefs = PointSongSettings.values
    if (
        prefs.fullMachineVolume || prefs.volume == 0 || !FMusicCore.isPlay() || FMusicCore.isMuted()
    ) {
      return false
    }
    // GT5 uses several sound domains, including gtceu for the bricked blast furnace.
    val type = sound.javaClass.name
    if (
        type == "gregtech.client.GTSoundLoop" ||
            type == "tectech.thing.metaTileEntity.multi.base.SoundLoopAnyBlock"
    )
        return true
    val id = sound.positionedSoundLocation
    return id.resourceDomain == "gregtech" && id.resourcePath.startsWith("machines.")
  }

  @JvmStatic
  fun routing(): Routing = PointSongSettings.values.let { Routing(it.outputMode, it.outputDevice) }

  @JvmStatic
  fun clearOutput() {
    activeOutput = ""
  }

  fun modes(): List<Int> =
      if (windows) {
        listOf(
            AudioOutputMode.AUTO,
            AudioOutputMode.WASAPI,
            AudioOutputMode.DIRECTSOUND,
            AudioOutputMode.ASIO,
            AudioOutputMode.JAVA_SOUND,
            AudioOutputMode.GAME,
        )
      } else {
        listOf(
            AudioOutputMode.AUTO,
            AudioOutputMode.NATIVE,
            AudioOutputMode.JAVA_SOUND,
            AudioOutputMode.GAME,
        )
      }

  fun label(mode: Int): String =
      when (mode) {
        AudioOutputMode.AUTO -> "Auto"
        AudioOutputMode.JAVA_SOUND -> "Java Sound"
        AudioOutputMode.GAME -> "Game OpenAL"
        else -> NativeAudioDevices.backendLabel(mode)
      }

  fun devices(mode: Int): Options =
      when (mode) {
        AudioOutputMode.JAVA_SOUND ->
            Options(
                listOf(defaultDevice) +
                    AudioOutputDevices.forMode(mode).map { Device(it.key, it.label) }
            )
        in AudioOutputMode.DIRECTSOUND..AudioOutputMode.NATIVE -> {
          val snapshot = NativeAudioDevices.snapshot(mode)
          val devices = snapshot.devices.map { Device(it.key, it.label.substringAfter(':')) }
          Options(
              listOf(defaultDevice) + devices,
              if (snapshot.loading) "Detecting output devices..." else snapshot.error,
          )
        }
        else -> Options(listOf(defaultDevice))
      }

  @JvmStatic
  fun open(requested: Routing, rate: Int, channels: Int, bufferMs: Int): AudioOutput {
    val system = if (windows) AudioOutputMode.WASAPI else AudioOutputMode.NATIVE
    val choices = LinkedHashSet<Routing>()
    if (requested.mode != AudioOutputMode.AUTO) {
      choices.add(requested)
      choices.add(requested.copy(device = ""))
    }
    if (JniAudioLibrary.available) choices.add(Routing(system, ""))
    choices.add(Routing(AudioOutputMode.GAME, ""))
    choices.add(Routing(AudioOutputMode.JAVA_SOUND, ""))
    var last: Exception? = null
    for (route in choices) {
      try {
        val output =
            when (route.mode) {
              AudioOutputMode.GAME ->
                  LegacyPlatform.openAudioOutput(rate, channels)
                      ?: error("Game audio is unavailable")
              AudioOutputMode.JAVA_SOUND -> javaSound(route.device, rate, channels, bufferMs)
              else -> openNativePcmOutput(route.mode, route.device, rate, channels, bufferMs)
            }
        activeOutput =
            if (route.device.isEmpty()) label(route.mode)
            else "${label(route.mode)} · ${deviceLabel(route)}"
        log.info("FMusic PCM output: {}", activeOutput)
        return output
      } catch (e: Exception) {
        last = e
        log.warn("FMusic output {} could not open: {}", label(route.mode), e.message)
      }
    }
    throw IllegalStateException("No FMusic playback device is available", last)
  }

  private fun deviceLabel(route: Routing): String =
      if (route.mode == AudioOutputMode.JAVA_SOUND)
          AudioOutputDevices.selected(route.device)?.label ?: route.device
      else NativeAudioDevices.deviceName(route.mode, route.device)

  private fun javaSound(key: String, rate: Int, channels: Int, bufferMs: Int): AudioOutput {
    val format = AudioFormat(rate.toFloat(), 16, channels, true, false)
    val line =
        if (key.isEmpty()) AudioSystem.getSourceDataLine(format)
        else {
          val device =
              AudioOutputDevices.selected(key) ?: error("Selected output device is disconnected")
          AudioSystem.getMixer(device.info)
              .getLine(DataLine.Info(SourceDataLine::class.java, format)) as SourceDataLine
        }
    try {
      line.open(format, (rate.toLong() * bufferMs / 1000L).toInt() * format.frameSize)
      return JavaSoundOutput(line)
    } catch (e: Exception) {
      line.close()
      throw e
    }
  }
}
