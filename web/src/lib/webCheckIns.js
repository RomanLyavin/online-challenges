export const CHECKIN_TABLE = 'challenge_checkins'
export const CONFIRMATION_TABLE = 'challenge_checkin_confirmations'
export const CHECKIN_BUCKET = 'challenge-checkins'
export const MAX_CHECKIN_VALUE = 10_000_000
export const MAX_PHOTO_BYTES = 40 * 1024 * 1024
export const MAX_ATTACHMENTS_PER_GOAL = 4

const ALLOWED_PHOTO_TYPES = new Set(['image/jpeg', 'image/png', 'image/webp', 'image/heic', 'image/heif'])

function requireClient(client) {
  if (!client) throw new Error('Отметки на сайте недоступны')
}

function safeSegment(value, fallback) {
  const cleaned = String(value || '').replace(/[^a-zA-Z0-9._-]/g, '_').replace(/^\.+/, '').slice(0, 100)
  return cleaned || fallback
}

function randomId() {
  return globalThis.crypto?.randomUUID?.() || `${Date.now()}-${Math.random().toString(36).slice(2)}`
}

function attachmentSignature(result) {
  return (result?.attachments || result?.proofs || [])
    .map((attachment) => attachment?.id || attachment?.storagePath || attachment?.url || '')
    .filter(Boolean)
    .sort()
}

export function checkInGoalId(goal, index = 0) {
  return String(goal?.id || goal?.goalId || goal?.name || `goal-${index}`)
}

export function checkInGoalName(goal) {
  return String(goal?.name || goal?.title || 'Цель')
}

export function checkInDateString(value = new Date()) {
  const date = value instanceof Date ? value : new Date(value)
  if (Number.isNaN(date.getTime())) return checkInDateString(new Date())
  const year = date.getFullYear()
  const month = String(date.getMonth() + 1).padStart(2, '0')
  const day = String(date.getDate()).padStart(2, '0')
  return `${year}-${month}-${day}`
}

export function parseCheckInNumber(value) {
  const raw = String(value ?? '').trim()
  if (!raw) return 0
  const actual = Number(raw.replace(',', '.'))
  if (!Number.isFinite(actual)) throw new Error('Введите корректное число')
  if (actual < 0) throw new Error('Значение не может быть отрицательным')
  if (actual > MAX_CHECKIN_VALUE) throw new Error('Слишком большое значение')
  return actual
}

export function buildCheckInResults(goals, values = {}, attachments = {}, goalIdFn = checkInGoalId) {
  const results = (goals || []).map((goal, index) => {
    const id = goalIdFn(goal, index)
    const actual = parseCheckInNumber(values[id])
    const proofs = (attachments[id] || []).slice(0, MAX_ATTACHMENTS_PER_GOAL)
    return { goalId: id, actual, attachments: proofs }
  })
  if (results.length && results.every((result) => result.actual <= 0 && result.attachments.length === 0)) {
    throw new Error('Отметьте хотя бы одну цель')
  }
  return results
}

async function compressProofFile(file) {
  if (typeof document === 'undefined' || typeof createImageBitmap !== 'function') return file
  const type = String(file.type || '').toLowerCase()
  if (!type.startsWith('image/') || type === 'image/heic' || type === 'image/heif') return file
  if (file.size <= 1.5 * 1024 * 1024) return file
  try {
    const bitmap = await createImageBitmap(file)
    const maxSide = 1920
    const scale = Math.min(1, maxSide / Math.max(bitmap.width, bitmap.height))
    if (scale >= 1 && file.size <= 3 * 1024 * 1024) return file
    const canvas = document.createElement('canvas')
    canvas.width = Math.max(1, Math.round(bitmap.width * scale))
    canvas.height = Math.max(1, Math.round(bitmap.height * scale))
    const ctx = canvas.getContext('2d')
    if (!ctx) return file
    ctx.drawImage(bitmap, 0, 0, canvas.width, canvas.height)
    const blob = await new Promise((resolve) => canvas.toBlob(resolve, 'image/jpeg', 0.82))
    if (!blob || blob.size >= file.size) return file
    const baseName = String(file.name || 'photo.jpg').replace(/\.[^.]+$/, '')
    return new File([blob], `${baseName}.jpg`, { type: 'image/jpeg' })
  } catch {
    return file
  }
}

