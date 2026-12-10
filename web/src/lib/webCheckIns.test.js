import { describe, expect, it } from 'vitest'
import {
  CHECKIN_TABLE,
  CONFIRMATION_TABLE,
  buildCheckInResults,
  checkInGoalId,
  checkInGoalName,
  confirmationActive,
  loadCheckIns,
  parseCheckInNumber,
  resultActual,
  resultAttachments,
  resultForGoal,
  saveCheckIn,
  toggleConfirmation,
  uploadProof,
  MAX_ATTACHMENTS_PER_GOAL,
  MAX_CHECKIN_VALUE
} from './webCheckIns.js'

const goals = [
  { id: 'steps', name: 'Шаги', unit: 'шагов', target: 10000, proofType: 'PHOTO' },
  { id: 'sleep', name: 'Сон', unit: 'ч', target: 7, proofType: 'PHOTO' }
]

describe('web check-ins', () => {
  it('builds valid per-goal results, including photo-only check-ins', () => {
    const photo = { id: 'p1', url: 'https://example.test/p.jpg' }
    const results = buildCheckInResults(goals, { steps: '10 000'.replace(' ', ''), sleep: '' }, { steps: [photo] })

    expect(results).toEqual([
      { goalId: 'steps', actual: 10000, attachments: [photo] },
      { goalId: 'sleep', actual: 0, attachments: [] }
    ])
    expect(checkInGoalId(goals[0])).toBe('steps')
    expect(checkInGoalName(goals[0])).toBe('Шаги')
    expect(resultForGoal({ results }, 'steps')?.actual).toBe(10000)
    expect(resultAttachments(results[0])).toEqual([photo])
    expect(resultActual(results[0])).toBe(10000)
  })

  it('accepts zero plus proof, blank values, comma decimals, and attachment limits safely', () => {
    const result = buildCheckInResults(goals, { steps: '', sleep: '7,5' }, {})
    expect(result[0].actual).toBe(0)
    expect(result[1].actual).toBe(7.5)
    expect(parseCheckInNumber('')).toBe(0)
    expect(parseCheckInNumber(' 2,5 ')).toBe(2.5)
    expect(MAX_ATTACHMENTS_PER_GOAL).toBe(4)
  })

  it.each([
    ['steps', '-1'],
    ['steps', 'abc'],
    ['steps', '1x'],
    ['steps', String(MAX_CHECKIN_VALUE + 1)],
    ['steps', 'Infinity'],
    ['steps', 'NaN']
  ])('rejects invalid value %s=%s', (goalId, value) => {
    expect(() => buildCheckInResults(goals, { [goalId]: value }, {})).toThrow()
  })

  it('rejects completely empty check-ins and invalid check-in context', async () => {
    expect(() => buildCheckInResults(goals, {}, {})).toThrow('Отметьте хотя бы одну цель')
    await expect(saveCheckIn(null, {})).rejects.toThrow('Отметки на сайте недоступны')
    await expect(saveCheckIn({}, { challengeId: '', userId: '', date: '', goals })).rejects.toThrow('Челлендж не найден')
  })

  it('uploads a valid image to per-user storage and returns a proof reference', async () => {
    const calls = []
    const client = {
      storage: {
        from(bucket) {
          expect(bucket).toBe('challenge-checkins')
          return {
            upload: async (path, file, options) => { calls.push({ path, file, options }); return { error: null } },
            getPublicUrl: (path) => ({ data: { publicUrl: `https://cdn.example.test/${path}` } })
          }
        }
      }
    }
    const file = new File(['photo'], 'proof.jpg', { type: 'image/jpeg' })
    const attachment = await uploadProof(client, { userId: 'u1', challengeId: 'c1', date: '2026-12-10', goalId: 'steps', file })

    expect(calls).toHaveLength(1)
    expect(calls[0].path.startsWith('u1/c1/2026-12-10/steps/')).toBe(true)
    expect(calls[0].options).toMatchObject({ contentType: 'image/jpeg', upsert: false })
    expect(attachment.url).toContain('https://cdn.example.test/')
    expect(attachment.fileName).toBe('proof.jpg')
    expect(attachment.sizeBytes).toBe(file.size)
  })

  it('rejects invalid, oversized, empty, and failed photo uploads', async () => {
    const client = { storage: { from: () => ({ upload: async () => ({ error: null }) }) } }
    await expect(uploadProof(client, { userId: 'u1', file: new File(['x'], 'x.svg', { type: 'image/svg+xml' }) })).rejects.toThrow()
    await expect(uploadProof(client, { userId: 'u1', file: new File([], 'empty.jpg', { type: 'image/jpeg' }) })).rejects.toThrow('Фото пустое')
    await expect(uploadProof(client, { userId: '', file: new File(['x'], 'x.jpg', { type: 'image/jpeg' }) })).rejects.toThrow('Войдите')

    const tooLarge = new File(['x'], 'large.jpg', { type: 'image/jpeg' })
    Object.defineProperty(tooLarge, 'size', { value: 41 * 1024 * 1024 })
    await expect(uploadProof(client, { userId: 'u1', file: tooLarge })).rejects.toThrow('Фото больше 40 МБ')

    const failed = { storage: { from: () => ({ upload: async () => ({ error: new Error('storage failed') }) }) } }
    await expect(uploadProof(failed, { userId: 'u1', file: new File(['x'], 'x.jpg', { type: 'image/jpeg' }) })).rejects.toThrow('storage failed')
  })
})

