package com.onlinechallenges.app.ui

import com.onlinechallenges.app.data.Attachment
import com.onlinechallenges.app.data.AttachmentType
import com.onlinechallenges.app.data.Challenge
import com.onlinechallenges.app.data.ChallengeGoal
import com.onlinechallenges.app.data.ChallengeMode
import com.onlinechallenges.app.data.CheckIn
import com.onlinechallenges.app.data.DEFAULT_CHART_COLOR
import com.onlinechallenges.app.data.GoalResult
import com.onlinechallenges.app.data.Profile
import com.onlinechallenges.app.data.ProofType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ParticipantPointsChartTest {
    private val today = LocalDate.of(2026, 12, 10)

    @Test
    fun `builds per-day points for each participant`() {
        val challenge = challenge(listOf("U-1", "U-2"))
        val checkIns = listOf(
            checkIn("U-1", "2026-12-01", completed = true),
            checkIn("U-2", "2026-12-01", completed = true),
            checkIn("U-1", "2026-12-02", completed = true),
            checkIn("U-1", "2026-12-02", completed = true, id = "U-1-extra")
        )

        val chart = participantPointsByDay(
            challenge = challenge,
            checkIns = checkIns,
            profiles = listOf(profile("U-1", "Аня", "#123abc"), profile("U-2", "Борис")),
            chartColors = mapOf("U-1" to "#123abc", "U-2" to "red"),
            today = today
        )

        assertEquals(listOf("2026-12-01", "2026-12-02"), chart.dates)
        assertEquals(listOf(1, 2), chart.series.first { it.code == "U-1" }.points)
        assertEquals(listOf(1, 0), chart.series.first { it.code == "U-2" }.points)
        assertEquals("#123abc", chart.series.first { it.code == "U-1" }.color)
        assertEquals(CHART_COLORS[1], chart.series.first { it.code == "U-2" }.color)
        assertEquals(2, chart.maxPoints)
    }

    @Test
    fun `selects at most five participants with stable ordering for equal dates`() {
        val codes = (1..7).map { "U-$it" }
        val checkIns = codes.mapIndexed { index, code ->
            checkIn(code, "2026-12-01", completed = true, id = "ci-$index")
        }
        val chart = participantPointsByDay(challenge(codes), checkIns, today = today, maxParticipants = 99)

        assertEquals(MAX_PARTICIPANTS, chart.series.size)
        assertTrue(codes.containsAll(chart.series.map { it.code }))
        assertEquals(chart.series.map { it.code }.distinct(), chart.series.map { it.code })
    }

    @Test
    fun `handles empty malformed invalid calendar dates equal keys and wrong challenge safely`() {
        val challenge = challenge(listOf("U-1"))
        val original = checkIn("U-1", "2026-12-01", completed = true)
        val malformed = listOf(
            original,
            original.copy(id = "equal", results = original.results, updatedAt = original.updatedAt + "x"),
            original.copy(id = "empty-date", date = ""),
            original.copy(id = "invalid-date", date = "2026-99-99"),
            original.copy(id = "malformed-date", date = "not-a-date"),
            original.copy(id = "wrong-challenge", challengeId = "other"),
            original.copy(id = "wrong-user", userCode = "U-other"),
            original.copy(id = "no-proof", results = listOf(GoalResult(goalId = "steps", actual = 1.0))),
            original.copy(id = "wrong-goal", results = listOf(completedResult("missing")))
        )

        assertEquals(emptyList<String>(), participantPointsByDay(challenge, emptyList(), today = today).dates)
        val chart = participantPointsByDay(challenge, malformed, today = today)
        assertTrue(chart.dates.contains("2026-12-01"))
        assertFalse(chart.dates.contains(""))
        assertFalse(chart.dates.contains("2026-99-99"))
        assertFalse(chart.dates.contains("not-a-date"))
    }

    @Test
    fun `only completed goals with proof or peer confirmation count and invalid dates in output are avoided`() {
        val challenge = challenge(listOf("U-1"))
        val noProof = checkIn("U-1", "2026-12-01", completed = false, id = "no-proof")
        val noProofButActual = checkIn("U-1", "2026-12-02", completed = false, id = "actual-no-proof")
            .copy(results = listOf(GoalResult(goalId = "steps", actual = 1.0)))

        val empty = participantPointsByDay(challenge, listOf(noProofButActual), today = today)
        assertEquals(0, empty.series.single().points.single())
        assertEquals(listOf("2026-12-02"), empty.dates)

        val proof = checkIn("U-1", "2026-12-03", completed = true, id = "proof")
        assertEquals(listOf(1), participantPointsByDay(challenge, listOf(proof), today = today).series.single().points)
        assertEquals(0, participantPointsByDay(challenge, listOf(noProof), today = today).maxPoints)
    }

    @Test
    fun `chart color validation normalization and profile sync round trip`() {
        assertTrue(isValidChartColor("#123ABC"))
        assertTrue(isValidChartColor(" #123abc "))
        assertFalse(isValidChartColor("123abc"))
        assertFalse(isValidChartColor("#12345"))
        assertFalse(isValidChartColor("#1234567"))
        assertFalse(isValidChartColor("red"))
        assertFalse(isValidChartColor("#12x456"))
        assertFalse(isValidChartColor(null))
        assertEquals("#123abc", normalizeChartColor(" #123ABC "))
        assertEquals(DEFAULT_CHART_COLOR, normalizeChartColor("not-a-color"))
        assertEquals(DEFAULT_CHART_COLOR, normalizeChartColor(null))
        assertEquals(DEFAULT_CHART_COLOR, profile("U-1").chartColor)

        val original = profile("U-1").copy(chartColor = "#123abc")
        val json = original.toJson()
        val syncJson = original.toSyncJson()
        assertEquals("#123abc", json.getString("chartColor"))
        assertEquals("#123abc", syncJson.getString("chartColor"))
        assertEquals("#123abc", Profile.fromJson(json).chartColor)
    }

    @Test
    fun `spreads equal chart points so each line stays visible`() {
        val spread = spreadCollidingChartYs(
            baseYs = listOf(100f, 100f, 100f),
            minGap = 8f,
            minY = 12f,
            maxY = 152f
        )

        assertEquals(listOf(92f, 100f, 108f), spread)
        assertEquals(3, spread.distinct().size)
    }

    @Test
    fun `does not move only a single chart point or points with a real gap`() {
        assertEquals(listOf(40f), spreadCollidingChartYs(listOf(40f), 8f, 0f, 180f))
        assertEquals(
            listOf(40f, 80f, 140f),
            spreadCollidingChartYs(listOf(40f, 80f, 140f), 8f, 0f, 180f)
        )
    }

    @Test
    fun `keeps a spread group inside the plot bounds at both edges`() {
        val nearZero = spreadCollidingChartYs(
            baseYs = List(5) { 152f },
            minGap = 8f,
            minY = 12f,
            maxY = 152f
        )
        val nearTop = spreadCollidingChartYs(
            baseYs = List(5) { 12f },
            minGap = 8f,
            minY = 12f,
            maxY = 152f
        )

        assertTrue(nearZero.all { it in 12f..152f })
        assertTrue(nearTop.all { it in 12f..152f })
        assertEquals(5, nearZero.distinct().size)
        assertEquals(5, nearTop.distinct().size)
    }

    private fun challenge(participants: List<String>) = Challenge(
        id = "ch-1",
        title = "Тест",
        description = "",
        startDate = "2026-12-01",
        endDate = "2026-12-31",
        mode = ChallengeMode.DAILY,
        intervalDays = 1,
        goals = listOf(ChallengeGoal(id = "steps", activityId = "steps", name = "Шаги", unit = "", emoji = "", target = 1.0, proofType = ProofType.ANY)),
        creatorCode = "U-1",
        creatorName = "Организатор",
        participantCodes = participants,
        createdAt = "",
        updatedAt = ""
    )

    private fun checkIn(code: String, date: String, completed: Boolean, id: String = "$code-$date") = CheckIn(
        id = id,
        challengeId = "ch-1",
        userCode = code,
        date = date,
        results = listOf(if (completed) completedResult("steps") else GoalResult(goalId = "steps", actual = 0.0)),
        note = "",
        createdAt = "",
        updatedAt = ""
    )

    private fun completedResult(goalId: String) = GoalResult(
        goalId = goalId,
        actual = 1.0,
        attachments = listOf(Attachment(id = "p-$goalId", fileName = "p.jpg", mime = "image/jpeg", type = AttachmentType.PHOTO, sizeBytes = 1, localPath = "p"))
    )

    private fun profile(code: String, name: String = code, chartColor: String = DEFAULT_CHART_COLOR) = Profile(
        code = code,
        name = name,
        birthDate = "2000-01-01",
        chartColor = chartColor
    )
}
