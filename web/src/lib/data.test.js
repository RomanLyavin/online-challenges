import { describe, expect, it } from 'vitest'
import { checkInDeadline, isCheckInOpen } from './data.js'

describe('check-in deadline', () => {
  const challenge = {
    startDate: '2026-11-01',
    endDate: '2026-11-24',
    checkInDeadline: '2026-11-25',
    status: 'FINISHED'
  }

  it('accepts check-ins until the day after endDate', () => {
    expect(checkInDeadline(challenge)).toBe('2026-11-25')
    expect(isCheckInOpen(challenge, new Date(2026, 10, 24))).toBe(true)
    expect(isCheckInOpen(challenge, new Date(2026, 10, 25))).toBe(true)
  })

  it('rejects check-ins after the deadline and before the start', () => {
    expect(isCheckInOpen(challenge, new Date(2026, 10, 26))).toBe(false)
    expect(isCheckInOpen(challenge, new Date(2026, 9, 31))).toBe(false)
  })

  it('falls back to endDate when deadline is missing', () => {
    const old = { startDate: '2026-11-01', endDate: '2026-11-24' }
    expect(checkInDeadline(old)).toBe('2026-11-24')
    expect(isCheckInOpen(old, new Date(2026, 10, 24))).toBe(true)
    expect(isCheckInOpen(old, new Date(2026, 10, 25))).toBe(false)
  })

  it('does not guess when dates are absent', () => {
    expect(isCheckInOpen({}, new Date(2026, 10, 24))).toBe(false)
  })
})
