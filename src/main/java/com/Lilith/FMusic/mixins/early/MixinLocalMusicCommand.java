package com.Lilith.FMusic.mixins.early;

import net.minecraft.client.entity.EntityClientPlayerMP;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.Lilith.FMusic.client.network.LocalMediaClient;

@Mixin(EntityClientPlayerMP.class)
public class MixinLocalMusicCommand {

    @Inject(method = "sendChatMessage", at = @At("HEAD"), cancellable = true)
    private void fmusic$localFile(String message, CallbackInfo ci) {
        if (LocalMediaClient.command(message)) ci.cancel();
    }
}
