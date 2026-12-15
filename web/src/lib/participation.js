const DEFAULT_NAME = 'Участник'

export function participantName(user) {
  return String(user?.user_metadata?.display_name || '').trim().slice(0, 120) || DEFAULT_NAME
}

export function challengeParticipationState(challenge, participation, sessionUser, ownCode = '') {
  const joinedWeb = (participation || []).filter((item) => item?.challenge_id === challenge?.id)
  const joinedWebForUser = Boolean(sessionUser?.id && joinedWeb.some((item) => item.user_id === sessionUser.id))
  const androidParticipant = Boolean(ownCode && (challenge?.participants || []).some((participant) => participant.code === ownCode))
  const isParticipant = androidParticipant || joinedWebForUser
  return {
    joinedWeb,
    joinedWebForUser,
    androidParticipant,
    isParticipant,
    isJoined: isParticipant,
    canLeave: joinedWebForUser
  }
}

export async function loadParticipation(client, { includeUserId = false } = {}) {
  if (!client) return []
  const select = includeUserId ? 'challenge_id,user_id,user_name' : 'challenge_id,user_name'
  const pageSize = 1000
  const rows = []
  for (let from = 0; from < 20000; from += pageSize) {
    const query = client.from('challenge_participants').select(select)
    const { data, error } = await (typeof query.range === 'function' ? query.range(from, from + pageSize - 1) : query)
    if (error) throw error
    const page = data || []
    rows.push(...page)
    if (page.length < pageSize) break
  }
  return rows
}

export async function loadChartColors(client) {
  if (!client) return {}
  const { data, error } = await client
    .from('participant_settings')
    .select('participant_code,chart_color')
  if (error) throw error
  return Object.fromEntries((data || [])
    .filter((row) => row.participant_code && /^#[0-9a-f]{6}$/i.test(row.chart_color || ''))
    .map((row) => [row.participant_code, String(row.chart_color).toLowerCase()]))
}

export async function saveChartColor(client, user, chartColor, { updateMetadata = true } = {}) {
  if (!client) throw new Error('Настройки недоступны')
  if (!user?.id) throw new Error('Войдите, чтобы выбрать цвет')
  const color = String(chartColor || '').toLowerCase()
  if (!/^#[0-9a-f]{6}$/.test(color)) throw new Error('Выберите корректный цвет')

  const metadata = user.user_metadata || {}
  const participantCode = String(metadata.participant_code || metadata.code || '').trim().slice(0, 80)
  // Прямой upsert в participant_settings требует SELECT на user_id, который
  // закрыт для authenticated после миграции приватности. Пишем через RPC.
  const { error } = await client.rpc('save_participant_chart_color', {
    p_participant_code: participantCode,
    p_chart_color: color
  })
  if (error) throw error

  // В saveProfile auth.updateUser уже вызван с chart_color — второй запрос не нужен.
  if (updateMetadata) {
    const { error: authError } = await client.auth.updateUser({ data: { chart_color: color } })
    if (authError) throw authError
  }
  return color
}

export async function joinChallenge(client, userId, userName, challengeId) {
  if (!client) throw new Error('Участие недоступно')
  if (!userId) throw new Error('Войдите, чтобы присоединиться к челленджу')
  const safeName = String(userName || '').trim().slice(0, 120) || DEFAULT_NAME
  const { error } = await client
    .from('challenge_participants')
    .upsert(
      {
        challenge_id: challengeId,
        user_id: userId,
        user_name: safeName,
        joined_at: new Date().toISOString()
      },
      { onConflict: 'challenge_id,user_id' }
    )
  if (error) throw error
  return 'joined'
}

export async function leaveChallenge(client, userId, challengeId) {
  if (!client) throw new Error('Участие недоступно')
  if (!userId) throw new Error('Войдите, чтобы выйти из челленджа')
  const { error } = await client
    .from('challenge_participants')
    .delete()
    .eq('challenge_id', challengeId)
    .eq('user_id', userId)
  if (error) throw error
  return 'left'
}
