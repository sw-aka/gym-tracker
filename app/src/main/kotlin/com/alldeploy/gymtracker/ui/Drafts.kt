package com.alldeploy.gymtracker.ui

import com.alldeploy.gymtracker.core.TimeWords
import com.alldeploy.gymtracker.core.Weights
import java.time.OffsetDateTime

/** Shown when what was typed is not a weight. */
internal const val BAD_WEIGHT = "Enter 0 to 9999 with at most 2 decimals, such as 0.5 or 62.25"

/** What happens to a weight that is still being typed when something else is tapped. */
internal sealed interface DraftStep {
    data class Log(val weight: Double, val at: OffsetDateTime) : DraftStep
    data object Drop : DraftStep
    data object KeepOpen : DraftStep
}

/**
 * Decides about the weight [typed] into a field that opened with [opening]. An unchanged number is
 * dropped: logging it would count a visit just because a line was tapped. A new one is logged at
 * [typedAt], the last keystroke, because the field may have been left open for days.
 */
internal fun settleDraft(opening: String, typed: String, typedAt: OffsetDateTime): DraftStep {
    if (typed.isBlank()) return DraftStep.Drop
    val weight = Weights.parse(typed) ?: return DraftStep.KeepOpen
    return if (weight == Weights.parse(opening)) DraftStep.Drop else DraftStep.Log(weight, typedAt)
}

/** Whether a name still being [typed] over [opening] is saved when another name is tapped. */
internal fun keepsName(opening: String, typed: String): Boolean = typed.isNotBlank() && typed.trim() != opening

/** What the message about a logged weight says: "Squat: 90", with the day when it is not today's. */
internal fun loggedWords(name: String, weight: Double, at: OffsetDateTime, now: OffsetDateTime): String {
    val day = if (at.toLocalDate() == now.toLocalDate()) "" else " on " + TimeWords.day(at, now)
    return "$name: ${Weights.format(weight)}$day"
}

/** The text size of the weights on the list, in sp. */
internal const val WEIGHT_SIZE = 22f

/** The least width, in dp, of the last and of the best weight. Both fit "142.5". */
internal const val LAST_WIDTH = 64f
internal const val BEST_WIDTH = 56f

/** The widths, in dp at normal text size, of the widest weight ("9998.99") and of the field to type it in. */
internal const val WIDEST_WEIGHT = 76f
internal const val TYPING_WIDTH = 82f

/**
 * Whether the names go above the weights, on a page [width] dp wide, because next to the widest
 * weights a name would have room for a few letters only. It does not look at the weights on the
 * list, so the layout never changes while one is typed.
 */
internal fun namesGoAbove(width: Float, textScale: Float): Boolean {
    val margins = 52f
    return minOf(width, 600f) - margins - (TYPING_WIDTH + WIDEST_WEIGHT) * textScale < 64f * textScale
}

/**
 * The text size of the weights in sp: [WEIGHT_SIZE], or less where two of the widest weights would
 * not fit beside each other, on a very narrow page with very large text.
 */
internal fun weightSize(width: Float, textScale: Float): Float {
    val margins = 42f
    val fits = (minOf(width, 600f) - margins) / ((TYPING_WIDTH + WIDEST_WEIGHT) * textScale)
    return WEIGHT_SIZE * fits.coerceAtMost(1f)
}

/** [ids] with [id] moved to place [to]. */
internal fun moved(ids: List<String>, id: String, to: Int): List<String> =
    ids.filter { it != id }.toMutableList().apply { add(to, id) }
