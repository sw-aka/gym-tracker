package com.alldeploy.gymtracker.ui

import com.alldeploy.gymtracker.core.GymLog
import com.alldeploy.gymtracker.core.ListRules
import com.alldeploy.gymtracker.withWeight
import java.time.OffsetDateTime

/** A weight that was confirmed and is being saved. [entryId] is the id its log will have. */
data class PendingLog(val entryId: String, val exerciseId: String, val weight: Double, val at: OffsetDateTime)

/**
 * The [log] as it will be once [pending] is saved, so a confirmed weight never shows its old value
 * while it is written. Each one follows the rules of the save itself, in the order they were
 * confirmed. One that [log] already has is left alone, also when it was changed or deleted since.
 */
internal fun withPending(log: GymLog, pending: List<PendingLog>, gapHours: Int, now: OffsetDateTime): GymLog =
    pending.fold(log) { shown, p ->
        val saved = shown.entries.any { it.id == p.entryId }
        val listed = ListRules.listed(shown).any { it.id == p.exerciseId }
        if (saved || !listed) shown else withWeight(shown, p.exerciseId, p.weight, p.at, gapHours, p.entryId, now) ?: shown
    }
