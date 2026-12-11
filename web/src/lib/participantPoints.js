export const MAX_PARTICIPANTS = 5
export const DEFAULT_CHART_COLOR = '#2563eb'
export const CHART_COLORS = ['#2563eb', '#dc2626', '#059669', '#d97706', '#7c3aed', '#eab308', '#ec4899']

export function normalizeChartColor(value, fallback = DEFAULT_CHART_COLOR) {
  const color = String(value || '').trim()
  return /^#[0-9a-f]{6}$/i.test(color) ? color.toLowerCase() : fallback
}

function participantName(participant, fallbackCode) {
  return participant?.name || participant?.code || fallbackCode || 'Участник'
}

function completedPoints(item) {
  const results = Array.isArray(item?.results) ? item.results : []
  return results.reduce((total, result) => total + (result?.completed ? 1 : 0), 0)
}

/**
 * @returns {{ dates: string[], series: Array<{ code: string, name: string, points: number[] }>, maxPoints: number }}
 */
export function participantPointsByDay(challenge, maxParticipants = MAX_PARTICIPANTS, chartColors = {}) {
  const recent = Array.isArray(challenge?.recent) ? challenge.recent : []
  const participants = Array.isArray(challenge?.participants) ? challenge.participants : []
  const requestedMax = Number.isFinite(Number(maxParticipants)) ? Math.floor(Number(maxParticipants)) : MAX_PARTICIPANTS
  const limit = Math.max(1, Math.min(MAX_PARTICIPANTS, requestedMax))

  let selected = participants
    .filter((participant) => participant?.code)
    .slice(0, limit)
    .map((participant) => ({ code: String(participant.code), name: participantName(participant, participant.code) }))

  if (!selected.length) {
    const seen = new Set()
    selected = recent
      .filter((item) => item?.code && !seen.has(item.code) && seen.add(item.code))
      .slice(0, limit)
      .map((item) => ({ code: String(item.code), name: participantName(item, item.code) }))
  }

  const selectedCodes = new Set(selected.map((participant) => participant.code))
  const relevant = recent.filter((item) => item?.date && selectedCodes.has(item.code))
  const dates = [...new Set(relevant.map((item) => item.date))].sort()
  const totals = new Map()

  for (const item of relevant) {
    const key = `${item.code}\u0000${item.date}`
    totals.set(key, (totals.get(key) || 0) + completedPoints(item))
  }

  const series = selected.map((participant, index) => ({
    ...participant,
    color: normalizeChartColor(chartColors?.[participant.code], CHART_COLORS[index % CHART_COLORS.length]),
    points: dates.map((date) => totals.get(`${participant.code}\u0000${date}`) || 0)
  }))
  const maxPoints = Math.max(0, ...series.flatMap((participant) => participant.points))

  return { dates, series, maxPoints }
}
