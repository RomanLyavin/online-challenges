import React, { useCallback, useEffect, useMemo, useState } from 'react'
import { supabase } from './lib/supabase.js'
import { profileFromUser } from './lib/auth.js'
import { joinChallenge, participantName } from './lib/participation.js'
import {
  checkInDateString,
  checkInGoalId,
  checkInGoalName,
  confirmationActive,
  loadChallengeCheckIns,
  resultActual,
  resultAttachments,
  resultForGoal,
  saveCheckIn,
  toggleConfirmation,
  uploadProof,
  removeUploadedProof,
  MAX_ATTACHMENTS_PER_GOAL
} from './lib/webCheckIns.js'

function todayIso() {
  return checkInDateString(new Date())
}

function clampDate(value, min, max) {
  let result = value || min || todayIso()
  if (min && result < min) result = min
  if (max && result > max) result = max
  return result
}

function challengeCheckInMaxDate(challenge) {
  const today = todayIso()
  const deadline = challenge?.checkInDeadline || challenge?.endDate || today
  const maxAllowed = deadline < today ? deadline : today
  return clampDate(maxAllowed, challenge?.startDate || '', today)
}

function emptyGoals(goals) {
  return Object.fromEntries((goals || []).map((goal, index) => [checkInGoalId(goal, index), '']))
}

function emptyAttachments(goals) {
  return Object.fromEntries((goals || []).map((goal, index) => [checkInGoalId(goal, index), []]))
}

function ownCheckInFor(checkIns, userId, date, challengeId) {
  return (checkIns || []).find((checkin) =>
    checkin.user_id === userId &&
    checkin.challenge_id === challengeId &&
    String(checkin.checkin_date).slice(0, 10) === date
  ) || null
}

function resetFormFromCheckIn(goals, checkin) {
  const values = emptyGoals(goals)
  const attachments = emptyAttachments(goals)
  for (let index = 0; index < (goals || []).length; index++) {
    const id = checkInGoalId(goals[index], index)
    const result = resultForGoal(checkin, id)
    values[id] = result && resultActual(result) > 0 ? String(resultActual(result)).replace('.', ',') : ''
    attachments[id] = [...resultAttachments(result)]
  }
  return { values, attachments, note: checkin?.note || '' }
}

