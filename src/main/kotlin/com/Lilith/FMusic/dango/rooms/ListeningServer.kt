package com.Lilith.FMusic.dango.rooms

import cpw.mods.fml.common.FMLCommonHandler
import cpw.mods.fml.common.event.FMLServerStartingEvent
import cpw.mods.fml.common.eventhandler.SubscribeEvent
import cpw.mods.fml.common.gameevent.PlayerEvent
import cpw.mods.fml.common.gameevent.TickEvent
import cpw.mods.fml.common.network.FMLNetworkEvent
import net.minecraft.command.CommandBase
import net.minecraft.command.ICommandSender
import net.minecraft.entity.player.EntityPlayerMP
import net.minecraft.network.NetHandlerPlayServer
import net.minecraft.util.ChatComponentText
import net.minecraft.util.ChatComponentTranslation
import net.minecraftforge.common.config.Configuration
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.sqrt

/** All room and preference changes run on the server tick thread. */
object ListeningServer {
    private data class Room(val id: String, val name: String, var owner: UUID, val members: LinkedHashSet<UUID>)
    private data class TimedState(val state: ListenState, val at: Long)
    private class Player(var entity: EntityPlayerMP) {
        var prefs = ListenPacket("prefs")
        var room = ""
        var audio: TimedState? = null
        var lastAction = 0L
        val invites = LinkedHashMap<String, String>()
    }

    private val players = LinkedHashMap<UUID, Player>()
    private val rooms = LinkedHashMap<String, Room>()
    private val actions = ArrayBlockingQueue<Pair<EntityPlayerMP, ListenPacket>>(256)
    private val updates = ConcurrentHashMap<UUID, Pair<EntityPlayerMP, ListenPacket>>()
    private val online = ConcurrentHashMap<UUID, EntityPlayerMP>()
    @Volatile private var running = false
    private var enabled = true
    private var nearby = true
    private var radius = 32
    private var maxMembers = 12
    private var ticks = 0

    @JvmStatic
    fun init(config: File) {
        val cfg = Configuration(File(config, "fmusic/dango/listening-server.cfg"))
        cfg.load()
        enabled = cfg.getBoolean("enabled", "listening", true, "Enable listening rooms")
        nearby = cfg.getBoolean("nearby", "listening", true, "Allow proximity sharing")
        radius = cfg.getInt("radius", "listening", 32, 4, 128, "Nearby listening range in blocks")
        maxMembers = cfg.getInt("maxMembers", "listening", 12, 2, 32, "Maximum players per listening room")
        if (cfg.hasChanged()) cfg.save()
        ListeningChannel.register(this)
        FMLCommonHandler.instance().bus().register(this)
    }

    @JvmStatic
    fun start(event: FMLServerStartingEvent) {
        running = true
        event.registerServerCommand(RoomCommand())
    }

    @JvmStatic
    fun stop() {
        running = false
        actions.clear()
        updates.clear()
        online.clear()
        players.clear()
        rooms.clear()
        ticks = 0
    }

    @SubscribeEvent
    fun login(event: PlayerEvent.PlayerLoggedInEvent) {
        val player = event.player as? EntityPlayerMP ?: return
        online[player.uniqueID] = player
    }

    @SubscribeEvent
    fun respawn(event: PlayerEvent.PlayerRespawnEvent) {
        val entity = event.player as? EntityPlayerMP ?: return
        online[entity.uniqueID] = entity
        players[entity.uniqueID]?.entity = entity
    }

    @SubscribeEvent
    fun logout(event: PlayerEvent.PlayerLoggedOutEvent) {
        val player = event.player as? EntityPlayerMP ?: return
        val id = player.uniqueID
        if (!online.remove(id, player)) return
        updates.remove(id)
        players.remove(id)?.let { leave(it) }
    }

