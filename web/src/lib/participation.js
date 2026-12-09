const DEFAULT_NAME = 'Участник'

export function participantName(user) {
  return String(user?.user_metadata?.display_name || '').trim().slice(0, 120) || DEFAULT_NAME
}

export async function loadParticipation(client, { includeUserId = false } = {}) {
  if (!client) return []
  const select = includeUserId ? 'challenge_id,user_id,user_name' : 'challenge_id,user_name'
  const { data, error } = await client
    .from('challenge_participants')
    .select(select)
  if (error) throw error
  return data || []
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
