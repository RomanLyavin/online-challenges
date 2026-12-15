package com.onlinechallenges.app.data

import java.time.LocalDate
import java.util.UUID

const val HEALTH_STEPS_ACTIVITY_ID = "steps"
const val HEALTH_SLEEP_ACTIVITY_ID = "sleep"
const val HEALTH_STEPS_TOLERANCE = 500.0
const val HEALTH_SLEEP_TOLERANCE_HOURS = 1.0
const val HEALTH_IMPORT_WINDOW_DAYS = 30

data class HealthConnectDay(
    val steps: Double? = null,
    val sleepHours: Double? = null
)

data class HealthImportResult(
    val data: AppData,
    val changed: Boolean,
    val updatedCheckIns: Int,
    val daysWithData: Int
)

/**
 * Применяет данные Health Connect к отметкам пользователя.
 *
 * Жёсткая привязка: только предустановленные активности steps и sleep.
 * Если значения ещё нет — берём Health Connect. Если значение уже получено из
 * Health Connect — обновляем на актуальное. Если значение введено вручную, то
 * Health Connect заменяет его только когда превышает ручное больше чем на
 * погрешность (500 шагов / 1 час сна); иначе ручное значение остаётся, но
 * помечается доверенным (manual) и баллы за него начисляются без фото.
 */
object HealthConnectImporter {