describe('loadCheckIns', () => {
  it('applies filters before ordering', async () => {
    const calls = []
    const query = {
      eq(column, value) { calls.push(['eq', column, value]); return query },
      order(column, options) { calls.push(['order', column, options]); return query },
      then(resolve) { return resolve({ data: [], error: null }) }
    }
    const client = { from() { return { select() { return query } } } }

    await loadCheckIns(client, 'c1', '2026-12-10')

    expect(calls.slice(0, 2)).toEqual([
      ['eq', 'challenge_id', 'c1'],
      ['eq', 'checkin_date', '2026-12-10']
    ])
    expect(calls.filter((call) => call[0] === 'order')).toEqual([
      ['order', 'checkin_date', { ascending: true }],
      ['order', 'created_at', { ascending: true }]
    ])
    expect(calls.findIndex((call) => call[0] === 'order')).toBeGreaterThan(calls.filter((call) => call[0] === 'eq').length - 1)
  })
})

function makeSaveClient(existing = null) {
  const calls = { upsert: null, revoked: [], challengeId: null }
  const checkinQuery = () => ({
    eq() { return checkinQuery() },
    maybeSingle: async () => ({ data: existing, error: null })
  })
  const client = {
    from(table) {
      if (table === CHECKIN_TABLE) {
        return {
          select() { return checkinQuery() },
          upsert(payload, options) {
            calls.upsert = { payload, options }
            return { select() { return { single: async () => ({ data: { id: 'ci-1' }, error: null }) } } }
          }
        }
      }
      if (table === CONFIRMATION_TABLE) {
        return {
          delete() {
            return {
              eq(column, value) {
                return {
                  eq(column2, value2) {
                    calls.revoked.push({ column, value, column2, value2 })
                    return { error: null }
                  }
                }
              }
            }
          }
        }
      }
      throw new Error(`Unexpected table ${table}`)
    }
  }
  return { client, calls }
}

describe('saveCheckIn', () => {
  it('saves results, note, participant, proof, and per-goal confirmations revocation', async () => {
    const photo = { id: 'p1', storagePath: 'u1/c1/steps/p1.jpg' }
    const { client, calls } = makeSaveClient({
      id: 'ci-1',
      results: [{ goalId: 'steps', actual: 100, attachments: [] }, { goalId: 'sleep', actual: 7, attachments: [] }]
    })

    await saveCheckIn(client, {
      challengeId: 'c1',
      userId: 'u1',
      date: '2026-12-10',
      values: { steps: '200', sleep: '7' },
      attachments: { steps: [photo] },
      note: '  утро  ',
      goals,
      participantCode: 'U-1',
      participantName: 'Аня'
    })

    expect(calls.upsert.payload).toMatchObject({
      challenge_id: 'c1',
      user_id: 'u1',
      checkin_date: '2026-12-10',
      note: 'утро',
      participant_code: 'U-1',
      participant_name: 'Аня'
    })
    expect(calls.upsert.options).toEqual({ onConflict: 'challenge_id,user_id,checkin_date' })
    expect(calls.upsert.payload.results).toEqual([
      { goalId: 'steps', actual: 200, attachments: [photo] },
      { goalId: 'sleep', actual: 7, attachments: [] }
    ])
    expect(calls.revoked).toEqual([{ column: 'checkin_id', value: 'ci-1', column2: 'goal_id', value2: 'steps' }])
  })

  it('rejects invalid data before writing', async () => {
    const { client, calls } = makeSaveClient()
    await expect(saveCheckIn(client, { challengeId: 'c1', userId: 'u1', date: '2026-12-10', goals, values: { steps: '-2' } })).rejects.toThrow()
    expect(calls.upsert).toBeNull()
    await expect(saveCheckIn(client, { challengeId: 'c1', userId: 'u1', date: '2026-12-10', goals })).rejects.toThrow('Отметьте хотя бы одну цель')
    expect(calls.upsert).toBeNull()
  })
})

