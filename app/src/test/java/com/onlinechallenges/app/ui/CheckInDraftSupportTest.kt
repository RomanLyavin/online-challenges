package com.onlinechallenges.app.ui

import com.onlinechallenges.app.data.Attachment
import com.onlinechallenges.app.data.AttachmentType
import com.onlinechallenges.app.data.ChallengeGoal
import com.onlinechallenges.app.data.CheckIn
import com.onlinechallenges.app.data.GoalResult
import com.onlinechallenges.app.data.ProofType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckInDraftSupportTest {

    private val goals = listOf(
        goal("steps", "Шаги", "шагов"),
        goal("plank", "Планка", "мин")
    )

    @Test
    fun `zero result is shown as empty input instead of zero`() {
        val checkIn = checkIn(
            result("steps", 0.0),
            result("plank", 2.5)
        )

        val values = draftValuesFor(goals, checkIn)

        assertEquals("", values["steps"])
        assertEquals("2.5", values["plank"])
    }

    @Test
    fun `switching to an unmarked date keeps typed values and attachments`() {
        val attachment = photo("proof.jpg")
        val draft = CheckInDraft(
            challengeId = "ch-1",
            date = "2026-12-09",
            values = mapOf("steps" to "10000", "plank" to ""),
            attachments = mapOf("steps" to listOf(attachment)),
            note = "вечерняя прогулка"
        )

        val moved = draft.movedTo("2026-12-08", goals, existing = null)

        assertEquals("2026-12-08", moved.date)
        assertEquals("10000", moved.values["steps"])
        assertEquals("", moved.values["plank"])
        assertEquals(listOf(attachment), moved.attachments["steps"])
        assertEquals("вечерняя прогулка", moved.note)
        assertFalse(moved.existing)
    }

    @Test
    fun `switching to a saved date loads that date and blanks zero results`() {
        val draft = CheckInDraft(
            challengeId = "ch-1",
            date = "2026-12-09",
            values = mapOf("steps" to "10000"),
            note = "черновик"
        )
        val saved = checkIn(
            result("steps", 0.0),
            result("plank", 2.0),
            note = "сохранённый комментарий"
        )

        val moved = draft.movedTo("2026-12-08", goals, existing = saved)

        assertEquals("", moved.values["steps"])
        assertEquals("2", moved.values["plank"])
        assertEquals("сохранённый комментарий", moved.note)
        assertTrue(moved.existing)
    }

    @Test
    fun `draft numbers use a dot and no trailing zeros`() {
        assertEquals("10000", formatDraftNumber(10_000.0))
        assertEquals("2.5", formatDraftNumber(2.50))
        assertEquals("0.25", formatDraftNumber(0.25))
        assertEquals("0.001", formatDraftNumber(0.001))
    }

    private fun goal(id: String, name: String, unit: String) = ChallengeGoal(
        id = id,
        activityId = id,
        name = name,
        unit = unit,
        emoji = "🎯",
        target = 1.0,
        proofType = ProofType.ANY
    )

    private fun checkIn(
        vararg results: GoalResult,
        note: String = ""
    ) = CheckIn(
        id = "ci-1",
        challengeId = "ch-1",
        userCode = "U-1",
        date = "2026-12-08",
        results = results.toList(),
        note = note
    )

    private fun result(goalId: String, actual: Double) = GoalResult(
        goalId = goalId,
        actual = actual,
        attachments = emptyList()
    )

    private fun photo(name: String) = Attachment(
        id = "a-1",
        fileName = name,
        mime = "image/jpeg",
        type = AttachmentType.PHOTO,
        sizeBytes = 1024,
        localPath = "media/U-1/ch-1/$name"
    )
}
