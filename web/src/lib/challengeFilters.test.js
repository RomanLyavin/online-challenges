import { describe, expect, it } from 'vitest'
import { CHALLENGE_FILTERS, filterAndSortChallenges } from './challengeFilters.js'

const challenges = [
  { id: 'later-finished', status: 'FINISHED', endDate: '2026-12-20' },
  { id: 'sooner-active', status: 'ACTIVE', endDate: '2026-12-11' },
  { id: 'same-a', status: 'ACTIVE', endDate: '2026-12-15' },
  { id: 'same-b', status: 'FINISHED', endDate: '2026-12-15' },
  { id: 'invalid', status: 'ACTIVE', endDate: 'not-a-date' },
  { id: 'missing', status: 'ACTIVE' },
  { id: 'upcoming', status: 'UPCOMING', endDate: '2026-12-12' }
]

describe('challenge filters and sorting', () => {
  it('exposes exactly Все / Идут сейчас / Завершены', () => {
    expect(CHALLENGE_FILTERS).toEqual([
      { id: 'all', label: 'Все' },
      { id: 'active', label: 'Идут сейчас' },
      { id: 'finished', label: 'Завершены' }
    ])
  })

  it('filters active and finished while preserving all statuses for Все', () => {
    expect(filterAndSortChallenges(challenges, 'active').map((item) => item.id)).toContain('sooner-active')
    expect(filterAndSortChallenges(challenges, 'active').every((item) => item.status === 'ACTIVE')).toBe(true)
    expect(filterAndSortChallenges(challenges, 'finished').map((item) => item.id)).toEqual(['same-b', 'later-finished'])
    expect(filterAndSortChallenges(challenges, 'all').length).toBe(challenges.length)
    expect(filterAndSortChallenges(challenges, 'unknown').length).toBe(challenges.length)
  })

  it('sorts endDate ascending or descending with stable ties and invalid dates last', () => {
    const ids = (direction) => filterAndSortChallenges(challenges, 'all', direction).map((item) => item.id)
    const ascending = ids('ascending')
    const descending = ids('descending')

    expect(ascending.slice(0, 5)).toEqual(['sooner-active', 'upcoming', 'same-a', 'same-b', 'later-finished'])
    expect(ascending.slice(-2)).toEqual(['invalid', 'missing'])
    expect(descending.slice(0, 3)).toEqual(['later-finished', 'same-a', 'same-b'])
    expect(descending.slice(-2)).toEqual(['invalid', 'missing'])
    expect(ascending.indexOf('same-a')).toBeLessThan(ascending.indexOf('same-b'))
    expect(descending.indexOf('same-a')).toBeLessThan(descending.indexOf('same-b'))
  })

  it('handles empty, malformed, equal, invalid calendar dates, and does not mutate input', () => {
    const input = [
      { id: 'equal-a', endDate: '2026-12-10' },
      { id: 'equal-b', endDate: '2026-12-10' },
      { id: 'calendar-invalid', endDate: '2026-99-99' },
      null,
      { id: 'malformed', endDate: { bad: true } }
    ]
    const snapshot = JSON.stringify(input)
    expect(filterAndSortChallenges([], 'all', 'ascending')).toEqual([])
    expect(filterAndSortChallenges(null, 'all', 'ascending')).toEqual([])
    expect(filterAndSortChallenges(input, 'all', 'ascending').map((item) => item.id)).toEqual(['equal-a', 'equal-b', 'calendar-invalid', 'malformed'])
    expect(JSON.stringify(input)).toBe(snapshot)
  })
})
