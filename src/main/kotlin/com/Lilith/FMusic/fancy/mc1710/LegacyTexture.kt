package com.Lilith.FMusic.fancy.mc1710

import com.Lilith.FMusic.fancy.gfx.Texture
import com.Lilith.FMusic.fancy.gfx.Textures

import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.util.ResourceLocation

import org.lwjgl.opengl.GL11

import java.awt.image.BufferedImage

/** 1.8.9 的贴图：交给原版 TextureManager 管理 */
class LegacyTexture(val location: ResourceLocation) : Texture {
    fun bind() {
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0)
        mc.textureManager.bindTexture(location)
    }
}

object LegacyTextures : Textures {
    override fun upload(name: String, image: BufferedImage): Texture =
        LegacyTexture(mc.textureManager.getDynamicTextureLocation(name, DynamicTexture(image)))

    override fun delete(texture: Texture) {
        mc.textureManager.deleteTexture((texture as LegacyTexture).location)
    }
}
