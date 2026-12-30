package com.Lilith.FMusic.mixins.early;

import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiChat;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiTextField;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.Lilith.FMusic.client.command.ClientCommandHint;
import com.Lilith.FMusic.fancy.mc1710.BrowserChat;
import com.Lilith.FMusic.fancy.mc1710.LegacyChatCopy;

/**
 * 1) 在聊天输入框上方实时绘制 /music 用法提示 (输入即提示)。
 * 2) 拦下点歌消息里的「点击复制」链接, 只复制到剪贴板, 不再把同一段文字填进聊天输入框。
 * 3) 聊天界面显示小窗控件，在原版滚屏和链接点击之前分发小窗鼠标事件。
 *
 * <p>
 * 只读输入框文本 + 画一行字, 不修改原版任何状态。inputField 声明在 GuiChat 上, 可以直接
 * {@code @Shadow} (reobf 后为 field_146415_a, 见构建产物); mc/width/height 声明在父类
 * GuiScreen 上, 不能 @Shadow, 用转型访问。所有异常都被吞掉: 提示只是锦上添花。
 */
@Mixin(GuiChat.class)
public class MixinGuiChat {

    @Shadow
    protected GuiTextField inputField;

    @Inject(method = "handleMouseInput", at = @At("HEAD"), cancellable = true)
    private void fmusic$browserMouse(CallbackInfo ci) {
        if (BrowserChat.mouse((GuiChat) (Object) this)) ci.cancel();
    }

    @Inject(method = "onGuiClosed", at = @At("HEAD"))
    private void fmusic$releaseBrowser(CallbackInfo ci) {
        BrowserChat.close((GuiChat) (Object) this);
    }

    @Inject(method = "drawScreen", at = @At("TAIL"))
    private void fmusic$browserOverlay(int mouseX, int mouseY, float partialTicks, CallbackInfo ci) {
        BrowserChat.draw((GuiChat) (Object) this);
    }

    /**
     * 只复制、不填输入框。
     *
     * <p>
     * 1.8.9 的 DangoMusic 是挂在 {@code GuiScreenEvent.MouseInputEvent.Pre} 上做
     * 「复制 + e.isCanceled = true」; 1.7.10 的 Forge 没有这个事件, 所以改成在
     * {@code GuiChat.mouseClicked} 的 HEAD 拦:
     * <ul>
     * <li>按下的不是左键 / 没点在我们自己的链接上 -> 什么都不做, 原版流程照旧 (含 chatLinks 的各种行为)</li>
     * <li>点中了 -> {@link LegacyChatCopy#handleClick(int)} 已经把内容写进剪贴板, 这里取消原版处理,
     * 免得原版按 SUGGEST_COMMAND 把同一段文字塞进输入框</li>
     * </ul>
     * 这个方法的名字 {@code mouseClicked} 在 reobf 后会被映射成对应的 SRG 名; 参数用原始鼠标坐标
     * 由 {@code LegacyChatCopy} 自己按原版方式取 (Mouse.getX/getY), 不用这里的缩放坐标。
     */
    @Inject(method = "mouseClicked", at = @At("HEAD"), cancellable = true)
    private void fmusic$copyChatLink(int mouseX, int mouseY, int mouseButton, CallbackInfo ci) {
        try {
            if (LegacyChatCopy.handleClick(mouseButton)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
            // 复制失败不该影响聊天界面
        }
    }

    @Inject(method = "drawScreen", at = @At("TAIL"))
    private void fmusic$drawCommandHint(int mouseX, int mouseY, float partialTicks, CallbackInfo ci) {
        try {
            String hint = ClientCommandHint.hintFor(inputField.getText());
            if (hint == null || hint.isEmpty()) {
                return;
            }

            GuiScreen screen = (GuiScreen) (Object) this;
            Minecraft mc = screen.mc;
            FontRenderer font = mc == null ? null : mc.fontRenderer;
            if (font == null) {
                return;
            }

            int maxWidth = Math.max(20, screen.width - 16);
            List<String> lines = font.listFormattedStringToWidth(hint, maxWidth);
            int count = Math.min(lines.size(), Math.max(1, Math.min(4, (screen.height - 30) / font.FONT_HEIGHT)));
            int y = screen.height - 26 - (count - 1) * font.FONT_HEIGHT;
            Gui.drawRect(2, y - 2, screen.width - 2, y + count * font.FONT_HEIGHT + 2, 0x90000000);
            for (int i = 0; i < count; i++) {
                String line = lines.get(i);
                if (i == count - 1 && lines.size() > count) {
                    line = font.trimStringToWidth(line, Math.max(1, maxWidth - font.getStringWidth(" …"))) + " …";
                }
                font.drawStringWithShadow(line, 6, y + i * font.FONT_HEIGHT, 0xFFFFFF);
            }
        } catch (Throwable ignored) {
            // 任何失败都不影响聊天界面
        }
    }
}