export default function ChallengeCheckInPanel({ challenge, sessionUser, isParticipant, checkInOpen }) {
  const goals = useMemo(() => challenge?.goals || [], [challenge?.goals])
  const challengeId = challenge?.id || ''
  const userId = sessionUser?.id || ''
  const profile = profileFromUser(sessionUser)
  const userName = participantName(sessionUser)
  const minDate = challenge?.startDate || ''
  const maxDate = challengeCheckInMaxDate(challenge)
  const [date, setDate] = useState(() => clampDate(todayIso(), minDate, maxDate))
  const [values, setValues] = useState(() => emptyGoals(goals))
  const [attachments, setAttachments] = useState(() => emptyAttachments(goals))
  const [note, setNote] = useState('')
  const [checkIns, setCheckIns] = useState([])
  const [confirmations, setConfirmations] = useState([])
  const [busyGoal, setBusyGoal] = useState(null)
  const [busy, setBusy] = useState(false)
  const [loading, setLoading] = useState(false)
  const [error, setError] = useState('')
  const [message, setMessage] = useState('')

  const canCheckIn = Boolean(sessionUser && isParticipant && checkInOpen)
  const ownCheckIn = useMemo(() => ownCheckInFor(checkIns, userId, date, challengeId), [checkIns, userId, date, challengeId])
  const otherCheckIns = useMemo(
    () => checkIns.filter((checkin) => checkin.user_id !== userId && String(checkin.checkin_date).slice(0, 10) === date),
    [checkIns, userId, date]
  )

  useEffect(() => {
    setDate((current) => clampDate(current, minDate, maxDate))
  }, [challengeId, minDate, maxDate])

  useEffect(() => {
    setValues(emptyGoals(goals))
    setAttachments(emptyAttachments(goals))
    setNote('')
  }, [challengeId, goals])

  const applyOwnCheckIn = useCallback((checkin) => {
    const next = resetFormFromCheckIn(goals, checkin)
    setValues(next.values)
    setAttachments(next.attachments)
    setNote(next.note)
  }, [goals])

  const refresh = useCallback(async (populateForm = false) => {
    if (!supabase || !userId || !isParticipant || !challengeId) {
      setCheckIns([])
      setConfirmations([])
      return
    }
    setLoading(true)
    try {
      const rows = await loadChallengeCheckIns(supabase, challengeId, date)
      setCheckIns(rows.checkIns)
      setConfirmations(rows.confirmations)
      if (populateForm) applyOwnCheckIn(ownCheckInFor(rows.checkIns, userId, date, challengeId))
    } catch (err) {
      setError(err?.message || 'Не удалось загрузить отметки')
    } finally {
      setLoading(false)
    }
  }, [applyOwnCheckIn, challengeId, date, isParticipant, userId])

  useEffect(() => {
    let cancelled = false
    async function load() {
      if (!supabase || !userId || !isParticipant || !challengeId) {
        setCheckIns([])
        setConfirmations([])
        return
      }
      setLoading(true)
      setError('')
      try {
        const rows = await loadChallengeCheckIns(supabase, challengeId, date)
        if (cancelled) return
        setCheckIns(rows.checkIns)
        setConfirmations(rows.confirmations)
        applyOwnCheckIn(ownCheckInFor(rows.checkIns, userId, date, challengeId))
      } catch (err) {
        if (!cancelled) setError(err?.message || 'Не удалось загрузить отметки')
      } finally {
        if (!cancelled) setLoading(false)
      }
    }
    load()
    return () => { cancelled = true }
  }, [applyOwnCheckIn, challengeId, date, isParticipant, userId])

  function setValue(goalId, value) {
    setValues((current) => ({ ...current, [goalId]: value }))
    setMessage('')
    setError('')
  }

  async function attachPhoto(goalId, file) {
    if (!file) return
    if (!canCheckIn) return setError('Сначала присоединитесь к челленджу')
    const current = attachments[goalId] || []
    if (current.length >= MAX_ATTACHMENTS_PER_GOAL) return setError(`К одной цели можно приложить не больше ${MAX_ATTACHMENTS_PER_GOAL} файлов`)
    setBusyGoal(goalId)
    setError('')
    setMessage('')
    try {
      const attachment = await uploadProof(supabase, { userId, challengeId, date, goalId, file })
      setAttachments((previous) => ({ ...previous, [goalId]: [...(previous[goalId] || []), attachment] }))
      setMessage('Фото загружено. Нажмите «Отметить», чтобы сохранить.')
    } catch (err) {
      setError(err?.message || 'Не удалось загрузить фото')
    } finally {
      setBusyGoal(null)
    }
  }

  function removeAttachment(goalId, attachmentId) {
    let removed = null
    setAttachments((current) => {
      removed = (current[goalId] || []).find((attachment) => attachment.id === attachmentId) || null
      return {
        ...current,
        [goalId]: (current[goalId] || []).filter((attachment) => attachment.id !== attachmentId)
      }
    })
    // Ранее сохранённое вложение удалим из Storage только после успешного сохранения,
    // а свежезагруженное, но не сохранённое — сразу, чтобы не оставлять сирот.
    const savedIds = new Set(
      (ownCheckIn?.results || []).flatMap((result) => (result.attachments || []).map((item) => item.id))
    )
    if (removed && !savedIds.has(removed.id)) {
      removeUploadedProof(supabase, removed)
    }
  }

  async function submitCheckIn(event) {
    event?.preventDefault()
    if (!canCheckIn) return setError('Присоединитесь к челленджу, чтобы отметиться')
    setBusy(true)
    setError('')
    setMessage('')
    try {
      const previousAttachments = (ownCheckIn?.results || [])
        .flatMap((result) => result.attachments || [])
      await joinChallenge(supabase, userId, userName, challengeId)
      await saveCheckIn(supabase, {
        challengeId,
        userId,
        date,
        values,
        attachments,
        note,
        goals,
        participantCode: profile.code || '',
        participantName: userName
      })
      const keptIds = new Set(
        Object.values(attachments).flatMap((list) => (list || []).map((item) => item.id))
      )
      for (const attachment of previousAttachments) {
        if (!keptIds.has(attachment.id)) await removeUploadedProof(supabase, attachment)
      }
      await refresh(true)
      setMessage(ownCheckIn ? 'Отметка обновлена.' : 'Отметка сохранена.')
    } catch (err) {
      setError(err?.message || 'Не удалось сохранить отметку')
    } finally {
      setBusy(false)
    }
  }

  async function confirmResult(checkin, goalId, actual) {
    if (!canCheckIn) return setError('Присоединитесь к челленджу, чтобы подтвердить результат')
    const confirmationKey = `${checkin.id}:${goalId}`
    setBusyGoal(confirmationKey)
    setError('')
    try {
      await toggleConfirmation(supabase, {
        checkinId: checkin.id,
        goalId,
        actual,
        userId,
        confirmerCode: profile.code || '',
        confirmerName: userName
      })
      await refresh(false)
    } catch (err) {
      setError(err?.message || 'Не удалось изменить подтверждение')
    } finally {
      setBusyGoal(null)
    }
  }

  return (
    <section className="checkin-panel" aria-label="Отметка участника">
      <div className="checkin-panel-head">
        <div>
          <h4>Отметиться в челлендже</h4>
          <small>Числа, фото и подтверждения других участников</small>
        </div>
        {checkInOpen ? <span className="chip">Отметки открыты</span> : <span className="chip">Отметки закрыты</span>}
      </div>

      {!sessionUser ? (
        <p className="muted">Войдите, чтобы отметиться и подтверждать результаты.</p>
      ) : !isParticipant ? (
        <p className="muted">Присоединитесь к челленджу, чтобы отметиться и подтверждать результаты.</p>
      ) : !supabase ? (
        <p className="muted">Отметки на сайте недоступны: Supabase не настроен.</p>
      ) : !checkInOpen ? (
        <p className="muted">Сейчас отметки не принимаются. Проверьте даты челленджа.</p>
      ) : (
        <>
          <form className="checkin-form" onSubmit={submitCheckIn}>
            <label className="checkin-date">
              Дата
              <input
                type="date"
                value={date}
                min={minDate || undefined}
                max={maxDate || undefined}
                onChange={(event) => setDate(clampDate(event.target.value, minDate, maxDate))}
              />
            </label>

            <div className="checkin-goals">
              {goals.map((goal, index) => {
                const goalId = checkInGoalId(goal, index)
                const goalAttachments = attachments[goalId] || []
                const photoAllowed = goal.proofType !== 'VIDEO'
                return (
                  <div className="checkin-goal" key={goalId}>
                    <div className="checkin-goal-title">
                      <span>{goal.emoji || '🎯'} {checkInGoalName(goal)}</span>
                      <small>{goal.target != null ? `Цель: ${String(goal.target).replace('.', ',')} ${goal.unit || ''}` : ''}</small>
                    </div>
                    <label>
                      Фактически{goal.unit ? ` (${goal.unit})` : ''}
                      <input
                        type="text"
                        inputMode="decimal"
                        value={values[goalId] || ''}
                        onChange={(event) => setValue(goalId, event.target.value)}
                        placeholder="0"
                      />
                    </label>
                    {photoAllowed ? (
                      <div className="checkin-photo">
                        <label className="secondary-button checkin-photo-button">
                          {busyGoal === goalId ? 'Загружаем…' : '📷 Фото'}
                          <input
                            type="file"
                            accept="image/jpeg,image/png,image/webp,image/heic,image/heif,.jpg,.jpeg,.png,.webp,.heic,.heif"
                            disabled={busyGoal === goalId || busy}
                            onChange={(event) => {
                              const file = event.target.files?.[0]
                              event.target.value = ''
                              if (file) attachPhoto(goalId, file)
                            }}
                          />
                        </label>
                        {goalAttachments.length > 0 && (
                          <div className="checkin-proofs">
                            {goalAttachments.map((attachment) => (
                              <div className="checkin-proof" key={attachment.id || attachment.storagePath || attachment.url}>
                                {attachment.url ? <img src={attachment.url} alt={attachment.fileName || 'Фото'} /> : null}
                                <span title={attachment.fileName}>{attachment.fileName || 'Фото'}</span>
                                <button type="button" onClick={() => removeAttachment(goalId, attachment.id)} aria-label="Убрать фото">×</button>
                              </div>
                            ))}
                          </div>
                        )}
                      </div>
                    ) : (
                      <small className="muted">Для этой цели нужно видео; веб-фото не засчитывается.</small>
                    )}
                  </div>
                )
              })}
            </div>

            <label className="checkin-note">
              Комментарий (необязательно)
              <textarea value={note} onChange={(event) => setNote(event.target.value)} maxLength={2000} />
            </label>

            <button className="secondary-button" type="submit" disabled={busy || busyGoal != null}>
              {busy ? 'Сохраняем…' : ownCheckIn ? 'Обновить отметку' : 'Отметить'}
            </button>
          </form>

          <div className="checkin-confirmations">
            <h4>Подтверждения других участников</h4>
            {loading ? <p className="muted">Загружаем…</p> : null}
            {!otherCheckIns.length && !loading ? <p className="muted">Пока нет чужих отметок за выбранный день.</p> : null}
            {otherCheckIns.map((checkin) => {
              const results = (checkin.results || []).filter((result) => resultActual(result) > 0)
              if (!results.length) return null
              return (
                <div className="checkin-other" key={checkin.id}>
                  <strong>{checkin.participant_name || checkin.participant_code || 'Участник'}</strong>
                  {results.map((result, index) => {
                    const resultGoalId = result.goalId || result.goal_id || checkInGoalId(goals[index], index)
                    const goal = goals.find((item, goalIndex) => checkInGoalId(item, goalIndex) === resultGoalId)
                    const actual = resultActual(result)
                    const active = confirmationActive(confirmations, checkin.id, resultGoalId, userId, actual)
                    const key = `${checkin.id}:${resultGoalId}`
                    return (
                      <div className="checkin-result" key={resultGoalId}>
                        <span>
                          {goal?.emoji || '🎯'} {goal ? checkInGoalName(goal) : resultGoalId}: {String(actual).replace('.', ',')} {goal?.unit || ''}
                          {resultAttachments(result).length ? ' · фото' : ''}
                        </span>
                        <button
                          type="button"
                          className={active ? 'checkin-confirmed' : ''}
                          disabled={busyGoal === key || busy}
                          onClick={() => confirmResult(checkin, resultGoalId, actual)}
                        >
                          {active ? 'Подтверждено' : 'Подтвердить'}
                        </button>
                      </div>
                    )
                  })}
                </div>
              )
            })}
          </div>
        </>
      )}

      {error && <p className="alert error checkin-message" role="alert">{error}</p>}
      {message && <p className="alert info checkin-message" role="status">{message}</p>}
    </section>
  )
}
