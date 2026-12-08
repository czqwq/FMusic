package com.Lilith.FMusic.dango.rooms

import com.Lilith.FMusic.dango.DangoClient
import com.Lilith.FMusic.dango.DangoMusic
import com.Lilith.FMusic.dango.module.impls.music.NeteaseMusicModule
import com.Lilith.FMusic.dango.music.MusicPlayer
import com.Lilith.FMusic.dango.music.SoundTuning
import com.Lilith.FMusic.dango.musicui.Library
import cpw.mods.fml.common.FMLCommonHandler
import cpw.mods.fml.common.eventhandler.SubscribeEvent
import cpw.mods.fml.common.network.FMLNetworkEvent
import cpw.mods.fml.relauncher.Side
import net.minecraft.client.Minecraft
import net.minecraft.client.network.NetHandlerPlayClient
import net.minecraft.network.NetworkManager
import net.minecraft.util.StatCollector

internal object ListeningClient {
    private data class Incoming(val view: ListenView, val at: Long)
    data class Reception(val target: ListenTarget, val blockedByPersonalPlayback: Boolean)

    @Volatile private var registered: NetworkManager? = null
    @Volatile private var incoming: Incoming? = null
    private var connection: NetworkManager? = null
    private var prefs: ListenPacket? = null
    private var lastState: ListenState? = null
    private var ticks = 0
    private var yieldedPosition: Int? = null
    private var attemptedRoom = ""
    val view: ListenView? get() = incoming?.view
    var reception: Reception? = null
        private set
    val roomListeningDisabled: Boolean get() = prefs?.hearRoom == false
    val canResumePersonal: Boolean get() = MusicPlayer.current != null && MusicPlayer.state == MusicPlayer.State.PAUSED &&
        (reception?.target?.room == true || MusicPlayer.isPausedForListening(yieldedPosition))

    fun init() {
        ListeningChannel.register(this)
        FMLCommonHandler.instance().bus().register(this)
    }

    @SubscribeEvent
    fun registration(event: FMLNetworkEvent.CustomPacketRegistrationEvent<*>) {
        if (event.side != Side.CLIENT || ListeningChannel.NAME !in event.registrations) return
        if (event.operation == "REGISTER") registered = event.manager
        else if (registered === event.manager) registered = null
    }

    @SubscribeEvent
    fun disconnect(event: FMLNetworkEvent.ClientDisconnectionFromServerEvent) {
        if (registered === event.manager) {
            registered = null
            incoming = null
        }
    }

    @SubscribeEvent
    fun receive(event: FMLNetworkEvent.ClientCustomPacketEvent) {
        val handler = event.handler as? NetHandlerPlayClient ?: return
        if (handler.networkManager !== registered) return
        val data = ListeningChannel.read(event.packet) ?: return
        when (data.type) {
            "view" -> {
                val view = data.view ?: return
                incoming = Incoming(view, System.nanoTime())
            }
            "notice" -> data.value?.takeIf { it.startsWith("fmusic.listening.") }?.let {
                Library.showTemporaryStatus(StatCollector.translateToLocal(it), 4000)
            }
        }
    }

    fun action(type: String, value: String = "") {
        if (view != null && connection != null && connection === registered) {
            ListeningChannel.toServer(ListenPacket(type, value))
        }
    }

    fun resumePersonal() {
        val room = view?.joined?.takeIf { it.isNotEmpty() } ?: return
        if (!canResumePersonal) return
        ListeningAudio.stop()
        yieldedPosition = null
        attemptedRoom = room
        MusicPlayer.resumePersonalPlayback()
    }

    fun tick() {
        val mc = Minecraft.getMinecraft()
        val network = mc.netHandler?.networkManager?.takeIf { it === registered }
        if (network !== connection) {
            connection = network
            incoming = null
            prefs = null
            lastState = null
            ticks = 0
            release()
        }
        if (network == null || mc.thePlayer == null) return
        ticks++
        val message = incoming
        if (message == null) {
            if (ticks % 40 == 1) ListeningChannel.toServer(ListenPacket("hello"))
            return
        }
        val module = DangoMusic.instance.moduleManager.get(NeteaseMusicModule::class.java)
        val nextPrefs = ListenPacket("prefs", shareNearby = module.enabled && module.shareNearby.get(),
            hearNearby = module.enabled && module.hearNearby.get(), shareRoom = module.enabled && module.shareRoom.get(),
            hearRoom = module.enabled && module.hearRoom.get())
        if (nextPrefs != prefs) {
            prefs = nextPrefs
            ListeningChannel.toServer(nextPrefs)
        }
        val local = MusicPlayer.current
        val song = local?.takeIf { MusicPlayer.state == MusicPlayer.State.PLAYING || MusicPlayer.state == MusicPlayer.State.PAUSED }
            ?.takeUnless { MusicPlayer.isPausedForListening(yieldedPosition) }
            ?.takeIf { nextPrefs.shareNearby || (nextPrefs.shareRoom && message.view.joined.isNotEmpty()) }
            ?.let(ListenSong::from)
        val state = song?.let {
            ListenState(it, MusicPlayer.positionMs, MusicPlayer.state == MusicPlayer.State.PLAYING, SoundTuning.effective(local.key).speed)
        }
        if (state?.song != lastState?.song || state?.playing != lastState?.playing || (state != null && ticks % 8 == 0)) {
            ListeningChannel.toServer(ListenPacket("state", state = state))
            lastState = state
        }
        val fresh = System.nanoTime() - message.at < 6_000_000_000L
        val target = message.view.target?.takeIf { fresh && if (it.room) nextPrefs.hearRoom else nextPrefs.hearNearby }
        val joined = message.view.joined
        val canTakeOver = nextPrefs.hearRoom && module.roomTakeover.get()
        if (attemptedRoom.isNotEmpty() && (joined != attemptedRoom || !canTakeOver)) release()
        if (joined.isNotEmpty() && target?.state?.playing == true && attemptedRoom != joined &&
            target.room && canTakeOver
        ) {
            attemptedRoom = joined
            yieldedPosition = MusicPlayer.pauseForListening()
        }
        val yieldValid = MusicPlayer.isPausedForListening(yieldedPosition)
        val incomingAudio = target?.let {
            val pausedInRoom = it.room && MusicPlayer.state == MusicPlayer.State.PAUSED
            Reception(it, MusicPlayer.active && !yieldValid && !pausedInRoom)
        }
        reception = incomingAudio
        ListeningAudio.follow(incomingAudio?.takeUnless { it.blockedByPersonalPlayback }?.target,
            message.at - DangoClient.platform.pingMs.coerceIn(0, 2000) * 500_000L)
    }

    private fun release() {
        reception = null
        ListeningAudio.stop()
        MusicPlayer.resumeAfterListening(yieldedPosition)
        yieldedPosition = null
        attemptedRoom = ""
    }
}
