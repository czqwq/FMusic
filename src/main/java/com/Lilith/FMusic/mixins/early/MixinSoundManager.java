package com.Lilith.FMusic.mixins.early;

import net.minecraft.client.audio.ISound;
import net.minecraft.client.audio.ITickableSound;
import net.minecraft.client.audio.SoundCategory;
import net.minecraft.client.audio.SoundManager;
import net.minecraft.client.audio.SoundPoolEntry;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.Lilith.FMusic.client.pointsong.PointSongAudio;

@Mixin(SoundManager.class)
public class MixinSoundManager {

    // Both playSound and updateAllSounds compute this value from scratch. Keep GT's fade and position intact.
    @Inject(method = "getNormalizedVolume", at = @At("RETURN"), cancellable = true)
    private void fmusic$mixMachineLoop(ISound sound, SoundPoolEntry entry, SoundCategory category,
        CallbackInfoReturnable<Float> cir) {
        if (category == SoundCategory.BLOCKS && sound instanceof ITickableSound
            && sound.canRepeat()
            && PointSongAudio.softenMachineLoop(sound)) {
            cir.setReturnValue(cir.getReturnValueF() * 0.25F);
        }
    }
}