    @SubscribeEvent
    fun receive(event: FMLNetworkEvent.ServerCustomPacketEvent) {
        if (!running || !enabled) return
        val entity = (event.handler as? NetHandlerPlayServer)?.playerEntity ?: return
        if (online[entity.uniqueID] !== entity) return
        val packet = ListeningChannel.read(event.packet) ?: return
        if (packet.type == "state") updates[entity.uniqueID] = entity to packet
        else actions.offer(entity to packet)
    }

    @SubscribeEvent
    fun tick(event: TickEvent.ServerTickEvent) {
        if (!running || !enabled || event.phase != TickEvent.Phase.END) return
        repeat(64) {
            val (entity, packet) = actions.poll() ?: return@repeat
            if (online[entity.uniqueID] !== entity) return@repeat
            runCatching { handle(entity, packet) }
        }
        val time = System.nanoTime()
        for ((id, update) in updates) {
            if (!updates.remove(id, update)) continue
            val player = players[id]?.takeIf { it.entity === update.first } ?: continue
            player.audio = runCatching { update.second.state?.let { value ->
                val song = value.song.clean() ?: return@let null
                TimedState(ListenState(song, value.position.coerceIn(0, ListenSong.MAX_POSITION),
                    value.playing, value.speed.takeIf { it.isFinite() }?.coerceIn(0.5f, 2f) ?: 1f), time)
            } }.getOrNull()
        }
        if (++ticks % 10 == 0) players.values.forEach { sendView(it, time) }
    }

    private fun handle(entity: EntityPlayerMP, packet: ListenPacket) {
        val id = entity.uniqueID
        if (packet.type == "hello") {
            val player = players.getOrPut(id) { Player(entity) }
            sendView(player, System.nanoTime())
            return
        }
        val player = players[id] ?: return
        if (packet.type == "prefs") {
            player.prefs = packet
            return
        }
        val now = System.nanoTime()
        if (now - player.lastAction < 200_000_000L) return
        player.lastAction = now
        val result = act(player, packet.type, packet.value.orEmpty())
        if (result != null) ListeningChannel.toClient(entity, ListenPacket("notice", result))
        sendView(player, now)
    }

    private fun act(player: Player, action: String, value: String): String? {
        val id = player.entity.uniqueID
        fun room() = rooms[value] ?: rooms.values.find { it.name.equals(value.trim(), ignoreCase = true) }
        return when (action) {
            "create" -> {
                val name = cleanText(value, 28)
                if (name.isEmpty() || rooms.size >= 48 || rooms.values.any { it.name.equals(name, ignoreCase = true) }) "fmusic.listening.room_name"
                else {
                    leave(player)
                    val created = Room(UUID.randomUUID().toString(), name, id, linkedSetOf(id))
                    rooms[created.id] = created
                    player.room = created.id
                    null
                }
            }
            "join", "accept" -> {
                val room = room() ?: return "fmusic.listening.room_missing"
                if (action == "accept" && player.invites[room.id] == null) return "fmusic.listening.room_missing"
                if (player.room == room.id) return null
                if (room.members.size >= maxMembers) return "fmusic.listening.room_full"
                leave(player)
                room.members.add(id)
                player.room = room.id
                player.invites.remove(room.id)
                null
            }
            "leave" -> { leave(player); null }
            "decline" -> { player.invites.remove(value); null }
            "invite" -> {
                val room = rooms[player.room] ?: return "fmusic.listening.room_missing"
                val target = players.values.find { it.entity.uniqueID.toString() == value || it.entity.commandSenderName.equals(value, true) }
                    ?: return "fmusic.listening.player_missing"
                if (target === player || target.entity.uniqueID in room.members) return "fmusic.listening.already_member"
                if (target.invites.size >= 12 && !target.invites.containsKey(room.id)) return "fmusic.listening.invites_full"
                if (target.invites.put(room.id, player.entity.commandSenderName) == null) {
                    target.entity.addChatMessage(ChatComponentTranslation("fmusic.listening.invite_chat", player.entity.commandSenderName, room.name))
                }
                sendView(target, System.nanoTime())
                "fmusic.listening.invite_sent"
            }
            else -> "fmusic.listening.usage"
        }
    }