    fun apply(
        data: AppData,
        profileCode: String,
        daily: Map<LocalDate, HealthConnectDay>,
        today: LocalDate,
        windowDays: Int = HEALTH_IMPORT_WINDOW_DAYS
    ): HealthImportResult {
        if (profileCode.isBlank()) {
            return HealthImportResult(data, changed = false, updatedCheckIns = 0, daysWithData = countDaysWithData(daily))
        }
        val windowStart = today.minusDays((windowDays - 1).coerceAtLeast(1).toLong())
        fun inWindow(date: LocalDate) = !date.isBefore(windowStart) && !date.isAfter(today)

        val existingByKey = data.checkIns
            .filter { !it.isDemo && it.userCode == profileCode }
            .associateBy { "${it.challengeId}|${it.date}" }
        val updated = LinkedHashMap<String, CheckIn>()
        val added = ArrayList<CheckIn>()
        val now = isoNow()
        val revokedGoalKeys = mutableSetOf<String>() // challengeId|date|goalId

        for (challenge in data.challenges) {
            if (challenge.isDemo) continue
            if (!challenge.participantCodes.contains(profileCode)) continue
            val healthGoals = challenge.goals.filter {
                it.activityId == HEALTH_STEPS_ACTIVITY_ID || it.activityId == HEALTH_SLEEP_ACTIVITY_ID
            }
            if (healthGoals.isEmpty()) continue
            val rangeStart = maxOf(challenge.start, windowStart)
            val rangeEnd = minOf(challenge.end, today)
            if (rangeStart.isAfter(rangeEnd)) continue

            var date = rangeStart
            while (!date.isAfter(rangeEnd)) {
                val key = "${challenge.id}|$date"
                val existing = existingByKey[key]
                val day = daily[date]
                val hasHealthData = day != null && ((day.steps ?: 0.0) > 0.0 || (day.sleepHours ?: 0.0) > 0.0)
                if (existing == null && !hasHealthData) {
                    date = date.plusDays(1)
                    continue
                }

                val results = existing?.results.orEmpty().toMutableList()
                var resultsChanged = false
                var checkInChanged = false
                for (goal in healthGoals) {
                    val index = results.indexOfFirst { it.goalId == goal.id }
                    val before = if (index >= 0) results[index] else null
                    val beforeActual = before?.actual ?: 0.0
                    val beforeSource = before?.trustedSource

                    val hcValue: Double? = when (goal.activityId) {
                        HEALTH_STEPS_ACTIVITY_ID -> day?.steps?.takeIf { it > 0.0 }
                        HEALTH_SLEEP_ACTIVITY_ID -> day?.sleepHours?.takeIf { it > 0.0 }
                        else -> null
                    }

                    var newActual = beforeActual
                    var newSource = beforeSource
                    var hasResult = before != null
                    when {
                        before == null || beforeActual <= 0.0 -> {
                            if (hcValue != null) {
                                newActual = hcValue
                                newSource = TrustedSources.HEALTH_CONNECT
                                hasResult = true
                            }
                        }
                        beforeSource == TrustedSources.HEALTH_CONNECT -> {
                            if (hcValue != null) {
                                newActual = hcValue
                                newSource = TrustedSources.HEALTH_CONNECT
                            }
                        }
                        else -> {
                            val tolerance = if (goal.activityId == HEALTH_STEPS_ACTIVITY_ID) {
                                HEALTH_STEPS_TOLERANCE
                            } else {
                                HEALTH_SLEEP_TOLERANCE_HOURS
                            }
                            if (hcValue != null && hcValue > beforeActual + tolerance) {
                                newActual = hcValue
                                newSource = TrustedSources.HEALTH_CONNECT
                            } else {
                                newActual = beforeActual
                                newSource = TrustedSources.MANUAL
                            }
                        }
                    }

                    if (!hasResult || newActual <= 0.0) continue
                    val actualChanged = before == null || kotlin.math.abs(newActual - beforeActual) >= 0.0001
                    val sourceChanged = before?.trustedSource != newSource
                    val updatedResult = if (before == null) {
                        GoalResult(
                            goalId = goal.id,
                            actual = newActual,
                            attachments = emptyList(),
                            trustedSource = newSource
                        )
                    } else {
                        before.copy(actual = newActual, trustedSource = newSource)
                    }
                    if (actualChanged || sourceChanged) {
                        if (index >= 0) results[index] = updatedResult else results.add(updatedResult)
                        resultsChanged = true
                        checkInChanged = true
                        if (actualChanged) revokedGoalKeys += "${challenge.id}|$date|${goal.id}"
                    }
                }

                if (checkInChanged) {
                    val newResults = results.toList()
                    val newCheckIn = if (existing != null) {
                        existing.copy(results = newResults, updatedAt = now)
                    } else {
                        CheckIn(
                            id = UUID.randomUUID().toString(),
                            challengeId = challenge.id,
                            userCode = profileCode,
                            date = date.toString(),
                            results = newResults,
                            note = "",
                            deletedAttachmentIds = emptyList(),
                            createdAt = now,
                            updatedAt = now
                        )
                    }
                    if (existing != null) updated[key] = newCheckIn else added += newCheckIn
                }
                date = date.plusDays(1)
            }
        }

        if (updated.isEmpty() && added.isEmpty()) {
            return HealthImportResult(data, changed = false, updatedCheckIns = 0, daysWithData = countDaysWithData(daily))
        }

        val nowConfirm = isoNow()
        val confirmations = if (revokedGoalKeys.isEmpty()) data.confirmations else data.confirmations.map { confirmation ->
            val goalKey = "${confirmation.challengeId}|${confirmation.date}|${confirmation.goalId}"
            if (!confirmation.revoked &&
                confirmation.checkInUserCode == profileCode &&
                goalKey in revokedGoalKeys
            ) {
                confirmation.copy(revoked = true, updatedAt = nowConfirm)
            } else {
                confirmation
            }
        }
        val finalCheckIns = data.checkIns.map { checkIn ->
            if (!checkIn.isDemo && checkIn.userCode == profileCode) {
                updated["${checkIn.challengeId}|${checkIn.date}"] ?: checkIn
            } else {
                checkIn
            }
        } + added
        return HealthImportResult(
            data = data.copy(checkIns = finalCheckIns, confirmations = confirmations),
            changed = true,
            updatedCheckIns = updated.size + added.size,
            daysWithData = countDaysWithData(daily)
        )
    }

    private fun countDaysWithData(daily: Map<LocalDate, HealthConnectDay>): Int =
        daily.values.count { (it.steps ?: 0.0) > 0.0 || (it.sleepHours ?: 0.0) > 0.0 }
}
