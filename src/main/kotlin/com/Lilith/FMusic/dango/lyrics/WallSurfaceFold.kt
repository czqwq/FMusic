package com.Lilith.FMusic.dango.lyrics

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

internal enum class WallCell { UNLOADED, OPEN, BACKING, BLOCKED, WATER, FOLIAGE }
internal fun interface WallCellQuery { fun cell(x: Int, y: Int, z: Int): WallCell }
internal data class WallVec3(val x: Double, val y: Double, val z: Double)
internal data class WallBounds(val minU: Double, val maxU: Double, val minV: Double, val maxV: Double)
internal enum class WallFace(val nx: Int, val ny: Int, val nz: Int, val yawDeg: Float, val pitchDeg: Float = 0f) {
    NORTH(0, 0, -1, 0f), SOUTH(0, 0, 1, 180f), EAST(1, 0, 0, 90f), WEST(-1, 0, 0, -90f),
    UP(0, 1, 0, 0f, 90f), DOWN(0, -1, 0, 0f, -90f),
}
internal data class WallPlacement(
    val face: WallFace, val planeCoord: Int, val wallAnchor: WallVec3, val bounds: WallBounds,
    val yawDeg: Float, val foliage: Boolean = false,
)

data class WallInt3(val x: Int, val y: Int, val z: Int)

/** U points screen-right and V points screen-up, with U × V equal to the outward normal. */
data class SurfaceFrame(val normal: WallInt3, val uAxis: WallInt3, val vAxis: WallInt3)

internal data class FoldedGlyphPose(val pos: WallVec3, val frame: SurfaceFrame)

private data class AnchorState(val point: WallVec3, val backing: WallInt3, val anchored: Boolean)

private data class FoldedResolveResult(val pose: FoldedGlyphPose, val supported: Boolean, val unloaded: Boolean)

internal fun frameFor(face: WallFace, yawDeg: Float): SurfaceFrame {
    val ux = when (yawDeg) {
        0f -> -1
        180f -> 1
        else -> 0
    }
    val uz = when (yawDeg) {
        90f -> -1
        -90f -> 1
        else -> 0
    }
    return SurfaceFrame(
        WallInt3(face.nx, face.ny, face.nz),
        WallInt3(ux, 0, uz),
        WallInt3(uz * face.ny, 1 - abs(face.ny), -ux * face.ny),
    )
}

internal object WallSurfaceFold {
    private const val MAX_FOLDS = 12
    private const val MAX_REANCHOR_DEPTH = 3
    const val SURFACE_OFFSET = 0.012

    /** True when the entire text footprint has backing and an open voxel in front. */
    fun isFlat(placement: WallPlacement, query: WallCellQuery): Boolean {
        val (normal, uAxis, vAxis) = frameFor(placement.face, placement.yawDeg)
        val plane = WallInt3(abs(normal.x), abs(normal.y), abs(normal.z)) * placement.planeCoord
        val bounds = placement.bounds
        val uCells = floor(bounds.minU).toInt() until ceil(bounds.maxU).toInt()
        val vCells = floor(bounds.minV).toInt() until ceil(bounds.maxV).toInt()
        for (u in uCells) for (v in vCells) {
            val back = plane + uAxis.backingCell(u) + vAxis.backingCell(v)
            if (!query.at(back).supports(placement.foliage) || !query.at(back + normal).isAirLike()) return false
        }
        return true
    }

    /** True when the conformed/folded surface along the lyric footprint still has sufficient solid backing. */
    fun isConformedSupported(placement: WallPlacement, query: WallCellQuery): Boolean {
        val uSpan = (placement.bounds.maxU - placement.bounds.minU).coerceAtLeast(0.0)
        val vSpan = (placement.bounds.maxV - placement.bounds.minV).coerceAtLeast(0.0)
        val midU = (placement.bounds.minU + placement.bounds.maxU) / 2.0
        val midV = (placement.bounds.minV + placement.bounds.maxV) / 2.0
        val uSteps = ceil(uSpan).toInt().coerceIn(3, 12)
        val vSteps = ceil(vSpan).toInt().coerceIn(1, 6)
        var total = 0
        var supported = 0
        for (iu in 0 until uSteps) {
            val du = (placement.bounds.minU + (iu + 0.5) / uSteps * uSpan) - midU
            for (iv in 0 until vSteps) {
                val dv = (placement.bounds.minV + (iv + 0.5) / vSteps * vSpan) - midV
                val res = resolveDetailed(placement, du, dv, SURFACE_OFFSET, query)
                if (res.unloaded) return false
                if (res.supported) supported++
                total++
            }
        }
        return total > 0 && supported * 3 >= total * 2
    }

