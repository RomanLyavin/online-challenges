export const CHALLENGE_FILTERS = [
  { id: 'all', label: 'Все' },
  { id: 'active', label: 'Идут сейчас' },
  { id: 'favorites', label: 'Избранные' }
]

export const CHALLENGE_SORT_DIRECTIONS = [
  { id: 'ascending', label: '↑ По возрастанию' },
  { id: 'descending', label: '↓ По убыванию' }
]

export function challengeFilterOrNull(value) {
  const normalized = String(value || '').trim().toLowerCase()
  if (normalized === 'all' || normalized === 'все') return 'all'
  if (normalized === 'active' || normalized === 'идут сейчас') return 'active'
  if (
    normalized === 'favorites' ||
    normalized === 'favorite' ||
    normalized === 'finished' ||
    normalized === 'завершены' ||
    normalized === 'завершённые' ||
    normalized === 'избранные'
  ) return 'favorites'
  return null
}

export function normalizeChallengeFilter(value, fallback = 'all') {
  return challengeFilterOrNull(value) || fallback
}

function endDateSortKey(value) {
  const match = String(value || '').slice(0, 10)
  if (!/^\d{4}-\d{2}-\d{2}$/.test(match)) return ''
  const timestamp = Date.parse(`${match}T00:00:00`)
  return Number.isFinite(timestamp) ? match : ''
}

function isPrivateChallenge(challenge) {
  return challenge?.isPrivate === true || challenge?.visibility === 'PRIVATE'
}

export function filterAndSortChallenges(challenges = [], filter = 'all', sortDirection = 'ascending', favoriteChallengeIds = []) {
  const source = Array.isArray(challenges) ? challenges : []
  const selectedFilter = normalizeChallengeFilter(filter, 'all')
  const favorites = new Set(Array.isArray(favoriteChallengeIds) ? favoriteChallengeIds : [...(favoriteChallengeIds || [])])
  const filtered = source.filter((challenge) => {
    if (!challenge) return false
    if (selectedFilter === 'active') return challenge.status === 'ACTIVE'
    if (selectedFilter === 'favorites') return favorites.has(challenge.id)
    return true
  })

  const direction = sortDirection === 'descending' ? -1 : 1
  return filtered
    .map((challenge, index) => ({ challenge, index }))
    .sort((a, b) => {
      const leftPrivate = isPrivateChallenge(a.challenge)
      const rightPrivate = isPrivateChallenge(b.challenge)
      if (leftPrivate !== rightPrivate) return leftPrivate ? -1 : 1

      const left = endDateSortKey(a.challenge?.endDate)
      const right = endDateSortKey(b.challenge?.endDate)
      if (!left && !right) return a.index - b.index
      if (!left) return 1
      if (!right) return -1
      if (left === right) return a.index - b.index
      return left < right ? -direction : direction
    })
    .map((entry) => entry.challenge)
}

export function challengeListPreferencesKey(userKey = 'anonymous') {
  return `online-challenges-challenge-list:${String(userKey || 'anonymous')}`
}

export function readChallengeListPreferences(storage, userKey = 'anonymous') {
  const fallback = { favoriteChallengeIds: [], filter: null, sortDirection: 'ascending' }
  if (!storage) return fallback
  try {
    const raw = storage.getItem(challengeListPreferencesKey(userKey))
    if (!raw) return fallback
    const parsed = JSON.parse(raw)
    if (!parsed || typeof parsed !== 'object') return fallback
    const savedIds = parsed.favoriteChallengeIds ?? parsed.favorites ?? parsed.favoriteIds
    const favoriteChallengeIds = Array.isArray(savedIds)
      ? [...new Set(savedIds.filter((id) => typeof id === 'string' && id).map((id) => id))]
      : []
    return {
      favoriteChallengeIds,
      filter: challengeFilterOrNull(parsed.filter ?? parsed.challengeFilter ?? parsed.activeFilter),
      sortDirection: (parsed.sortDirection ?? parsed.ordering ?? parsed.sortOrder) === 'descending' ? 'descending' : 'ascending'
    }
  } catch {
    return fallback
  }
}

export function saveChallengeListPreferences(storage, userKey = 'anonymous', preferences = {}) {
  if (!storage) return
  try {
    storage.setItem(challengeListPreferencesKey(userKey), JSON.stringify({
      favoriteChallengeIds: Array.isArray(preferences.favoriteChallengeIds) ? preferences.favoriteChallengeIds : [],
      filter: normalizeChallengeFilter(preferences.filter, 'active'),
      sortDirection: preferences.sortDirection === 'descending' ? 'descending' : 'ascending'
    }))
  } catch {
    // Local persistence is best-effort; challenges remain usable when storage is unavailable.
  }
}