function makeConfirmationClient(existing = null, checkinUserId = 'other') {
  const calls = { upsert: null, removed: false }
  const confirmationQuery = () => ({
    eq() { return confirmationQuery() },
    maybeSingle: async () => ({ data: existing, error: null })
  })
  const client = {
    from(table) {
      if (table === CHECKIN_TABLE) return { select() { return { eq() { return { maybeSingle: async () => ({ data: { user_id: checkinUserId }, error: null }) } } } } }
      if (table === CONFIRMATION_TABLE) return {
        select() { return confirmationQuery() },
        upsert(payload, options) { calls.upsert = { payload, options }; return { error: null } },
        delete() {
          return {
            eq() {
              return {
                eq() {
                  return {
                    eq() { calls.removed = true; return { error: null } }
                  }
                }
              }
            }
          }
        }
      }
      throw new Error(`Unexpected table ${table}`)
    }
  }
  return { client, calls }
}

describe('toggleConfirmation', () => {
  const base = { checkinId: 'ci-1', goalId: 'steps', actual: 100, userId: 'u1', confirmerCode: 'U-1', confirmerName: 'Аня' }

  it('adds and updates confirmations with actual snapshot', async () => {
    const { client, calls } = makeConfirmationClient()
    expect(await toggleConfirmation(client, base)).toBe('saved')
    expect(calls.upsert.payload).toMatchObject({ checkin_id: 'ci-1', goal_id: 'steps', confirmer_id: 'u1', actual: 100 })
    expect(calls.upsert.options).toEqual({ onConflict: 'checkin_id,goal_id,confirmer_id' })
  })

  it('removes only an already-active confirmation', async () => {
    const { client, calls } = makeConfirmationClient({ actual: 100 })
    expect(await toggleConfirmation(client, base)).toBe('removed')
    expect(calls.removed).toBe(true)
    expect(calls.upsert).toBeNull()
  })

  it('updates stale confirmation actual instead of removing it', async () => {
    const { client, calls } = makeConfirmationClient({ actual: 50 })
    expect(await toggleConfirmation(client, base)).toBe('saved')
    expect(calls.removed).toBe(false)
    expect(calls.upsert.payload.actual).toBe(100)
  })

  it('rejects own check-ins, missing user, missing check-in, and invalid actual', async () => {
    await expect(toggleConfirmation(makeConfirmationClient().client, { ...base, userId: '' })).rejects.toThrow('Войдите')
    await expect(toggleConfirmation(makeConfirmationClient().client, { ...base, actual: 0 })).rejects.toThrow('Нет результата')
    await expect(toggleConfirmation(makeConfirmationClient().client, { ...base, actual: -1 })).rejects.toThrow()
    await expect(toggleConfirmation(makeConfirmationClient(null, 'u1').client, base)).rejects.toThrow('Нельзя подтвердить свою отметку')
  })
})

describe('confirmationActive', () => {
  it('matches participant, check-in, goal, and current actual value', () => {
    const confirmation = { checkin_id: 'ci-1', goal_id: 'steps', confirmer_id: 'u1', actual: 100 }
    expect(confirmationActive([confirmation], 'ci-1', 'steps', 'u1', 100)).toBe(true)
    expect(confirmationActive([confirmation], 'ci-1', 'steps', 'u1', 101)).toBe(false)
    expect(confirmationActive([confirmation], 'ci-1', 'sleep', 'u1', 100)).toBe(false)
    expect(confirmationActive([confirmation], 'ci-1', 'steps', 'u2', 100)).toBe(false)
  })
})
