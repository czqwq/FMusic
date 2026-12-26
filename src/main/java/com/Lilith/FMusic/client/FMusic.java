package com.Lilith.FMusic.client;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.Collections;
import java.util.Set;

import net.minecraft.client.Minecraft;
import net.minecraft.client.audio.ISound;
import net.minecraft.client.audio.SoundCategory;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.network.NetworkManager;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.client.event.sound.PlaySoundEvent17;
import net.minecraftforge.common.MinecraftForge;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.input.Keyboard;

import com.Lilith.FMusic.client.core.FMusicBridge;
import com.Lilith.FMusic.client.core.FMusicCore;
import com.Lilith.FMusic.client.core.render.PictureFrameBuffer;
import com.Lilith.FMusic.client.core.render.TextFrameBuffer;
import com.Lilith.FMusic.client.core.render.TextureRender;
import com.Lilith.FMusic.client.network.ClientPointSongHandler;
import com.Lilith.FMusic.client.pointsong.PointSongScreen;
import com.Lilith.FMusic.client.pointsong.PointSongSettings;
import com.Lilith.FMusic.client.pointsong.PointSongState;
import com.Lilith.FMusic.network.PointSongChannel;
import com.google.common.collect.MapMaker;

import cpw.mods.fml.client.FMLClientHandler;
import cpw.mods.fml.client.registry.ClientRegistry;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.event.FMLLoadCompleteEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import cpw.mods.fml.common.eventhandler.EventPriority;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent;
import cpw.mods.fml.common.network.NetworkRegistry;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import paulscode.sound.SoundSystem;

@SideOnly(Side.CLIENT)
public class FMusic implements FMusicBridge {

    public static final Logger LOGGER = LogManager.getLogger("FMusic Client");
    public static SoundSystem sound;
    // Keep only weak identities. SoundManager owns the lifetime of the playing sounds.
    private final Set<ISound> musicSounds = Collections.newSetFromMap(
        new MapMaker().weakKeys()
            .makeMap());
    private final KeyBinding pointSongKey = new KeyBinding(
        "key.fmusic.open_pointsong",
        Keyboard.KEY_NONE,
        "key.categories.fmusic");

    public static void runMain(Runnable runnable) {
        FMLClientHandler.instance()
            .getClient()
            .func_152344_a(runnable);
    }

    public void sendMessage(String data) {
        data = "[FMusic Client]" + data;
        LOGGER.warn(data);
        String finalData = data;
        FMLClientHandler.instance()
            .getClient()
            .func_152344_a(
                () -> FMLClientHandler.instance()
                    .getClient().ingameGUI.getChatGUI()
                        .addToSentMessages(finalData));
    }

    /**
     * 所有模组加载完成后初始化 FMusic 客户端核心。
     *
     * <p>
     * 这里必须失败安全: 核心没初始化好时, 后续的渲染 (RenderGameOverlayEvent) 与
     * 断线 (ClientDisconnectionFromServerEvent) 事件仍然会触发, 原先会直接 NPE 崩掉客户端。
     * 所以这里把所有失败原因都记录到日志 (日志不是给玩家看的, 直接用英文),
     * 并且 FMusicCore 里对 hud/player 做了 null 保护。
     *
     * <p>
     * 注意: 异常不能往外抛。@Mod.EventHandler 抛出的异常会一路冒到
     * Loader.loadMods 导致启动直接失败 (dedicated server 的 @SidedProxy 崩溃就是这条路径)。
     */
    public void test(final FMLLoadCompleteEvent event) {
        try {
            FMusicCore.init(new File("config").toPath(), this);
            FMusicCore.renderInit();
            LOGGER.info(
                "FMusic client core initialized: picSize={}",
                FMusicCore.config == null ? "?" : String.valueOf(FMusicCore.config.picSize));
        } catch (Throwable t) {
            LOGGER.error("FMusic client init failed; music HUD and playback stay disabled", t);
        }
    }

