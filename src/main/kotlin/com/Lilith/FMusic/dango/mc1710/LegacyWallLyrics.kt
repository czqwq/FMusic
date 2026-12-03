package com.Lilith.FMusic.dango.mc1710

import com.Lilith.FMusic.dango.DangoClient
import com.Lilith.FMusic.dango.gfx.CjkStyle
import com.Lilith.FMusic.dango.lyrics.FoldedGlyphPose
import com.Lilith.FMusic.dango.lyrics.WallBounds
import com.Lilith.FMusic.dango.lyrics.WallCell
import com.Lilith.FMusic.dango.lyrics.WallCellQuery
import com.Lilith.FMusic.dango.lyrics.WallFace
import com.Lilith.FMusic.dango.lyrics.WallPlacement
import com.Lilith.FMusic.dango.lyrics.WallSurfaceFold
import com.Lilith.FMusic.dango.lyrics.WallVec3
import com.Lilith.FMusic.dango.lyrics.frameFor
import net.minecraft.client.Minecraft
import net.minecraft.util.MovingObjectPosition
import org.lwjgl.opengl.GL11
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.roundToInt

internal object LegacyWallLyrics {
    private const val FONT_SIZE = 10f
    private const val TEXT_BASELINE = 8f

    /** Returns the number of glyphs drawn on a face other than the starting face. */
    fun draw(lines: List<String>, partialTicks: Float, range: Int, scale: Float, glow: Boolean): Int {
        if (lines.isEmpty()) return 0
        val mc = Minecraft.getMinecraft()
        val camera = mc.renderViewEntity ?: return 0
        val level = mc.theWorld ?: return 0
        val hit = camera.rayTrace(range.toDouble(), partialTicks) ?: return 0
        if (hit.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK) return 0
        val face = when (hit.sideHit) {
            0 -> WallFace.DOWN
            1 -> WallFace.UP
            2 -> WallFace.NORTH
            3 -> WallFace.SOUTH
            4 -> WallFace.WEST
            5 -> WallFace.EAST
            else -> return 0
        }
        val gfx = DangoClient.gfx.world
        val text = DangoClient.gfx.text
        val yaw = if (face.ny == 0) face.yawDeg else {
            val quarter = (camera.rotationYaw / 90f).roundToInt()
            Math.floorMod(quarter + 1, 4) * 90f - 90f
        }
        fun widthOf(value: String) = text.smoothWidth(value, FONT_SIZE, CjkStyle.BOLD)
        val width = lines.maxOf(::widthOf).coerceAtLeast(1f)
        val flatSize = (0.010f * scale).coerceAtMost(0.88f / maxOf(width, lines.size * 11f))
        val foldSize = (0.016f * scale).coerceAtMost(3.8f / maxOf(width, lines.size * 11f))
        val center = WallVec3(
            if (face.nx != 0) hit.hitVec.xCoord else hit.blockX + 0.5,
            if (face.ny != 0) hit.hitVec.yCoord else hit.blockY + 0.5,
            if (face.nz != 0) hit.hitVec.zCoord else hit.blockZ + 0.5,
        )
        val originalFrame = frameFor(face, yaw)
        val plane = when {
            face.nx != 0 -> hit.blockX
            face.ny != 0 -> hit.blockY
            else -> hit.blockZ
        }
        val foldAnchor = WallVec3(
            if (face.nx == 0) center.x else hit.blockX + if (face.nx > 0) 1.0 else 0.0,
            if (face.ny == 0) center.y else hit.blockY + if (face.ny > 0) 1.0 else 0.0,
            if (face.nz == 0) center.z else hit.blockZ + if (face.nz > 0) 1.0 else 0.0,
        )
        val u = originalFrame.uAxis.let { it.x * foldAnchor.x + it.y * foldAnchor.y + it.z * foldAnchor.z }
        val v = originalFrame.vAxis.let { it.x * foldAnchor.x + it.y * foldAnchor.y + it.z * foldAnchor.z }
        val halfWidth = width * foldSize / 2.0
        val halfHeight = lines.size * 11 * foldSize / 2.0
        val placement = WallPlacement(face, plane, foldAnchor,
            WallBounds(u - halfWidth, u + halfWidth, v - halfHeight, v + halfHeight), yaw)
        val query = WallCellQuery { x, y, z ->
            if (!level.blockExists(x, y, z)) WallCell.UNLOADED
            else if (level.isAirBlock(x, y, z)) WallCell.OPEN
            else if (level.getBlock(x, y, z).isNormalCube) WallCell.BACKING
            else WallCell.BLOCKED
        }
        val fold = query.cell(hit.blockX, hit.blockY, hit.blockZ) == WallCell.BACKING &&
            !WallSurfaceFold.isFlat(placement, query) && WallSurfaceFold.isConformedSupported(placement, query)
        val offset = WallSurfaceFold.SURFACE_OFFSET
        var turned = 0
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT or GL11.GL_DEPTH_BUFFER_BIT)
        try {
            gfx.begin()
            GL11.glEnable(GL11.GL_DEPTH_TEST)
            GL11.glDisable(GL11.GL_CULL_FACE)
            text.beginSmooth()
            fun ink(value: String, x: Float, y: Float, color: Int) {
                text.color((color ushr 16 and 255) / 255f, (color ushr 8 and 255) / 255f,
                    (color and 255) / 255f, (color ushr 24) / 255f)
                text.smoothText(value, x, y + TEXT_BASELINE, FONT_SIZE, CjkStyle.BOLD)
            }
            fun drawText(value: String, x: Float, y: Float, color: Int) {
                if (glow) {
                    val halo = 0x705BCCDF
                    ink(value, x - 0.75f, y, halo)
                    ink(value, x + 0.75f, y, halo)
                    ink(value, x, y - 0.75f, halo)
                    ink(value, x, y + 0.75f, halo)
                } else ink(value, x + 0.65f, y + 0.65f, 0xA0131822.toInt())
                ink(value, x, y, color)
            }
            if (fold) {
                val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
                lines.forEachIndexed { index, line ->
                    val left = -widthOf(line) / 2f
                    val top = index * 11f - lines.size * 5.5f
                    val color = if (index == lines.lastIndex) 0xFFF5FBFF.toInt() else 0xFFB7C9D6.toInt()
                    iterator.setText(line)
                    var start = iterator.first()
                    var end = iterator.next()
                    while (end != BreakIterator.DONE) {
                        val glyph = line.substring(start, end)
                        if (glyph.isNotBlank()) {
                            val glyphWidth = widthOf(glyph)
                            val x = left + widthOf(line.substring(0, start)) + glyphWidth / 2f
                            val pose = WallSurfaceFold.resolve(placement, x * foldSize.toDouble(),
                                -(top + 4.5f) * foldSize.toDouble(), offset, query)
                            if (pose.frame.normal != originalFrame.normal) turned++
                            GL11.glPushMatrix()
                            try {
                                drawFolded(pose, foldSize)
                                drawText(glyph, -glyphWidth / 2f, -4.5f, color)
                            } finally {
                                GL11.glPopMatrix()
                            }
                        }
                        start = end
                        end = iterator.next()
                    }
                }
            } else {
                gfx.push(center.x + face.nx * offset - gfx.cameraX, center.y + face.ny * offset - gfx.cameraY,
                    center.z + face.nz * offset - gfx.cameraZ, yaw, face.pitchDeg, flatSize)
                try {
                    lines.forEachIndexed { index, line ->
                        drawText(line, -widthOf(line) / 2f, index * 11f - lines.size * 5.5f,
                            if (index == lines.lastIndex) 0xFFF5FBFF.toInt() else 0xFFB7C9D6.toInt())
                    }
                } finally {
                    gfx.pop()
                }
            }
        } finally {
            text.endSmooth()
            GL11.glPopAttrib()
        }
        return turned
    }

    private fun drawFolded(pose: FoldedGlyphPose, scale: Float) {
        val gfx = DangoClient.gfx.world
        val (normal, right, up) = pose.frame
        GL11.glTranslated(pose.pos.x - gfx.cameraX, pose.pos.y - gfx.cameraY, pose.pos.z - gfx.cameraZ)
        val matrix = matrixBuffer
        matrix.clear()
        matrix.put(floatArrayOf(
            right.x * scale, right.y * scale, right.z * scale, 0f,
            -up.x * scale, -up.y * scale, -up.z * scale, 0f,
            normal.x * scale, normal.y * scale, normal.z * scale, 0f,
            0f, 0f, 0f, 1f,
        ))
        matrix.flip()
        GL11.glMultMatrix(matrix)
    }

    private val matrixBuffer = org.lwjgl.BufferUtils.createFloatBuffer(16)
}
