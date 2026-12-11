package com.onlinechallenges.app.data

import java.time.LocalDate

enum class HomeChallengeFilter { ALL, ACTIVE, FAVORITES }

data class HomeChallengeGroups(
    val active: List<Challenge>,
    val finished: List<Challenge>,
    val available: List<Challenge>
)

fun parseChallengeFilter(
    value: String?,
    fallback: HomeChallengeFilter = HomeChallengeFilter.ALL
): HomeChallengeFilter = when (value?.trim()?.uppercase()) {
    "ALL" -> HomeChallengeFilter.ALL
    "ACTIVE" -> HomeChallengeFilter.ACTIVE
    "FAVORITES", "FAVORITE", "FINISHED" -> HomeChallengeFilter.FAVORITES
    "ИЗБРАННЫЕ", "ЗАВЕРШЕНЫ", "ЗАВЕРШЁННЫЕ" -> HomeChallengeFilter.FAVORITES
    else -> fallback
}

/** Отбор + сортировка главного списка: приватные сначала, внутри групп по endDate. */
fun filterAndSortChallenges(
    challenges: List<Challenge>,
    filter: HomeChallengeFilter = HomeChallengeFilter.ALL,
    earliestFirst: Boolean = true,
    favoriteChallengeIds: Set<String> = emptySet(),
    today: LocalDate = LocalDate.now()
): List<Challenge> {
    val direction = if (earliestFirst) 1 else -1
    val filtered = challenges.withIndex().filter { (_, challenge) ->
        when (filter) {
            HomeChallengeFilter.ALL -> true
            HomeChallengeFilter.ACTIVE -> challenge.status(today) == ChallengeStatus.ACTIVE
            HomeChallengeFilter.FAVORITES -> challenge.id in favoriteChallengeIds
        }
    }

    return filtered.sortedWith(Comparator { a, b ->
        val leftChallenge = a.value
        val rightChallenge = b.value

        // Приватные челленджи всегда идут первыми, сортировка применяется внутри групп.
        if (leftChallenge.isPrivate != rightChallenge.isPrivate) {
            return@Comparator if (leftChallenge.isPrivate) -1 else 1
        }

        val leftDate = parseDateOrNull(leftChallenge.endDate.take(10))
        val rightDate = parseDateOrNull(rightChallenge.endDate.take(10))
        if (leftDate == null && rightDate == null) return@Comparator a.index.compareTo(b.index)
        if (leftDate == null) return@Comparator 1
        if (rightDate == null) return@Comparator -1
        if (leftDate == rightDate) return@Comparator a.index.compareTo(b.index)

        val result = if (leftDate.isBefore(rightDate)) -1 else 1
        result * direction
    }).map { it.value }
}

/** Разделяет челленджи для главного экрана и сортирует их по дате окончания. */
fun groupHomeChallenges(
    challenges: List<Challenge>,
    profileCode: String?,
    today: LocalDate = LocalDate.now(),
    earliestFirst: Boolean = true
): HomeChallengeGroups {
    val endDateOrder = if (earliestFirst) {
        compareBy<Challenge> { it.end }
    } else {
        compareByDescending<Challenge> { it.end }
    }
    val mine = challenges
        .filter { challenge -> profileCode != null && challenge.participantCodes.contains(profileCode) }
        .sortedWith(
            compareBy<Challenge> { it.status(today) == ChallengeStatus.FINISHED }.then(endDateOrder)
        )
    return HomeChallengeGroups(
        active = mine.filter { it.status(today) == ChallengeStatus.ACTIVE },
        finished = mine.filter { it.status(today) == ChallengeStatus.FINISHED },
        available = challenges
            .filter { challenge ->
                profileCode != null && !challenge.participantCodes.contains(profileCode) &&
                    challenge.status(today) != ChallengeStatus.FINISHED
            }
            .sortedByDescending { it.participantCodes.size }
    )
}
