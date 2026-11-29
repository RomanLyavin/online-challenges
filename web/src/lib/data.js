export async function loadStandings() {
  const url = `${import.meta.env.BASE_URL}data/standings.json`
  const response = await fetch(url, { cache: 'no-store' })
  if (!response.ok) throw new Error(`Не удалось загрузить данные (${response.status})`)
  const data = await response.json()
  if (!data || !Array.isArray(data.challenges)) throw new Error('Некорректный файл результатов')
  return data
}

export function recentCheckIns(standings) {
  return (standings?.challenges || [])
    .filter((challenge) => challenge.visibility !== 'PRIVATE')
    .flatMap((challenge) =>
      (challenge.recent || []).map((item) => ({ ...item, challengeId: challenge.id, challengeTitle: challenge.title }))
    )
    .sort((a, b) => String(b.date).localeCompare(String(a.date)))
    .slice(0, 30)
}

function localDate(value) {
  const parts = String(value || '').slice(0, 10).split('-').map(Number)
  if (parts.length !== 3 || parts.some((part) => !Number.isFinite(part))) return null
  return new Date(parts[0], parts[1] - 1, parts[2])
}

export function checkInDeadline(challenge) {
  return challenge?.checkInDeadline || challenge?.endDate || ''
}

/** Отметки за дни челленджа принимаются до конца следующего после endDate дня. */
export function isCheckInOpen(challenge, now = new Date()) {
  const start = localDate(challenge?.startDate)
  const deadline = localDate(checkInDeadline(challenge))
  if (!start || !deadline) return false
  const today = new Date(now.getFullYear(), now.getMonth(), now.getDate())
  return today >= start && today <= deadline
}