    /** Follow the surface vertically, then horizontally in the resulting frame. */
    fun resolve(
        placement: WallPlacement, du: Double, dv: Double, surfaceOffset: Double, query: WallCellQuery,
    ): FoldedGlyphPose = resolveDetailed(placement, du, dv, surfaceOffset, query).pose

    private fun resolveDetailed(
        placement: WallPlacement, du: Double, dv: Double, surfaceOffset: Double, query: WallCellQuery,
    ): FoldedResolveResult {
        var point = placement.wallAnchor
        var frame = frameFor(placement.face, placement.yawDeg)
        var backing = backingAt(placement, frame.normal, point)
        val allowFoliage = placement.foliage
        val concaveNudge = if (surfaceOffset > 0.0) SURFACE_OFFSET else 0.0

        fun walk(distance: Double, alongU: Boolean) {
            if (distance == 0.0 || !distance.isFinite()) return
            val sign = if (distance < 0.0) -1 else 1
            var direction = (if (alongU) frame.uAxis else frame.vAxis) * sign
            if (direction == WallInt3(0, 0, 0)) return
            var remaining = abs(distance)
            var folds = 0
            while (remaining > 0.0) {
                val room = direction.distanceToEdge(point, backing)
                if (remaining <= room) {
                    point = point.advance(direction, remaining)
                    return
                }

                point = point.advance(direction, room)
                remaining -= room
                val normal = frame.normal
                val frontHere = backing + normal
                val backNext = backing + direction
                val frontNext = frontHere + direction
                val frontCell = query.at(frontNext)
                val backCell = if (frontCell.isAirLike()) query.at(backNext) else null
                if (backCell != null && backCell.supports(allowFoliage)) {
                    backing = backNext
                    continue
                }

                val concave = frontCell.supports(allowFoliage) && query.at(frontHere).isAirLike()
                val convex = backCell != null && backCell.isAirLike() && query.at(backing).supports(allowFoliage)
                if (folds == MAX_FOLDS || (!concave && !convex)) {
                    point = point.advance(direction, remaining)
                    // Carry the terminal voxel into the next walk, even over unsupported cells.
                    backing += direction * ceil(remaining).toInt()
                    return
                }

                val nextNormal = if (concave) -direction else direction
                val nextDirection = if (concave) normal else -normal
                // Restore the sign of the screen axis and keep the tangent along the seam.
                val nextAxis = nextDirection * sign
                frame = if (alongU) frame.copy(normal = nextNormal, uAxis = nextAxis)
                else frame.copy(normal = nextNormal, vAxis = nextAxis)
                direction = nextDirection
                folds++
                if (concave) {
                    backing = frontNext
                    point = point.advance(direction, concaveNudge)
                }
            }
        }

        if (placement.face.ny == 0) {
            val targetY = placement.wallAnchor.y + dv
            val rowPoint = WallVec3(placement.wallAnchor.x, targetY, placement.wallAnchor.z)
            val rowBacking = backingAt(placement, frame.normal, rowPoint)
            val rowAnchor = reanchor(rowPoint, rowBacking, frame.normal, allowFoliage, query)
            if (rowAnchor.anchored) {
                point = rowAnchor.point
                backing = rowAnchor.backing
                walk(du, alongU = true)
            } else if (targetY in placement.bounds.minV..placement.bounds.maxV) {
                point = rowPoint
                backing = rowBacking
                walk(du, alongU = true)
            } else {
                val baseAnchor = reanchor(point, backing, frame.normal, allowFoliage, query)
                point = baseAnchor.point
                backing = baseAnchor.backing
                walk(dv, alongU = false)
                walk(du, alongU = true)
            }
        } else {
            val baseAnchor = reanchor(point, backing, frame.normal, allowFoliage, query)
            point = baseAnchor.point
            backing = baseAnchor.backing
            walk(dv, alongU = false)
            walk(du, alongU = true)
        }

        val backCell = query.at(backing)
        val frontCell = query.at(backing + frame.normal)
        val unloaded = backCell == WallCell.UNLOADED || frontCell == WallCell.UNLOADED
        val supported = !unloaded && backCell.supports(allowFoliage) && frontCell.isAirLike()
        return FoldedResolveResult(FoldedGlyphPose(point.advance(frame.normal, surfaceOffset), frame), supported, unloaded)
    }

