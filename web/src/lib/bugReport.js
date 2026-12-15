import { BUG_REPORT_ENDPOINT, SUPABASE_PUBLISHABLE_KEY } from './bugReportConfig.js'
import { BUG_REPORT_TEXTS as t } from './bugReportTexts.js'

export const MAX_BUG_REPORT_BYTES = 10 * 1024 * 1024
export const ALLOWED_EXTENSIONS = ['png', 'jpg', 'jpeg', 'webp', 'txt', 'log', 'json']
const EMAIL_PATTERN = /^[^\s@]+@[^\s@]+\.[^\s@]+$/

export function fileExtension(name) {
  const value = String(name || '')
  const index = value.lastIndexOf('.')
  return index < 0 ? '' : value.slice(index + 1).toLowerCase()
}

export function validateBugReportFiles(files) {
  const list = Array.from(files || [])
  if (!list.length) return { ok: false, message: t.needFiles }
  let total = 0
  for (const file of list) {
    if (!ALLOWED_EXTENSIONS.includes(fileExtension(file.name))) {
      return { ok: false, message: t.wrongExtension }
    }
    total += Number(file.size || 0)
  }
  if (total > MAX_BUG_REPORT_BYTES) return { ok: false, message: t.tooLarge }
  return { ok: true, files: list }
}

export function isValidEmail(value) {
  return EMAIL_PATTERN.test(String(value || '').trim())
}

export function buildBugReportForm({ files, comment, email, meta = {} }) {
  const form = new FormData()
  form.append('comment', String(comment || '').trim())
  form.append('email', String(email || '').trim())
  form.append('client', String(meta.client || 'web'))
  form.append('version', String(meta.version || 'unknown'))
  form.append('mode', String(meta.mode || 'unknown'))
  form.append('settings', JSON.stringify(meta.settings || {}))
  files.forEach((file) => form.append('files', file, file.name))
  return form
}

export async function submitBugReport({ files, comment, email, meta }) {
  const headers = {}
  if (SUPABASE_PUBLISHABLE_KEY) {
    headers.apikey = SUPABASE_PUBLISHABLE_KEY
    headers.Authorization = `Bearer ${SUPABASE_PUBLISHABLE_KEY}`
  }
  const response = await fetch(BUG_REPORT_ENDPOINT, {
    method: 'POST',
    headers,
    body: buildBugReportForm({ files, comment, email, meta })
  })
  let payload = null
  try {
    payload = await response.json()
  } catch (error) {
    payload = null
  }
  if (!response.ok || !payload?.issueUrl) {
    throw new Error(payload?.error || t.error)
  }
  return payload
}
