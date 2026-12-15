package com.onlinechallenges.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class HealthConnectImportTest {

    private val today = LocalDate.of(2026, 12, 15)
    private val stepsGoal = ChallengeGoal(
        id = "ch-1-steps",
        activityId = HEALTH_STEPS_ACTIVITY_ID,
        name = "Шаги",
        unit = "шагов",
        emoji = "👟",
        target = 5000.0,
        proofType = ProofType.PHOTO
    )
    private val sleepGoal = ChallengeGoal(
        id = "ch-1-sleep",
        activityId = HEALTH_SLEEP_ACTIVITY_ID,
        name = "Сон",
        unit = "ч",
        emoji = "😴",
        target = 7.0,
        proofType = ProofType.PHOTO
    )
    private val challenge = Challenge(
        id = "ch-1",
        title = "Тест",
        description = "",
        startDate = "2026-12-10",
        endDate = "2026-12-20",
        mode = ChallengeMode.DAILY,
        intervalDays = 1,
        goals = listOf(stepsGoal, sleepGoal),
        creatorCode = "U-1",
        creatorName = "Тест",
        participantCodes = listOf("U-1"),
        createdAt = "2026-12-01T00:00:00Z",
        updatedAt = "2026-12-01T00:00:00Z"
    )

    private fun emptyData() = AppData(challenges = listOf(challenge))

    private fun checkIn(date: String, results: List<GoalResult>) = CheckIn(
        id = "ci-$date",
        challengeId = "ch-1",
        userCode = "U-1",
        date = date,
        results = results,
        createdAt = "2026-12-01T00:00:00Z",
        updatedAt = "2026-12-01T00:00:00Z"
    )

    @Test
    fun `health connect fills empty day and marks trusted`() {
        val date = LocalDate.of(2026, 12, 15)
        val result = HealthConnectImporter.apply(
            emptyData(),
            "U-1",
            mapOf(date to HealthConnectDay(steps = 6500.0, sleepHours = 7.5)),
            today
        )
        assertTrue(result.changed)
        val saved = result.data.checkIns.single()
        val steps = saved.resultFor(stepsGoal.id)!!
        assertEquals(6500.0, steps.actual, 0.001)
        assertEquals(TrustedSources.HEALTH_CONNECT, steps.trustedSource)
        val sleep = saved.resultFor(sleepGoal.id)!!
        assertEquals(7.5, sleep.actual, 0.001)
        assertEquals(TrustedSources.HEALTH_CONNECT, sleep.trustedSource)
    }

    @Test
    fun `manual steps within 500 tolerance wins over smaller health connect value`() {
        val date = "2026-12-15"
        val data = emptyData().copy(
            checkIns = listOf(checkIn(date, listOf(GoalResult(stepsGoal.id, 5000.0))))
        )
        val result = HealthConnectImporter.apply(
            data,
            "U-1",
            mapOf(LocalDate.parse(date) to HealthConnectDay(steps = 5400.0)),
            today
        )
        val steps = result.data.checkIns.first().resultFor(stepsGoal.id)!!
        assertEquals(5000.0, steps.actual, 0.001)
        assertEquals(TrustedSources.MANUAL, steps.trustedSource)
    }

    @Test
    fun `manual steps replaced when health connect exceeds by more than 500`() {
        val date = "2026-12-15"
        val data = emptyData().copy(
            checkIns = listOf(checkIn(date, listOf(GoalResult(stepsGoal.id, 5000.0))))
        )
        val result = HealthConnectImporter.apply(
            data,
            "U-1",
            mapOf(LocalDate.parse(date) to HealthConnectDay(steps = 5600.0)),
            today
        )
        val steps = result.data.checkIns.first().resultFor(stepsGoal.id)!!
        assertEquals(5600.0, steps.actual, 0.001)
        assertEquals(TrustedSources.HEALTH_CONNECT, steps.trustedSource)
    }

    @Test
    fun `manual sleep within 1 hour tolerance wins over health connect`() {
        val date = "2026-12-15"
        val data = emptyData().copy(
            checkIns = listOf(checkIn(date, listOf(GoalResult(sleepGoal.id, 6.5))))
        )
        val result = HealthConnectImporter.apply(
            data,
            "U-1",
            mapOf(LocalDate.parse(date) to HealthConnectDay(sleepHours = 6.0)),
            today
        )
        val sleep = result.data.checkIns.first().resultFor(sleepGoal.id)!!
        assertEquals(6.5, sleep.actual, 0.001)
        assertEquals(TrustedSources.MANUAL, sleep.trustedSource)
    }

    @Test
    fun `manual sleep replaced when health connect exceeds by more than 1 hour`() {
        val date = "2026-12-15"
        val data = emptyData().copy(
            checkIns = listOf(checkIn(date, listOf(GoalResult(sleepGoal.id, 6.5))))
        )
        val result = HealthConnectImporter.apply(
            data,
            "U-1",
            mapOf(LocalDate.parse(date) to HealthConnectDay(sleepHours = 8.0)),
            today
        )
        val sleep = result.data.checkIns.first().resultFor(sleepGoal.id)!!
        assertEquals(8.0, sleep.actual, 0.001)
        assertEquals(TrustedSources.HEALTH_CONNECT, sleep.trustedSource)
    }

    @Test
    fun `previous health connect value updates even when new value is lower`() {
        val date = "2026-12-15"
        val data = emptyData().copy(
            checkIns = listOf(
                checkIn(
                    date,
                    listOf(GoalResult(stepsGoal.id, 6000.0, trustedSource = TrustedSources.HEALTH_CONNECT))
                )
            )
        )
        val result = HealthConnectImporter.apply(
            data,
            "U-1",
            mapOf(LocalDate.parse(date) to HealthConnectDay(steps = 5200.0)),
            today
        )
        val steps = result.data.checkIns.first().resultFor(stepsGoal.id)!!
        assertEquals(5200.0, steps.actual, 0.001)
        assertEquals(TrustedSources.HEALTH_CONNECT, steps.trustedSource)
    }

    @Test
    fun `does not touch dates outside 30 day window or other participants`() {
        val oldDate = today.minusDays(40)
        val data = AppData(
            challenges = listOf(
                challenge.copy(
                    startDate = oldDate.minusDays(1).toString(),
                    endDate = oldDate.plusDays(1).toString()
                )
            )
        )
        val result = HealthConnectImporter.apply(
            data,
            "U-1",
            mapOf(oldDate to HealthConnectDay(steps = 10000.0, sleepHours = 8.0)),
            today
        )
        assertFalse(result.changed)
        assertTrue(result.data.checkIns.isEmpty())

        val foreign = HealthConnectImporter.apply(
            emptyData(),
            "U-OTHER",
            mapOf(today to HealthConnectDay(steps = 10000.0)),
            today
        )
        assertFalse(foreign.changed)
    }

    @Test
    fun `trusted check-in is counted as completed without photo`() {
        val date = today.toString()
        val data = emptyData().copy(
            checkIns = listOf(
                checkIn(
                    date,
                    listOf(
                        GoalResult(stepsGoal.id, 7000.0, trustedSource = TrustedSources.HEALTH_CONNECT),
                        GoalResult(sleepGoal.id, 6.0)
                    )
                )
            )
        )
        val scores = ChallengeEngine.scoreChallenge(challenge, data.checkIns, emptyList(), today, confirmations = emptyList())
        val participant = scores.single()
        assertEquals(1, participant.points)
        val todayPeriod = participant.periods.first { it.startDate == today }
        assertEquals(1, todayPeriod.points)
        assertTrue(todayPeriod.goalScores.first { it.goal.id == stepsGoal.id }.hasTrustedSource)
        assertFalse(todayPeriod.goalScores.first { it.goal.id == sleepGoal.id }.completed)
        assertNull(data.checkIns.first().resultFor(sleepGoal.id)!!.trustedSource)
    }
}
