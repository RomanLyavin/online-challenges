import { describe, expect, it } from 'vitest'
import { normalizeChartColor, participantPointsByDay } from './participantPoints.js'

describe('participantPointsByDay', () => {
  it('builds per-day points for each participant', () => {
    const chart = participantPointsByDay({
      participants: [
        { code: 'U-1', name: 'Анна' },
        { code: 'U-2', name: 'Борис' }
      ],
      recent: [
        { code: 'U-1', date: '2026-12-01', results: [{ completed: true }, { completed: false }, { completed: true }] },
        { code: 'U-2', date: '2026-12-01', results: [{ completed: true }] },
        { code: 'U-1', date: '2026-12-02', results: [{ completed: true }] }
      ]
    })

    expect(chart.dates).toEqual(['2026-12-01', '2026-12-02'])
    expect(chart.series).toEqual([
      { code: 'U-1', name: 'Анна', color: '#2563eb', points: [2, 1] },
      { code: 'U-2', name: 'Борис', color: '#dc2626', points: [1, 0] }
    ])
    expect(chart.maxPoints).toBe(2)
  })

  it('shows at most five participants and handles empty days', () => {
    const chart = participantPointsByDay({
      participants: Array.from({ length: 7 }, (_, index) => ({ code: `U-${index + 1}`, name: `P${index + 1}` })),
      recent: [
        { code: 'U-1', date: '2026-12-01', results: [] },
        { code: 'U-5', date: '2026-12-02', results: [{ completed: true }] },
        { code: 'U-6', date: '2026-12-03', results: [{ completed: true }] }
      ]
    })

    expect(chart.series).toHaveLength(5)
    expect(chart.series.map((participant) => participant.code)).toEqual(['U-1', 'U-2', 'U-3', 'U-4', 'U-5'])
    expect(chart.series[0].points).toEqual([0, 0])
    expect(chart.series[4].points).toEqual([0, 1])
  })

  it('uses a user-selected color and safely falls back for invalid colors', () => {
    const challenge = {
      participants: [{ code: 'U-1', name: 'Анна' }, { code: 'U-2', name: 'Борис' }],
      recent: [
        { code: 'U-1', date: '2026-12-01', results: [{ completed: true }] },
        { code: 'U-2', date: '2026-12-01', results: [{ completed: true }] }
      ]
    }
    const chart = participantPointsByDay(challenge, 5, { 'U-1': '#123ABC', 'U-2': 'red' })

    expect(chart.series[0].color).toBe('#123abc')
    expect(chart.series[1].color).toBe('#dc2626')
    expect(normalizeChartColor('not-a-color', '#123abc')).toBe('#123abc')
    expect(normalizeChartColor('#ABCDEF')).toBe('#abcdef')
  })

  it('returns an empty chart for missing, malformed, or incomplete data', () => {
    expect(participantPointsByDay(null)).toEqual({ dates: [], series: [], maxPoints: 0 })
    expect(participantPointsByDay({ participants: [{ code: 'U-1' }], recent: [{ code: 'U-1' }] }).dates).toEqual([])
    expect(participantPointsByDay({ participants: [{ code: 'U-1' }], recent: [{ code: 'U-1', date: '2026-12-01', results: null }] }).series[0].points).toEqual([0])
    expect(participantPointsByDay({ recent: [] }, 0).series).toEqual([])
  })
})