export async function uploadProof(client, { userId, challengeId, date, goalId, file: originalFile }) {
  requireClient(client)
  if (!userId) throw new Error('Войдите, чтобы загрузить фото')
  if (!originalFile) throw new Error('Выберите фото')
  if (!ALLOWED_PHOTO_TYPES.has(String(originalFile.type || '').toLowerCase())) {
    throw new Error('Поддерживаются JPEG, PNG, WebP, HEIC и HEIF')
  }
  if (!originalFile.size || originalFile.size <= 0) throw new Error('Фото пустое')
  if (originalFile.size > MAX_PHOTO_BYTES) throw new Error('Фото больше 40 МБ')
  const file = await compressProofFile(originalFile)

  const originalName = String(file.name || 'photo.jpg')
  const sourceExtension = safeSegment(originalName.split('.').pop(), 'jpg').slice(0, 8)
  const extension = String(file.type).includes('png') ? 'png' : String(file.type).includes('webp') ? 'webp' : sourceExtension
  const safeExtension = safeSegment(extension, 'jpg').replace(/[^a-zA-Z0-9]/g, '').slice(0, 8) || 'jpg'
  const path = [
    safeSegment(userId, 'user'),
    safeSegment(challengeId, 'challenge'),
    safeSegment(date, checkInDateString()),
    safeSegment(goalId, 'goal'),
    `${randomId()}.${safeExtension}`
  ].join('/')

  const { error } = await client.storage.from(CHECKIN_BUCKET).upload(path, file, {
    contentType: file.type || 'image/jpeg',
    upsert: false
  })
  if (error) throw error

  const { data } = client.storage.from(CHECKIN_BUCKET).getPublicUrl(path)
  return {
    id: randomId(),
    storagePath: path,
    url: data?.publicUrl || '',
    fileName: originalName.slice(0, 180),
    mime: file.type || 'image/jpeg',
    sizeBytes: file.size
  }
}

export async function removeUploadedProof(client, attachment) {
  if (!client || !attachment?.storagePath) return
  try {
    await client.storage.from(CHECKIN_BUCKET).remove([attachment.storagePath])
  } catch {
    // Orphaned storage cleanup must not hide a successful check-in result.
  }
}

export async function saveCheckIn(client, {
  challengeId,
  userId,
  date,
  values = {},
  attachments = {},
  note = '',
  goals = [],
  participantCode = '',
  participantName = ''
}) {
  requireClient(client)
  if (!challengeId) throw new Error('Челлендж не найден')
  if (!userId) throw new Error('Войдите, чтобы отметиться')
  if (!date) throw new Error('Выберите дату')
  const safeChallengeId = String(challengeId)
  const checkinDate = String(date)
  const results = buildCheckInResults(goals, values, attachments, checkInGoalId)

  // Подтверждения по изменившимся целям удаляет серверный триггер
  // trg_revoke_stale_checkin_confirmations (см. миграцию 20261215090000):
  // напрямую DELETE из клиента RLS-blocked для владельца отметки.
  const { data: checkin, error } = await client
    .from(CHECKIN_TABLE)
    .upsert({
      challenge_id: safeChallengeId,
      user_id: userId,
      checkin_date: checkinDate,
      results,
      note: String(note || '').trim().slice(0, 2000),
      participant_code: String(participantCode || '').slice(0, 80),
      participant_name: String(participantName || '').trim().slice(0, 120) || 'Участник',
      updated_at: new Date().toISOString()
    }, { onConflict: 'challenge_id,user_id,checkin_date' })
    .select('id')
    .single()
  if (error) throw error

  return checkin
}

