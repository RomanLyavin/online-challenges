export function normalizeEmail(value) {
  return String(value || '').trim().toLowerCase()
}

export function isValidEmail(value) {
  return /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(normalizeEmail(value))
}

export function isValidPassword(value) {
  return String(value || '').length >= 6
}



export function profileFromUser(user) {
  const metadata = user?.user_metadata || {}
  const requestedColor = String(metadata.chart_color || metadata.chartColor || '#2563eb').trim().toLowerCase()
  return {
    name: metadata.display_name || metadata.name || String(user?.email || '').split('@')[0],
    code: metadata.participant_code || metadata.code || '',
    email: user?.email || '',
    chartColor: /^#[0-9a-f]{6}$/.test(requestedColor) ? requestedColor : '#2563eb'
  }
}
