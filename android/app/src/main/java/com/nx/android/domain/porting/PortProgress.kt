package com.nx.android.domain.porting

/**
 * The build's own completion: finished stages plus the current stage's own fraction. The porter's frac describes
 * only the **current stage** (most stages have no count and stay at 0), so using it directly as overall progress
 * would sit at 0% for a long time — and those stages are exactly the longest ones. Advance one notch when a stage
 * ends, so the bar and the card's percentage follow the build.
 */
object PortProgress {

    fun overall(stage: Int, stages: Int, stageFrac: Float): Float {
        if (stages <= 0) return 0f
        val finished = (stage - 1).coerceIn(0, stages)
        return ((finished + stageFrac.coerceIn(0f, 1f)) / stages).coerceIn(0f, 1f)
    }
}