export async function loadCheckIns(client, challengeId, date = null) {
  requireClient(client)
  let query = client
    .from(CHECKIN_TABLE)
    .select('id,challenge_id,user_id,participant_code,participant_name,checkin_date,results,note,created_at,updated_at')
    .eq('challenge_id', String(challengeId))
  if (date) query = query.eq('checkin_date', String(date))
  query = query
    .order('checkin_date', { ascending: true })
    .order('created_at', { ascending: true })
  const { data, error } = await query
  if (error) throw error
  return data || []
}

export async function loadConfirmations(client, checkinIds = []) {
  requireClient(client)
  const ids = [...new Set(checkinIds.filter(Boolean))]
  if (!ids.length) return []
  const { data, error } = await client
    .from(CONFIRMATION_TABLE)
    .select('checkin_id,goal_id,confirmer_id,confirmer_code,confirmer_name,actual,created_at,updated_at')
    .in('checkin_id', ids)
  if (error) throw error
  return data || []
}

export async function loadChallengeCheckIns(client, challengeId, date = null) {
  const checkIns = await loadCheckIns(client, challengeId, date)
  const confirmations = await loadConfirmations(client, checkIns.map((checkin) => checkin.id))
  return { checkIns, confirmations }
}

export async function toggleConfirmation(client, {
  checkinId,
  goalId,
  actual,
  userId,
  confirmerCode = '',
  confirmerName = ''
}) {
  requireClient(client)
  if (!checkinId) throw new Error('Отметка не найдена')
  if (!goalId) throw new Error('Цель не найдена')
  if (!userId) throw new Error('Войдите, чтобы подтвердить результат')
  const confirmedActual = Number(actual)
  if (!Number.isFinite(confirmedActual) || confirmedActual <= 0) throw new Error('Нет результата для подтверждения')
  if (confirmedActual > MAX_CHECKIN_VALUE) throw new Error('Слишком большое значение')

  const { data: checkin, error: checkinError } = await client
    .from(CHECKIN_TABLE)
    .select('user_id')
    .eq('id', checkinId)
    .maybeSingle()
  if (checkinError) throw checkinError
  if (!checkin) throw new Error('Отметка не найдена')
  if (checkin.user_id === userId) throw new Error('Нельзя подтвердить свою отметку')

  const { data: existing, error: existingError } = await client
    .from(CONFIRMATION_TABLE)
    .select('actual')
    .eq('checkin_id', checkinId)
    .eq('goal_id', goalId)
    .eq('confirmer_id', userId)
    .maybeSingle()
  if (existingError) throw existingError

  const alreadyActive = existing != null && Math.abs(Number(existing.actual) - confirmedActual) < 0.0001
  if (alreadyActive) {
    const { error } = await client
      .from(CONFIRMATION_TABLE)
      .delete()
      .eq('checkin_id', checkinId)
      .eq('goal_id', goalId)
      .eq('confirmer_id', userId)
    if (error) throw error
    return 'removed'
  }

  const { error } = await client
    .from(CONFIRMATION_TABLE)
    .upsert({
      checkin_id: checkinId,
      goal_id: goalId,
      confirmer_id: userId,
      confirmer_code: String(confirmerCode || '').slice(0, 80),
      confirmer_name: String(confirmerName || '').trim().slice(0, 120) || 'Участник',
      actual: confirmedActual,
      updated_at: new Date().toISOString()
    }, { onConflict: 'checkin_id,goal_id,confirmer_id' })
  if (error) throw error
  return 'saved'
}

export function confirmationActive(confirmations, checkinId, goalId, userId, actual) {
  const value = Number(actual)
  return (confirmations || []).some((confirmation) =>
    confirmation.checkin_id === checkinId &&
    confirmation.goal_id === goalId &&
    confirmation.confirmer_id === userId &&
    Math.abs(Number(confirmation.actual) - value) < 0.0001
  )
}

export function resultForGoal(checkin, goalId) {
  return (checkin?.results || []).find((result) => (result.goalId || result.goal_id) === goalId) || null
}

export function resultAttachments(result) {
  return result?.attachments || result?.proofs || []
}

export function resultActual(result) {
  return Number(result?.actual || 0)
}
