import { describe, expect, it } from 'vitest'
import {
  CHALLENGE_FILTERS,
  filterAndSortChallenges,
  readChallengeListPreferences,
  saveChallengeListPreferences
} from './challengeFilters.js'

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
  it('exposes exactly Все / Идут сейчас / Избранные', () => {
    expect(CHALLENGE_FILTERS).toEqual([
      { id: 'all', label: 'Все' },
      { id: 'active', label: 'Идут сейчас' },
      { id: 'favorites', label: 'Избранные' }
    ])
  })

  it('filters active and favorites while preserving all statuses for Все', () => {
    expect(filterAndSortChallenges(challenges, 'active').map((item) => item.id)).toContain('sooner-active')
    expect(filterAndSortChallenges(challenges, 'active').every((item) => item.status === 'ACTIVE')).toBe(true)
    expect(filterAndSortChallenges(challenges, 'favorites', 'ascending', ['same-b', 'later-finished']).map((item) => item.id)).toEqual(['same-b', 'later-finished'])
    expect(filterAndSortChallenges(challenges, 'finished', 'ascending', ['same-b', 'later-finished']).map((item) => item.id)).toEqual(['same-b', 'later-finished'])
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

  it('keeps private challenges first and applies sorting inside private/public groups', () => {
    const mixed = [
      { id: 'public-soon', endDate: '2026-12-11' },
      { id: 'private-late', endDate: '2026-12-20', visibility: 'PRIVATE' },
      { id: 'public-late', endDate: '2026-12-30' },
      { id: 'private-soon', endDate: '2026-12-12', visibility: 'PRIVATE' },
      { id: 'private-invalid', endDate: 'bad', visibility: 'PRIVATE' },
      { id: 'public-invalid', endDate: 'bad' }
    ]
    expect(filterAndSortChallenges(mixed, 'all', 'ascending').map((item) => item.id)).toEqual([
      'private-soon', 'private-late', 'private-invalid', 'public-soon', 'public-late', 'public-invalid'
    ])
    expect(filterAndSortChallenges(mixed, 'all', 'descending').map((item) => item.id)).toEqual([
      'private-late', 'private-soon', 'private-invalid', 'public-late', 'public-soon', 'public-invalid'
    ])
  })

  it('saves and restores favorites/filter/sorting per user and migrates legacy finished', () => {
    const values = new Map()
    const storage = { getItem: (key) => values.get(key) ?? null, setItem: (key, value) => values.set(key, value) }
    saveChallengeListPreferences(storage, 'user-a', { favoriteChallengeIds: ['a'], filter: 'favorites', sortDirection: 'descending' })
    saveChallengeListPreferences(storage, 'user-b', { favoriteChallengeIds: ['b'], filter: 'all', sortDirection: 'ascending' })
    expect(readChallengeListPreferences(storage, 'user-a')).toEqual({ favoriteChallengeIds: ['a'], filter: 'favorites', sortDirection: 'descending' })
    expect(readChallengeListPreferences(storage, 'user-b')).toEqual({ favoriteChallengeIds: ['b'], filter: 'all', sortDirection: 'ascending' })

    const key = [...values.keys()].find((item) => item.endsWith('user-a'))
    values.set(key, JSON.stringify({ favoriteChallengeIds: ['a'], filter: 'finished', sortDirection: 'descending' }))
    expect(readChallengeListPreferences(storage, 'user-a').filter).toBe('favorites')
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