    private fun reanchor(
        point: WallVec3, backing: WallInt3, normal: WallInt3, allowFoliage: Boolean, query: WallCellQuery,
    ): AnchorState {
        val backCell = query.at(backing)
        val frontCell = query.at(backing + normal)
        if (backCell.supports(allowFoliage) && frontCell.isAirLike()) {
            return AnchorState(point, backing, true)
        }
        if (!backCell.supports(allowFoliage)) {
            if (!backCell.isAirLike()) return AnchorState(point, backing, false)
            for (depth in 1..MAX_REANCHOR_DEPTH) {
                val candBack = backing - normal * depth
                val cell = query.at(candBack)
                if (cell.supports(allowFoliage)) {
                    return AnchorState(point.advance(-normal, depth.toDouble()), candBack, true)
                }
                if (!cell.isAirLike()) break
            }
            return AnchorState(point, backing, false)
        }
        for (depth in 1..MAX_REANCHOR_DEPTH) {
            val candBack = backing + normal * depth
            val candBackCell = query.at(candBack)
            val candFrontCell = query.at(candBack + normal)
            if (candBackCell == WallCell.UNLOADED || candFrontCell == WallCell.UNLOADED) break
            if (candBackCell.supports(allowFoliage) && candFrontCell.isAirLike()) {
                return AnchorState(point.advance(normal, depth.toDouble()), candBack, true)
            }
        }
        return AnchorState(point, backing, false)
    }

    private fun backingAt(placement: WallPlacement, normal: WallInt3, point: WallVec3): WallInt3 {
        fun coord(axis: Int, anchor: Double) = if (axis == 0) floor(anchor).toInt() else placement.planeCoord
        return WallInt3(coord(normal.x, point.x), coord(normal.y, point.y), coord(normal.z, point.z))
    }
}

private fun WallCellQuery.at(pos: WallInt3) = cell(pos.x, pos.y, pos.z)
private fun WallCell.isAirLike() = this == WallCell.OPEN || this == WallCell.WATER
private fun WallCell.supports(foliage: Boolean) = this == WallCell.BACKING || (foliage && this == WallCell.FOLIAGE)

private fun WallInt3.backingCell(cell: Int): WallInt3 {
    // A reversed axis maps [i, i + 1] to [-i - 1, -i].
    fun coord(axis: Int) = when (axis) {
        1 -> cell
        -1 -> -cell - 1
        else -> 0
    }
    return WallInt3(coord(x), coord(y), coord(z))
}

private fun WallInt3.distanceToEdge(point: WallVec3, backing: WallInt3): Double {
    val origin = x * backing.x.toDouble() + y * backing.y.toDouble() + z * backing.z.toDouble()
    val edge = origin + if (x + y + z > 0) 1.0 else 0.0
    val cursor = x * point.x + y * point.y + z * point.z
    return (edge - cursor).coerceAtLeast(0.0)
}

private operator fun WallInt3.plus(other: WallInt3) = WallInt3(x + other.x, y + other.y, z + other.z)
private operator fun WallInt3.minus(other: WallInt3) = this + (-other)
private operator fun WallInt3.times(scale: Int) = WallInt3(x * scale, y * scale, z * scale)
private operator fun WallInt3.unaryMinus() = this * -1
private fun WallVec3.advance(axis: WallInt3, distance: Double) =
    WallVec3(x + axis.x * distance, y + axis.y * distance, z + axis.z * distance)
