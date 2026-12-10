export const CHALLENGE_FILTERS = [
  { id: 'all', label: 'Все' },
  { id: 'active', label: 'Идут сейчас' },
  { id: 'finished', label: 'Завершены' }
]

export const CHALLENGE_SORT_DIRECTIONS = [
  { id: 'ascending', label: '↑ По возрастанию' },
  { id: 'descending', label: '↓ По убыванию' }
]

function endDateSortKey(value) {
  const match = String(value || '').slice(0, 10)
  if (!/^\d{4}-\d{2}-\d{2}$/.test(match)) return ''
  const timestamp = Date.parse(`${match}T00:00:00`)
  return Number.isFinite(timestamp) ? match : ''
}

export function filterAndSortChallenges(challenges = [], filter = 'all', sortDirection = 'ascending') {
  const source = Array.isArray(challenges) ? challenges : []
  const filtered = source.filter((challenge) => {
    if (!challenge) return false
    if (filter === 'active') return challenge.status === 'ACTIVE'
    if (filter === 'finished') return challenge?.status === 'FINISHED'
    return true
  })

  const direction = sortDirection === 'descending' ? -1 : 1
  return filtered
    .map((challenge, index) => ({ challenge, index }))
    .sort((a, b) => {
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
