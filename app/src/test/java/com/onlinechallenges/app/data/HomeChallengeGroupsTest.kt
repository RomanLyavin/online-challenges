package com.onlinechallenges.app.data

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class HomeChallengeGroupsTest {

    private val today = LocalDate.of(2026, 11, 25)

    private fun challenge(
        id: String,
        end: String,
        participants: List<String> = listOf("U-ME"),
        start: String = "2026-11-20"
    ) = Challenge(
        id = id,
        title = id,
        description = "",
        startDate = start,
        endDate = end,
        mode = ChallengeMode.DAILY,
        intervalDays = 1,
        goals = emptyList(),
        creatorCode = "U-ME",
        creatorName = "Я",
        participantCodes = participants,
        createdAt = "",
        updatedAt = ""
    )

    @Test
    fun `groups active finished and available challenges`() {
        val groups = groupHomeChallenges(
            challenges = listOf(
                challenge("active", "2026-11-30"),
                challenge("finished", "2026-11-20", start = "2026-11-01"),
                challenge("popular", "2026-11-29", listOf("U-A", "U-B")),
                challenge("small", "2026-11-28", listOf("U-C")),
                challenge("other-finished", "2026-11-21", listOf("U-A"), "2026-11-01")
            ),
            profileCode = "U-ME",
            today = today
        )

        assertEquals(listOf("active"), groups.active.map { it.id })
        assertEquals(listOf("finished"), groups.finished.map { it.id })
        assertEquals(listOf("popular", "small"), groups.available.map { it.id })
    }

    @Test
    fun `finished challenge accepts check-ins for one extra day`() {
        val endedYesterday = challenge("ended-yesterday", "2026-11-24")
        val endedTwoDaysAgo = challenge("ended-two-days-ago", "2026-11-23")

        assertEquals(ChallengeStatus.FINISHED, ChallengeStatus.of(endedYesterday, today))
        assertEquals(true, endedYesterday.canAddCheckIn(today))
        assertEquals(false, endedTwoDaysAgo.canAddCheckIn(today))
        assertEquals(LocalDate.of(2026, 11, 25), endedYesterday.checkInDeadline())
        assertEquals(false, challenge("not-started", "2026-11-30", start = "2026-11-26").canAddCheckIn(today))
    }

    @Test
    fun `sorts by end date in both directions`() {
        val challenges = listOf(
            challenge("later", "2026-11-30"),
            challenge("sooner", "2026-11-27")
        )

        assertEquals(
            listOf("sooner", "later"),
            groupHomeChallenges(challenges, "U-ME", today, earliestFirst = true).active.map { it.id }
        )
        assertEquals(
            listOf("later", "sooner"),
            groupHomeChallenges(challenges, "U-ME", today, earliestFirst = false).active.map { it.id }
        )
    }

    @Test
    fun `filters favorites and active replacing finished`() {
        val challenges = listOf(
            challenge("favorite-finished", "2026-11-20", start = "2026-11-01"),
            challenge("favorite-active", "2026-11-30"),
            challenge("ordinary-active", "2026-11-28")
        )

        val favorites = filterAndSortChallenges(
            challenges = challenges,
            filter = HomeChallengeFilter.FAVORITES,
            favoriteChallengeIds = setOf("favorite-finished", "favorite-active")
        )
        assertEquals(listOf("favorite-finished", "favorite-active"), favorites.map { it.id })
        assertEquals(HomeChallengeFilter.FAVORITES, parseChallengeFilter("FINISHED"))
        assertEquals(HomeChallengeFilter.FAVORITES, parseChallengeFilter("favorites"))

        val active = filterAndSortChallenges(challenges, HomeChallengeFilter.ACTIVE, today = today)
        assertEquals(listOf("ordinary-active", "favorite-active"), active.map { it.id })
    }

    @Test
    fun `private first and sorting applies inside private public groups with invalid dates last`() {
        val challenges = listOf(
            challenge("public-soon", "2026-11-26"),
            challenge("private-late", "2026-11-30").copy(visibility = ChallengeVisibility.PRIVATE),
            challenge("public-late", "2026-12-01"),
            challenge("private-soon", "2026-11-27").copy(visibility = ChallengeVisibility.PRIVATE),
            challenge("private-invalid", "not-a-date").copy(visibility = ChallengeVisibility.PRIVATE),
            challenge("public-invalid", "not-a-date")
        )

        assertEquals(
            listOf("private-soon", "private-late", "private-invalid", "public-soon", "public-late", "public-invalid"),
            filterAndSortChallenges(challenges, earliestFirst = true).map { it.id }
        )
        assertEquals(
            listOf("private-late", "private-soon", "private-invalid", "public-late", "public-soon", "public-invalid"),
            filterAndSortChallenges(challenges, earliestFirst = false).map { it.id }
        )
    }

    @Test
    fun `without profile there are no personal or available challenges`() {
        val groups = groupHomeChallenges(listOf(challenge("active", "2026-11-30")), null, today)

        assertEquals(emptyList<String>(), groups.active.map { it.id })
        assertEquals(emptyList<String>(), groups.finished.map { it.id })
        assertEquals(emptyList<String>(), groups.available.map { it.id })
    }
}
