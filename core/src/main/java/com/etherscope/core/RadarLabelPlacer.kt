package com.etherscope.core

/**
 * Axis-Aligned Bounding Box (AABB) collision-avoidance layout engine for radar callout labels.
 * - Evaluates 4 candidate anchor slots around each target marker (`RIGHT`, `TOP`, `LEFT`, `BOTTOM`)
 * - Rejects any slot overlapping an already placed higher-priority label or viewport edges
 * - Hides the label completely if all 4 slots collide
 * - Applies `-0.6 m` priority hysteresis bonus to targets labeled on the previous frame
 *   so neighboring routers never flicker labels back and forth
 */
object RadarLabelPlacer {

    enum class AnchorSlot {
        RIGHT,
        TOP,
        LEFT,
        BOTTOM
    }

    data class Aabb(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float
    ) {
        fun intersects(other: Aabb, marginPx: Float = 3f): Boolean {
            return (this.left - marginPx) < other.right &&
                (this.right + marginPx) > other.left &&
                (this.top - marginPx) < other.bottom &&
                (this.bottom + marginPx) > other.top
        }

        fun fitsInside(width: Float, height: Float, edgePadPx: Float = 4f): Boolean {
            return left >= edgePadPx &&
                top >= edgePadPx &&
                right <= width - edgePadPx &&
                bottom <= height - edgePadPx
        }
    }

    data class LabelCandidate(
        val id: String,
        val markerX: Float,
        val markerY: Float,
        val markerRadiusPx: Float = 7f,
        val textWidthPx: Float,
        val textHeightPx: Float,
        val distanceM: Float,
        val isLocked: Boolean = false,
        val isSelected: Boolean = false,
        val wasLabeledPrevFrame: Boolean = false
    ) {
        val priorityScoreM: Float
            get() = when {
                isLocked -> -10_000f
                isSelected -> -5_000f
                wasLabeledPrevFrame -> distanceM - HYSTERESIS_BONUS_M
                else -> distanceM
            }
    }

    data class PlacedLabel(
        val id: String,
        val slot: AnchorSlot,
        val bounds: Aabb,
        val drawX: Float,
        val baselineY: Float
    )

    const val HYSTERESIS_BONUS_M = 0.6f
    private const val MARKER_GAP_PX = 6f
    private val SlotsArray = AnchorSlot.entries.toTypedArray()
    private val CandidateComparator = Comparator<LabelCandidate> { a, b ->
        val c = a.priorityScoreM.compareTo(b.priorityScoreM)
        if (c != 0) c else a.id.compareTo(b.id)
    }

    fun placeLabels(
        candidates: List<LabelCandidate>,
        viewportWidth: Float,
        viewportHeight: Float,
        maxLabels: Int = 10
    ): List<PlacedLabel> {
        if (candidates.isEmpty() || viewportWidth <= 0f || viewportHeight <= 0f) {
            return emptyList()
        }
        val out = ArrayList<PlacedLabel>(minOf(candidates.size, maxLabels))
        val scratch = ArrayList<LabelCandidate>(candidates.size)
        placeLabelsInto(
            candidates = candidates,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            maxLabels = maxLabels,
            outPlaced = out,
            scratchSorted = scratch
        )
        return out
    }

    /**
     * Zero-allocation in-frame AABB placement reusing caller-owned [outPlaced] and [scratchSorted] buffers.
     */
    fun placeLabelsInto(
        candidates: List<LabelCandidate>,
        viewportWidth: Float,
        viewportHeight: Float,
        maxLabels: Int,
        outPlaced: MutableList<PlacedLabel>,
        scratchSorted: MutableList<LabelCandidate>
    ) {
        outPlaced.clear()
        if (candidates.isEmpty() || viewportWidth <= 0f || viewportHeight <= 0f || maxLabels <= 0) {
            return
        }

        scratchSorted.clear()
        scratchSorted.addAll(candidates)
        if (scratchSorted.size > 1) {
            scratchSorted.sortWith(CandidateComparator)
        }

        for (i in 0 until scratchSorted.size) {
            if (outPlaced.size >= maxLabels) break
            val cand = scratchSorted[i]
            if (cand.textWidthPx <= 0f || cand.textHeightPx <= 0f) continue

            for (sIdx in SlotsArray.indices) {
                val slot = SlotsArray[sIdx]
                val box = computeSlotBounds(cand, slot)
                if (!box.fitsInside(viewportWidth, viewportHeight)) continue

                var collides = false
                for (pIdx in 0 until outPlaced.size) {
                    if (box.intersects(outPlaced[pIdx].bounds)) {
                        collides = true
                        break
                    }
                }
                if (!collides) {
                    outPlaced.add(
                        PlacedLabel(
                            id = cand.id,
                            slot = slot,
                            bounds = box,
                            drawX = box.left,
                            baselineY = box.bottom - cand.textHeightPx * 0.18f
                        )
                    )
                    break
                }
            }
        }
    }

    fun computeSlotBounds(cand: LabelCandidate, slot: AnchorSlot): Aabb {
        val gap = cand.markerRadiusPx + MARKER_GAP_PX
        val w = cand.textWidthPx
        val h = cand.textHeightPx
        val verticalGap = kotlin.math.max(gap, h * 0.5f + 4f)
        val cx = cand.markerX
        val cy = cand.markerY

        return when (slot) {
            AnchorSlot.RIGHT -> Aabb(
                left = cx + gap,
                top = cy - h * 0.5f,
                right = cx + gap + w,
                bottom = cy + h * 0.5f
            )
            AnchorSlot.TOP -> Aabb(
                left = cx - w * 0.5f,
                top = cy - verticalGap - h,
                right = cx + w * 0.5f,
                bottom = cy - verticalGap
            )
            AnchorSlot.LEFT -> Aabb(
                left = cx - gap - w,
                top = cy - h * 0.5f,
                right = cx - gap,
                bottom = cy + h * 0.5f
            )
            AnchorSlot.BOTTOM -> Aabb(
                left = cx - w * 0.5f,
                top = cy + verticalGap,
                right = cx + w * 0.5f,
                bottom = cy + verticalGap + h
            )
        }
    }
}