    private fun leave(player: Player) {
        val id = player.entity.uniqueID
        val room = rooms[player.room]
        player.room = ""
        room ?: return
        room.members.remove(id)
        if (room.members.isEmpty()) {
            rooms.remove(room.id)
            players.values.forEach { it.invites.remove(room.id) }
        } else if (room.owner == id) room.owner = room.members.first()
    }

    private fun describe(room: Room): ListenRoom =
        ListenRoom(room.id, room.name, players[room.owner]?.entity?.commandSenderName.orEmpty(), room.members.size)

    private fun sendView(player: Player, now: Long) {
        val room = rooms[player.room]
        val group = if (room != null && player.prefs.hearRoom) {
            val candidates = room.members.mapNotNull(players::get).filter { it.prefs.shareRoom && audio(it, now) != null }
            val speaker = candidates.firstOrNull { it.entity.uniqueID == room.owner }
                ?: candidates.firstOrNull { it.audio?.state?.playing == true }
                ?: candidates.firstOrNull()
            speaker?.takeUnless { it === player }?.let { target(it, now, 1f, true) }
        } else null
        val nearbyTarget = if (group == null && nearby && player.prefs.hearNearby) {
            val entity = player.entity
            players.values.asSequence().filter { it !== player && it.prefs.shareNearby && it.entity.dimension == entity.dimension &&
                it.audio?.state?.playing == true && audio(it, now) != null }
                .map { it to entity.getDistanceSqToEntity(it.entity) }
                .filter { it.second <= radius.toDouble() * radius }.minByOrNull { it.second }
                ?.let { (peer, distance) -> target(peer, now, (1.0 - sqrt(distance) / radius).toFloat().coerceIn(0.1f, 1f)) }
        } else null
        val view = ListenView(rooms.values.map(::describe), player.room, player.invites.mapNotNull { (id, from) ->
            rooms[id]?.let { ListenInvite(describe(it), from) }
        }, players.values.asSequence().filter { it !== player }.map { peer(it) }.take(128).toList(),
            group ?: nearbyTarget, radius)
        ListeningChannel.toClient(player.entity, ListenPacket("view", view = view))
    }

    private fun audio(player: Player, now: Long): ListenState? {
        val audio = player.audio ?: return null
        val age = (now - audio.at) / 1_000_000L
        if (age > 6_000) return null
        return audio.state.copy(position = audio.state.positionAfter(age + player.entity.ping.coerceIn(0, 2000) / 2))
    }

    private fun peer(player: Player) = ListenPeer(player.entity.uniqueID.toString(), player.entity.commandSenderName)
    private fun target(player: Player, now: Long, gain: Float, room: Boolean = false): ListenTarget? =
        audio(player, now)?.let { ListenTarget(peer(player), it, gain, room) }

    private class RoomCommand : CommandBase() {
        override fun getCommandName() = "dangomusic"
        override fun getCommandUsage(sender: ICommandSender) = "/dangomusic <list|create|join|leave|invite|accept|decline>"
        override fun getRequiredPermissionLevel() = 0
        override fun processCommand(sender: ICommandSender, args: Array<String>) {
            val entity = sender as? EntityPlayerMP
            val player = entity?.let { players[it.uniqueID] }
            if (!enabled || entity == null || player == null) {
                sender.addChatMessage(ChatComponentTranslation("fmusic.listening.unavailable"))
                return
            }
            val action = args.firstOrNull()?.lowercase(Locale.ROOT) ?: "list"
            if (action == "list") {
                val names = rooms.values.joinToString(", ") { it.name }
                if (names.isEmpty()) sender.addChatMessage(ChatComponentTranslation("fmusic.listening.empty"))
                else sender.addChatMessage(ChatComponentText(names))
                return
            }
            handle(entity, ListenPacket(action, args.drop(1).joinToString(" ").take(96)))
        }
    }
}
