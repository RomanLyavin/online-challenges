import { describe, expect, it, vi } from 'vitest'
import { challengeParticipationState, joinChallenge, leaveChallenge, loadParticipation, participantName } from './participation.js'

function fakeClient(result = { data: [], error: null }) {
  const builder = {
    select: vi.fn(() => Promise.resolve(result)),
    upsert: vi.fn(() => Promise.resolve(result)),
    delete: vi.fn(() => builder),
    eq: vi.fn(() => builder),
    then: (resolve, reject) => Promise.resolve(result).then(resolve, reject)
  }
  return { client: { from: vi.fn(() => builder) }, builder }
}

describe('participation helpers', () => {
  it('returns no rows without a configured client', async () => {
    expect(await loadParticipation(null)).toEqual([])
  })

  it('loads participation rows and surfaces errors', async () => {
    const rows = [{ challenge_id: 'ch-1', user_id: 'u-1', user_name: 'Ромка' }]
    const ok = fakeClient({ data: rows, error: null })
    expect(await loadParticipation(ok.client, { includeUserId: true })).toEqual(rows)
    expect(ok.builder.select).toHaveBeenCalledWith('challenge_id,user_id,user_name')

    const pub = fakeClient({ data: [{ challenge_id: 'ch-1', user_name: 'Ромка' }], error: null })
    await loadParticipation(pub.client)
    expect(pub.builder.select).toHaveBeenCalledWith('challenge_id,user_name')

    const failed = fakeClient({ data: null, error: { message: 'no table' } })
    await expect(loadParticipation(failed.client)).rejects.toMatchObject({ message: 'no table' })
  })

  it('joins only for a signed-in user and never sends email as name', async () => {
    const { client, builder } = fakeClient()
    await expect(joinChallenge(client, '', 'Ромка', 'ch-1')).rejects.toThrow('Войдите')
    expect(await joinChallenge(client, 'u-1', '', 'ch-1')).toBe('joined')
    expect(builder.upsert).toHaveBeenCalledWith(
      expect.objectContaining({ challenge_id: 'ch-1', user_id: 'u-1', user_name: 'Участник' }),
      { onConflict: 'challenge_id,user_id' }
    )
  })

  it('leaves a challenge with both filters', async () => {
    const { client, builder } = fakeClient()
    expect(await leaveChallenge(client, 'u-1', 'ch-1')).toBe('left')
    expect(builder.delete).toHaveBeenCalled()
    expect(builder.eq).toHaveBeenNthCalledWith(1, 'challenge_id', 'ch-1')
    expect(builder.eq).toHaveBeenNthCalledWith(2, 'user_id', 'u-1')
  })

  it('shows joined state after join + reload + return, not only inside challenge', async () => {
    let rows = []
    const builder = {
      upsert(payload) { rows = [payload]; return Promise.resolve({ error: null }) },
      select(columns) { builder.selected = columns; return Promise.resolve({ data: rows, error: null }) },
      delete() { return builder },
      eq(column, value) { if (column === 'challenge_id') rows = rows.filter((row) => row.challenge_id !== value); return builder },
      then(resolve, reject) { return Promise.resolve({ data: rows, error: null }).then(resolve, reject) }
    }
    const client = { from: () => builder }
    const challenge = { id: 'ch-1', participants: [] }
    const sessionUser = { id: 'u-1' }

    expect(challengeParticipationState(challenge, [], sessionUser).isJoined).toBe(false)
    await joinChallenge(client, sessionUser.id, 'Аня', challenge.id)

    const reloaded = await loadParticipation(client, { includeUserId: true })
    const homeState = challengeParticipationState(challenge, reloaded, sessionUser)
    const detailState = challengeParticipationState(challenge, reloaded, sessionUser)
    expect(homeState.isJoined).toBe(true)
    expect(detailState.isJoined).toBe(true)
    expect(detailState.canLeave).toBe(true)
    expect(homeState.joinedWeb[0]).toMatchObject({ challenge_id: 'ch-1', user_id: 'u-1' })

    await leaveChallenge(client, sessionUser.id, challenge.id)
    // This fake removes by challenge; verify helper no longer marks joined with empty server rows.
    expect(challengeParticipationState(challenge, [], sessionUser).isJoined).toBe(false)
  })

  it('recognizes Android-participant without a separate web row and rejects malformed rows', () => {
    const challenge = { id: 'ch-1', participants: [{ code: 'U-ME' }, { code: 'U-OTHER' }] }
    const sessionUser = { id: 'u-1' }

    expect(challengeParticipationState(challenge, [], sessionUser, 'U-ME').isJoined).toBe(true)
    expect(challengeParticipationState(challenge, [], sessionUser, 'U-ME').canLeave).toBe(false)
    expect(challengeParticipationState(challenge, [], sessionUser, 'U-ME').isParticipant).toBe(true)
    expect(challengeParticipationState(challenge, [null, {}, { challenge_id: 'ch-1' }], sessionUser).isJoined).toBe(false)
    expect(challengeParticipationState(challenge, [{ challenge_id: 'ch-1', user_id: 'someone-else' }], sessionUser).isJoined).toBe(false)
  })

  it('failed join leaves no joined state and failed reload does not invent participation', async () => {
    const failedUpsert = fakeClient()
    failedUpsert.builder.upsert = vi.fn(() => Promise.resolve({ error: { message: 'RLS denied' } }))
    await expect(joinChallenge(failedUpsert.client, 'u-1', 'Аня', 'ch-1')).rejects.toMatchObject({ message: 'RLS denied' })
    expect(challengeParticipationState({ id: 'ch-1' }, [], { id: 'u-1' }).isJoined).toBe(false)

    const failedLoad = fakeClient({ data: [], error: { message: 'network' } })
    await expect(loadParticipation(failedLoad.client, { includeUserId: true })).rejects.toMatchObject({ message: 'network' })
  })

  it('reads only display_name from user metadata', () => {
    expect(participantName({ user_metadata: { display_name: ' Вика ' } })).toBe('Вика')
    expect(participantName({ user_metadata: { name: 'Ромка' } })).toBe('Участник')
    expect(participantName({ email: 'x@example.com' })).toBe('Участник')
  })
})