    public void preload(final FMLPreInitializationEvent evt) {
        ClientRegistry.registerKeyBinding(pointSongKey);
        PointSongSettings.INSTANCE.load(
            evt.getModConfigurationDirectory()
                .toPath());
        MinecraftForge.EVENT_BUS.register(this);
        FMLCommonHandler.instance()
            .bus()
            .register(this);
        NetworkRegistry.INSTANCE.newEventDrivenChannel("fmusic:channel")
            .register(this);
        // 点歌通道（fmusic:req）用独立 handler：旧通道那个 onClientPacket 会把点歌包当老协议解析
        PointSongChannel.init(new ClientPointSongHandler());
        com.Lilith.FMusic.network.LocalMediaChannel.init(new com.Lilith.FMusic.client.network.LocalMediaClient());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onSound(final PlaySoundEvent17 e) {
        if (e.result == null || (e.category != SoundCategory.MUSIC && e.category != SoundCategory.RECORDS)) return;
        if (FMusicCore.isPlay()) {
            e.result = null;
        } else {
            musicSounds.add(e.result);
        }
    }

    @SubscribeEvent
    public void onServerQuit(final FMLNetworkEvent.ClientDisconnectionFromServerEvent e) {
        FMusicCore.onServerQuit();
        com.Lilith.FMusic.client.network.LocalMediaClient.disconnect();
        // 断线后清掉「服务端支持右键点歌」的能力位：否则先连新服再连老服时，会以为老服也支持，
        // 请求发出去没人处理、也不会有结果包回来
        PointSongState.feature(false, false);
    }

    public int getScreenWidth() {
        Minecraft mc = Minecraft.getMinecraft();
        ScaledResolution scaledresolution = new ScaledResolution(mc, mc.displayWidth, mc.displayHeight);
        return scaledresolution.getScaledWidth();
    }

    public int getScreenHeight() {
        Minecraft mc = Minecraft.getMinecraft();
        ScaledResolution scaledresolution = new ScaledResolution(mc, mc.displayWidth, mc.displayHeight);
        return scaledresolution.getScaledHeight();
    }

    public int getTextWidth(String item) {
        return Minecraft.getMinecraft().fontRenderer.getStringWidth(item);
    }

    public int getFontHeight() {
        return Minecraft.getMinecraft().fontRenderer.FONT_HEIGHT;
    }

    @Override
    public void stopPlayMusic() {
        // PLAY can arrive on the network thread. Stopping all sounds would also discard running GT loops.
        runMain(() -> {
            for (ISound sound : musicSounds) {
                Minecraft.getMinecraft()
                    .getSoundHandler()
                    .stopSound(sound);
            }
            musicSounds.clear();
        });
    }

    @Override
    public TextFrameBuffer makeTextRender(String name) {
        return new CoreRenderTarget(name);
    }

    @Override
    public TextureRender makeTextureRender(String file) {
        return new TexRender(file);
    }

    @Override
    public PictureFrameBuffer makePictureRender(int size) {
        return new PicRender(size);
    }

    @Override
    public String readText(String file) {
        try {
            IResource resource = Minecraft.getMinecraft()
                .getResourceManager()
                .getResource(new ResourceLocation("fmusic", file));
            InputStream inputStream = resource.getInputStream();
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int length;
            while ((length = inputStream.read(buffer)) != -1) {
                result.write(buffer, 0, length);
            }
            inputStream.close();
            return result.toString("UTF-8");
        } catch (Exception e) {
            e.printStackTrace();
            return null;
        }
    }

    @Override
    public InputStream readFile(String file) {
        try {
            IResource resource = Minecraft.getMinecraft()
                .getResourceManager()
                .getResource(new ResourceLocation("fmusic", file));
            return resource.getInputStream();
        } catch (Exception e) {
            e.printStackTrace();
            return null;
        }
    }

    @SubscribeEvent
    @SideOnly(Side.CLIENT)
    public void onClientPacket(final FMLNetworkEvent.ClientCustomPacketEvent evt) {
        try {
            FMusicCore.packRead(evt.packet.payload());
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    @SubscribeEvent
    @SideOnly(Side.CLIENT)
    public void onRenderOverlay(final RenderGameOverlayEvent.Pre e) {
        if (e.type == RenderGameOverlayEvent.ElementType.PORTAL
            && !(Minecraft.getMinecraft().currentScreen instanceof PointSongScreen)) {
            FMusicCore.hudUpdate();
        }
    }

    @SubscribeEvent
    @SideOnly(Side.CLIENT)
    public void onTick(final TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.END) {
            Minecraft mc = Minecraft.getMinecraft();
            if (pointSongKey.isPressed() && mc.currentScreen == null && mc.thePlayer != null) {
                mc.displayGuiScreen(new PointSongScreen(null));
            }
            FMusicCore.tick();
            com.Lilith.FMusic.client.network.LocalMediaClient.tick();
        }
    }

    public float getVolume() {
        return Minecraft.getMinecraft().gameSettings.getSoundLevel(SoundCategory.RECORDS);
    }

    @Override
    public void kick() {
        Minecraft client = Minecraft.getMinecraft();

        NetHandlerPlayClient packetListener = client.getNetHandler();
        if (packetListener != null) {
            NetworkManager connection = packetListener.getNetworkManager();
            connection.closeChannel(new ChatComponentText("Old FMusic server"));
        }
    }
}
