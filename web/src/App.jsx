import React, { useCallback, useEffect, useMemo, useState } from 'react'
import { checkInDeadline, isCheckInOpen, loadStandings, recentCheckIns } from './lib/data.js'
import { isSupabaseConfigured, supabase, authMessage, siteUrl } from './lib/supabase.js'
import {
  isValidEmail,
  isValidPassword,
  normalizeEmail,
  profileFromUser
} from './lib/auth.js'
import { REACTIONS, checkInId, loadReactions, toggleReaction } from './lib/reactions.js'
import {
  challengeParticipationState,
  joinChallenge,
  leaveChallenge,
  loadChartColors,
  loadParticipation,
  participantName,
  saveChartColor
} from './lib/participation.js'
import {
  CHART_COLORS,
  DEFAULT_CHART_COLOR,
  normalizeChartColor,
  participantPointsByDay,
  spreadCollidingChartYs
} from './lib/participantPoints.js'
import {
  CHALLENGE_FILTERS,
  CHALLENGE_SORT_DIRECTIONS,
  filterAndSortChallenges,
  readChallengeListPreferences,
  saveChallengeListPreferences
} from './lib/challengeFilters.js'
import ChallengeCheckInPanel from './ChallengeCheckInPanel.jsx'
import BugReportDialog from './BugReportDialog.jsx'
import { BUG_REPORT_TEXTS as BUG_REPORT_TEXT } from './lib/bugReportTexts.js'
import donateImage from './assets/donate.jpg'

const APP_VERSION = '1.6.20.1'
const SUPPORT_URL = 'https://t.tb.ru/pm_short/AOdA22MAdsS'
const TABS = [
  { id: 'home', label: 'Главная', icon: '🏠' },
  { id: 'catalog', label: 'Каталог', icon: '🎯' },
  { id: 'account', label: 'Профиль', icon: '👤' },
  { id: 'support', label: 'Поддержка', icon: '💛' },
  { id: 'about', label: 'О программе', icon: 'ℹ️' }
]

function number(value) {
  return Number.isFinite(Number(value)) ? Number(value) : 0
}

function formatNumber(value) {
  return new Intl.NumberFormat('ru-RU', { maximumFractionDigits: 1 }).format(number(value))
}

function App() {
  const [standings, setStandings] = useState(null)
  const [dataError, setDataError] = useState('')
  const [session, setSession] = useState(null)
  const [authReady, setAuthReady] = useState(!isSupabaseConfigured)
  const [route, setRoute] = useState(() => window.location.hash.slice(1) || 'home')
  const [mode, setMode] = useState('login')
  const [form, setForm] = useState({ email: '', password: '', confirm: '' })
  const [profileDraft, setProfileDraft] = useState(() => profileFromUser(null))
  const [emailDraft, setEmailDraft] = useState('')
  const [newPassword, setNewPassword] = useState('')
  const [recoveryMode, setRecoveryMode] = useState(() => {
    if (typeof window === 'undefined') return false
    const hash = window.location.hash || ''
    const search = window.location.search || ''
    const inHash = /(?:^|[#&?])type=recovery(?:&|$)/.test(hash)
    const inSearch = /(?:^|[?&])type=recovery(?:&|$)/.test(search)
    return inHash || inSearch
  })
  const [resetForm, setResetForm] = useState({ password: '', confirm: '' })
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [message, setMessage] = useState('')
  const [summary, setSummary] = useState({ counts: {}, mine: {} })
  const [participation, setParticipation] = useState([])
  const [participationTableMissing, setParticipationTableMissing] = useState(false)
  const [theme, setTheme] = useState(() => localStorage.getItem('online-challenges-theme') || 'light')
  const [bugReportOpen, setBugReportOpen] = useState(false)
  const [chartColors, setChartColors] = useState({})

  useEffect(() => {
    document.documentElement.dataset.theme = theme
    localStorage.setItem('online-challenges-theme', theme)
  }, [theme])

  useEffect(() => {
    loadStandings()
      .then(setStandings)
      .catch((err) => setDataError(err.message || 'Не удалось загрузить данные'))
  }, [])

  useEffect(() => {
    const onHash = () => setRoute(window.location.hash.slice(1) || 'home')
    window.addEventListener('hashchange', onHash)
    return () => window.removeEventListener('hashchange', onHash)
  }, [])

  useEffect(() => {
    if (!supabase) {
      setAuthReady(true)
      return undefined
    }
    supabase.auth.getSession().then(({ data }) => {
      setSession(data.session)
      setAuthReady(true)
    })
    const { data: listener } = supabase.auth.onAuthStateChange((event, nextSession) => {
      if (event === 'PASSWORD_RECOVERY') setRecoveryMode(true)
      setSession(nextSession)
      setAuthReady(true)
    })
    return () => listener.subscription.unsubscribe()
  }, [])

  useEffect(() => {
    if (session) setProfileDraft(profileFromUser(session.user))
  }, [session?.user?.id])

  const checkIns = useMemo(() => recentCheckIns(standings), [standings])
  // Счётчики реакций нужны для всех отметок, которые могут отображаться,
  // включая recent открытого челленджа (а не только 30 последних).
  const ids = useMemo(() => {
    const all = []
    for (const challenge of standings?.challenges || []) {
      if (challenge?.visibility === 'PRIVATE') continue
      for (const item of challenge?.recent || []) {
        all.push(checkInId(challenge.id, item.code, item.date))
      }
    }
    return [...new Set(all)]
  }, [standings])

  const refreshReactions = useCallback(async () => {
    if (!ids.length) return
    try {
      setSummary(await loadReactions(supabase, ids, session?.user?.id || null))
    } catch (err) {
      const text = err?.message || ''
      if (!/schema cache|relation .* does not exist/i.test(text)) setMessage(authMessage(err))
    }
  }, [ids.join('|'), session?.user?.id])

  const refreshParticipation = useCallback(async () => {
    if (!supabase) {
      setParticipation([])
      return
    }
    try {
      setParticipation(await loadParticipation(supabase, { includeUserId: !!session?.user?.id }))
      setParticipationTableMissing(false)
    } catch (err) {
      const text = err?.message || ''
      if (/schema cache|challenge_participants|relation .* does not exist/i.test(text)) {
        setParticipationTableMissing(true)
      } else {
        setMessage(authMessage(err))
      }
    }
  }, [session?.user?.id])

  useEffect(() => {
    refreshReactions()
  }, [refreshReactions, session?.user?.id])

  useEffect(() => {
    refreshParticipation()
  }, [refreshParticipation, session?.user?.id])

  useEffect(() => {
    if (!supabase) return
    let cancelled = false
    async function refreshChartColors() {
      try {
        const colors = await loadChartColors(supabase)
        if (!cancelled) setChartColors(colors)
      } catch (err) {
        const text = err?.message || ''
        if (!/schema cache|participant_settings|relation .* does not exist/i.test(text) && !cancelled) {
          setMessage(authMessage(err))
        }
      }
    }
    refreshChartColors()
    return () => { cancelled = true }
  }, [session?.user?.id])

  const renderedChartColors = useMemo(() => {
    const ownCode = profileFromUser(session?.user).code
    const ownColor = profileDraft.chartColor || profileFromUser(session?.user).chartColor
    return ownCode ? { ...chartColors, [ownCode]: ownColor } : chartColors
  }, [chartColors, profileDraft.chartColor, session?.user])

  function navigate(tab) {
    window.location.hash = tab
    setRoute(tab)
    setError('')
    setMessage('')
  }

  function updateForm(key, value) {
    setForm((current) => ({ ...current, [key]: value }))
    setError('')
  }

  async function run(action) {
    setBusy(true)
    setError('')
    try {
      await action()
    } catch (err) {
      setError(authMessage(err))
    } finally {
      setBusy(false)
    }
  }

  async function register() {
    const email = normalizeEmail(form.email)
    if (!isValidEmail(email)) return setError('Введите корректный email')
    if (!isValidPassword(form.password)) return setError('Пароль должен быть не короче 6 символов')
    if (form.password !== form.confirm) return setError('Пароли не совпадают')
    if (!supabase) return setError('Личный кабинет не настроен на этом сайте')
    await run(async () => {
      const { data, error } = await supabase.auth.signUp({
        email,
        password: form.password,
        options: {
          emailRedirectTo: siteUrl(),
          data: { display_name: (profileDraft.name || '').trim().slice(0, 120) }
        }
      })
      if (error) throw error
      setForm((current) => ({ ...current, password: '', confirm: '' }))
      if (data?.session) {
        setMessage('Аккаунт создан. Вы вошли в личный кабинет.')
        navigate('account')
      } else {
        setMessage('Проверьте почту и подтвердите регистрацию по ссылке из письма.')
      }
    })
  }

  async function login() {
    const email = normalizeEmail(form.email)
    if (!isValidEmail(email)) return setError('Введите корректный email')
    if (!supabase) return setError('Личный кабинет не настроен на этом сайте')
    await run(async () => {
      const { error: signInError } = await supabase.auth.signInWithPassword({
        email,
        password: form.password
      })
      if (signInError) throw signInError
      setMessage('Вы вошли в аккаунт')
      setForm((current) => ({ ...current, password: '', confirm: '' }))
    })
  }

  async function requestPasswordReset() {
    const email = normalizeEmail(form.email)
    if (!isValidEmail(email)) return setError('Введите корректный email')
    if (!supabase) return setError('Личный кабинет не настроен на этом сайте')
    await run(async () => {
      const { error: resetError } = await supabase.auth.resetPasswordForEmail(email, {
        redirectTo: siteUrl()
      })
      if (resetError) throw resetError
      setMode('login')
      setMessage('Если аккаунт с таким email существует, на него отправлено письмо со ссылкой для сброса пароля. Проверьте почту и папку «Спам».')
    })
  }

  async function saveRecoveredPassword() {
    if (!isValidPassword(resetForm.password)) return setError('Пароль должен быть не короче 6 символов')
    if (resetForm.password !== resetForm.confirm) return setError('Пароли не совпадают')
    if (!supabase) return setError('Личный кабинет не настроен на этом сайте')
    await run(async () => {
      const { error: updateError } = await supabase.auth.updateUser({ password: resetForm.password })
      if (updateError) throw updateError
      setResetForm({ password: '', confirm: '' })
      setRecoveryMode(false)
      try {
        window.history.replaceState(null, '', `${window.location.pathname}#account`)
      } catch { /* ignore */ }
      setRoute('account')
      setMessage('Пароль обновлён. Теперь можно войти с новым паролем.')
    })
  }

  function leaveRecovery() {
    setRecoveryMode(false)
    setResetForm({ password: '', confirm: '' })
    setError('')
    navigate(session ? 'account' : 'home')
  }

  async function changeEmail() {
    const email = normalizeEmail(emailDraft)
    if (!isValidEmail(email)) return setError('Введите корректный email')
    if (!supabase || !session) return setError('Войдите в аккаунт')
    if (email === normalizeEmail(session.user.email || '')) {
      return setError('Этот email уже привязан к аккаунту')
    }
    await run(async () => {
      const { error: changeError } = await supabase.auth.updateUser(
        { email },
        { emailRedirectTo: siteUrl() }
      )
      if (changeError) throw changeError
      setEmailDraft('')
      setMessage('Письмо для подтверждения нового email отправлено. Откройте ссылку из письма, чтобы завершить смену адреса.')
    })
  }

  async function saveProfile() {
    const displayName = String(profileDraft.name || '').trim().slice(0, 120)
    const participantCode = String(profileDraft.code || '').trim().toUpperCase().slice(0, 80)
    if (!displayName) return setError('Введите имя')
    if (participantCode && !/^[A-Z0-9_-]{3,80}$/.test(participantCode)) {
      return setError('Код участника: 3–80 символов A-Z, 0-9, _ или -')
    }
    await run(async () => {
      const previousCode = profileFromUser(session?.user).code
      const chartColor = normalizeChartColor(profileDraft.chartColor, DEFAULT_CHART_COLOR)
      const { data, error: updateError } = await supabase.auth.updateUser({
        data: {
          display_name: displayName,
          participant_code: participantCode,
          chart_color: chartColor
        }
      })
      if (updateError) throw updateError
      const updatedUser = data?.user || { ...session.user, user_metadata: { ...(session.user?.user_metadata || {}), display_name: displayName, participant_code: participantCode, chart_color: chartColor } }
      await saveChartColor(supabase, updatedUser, chartColor, { updateMetadata: false })
      setChartColors((current) => {
        const next = { ...current }
        if (previousCode && previousCode !== participantCode) delete next[previousCode]
        if (participantCode) next[participantCode] = chartColor
        return next
      })
      setProfileDraft((current) => ({ ...current, name: displayName, code: participantCode, chartColor }))
      setMessage('Профиль сохранён')
    })
  }

  async function savePassword() {
    if (!isValidPassword(newPassword)) return setError('Пароль должен быть не короче 6 символов')
    await run(async () => {
      const { error: updateError } = await supabase.auth.updateUser({ password: newPassword })
      if (updateError) throw updateError
      setNewPassword('')
      setMessage('Пароль обновлён')
    })
  }

  async function signOut() {
    await run(async () => {
      await supabase.auth.signOut()
      setProfileDraft(profileFromUser(null))
      setMessage('Вы вышли из аккаунта')
    })
  }

  async function react(item, type, challenge) {
    if (!session) {
      setError('Войдите, чтобы оставить реакцию')
      navigate('account')
      return
    }
    const profile = profileFromUser(session.user)
    const ownCode = profile.code
    if (ownCode && item.code === ownCode) {
      setError('Нельзя ставить реакцию на свою отметку')
      return
    }
    if (!isCheckInOpen(challenge)) {
      setError(challenge?.status === 'FINISHED'
        ? 'В завершённом челлендже реакции недоступны'
        : 'Реакции доступны только в дни челленджа')
      return
    }
    const challengeInfo = challenge || (standings?.challenges || []).find((c) => c.id === item.challengeId)
    const joinedFromWeb = (participation || []).some(
      (row) => row.challenge_id === item.challengeId && row.user_id === session.user.id
    )
    const joinedFromStandings = Boolean(
      profile.code && (challengeInfo?.participants || []).some((p) => p.code === profile.code)
    )
    if (!joinedFromWeb && !joinedFromStandings) {
      setError('Реакции могут ставить только участники этого челленджа')
      return
    }
    await run(async () => {
      await toggleReaction(supabase, session.user.id, checkInId(item.challengeId, item.code, item.date), type)
      await refreshReactions()
    })
  }

  async function join(challengeId) {
    if (!session) {
      setError('Войдите, чтобы присоединиться к челленджу')
      navigate('account')
      return
    }
    await run(async () => {
      const name = participantName(session.user)
      await joinChallenge(supabase, session.user.id, name, challengeId)
      await refreshParticipation()
      setMessage('Вы присоединились к челленджу')
    })
  }

  async function leave(challengeId) {
    if (!session) {
      setError('Войдите, чтобы выйти из челленджа')
      navigate('account')
      return
    }
    await run(async () => {
      await leaveChallenge(supabase, session.user.id, challengeId)
      await refreshParticipation()
      setMessage('Вы вышли из челленджа')
    })
  }

  const challengeMatch = route.match(/^challenge\/([^/]+)$/)
  let selectedChallengeId = ''
  if (challengeMatch) {
    try { selectedChallengeId = decodeURIComponent(challengeMatch[1]) } catch { selectedChallengeId = challengeMatch[1] }
  }
  const selectedChallenge = selectedChallengeId
    ? (standings?.challenges || []).find((challenge) => challenge.id === selectedChallengeId)
    : null
  const baseTab = selectedChallenge ? 'challenge' : TABS.some((item) => item.id === route) ? route : 'home'
  const tab = recoveryMode ? 'account' : baseTab
  const repoUrl = standings?.repoUrl || 'https://github.com/RomanLyavin/online-challenges'
  const pagesUrl = standings?.pagesUrl || 'https://romanlyavin.github.io/online-challenges/'

  useEffect(() => {
    const titles = {
      home: 'Онлайн-челленджи — бесплатно в вебе и на Android',
      catalog: 'Каталог активностей — онлайн-челленджи по шагам, сну и спорту',
      account: 'Личный кабинет — Онлайн челленджи',
      support: 'Поддержать проект — Онлайн челленджи',
      about: 'О программе — Онлайн челленджи'
    }
    const descriptions = {
      home: 'Бесплатные онлайн-челленджи и соревнования по шагам, сну, бегу и тренировкам: цели, подтверждения, рейтинг, награды и медали в веб-версии и Android.',
      catalog: 'Каталог активностей онлайн-челленджей: шаги, сон, пробежка, отжимания, планка, пресс, танцы, футбол, лыжи, коньки и другие цели.',
      account: 'Личный кабинет «Онлайн челленджи»: профиль, челленджи, отметки, награды и медали.',
      support: 'Поддержать бесплатный проект «Онлайн челленджи».',
      about: 'О приложении и сайте «Онлайн челленджи»: бесплатные челленджи по активности для Android и веба.'
    }
    const title = selectedChallenge
      ? `${selectedChallenge.title} — онлайн-челлендж | Онлайн челленджи`
      : titles[tab] || titles.home
    const description = selectedChallenge
      ? `Онлайн-челлендж «${selectedChallenge.title}»: цели, участники, рейтинг, отметки и медали на сайте «Онлайн челленджи».`
      : descriptions[tab] || descriptions.home
    document.title = title
    const meta = document.querySelector('meta[name="description"]')
    if (meta) meta.setAttribute('content', description)
    const ogTitle = document.querySelector('meta[property="og:title"]')
    if (ogTitle) ogTitle.setAttribute('content', title)
    const ogDescription = document.querySelector('meta[property="og:description"]')
    if (ogDescription) ogDescription.setAttribute('content', description)
  }, [tab, selectedChallenge?.id, selectedChallenge?.title])

  return (
    <div className="app-shell">
      <header className="topbar">
        <div className="topbar-inner">
          <button className="brand" onClick={() => navigate('home')} type="button">
            <span className="brand-mark">✓</span>
            <span>
              <strong>Онлайн челленджи</strong>
              <small>версия {APP_VERSION}</small>
            </span>
          </button>
          <div className="topbar-actions">
            <button
              className="icon-button"
              type="button"
              onClick={() => setTheme(theme === 'dark' ? 'light' : 'dark')}
              aria-label="Переключить тему"
            >
              {theme === 'dark' ? '☀️' : '🌙'}
            </button>
            <a className="icon-button" href={repoUrl} target="_blank" rel="noreferrer" aria-label="GitHub">⌘</a>
          </div>
        </div>
      </header>

      <main className="content">
        {error && <div className="alert error" role="alert">{error}</div>}
        {message && <div className="alert info" role="status">{message}</div>}
        {dataError && <div className="alert error" role="alert">{dataError}</div>}

        {!recoveryMode && selectedChallenge && (
          <section className="challenge-detail">
            <button className="text-button" type="button" onClick={() => navigate('home')}>← Назад к челленджам</button>
            <ChallengeCard
              key={selectedChallenge.id}
              challenge={selectedChallenge}
              summary={summary}
              participation={participation}
              participationTableMissing={participationTableMissing}
              sessionUser={session?.user}
              onReact={react}
              onJoin={join}
              onLeave={leave}
              chartColors={renderedChartColors}
              detail
            />
          </section>
        )}
        {!selectedChallenge && tab === 'home' && (
          <HomeView
            key={session?.user?.id || profileFromUser(session?.user).code || 'anonymous'}
            standings={standings}
            checkIns={checkIns}
            summary={summary}
            participation={participation}
            participationTableMissing={participationTableMissing}
            sessionUser={session?.user}
            onReact={react}
            onJoin={join}
            onLeave={leave}
            onOpen={(id) => navigate(`challenge/${encodeURIComponent(id)}`)}
            chartColors={renderedChartColors}
            onAccount={() => navigate('account')}
          />
        )}
        {!selectedChallenge && tab === 'catalog' && <CatalogView standings={standings} />}
        {tab === 'account' && (
          <AccountView
            session={session}
            authReady={authReady}
            mode={mode}
            setMode={(next) => { setMode(next); setError(''); setMessage('') }}
            form={form}
            updateForm={updateForm}
            busy={busy}
            profileDraft={profileDraft}
            setProfileDraft={setProfileDraft}
            emailDraft={emailDraft}
            setEmailDraft={setEmailDraft}
            newPassword={newPassword}
            setNewPassword={setNewPassword}
            recoveryMode={recoveryMode}
            resetForm={resetForm}
            setResetForm={setResetForm}
            handlers={{
              register,
              login,
              requestPasswordReset,
              saveRecoveredPassword,
              leaveRecovery,
              changeEmail,
              saveProfile,
              savePassword,
              signOut,
              onBugReport: () => setBugReportOpen(true)
            }}
          />
        )}
        {tab === 'support' && <SupportView />}
        {tab === 'about' && (
          <AboutView
            repoUrl={repoUrl}
            pagesUrl={pagesUrl}
            onSupport={() => navigate('support')}
          />
        )}
        <SiteFooter repoUrl={repoUrl} />
      </main>

      <nav className="bottom-nav" aria-label="Разделы">
        {TABS.map((item) => (
          <button
            key={item.id}
            type="button"
            className={tab === item.id ? 'nav-item active' : 'nav-item'}
            onClick={() => navigate(item.id)}
          >
            <span aria-hidden="true">{item.icon}</span>
            <small>{item.label}</small>
          </button>
        ))}
      </nav>

      {bugReportOpen && (
        <BugReportDialog
          version={APP_VERSION}
          mode={tab}
          settings={{ theme, signedIn: Boolean(session) }}
          onClose={() => setBugReportOpen(false)}
        />
      )}
    </div>
  )
}

function HomeView({ standings, checkIns, summary, participation, participationTableMissing, sessionUser, onReact, onJoin, onLeave, onOpen, chartColors, onAccount }) {
  const userKey = sessionUser?.id || profileFromUser(sessionUser).code || sessionUser?.email || 'anonymous'
  const preferencesStorage = typeof window === 'undefined' ? null : window.localStorage
  const [savedPreferences] = useState(() => readChallengeListPreferences(preferencesStorage, userKey))
  const [challengeFilter, setChallengeFilter] = useState(savedPreferences.filter || 'active')
  const [sortDirection, setSortDirection] = useState(savedPreferences.sortDirection)
  const [favoriteChallengeIds, setFavoriteChallengeIds] = useState(savedPreferences.favoriteChallengeIds)
  const [filterRestored, setFilterRestored] = useState(savedPreferences.filter !== null)
  const favoriteIdSet = useMemo(() => new Set(favoriteChallengeIds), [favoriteChallengeIds])

  useEffect(() => {
    if (filterRestored || !standings) return
    const hasFavorite = (standings.challenges || []).some((challenge) => challenge && favoriteIdSet.has(challenge.id))
    setChallengeFilter(hasFavorite ? 'favorites' : 'active')
    setFilterRestored(true)
  }, [standings, filterRestored, favoriteIdSet])

  useEffect(() => {
    if (!filterRestored) return
    saveChallengeListPreferences(preferencesStorage, userKey, {
      favoriteChallengeIds,
      filter: challengeFilter,
      sortDirection
    })
  }, [preferencesStorage, userKey, filterRestored, favoriteChallengeIds, challengeFilter, sortDirection])

  if (!standings) return <Loading />
  const users = [...(standings.users || [])]
    .filter((user) => number(user.points) > 0)
    .sort((a, b) => number(b.points) - number(a.points))
    .slice(0, 5)
  const totals = standings.totals || {}
  const totalPoints = (standings.users || []).reduce((sum, user) => sum + number(user.points), 0)
  const challenges = filterAndSortChallenges(standings.challenges || [], challengeFilter, sortDirection, favoriteChallengeIds)

  function toggleFavorite(challengeId, checked) {
    setFavoriteChallengeIds((current) => {
      const id = String(challengeId || '')
      if (!id) return current
      if (checked) return current.includes(id) ? current : [...current, id]
      return current.filter((item) => item !== id)
    })
  }

  return (
    <>
      <section className="hero-card">
        <div>
          <span className="chip">Общий рейтинг</span>
          <h1>Каждый день — шаг к цели</h1>
          <p>Ставьте измеримые цели, отмечайте результат и поддерживайте других участников.</p>
          <button className="primary-button" type="button" onClick={onAccount}>
            Личный кабинет
          </button>
        </div>
        <div className="hero-stats">
          <Stat value={number(totals.users)} label="участников" />
          <Stat value={number(totals.challenges)} label="челленджей" />
          <Stat value={formatNumber(totalPoints)} label="баллов" />
        </div>
      </section>

      <section>
        <SectionTitle title="Рейтинг" subtitle="По баллам за все челленджи" />
        <div className="card list-card">
          {users.map((user, index) => (
            <div className="leader-row" key={user.code}>
              <span className="place">{index + 1}</span>
              <Avatar name={user.name} url={user.avatarUrl} />
              <div className="grow">
                <strong>{user.name}</strong>
                <small>{user.challenges || 0} челленджей · {user.gold || 0}🥇 {user.silver || 0}🥈 {user.bronze || 0}🥉</small>
              </div>
              <b>{formatNumber(user.points)}</b>
            </div>
          ))}
          {!users.length && <Empty text="Рейтинг пока пуст" />}
        </div>
      </section>

      <section>
        <SectionTitle title="Челленджи" subtitle="Открытые и приватные" />
        <div className="challenge-controls">
          <div className="filter-row" role="group" aria-label="Отбор челленджей">
            {CHALLENGE_FILTERS.map((filter) => (
              <button
                key={filter.id}
                type="button"
                className={challengeFilter === filter.id ? 'filter-button active' : 'filter-button'}
                onClick={() => setChallengeFilter(filter.id)}
              >
                {filter.label}
              </button>
            ))}
          </div>
          <label className="sort-control" title="Сортировка по дате окончания">
            Сортировка
            <select value={sortDirection} onChange={(event) => setSortDirection(event.target.value)} aria-label="Сортировка по возрастанию или убыванию">
              {CHALLENGE_SORT_DIRECTIONS.map((direction) => (
                <option key={direction.id} value={direction.id}>{direction.label}</option>
              ))}
            </select>
          </label>
        </div>
        <div className="challenge-grid">
          {challenges.map((challenge) => (
            <ChallengeCard
              key={challenge.id}
              challenge={challenge}
              summary={summary}
              participation={participation}
              participationTableMissing={participationTableMissing}
              sessionUser={sessionUser}
              onReact={onReact}
              onJoin={onJoin}
              onLeave={onLeave}
              onOpen={onOpen}
              chartColors={chartColors || {}}
              favorite={favoriteIdSet.has(challenge.id)}
              onFavoriteToggle={(checked) => toggleFavorite(challenge.id, checked)}
            />
          ))}
          {!challenges.length && <Empty text="Челленджей по этому отбору нет" />}
        </div>
      </section>

      {!!checkIns.length && (
        <section>
          <SectionTitle title="Последние отметки" subtitle="Реакции доступны после входа" />
          <div className="card list-card">
            {checkIns.map((item, index) => (
              <RecentRow
                key={`${item.challengeId}-${item.code}-${item.date}-${index}`}
                item={item}
                summary={summary}
                participation={participation}
                participationTableMissing={participationTableMissing}
                sessionUser={sessionUser}
                challenge={(standings.challenges || []).find((c) => c.id === item.challengeId)}
                onReact={onReact}
              />
            ))}
          </div>
        </section>
      )}
    </>
  )
}

function chartVisibilityKey(challengeId) {
  return `online-challenges-chart-visible:${challengeId || 'challenge'}`
}

function readChartVisible(challengeId) {
  try {
    return window.localStorage.getItem(chartVisibilityKey(challengeId)) !== 'false'
  } catch {
    return true
  }
}

function ParticipantPointsChart({ challenge, chartColors = {} }) {
  const chart = participantPointsByDay(challenge, 5, chartColors)
  if (!chart.dates.length || !chart.series.length) return null

  const width = Math.max(320, chart.dates.length * 34)
  const height = 180
  const left = 28
  const right = 10
  const top = 12
  const bottom = 28
  const plotWidth = width - left - right
  const plotHeight = height - top - bottom
  const maxPoints = Math.max(1, chart.maxPoints)
  const x = (index) => chart.dates.length === 1
    ? left + plotWidth / 2
    : left + (index / (chart.dates.length - 1)) * plotWidth
  const y = (value) => top + plotHeight - (value / maxPoints) * plotHeight
  // Точки с одинаковым баллом за день получают небольшой вертикальный
  // разброс, иначе линии и цвета участников накладываются друг на друга.
  const pointYs = chart.dates.map((_, index) =>
    spreadCollidingChartYs(
      chart.series.map((participant) => y(participant.points[index])),
      8,
      top,
      top + plotHeight
    )
  )

  return (
    <section className="participant-chart" aria-label="График баллов участников по дням">
      <div className="participant-chart-title">
        <strong>Баллы по дням</strong>
        <small>до 5 участников</small>
      </div>
      <div className="participant-chart-scroll">
        <svg
          viewBox={`0 0 ${width} ${height}`}
          style={{ width, maxWidth: 'none', height }}
          role="img"
          aria-label="Сколько баллов получил каждый участник за каждый день"
        >
          <line x1={left} y1={top + plotHeight} x2={width - right} y2={top + plotHeight} className="chart-axis" />
          <line x1={left} y1={top} x2={left} y2={top + plotHeight} className="chart-axis" />
          <text x="0" y={top + 4} className="chart-label">{maxPoints}</text>
          <text x="0" y={top + plotHeight} className="chart-label">0</text>
          {chart.series.map((participant, seriesIndex) => {
            const color = participant.color
            const points = participant.points
              .map((_, index) => `${x(index)},${pointYs[index][seriesIndex]}`)
              .join(' ')
            return (
              <polyline
                key={participant.code}
                points={points}
                fill="none"
                stroke={color}
                strokeWidth="2"
                strokeLinejoin="round"
                strokeLinecap="round"
              />
            )
          })}
          {chart.series.map((participant, seriesIndex) => (
            <g key={participant.code} color={participant.color}>
              {participant.points.map((value, index) => (
                <circle key={`${participant.code}-${chart.dates[index]}`} cx={x(index)} cy={pointYs[index][seriesIndex]} r="3" fill={participant.color}>
                  <title>{participant.name} · {chart.dates[index]}: {value}</title>
                </circle>
              ))}
            </g>
          ))}
          {chart.dates.map((date, index) => (
            <text key={date} x={x(index)} y={height - 8} textAnchor="middle" className="chart-label">
              {date.slice(5)}
            </text>
          ))}
        </svg>
      </div>
      <div className="participant-chart-legend">
        {chart.series.map((participant) => (
          <span key={participant.code} title={participant.name}>
            <i style={{ background: participant.color }} />
            {participant.name}
          </span>
        ))}
      </div>
    </section>
  )
}

function ChallengeCard({ challenge, summary, participation, participationTableMissing, sessionUser, onReact, onJoin, onLeave, onOpen, chartColors = {}, detail = false, favorite = false, onFavoriteToggle = null }) {
  const isPrivate = challenge.visibility === 'PRIVATE'
  const ownCode = profileFromUser(sessionUser).code
  const {
    joinedWeb,
    canLeave,
    isJoined,
    isParticipant
  } = challengeParticipationState(challenge, participation, sessionUser, ownCode)
  const participantCount = (challenge.participantCount ?? (challenge.participants || []).length) + joinedWeb.length
  const checkInOpen = isCheckInOpen(challenge)
  const [showChart, setShowChart] = useState(() => readChartVisible(challenge.id))
  const setChartVisible = (visible) => {
    setShowChart(visible)
    try { window.localStorage.setItem(chartVisibilityKey(challenge.id), String(visible)) } catch { /* ignore */ }
  }
  return (
    <article className="card challenge-card">
      <div className="challenge-head">
        <div>
          <span className={isPrivate ? 'chip chip-private' : 'chip'}>{isPrivate ? 'Приватный' : challenge.statusLabel || challenge.status}</span>
          <h3>
            {onOpen ? (
              <button className="challenge-title-button" type="button" onClick={() => onOpen(challenge.id)}>{challenge.title}</button>
            ) : challenge.title}
          </h3>
          {challenge.description && <p>{challenge.description}</p>}
          {challenge.status === 'FINISHED' && isCheckInOpen(challenge) && (
            <small className="muted">Отметки за последний день принимаются до {checkInDeadline(challenge)}.</small>
          )}
          {onFavoriteToggle && (
            <label
              className="favorite-toggle"
              onClick={(event) => event.stopPropagation()}
            >
              <input
                type="checkbox"
                checked={favorite}
                onChange={(event) => onFavoriteToggle(event.target.checked)}
              />
              Избранное
            </label>
          )}
        </div>
        <b className="points">{formatNumber(participantCount)} уч.</b>
      </div>
      {!isPrivate && challenge.status !== 'FINISHED' && (
        <div className="join-row">
          {participationTableMissing ? (
            <small className="muted">Вступление с сайта появится после настройки Supabase.</small>
          ) : isJoined ? (
            <>
              <span className="chip">Вы участвуете</span>
              {canLeave && <button className="text-button" type="button" onClick={() => onLeave(challenge.id)}>Выйти</button>}
            </>
          ) : (
            <button className="secondary-button" type="button" onClick={() => onJoin(challenge.id)}>
              {sessionUser ? 'Присоединиться' : 'Войти, чтобы присоединиться'}
            </button>
          )}
          {!participationTableMissing && !!joinedWeb.length && (
            <small className="muted">На сайте: {joinedWeb.map((item) => item.user_name || 'Участник').join(', ')}</small>
          )}
        </div>
      )}
      {!isPrivate && (
        <>
          <div className="goal-row">
            {(challenge.goals || []).map((goal, index) => (
              <span className="goal-chip" key={`${goal.name}-${index}`}>
                {goal.emoji} {goal.name} · {formatNumber(goal.target)} {goal.unit}
              </span>
            ))}
          </div>
          <div className="podium">
            {(challenge.podium || []).map((entry) => (
              <span key={entry.code}>{entry.medal} {entry.name} · {formatNumber(entry.points)}</span>
            ))}
          </div>
          {detail && (
            <ChallengeCheckInPanel
              challenge={challenge}
              sessionUser={sessionUser}
              isParticipant={isParticipant}
              checkInOpen={checkInOpen}
            />
          )}
          <label className="participant-chart-toggle">
            <input type="checkbox" checked={showChart} onChange={(event) => setChartVisible(event.target.checked)} />
            Показывать график
          </label>
          {showChart && <ParticipantPointsChart challenge={challenge} chartColors={chartColors} />}
          <div className="recent-block">
            {(challenge.recent || []).slice(0, 3).map((item, index) => (
              <RecentRow
                key={`${item.code}-${item.date}-${index}`}
                item={{ ...item, challengeId: challenge.id }}
                summary={summary}
                participation={participation}
                participationTableMissing={participationTableMissing}
                sessionUser={sessionUser}
                challenge={challenge}
                onReact={onReact}
                compact
              />
            ))}
          </div>
        </>
      )}
      {isPrivate && <p className="muted">Видно только имя, очки и место участников.</p>}
    </article>
  )
}

function RecentRow({ item, summary, participation, participationTableMissing, sessionUser, challenge, onReact, compact }) {
  const id = item.checkInId || checkInId(item.challengeId, item.code, item.date)
  const counts = summary.counts[id] || {}
  const mine = summary.mine[id]
  const ownCode = profileFromUser(sessionUser).code
  const joinedFromWeb = Boolean(sessionUser && (participation || []).some(
    (row) => row.challenge_id === item.challengeId && row.user_id === sessionUser.id
  ))
  const joinedFromStandings = Boolean(
    ownCode && (challenge?.participants || []).some((p) => p.code === ownCode)
  )
  const joined = joinedFromWeb || joinedFromStandings
  const isOwn = Boolean(ownCode && item.code === ownCode)
  const canReact = !participationTableMissing && joined && !isOwn && isCheckInOpen(challenge)
  return (
    <div className={compact ? 'recent-row compact' : 'recent-row'}>
      <div className="grow">
        <strong>{item.name || item.code}</strong>
        <small>{item.date}{item.challengeTitle ? ` · ${item.challengeTitle}` : ''}</small>
        <div className="result-row">
          {(item.results || []).map((result, index) => (
            <span className={result.completed ? 'result done' : 'result'} key={`${result.goal}-${index}`}>
              {result.emoji} {result.goal}: {formatNumber(result.actual)}/{formatNumber(result.target)} {result.unit}
            </span>
          ))}
        </div>
      </div>
      <div className="reactions">
        {REACTIONS.map((reaction) => (
          <button
            key={reaction.key}
            type="button"
            title={reaction.label}
            disabled={!canReact}
            className={mine === reaction.key ? 'reaction selected' : 'reaction'}
            onClick={() => onReact(item, reaction.key, challenge)}
          >
            {reaction.emoji}<small>{counts[reaction.key] || 0}</small>
          </button>
        ))}
      </div>
    </div>
  )
}

function CatalogView({ standings }) {
  if (!standings) return <Loading />
  const goals = new Map()
  for (const challenge of standings.challenges || []) {
    if (challenge.visibility === 'PRIVATE') continue
    for (const goal of challenge.goals || []) {
      if (!goals.has(goal.name)) goals.set(goal.name, goal)
    }
  }
  return (
    <section>
      <SectionTitle title="Каталог активностей" subtitle="Цели, которые используют участники" />
      <div className="catalog-grid">
        {[...goals.values()].map((goal, index) => (
          <div className="card catalog-item" key={`${goal.name}-${index}`}>
            <span className="catalog-emoji">{goal.emoji || '🎯'}</span>
            <div>
              <strong>{goal.name}</strong>
              <small>Цель: {formatNumber(goal.target)} {goal.unit}</small>
            </div>
          </div>
        ))}
      </div>
      {!goals.size && <Empty text="Активностей пока нет" />}
    </section>
  )
}

function readableChartTextColor(hexColor) {
  const hex = String(hexColor || '').replace('#', '')
  if (!/^[0-9a-f]{6}$/i.test(hex)) return '#111827'
  const red = parseInt(hex.slice(0, 2), 16) / 255
  const green = parseInt(hex.slice(2, 4), 16) / 255
  const blue = parseInt(hex.slice(4, 6), 16) / 255
  return 0.299 * red + 0.587 * green + 0.114 * blue > 0.55 ? '#111827' : '#ffffff'
}

function ChartColorChoice({ selectedColor, onColorSelected }) {
  const current = normalizeChartColor(selectedColor, DEFAULT_CHART_COLOR)
  const [hexDraft, setHexDraft] = useState(current)
  useEffect(() => setHexDraft(current), [current])

  const trimmedDraft = hexDraft.trim().toLowerCase()
  const validDraft = /^#[0-9a-f]{6}$/.test(trimmedDraft)
  const fieldColor = validDraft ? trimmedDraft : current
  const invalid = hexDraft.trim().length > 0 && !validDraft

  function chooseColor(color) {
    const normalized = color.trim().toLowerCase()
    if (!/^#[0-9a-f]{6}$/.test(normalized)) return
    setHexDraft(normalized)
    onColorSelected(normalized)
  }

  return (
    <div className="chart-color-choice">
      <div className="chart-color-presets" aria-label="Предустановленные цвета">
        {CHART_COLORS.map((color) => (
          <button
            key={color}
            type="button"
            className={current === color ? 'chart-color-preset active' : 'chart-color-preset'}
            style={{ backgroundColor: color }}
            title={color}
            aria-label={`Выбрать ${color}`}
            aria-pressed={current === color}
            onClick={() => chooseColor(color)}
          />
        ))}
      </div>
      <label className="chart-color-label">Свой цвет #RRGGBB
        <input
          type="text"
          value={hexDraft}
          placeholder="#RRGGBB"
          aria-invalid={invalid}
          style={{
            backgroundColor: fieldColor,
            color: readableChartTextColor(fieldColor),
            borderColor: invalid ? '#dc2626' : undefined
          }}
          onChange={(event) => {
            const input = event.target.value
            setHexDraft(input)
            const normalized = input.trim().toLowerCase()
            if (/^#[0-9a-f]{6}$/.test(normalized)) onColorSelected(normalized)
          }}
        />
      </label>
    </div>
  )
}

function AccountView(props) {
  const {
    session, authReady, mode, setMode, form, updateForm, busy,
    profileDraft, setProfileDraft, emailDraft, setEmailDraft,
    newPassword, setNewPassword, recoveryMode, resetForm, setResetForm, handlers
  } = props

  if (!authReady) return <Loading />
  if (!isSupabaseConfigured) {
    return (
      <section className="card account-card">
        <h2>Личный кабинет</h2>
        <p className="muted">На этом сайте не задан адрес Supabase. Публичный рейтинг доступен без входа.</p>
      </section>
    )
  }

  if (recoveryMode) {
    return (
      <section className="card account-card">
        <h2>Новый пароль</h2>
        {session ? (
          <>
            <p className="muted">Придумайте новый пароль для {session.user.email}.</p>
            <label>Новый пароль
              <input
                type="password"
                autoComplete="new-password"
                value={resetForm.password}
                onChange={(event) => setResetForm((current) => ({ ...current, password: event.target.value }))}
              />
            </label>
            <label>Повторите пароль
              <input
                type="password"
                autoComplete="new-password"
                value={resetForm.confirm}
                onChange={(event) => setResetForm((current) => ({ ...current, confirm: event.target.value }))}
              />
            </label>
            <button className="primary-button" type="button" disabled={busy} onClick={handlers.saveRecoveredPassword}>
              Сохранить новый пароль
            </button>
          </>
        ) : (
          <p className="muted">Ссылка для сброса пароля недействительна или истекла. Запросите новое письмо на странице входа.</p>
        )}
        <button className="text-button" type="button" onClick={handlers.leaveRecovery}>
          {session ? 'Перейти в личный кабинет' : 'Ко входу'}
        </button>
      </section>
    )
  }

  if (!session) {
    return (
      <AuthPanel
        mode={mode}
        setMode={setMode}
        form={form}
        updateForm={updateForm}
        busy={busy}
        handlers={handlers}
      />
    )
  }

  return (
    <section className="account-layout">
      <div className="card profile-card">
        <div className="profile-head">
          <Avatar name={profileDraft.name || session.user.email} large />
          <div className="grow">
            <h2>{profileDraft.name || 'Участник'}</h2>
            <p className="muted">{session.user.email}</p>
            {!!profileDraft.code && <span className="chip">Код: {profileDraft.code}</span>}
          </div>
        </div>
        <h3>Профиль</h3>
        <label>Имя
          <input value={profileDraft.name} onChange={(event) => setProfileDraft({ ...profileDraft, name: event.target.value })} />
        </label>
        <label>Код участника
          <input value={profileDraft.code} onChange={(event) => setProfileDraft({ ...profileDraft, code: event.target.value.toUpperCase() })} />
        </label>
        <div className="chart-color-section">
          <span className="chart-color-heading">Цвет графика</span>
          <ChartColorChoice
            selectedColor={profileDraft.chartColor || DEFAULT_CHART_COLOR}
            onColorSelected={(chartColor) => setProfileDraft((current) => ({ ...current, chartColor }))}
          />
        </div>
        <button className="primary-button" type="button" disabled={busy} onClick={handlers.saveProfile}>Сохранить профиль</button>
        <button className="secondary-button" type="button" onClick={handlers.onBugReport}>{BUG_REPORT_TEXT.button}</button>
        <hr />
        <h3>Безопасность</h3>
        <label>Новый пароль
          <input type="password" value={newPassword} onChange={(event) => setNewPassword(event.target.value)} />
        </label>
        <button className="secondary-button" type="button" disabled={busy} onClick={handlers.savePassword}>Обновить пароль</button>
        <label>Новый email
          <input
            type="email"
            value={emailDraft}
            autoComplete="email"
            placeholder={session.user.email || ''}
            onChange={(event) => setEmailDraft(event.target.value)}
          />
        </label>
        <button className="secondary-button" type="button" disabled={busy} onClick={handlers.changeEmail}>Изменить email</button>
        <small className="muted">На новый адрес придёт письмо со ссылкой — откройте её, чтобы подтвердить смену. Если включено двойное подтверждение, понадобятся письма на старый и новый адрес.</small>
        <button className="text-button" type="button" onClick={handlers.signOut}>Выйти из аккаунта</button>
      </div>
    </section>
  )
}

function AuthPanel({ mode, setMode, form, updateForm, busy, handlers }) {
  const tabs = [
    { id: 'login', label: 'Вход' },
    { id: 'register', label: 'Регистрация' }
  ]

  if (mode === 'forgot') {
    return (
      <section className="card account-card">
        <h2>Восстановление пароля</h2>
        <p className="muted">Укажите email аккаунта — на него придёт письмо со ссылкой для установки нового пароля.</p>
        <Field label="Email" type="email" value={form.email} onChange={(value) => updateForm('email', value)} />
        <button className="primary-button" type="button" disabled={busy} onClick={handlers.requestPasswordReset}>Отправить письмо</button>
        <button className="text-button" type="button" onClick={() => setMode('login')}>Назад ко входу</button>
      </section>
    )
  }

  return (
    <section className="card account-card">
      <h2>{mode === 'register' ? 'Регистрация' : 'Вход'}</h2>
      <div className="auth-tabs">
        {tabs.map((tab) => (
          <button
            key={tab.id}
            type="button"
            className={mode === tab.id ? 'auth-tab active' : 'auth-tab'}
            onClick={() => setMode(tab.id)}
          >
            {tab.label}
          </button>
        ))}
      </div>

      {mode === 'login' && (
        <>
          <Field label="Email" type="email" value={form.email} onChange={(value) => updateForm('email', value)} />
          <Field label="Пароль" type="password" value={form.password} onChange={(value) => updateForm('password', value)} />
          <button className="primary-button" type="button" disabled={busy} onClick={handlers.login}>Войти</button>
          <button className="text-button" type="button" onClick={() => setMode('forgot')}>Забыл пароль?</button>
        </>
      )}

      {mode === 'register' && (
        <>
          <Field label="Email" type="email" value={form.email} onChange={(value) => updateForm('email', value)} />
          <Field label="Пароль" type="password" value={form.password} onChange={(value) => updateForm('password', value)} />
          <Field label="Повторите пароль" type="password" value={form.confirm} onChange={(value) => updateForm('confirm', value)} />
          <button className="primary-button" type="button" disabled={busy} onClick={handlers.register}>Зарегистрироваться</button>
        </>
      )}
    </section>
  )
}

function SupportView() {
  return (
    <section className="card about-card support-card">
      <span className="chip">Онлайн челленджи</span>
      <h2>Поддержать проект</h2>
      <p>Спасибо за поддержку «Онлайн челленджей»!</p>
      <a className="support-image" href={SUPPORT_URL} target="_blank" rel="noreferrer">
        <img src={donateImage} alt="Картинка для поддержки проекта" />
      </a>
      <p className="muted">Нажмите на картинку, чтобы перейти к оплате.</p>
      <a className="primary-button support-button" href={SUPPORT_URL} target="_blank" rel="noreferrer">
        Перейти к оплате
      </a>
    </section>
  )
}

function AboutView({ repoUrl, pagesUrl, onSupport }) {
  return (
    <section className="card about-card">
      <span className="chip">Онлайн челленджи</span>
      <h2>О программе</h2>
      <p>Приложение и сайт для челленджей по активности: шаги, пробежки, сон, отжимания, приседания, планка и другие цели.</p>
      <p>Участники каждый день вносят результат. Фото, видео или подтверждение другого участника даёт балл. В рейтинге видны очки, места и медали.</p>
      <h3>Приватность</h3>
      <p>В публичных данных находятся только имя, аватар, очки и хэш email. Приватные челленджи шифруются; на сайте по ним видны только имена, очки и места.</p>
      <h3>Ссылки</h3>
      <div className="link-list">
        <a href={pagesUrl} target="_blank" rel="noreferrer">Сайт</a>
        <a href={`${repoUrl}/releases/latest`} target="_blank" rel="noreferrer">Скачать APK</a>
        <button type="button" onClick={onSupport}>Поддержать проект</button>
      </div>
      <p className="muted">Версия {APP_VERSION}. Веб-версия всегда соответствует последней публикации.</p>
    </section>
  )
}

function SiteFooter({ repoUrl }) {
  const faq = [
    {
      q: 'Онлайн-челленджи бесплатные?',
      a: 'Да. Создание челленджей, участие в соревнованиях, отметки, рейтинг, награды и медали в «Онлайн челленджах» бесплатны — платной подписки нет.'
    },
    {
      q: 'Какие активности можно отслеживать?',
      a: 'Шаги, пробежку, сон, отжимания, приседания, планку, пресс, чистку зубов, домашнюю работу, танцы, футбол, лыжи, коньки и свои активности. Шаги и сон в Android можно автоматически загружать из Google Health Connect.'
    },
    {
      q: 'Как начисляются баллы, награды и медали?',
      a: 'Один балл даётся за каждую полностью выполненную цель с подтверждением: фото, видео, отметкой другого участника или данными Health Connect. В завершённых челленджах первые три места получают медали, которые видны в профиле и рейтинге.'
    },
    {
      q: 'Есть ли веб-версия и Android-приложение?',
      a: 'Да: сайт работает в браузере на компьютере и телефоне, а Android-приложение можно бесплатно скачать из GitHub Releases. Данные синхронизируются между устройствами.'
    },
    {
      q: 'Можно ли проводить приватные челленджи?',
      a: 'Да: приватный челлендж открывается по коду приглашения, а его цели, отметки, фото и подтверждения шифруются.'
    }
  ]
  return (
    <footer className="seo-footer">
      <div className="seo-footer-inner">
        <h2>Онлайн-челленджи бесплатно — в веб-версии и на Android</h2>
        <p>
          «Онлайн челленджи» — это бесплатные онлайн-челленджи и соревнования по шагам, сну, бегу,
          отжиманиям, планке, прессу и другим активностям. Создавайте личные и групповые челленджи,
          ставьте ежедневные цели, подтверждайте выполнение фото, видео или отметкой другого участника,
          получайте баллы, награды и медали. Сайт работает в браузере, а Android-приложение
          поддерживает Google Health Connect и автоматическую загрузку шагов и сна.
        </p>
        <div className="seo-columns">
          <div>
            <h3>Соревнования и рейтинг</h3>
            <p>Участники соревнуются по сумме баллов, проценту выполнения целей и активности. На сайте видны рейтинг, подиумы, последние отметки и график баллов по дням.</p>
          </div>
          <div>
            <h3>Награды и медали</h3>
            <p>За 1–3 места в завершённых челленджах начисляются золотые, серебряные и бронзовые медали. Они отображаются в профиле и общем рейтинге.</p>
          </div>
          <div>
            <h3>Бесплатно и приватно</h3>
            <p>Платная подписка не нужна. Приватные челленджи защищены шифрованием и открываются по коду приглашения; на сайте по ним видны только имена, очки и места.</p>
          </div>
        </div>
        <div className="seo-faq">
          <h3>Частые вопросы</h3>
          {faq.map((item) => (
            <details key={item.q}>
              <summary>{item.q}</summary>
              <p>{item.a}</p>
            </details>
          ))}
        </div>
        <p className="seo-links">
          <a href="./online-challenges.html">О проекте</a> ·{' '}
          <a href={`${repoUrl}/releases/latest`} target="_blank" rel="noreferrer">Скачать APK для Android</a> ·{' '}
          <a href={`${repoUrl}`} target="_blank" rel="noreferrer">GitHub</a> ·{' '}
          <a href="./privacy-policy.html">Политика конфиденциальности</a> ·{' '}
          <a href="./data-rights.html">Права на данные</a>
        </p>
      </div>
    </footer>
  )
}

function Field({ label, type = 'text', value, onChange }) {
  return (
    <label className="field">
      {label}
      <input type={type} value={value} onChange={(event) => onChange(event.target.value)} />
    </label>
  )
}



function SectionTitle({ title, subtitle }) {
  return (
    <div className="section-title">
      <h2>{title}</h2>
      {subtitle && <small>{subtitle}</small>}
    </div>
  )
}

function Stat({ value, label }) {
  return (
    <div className="stat">
      <strong>{value}</strong>
      <small>{label}</small>
    </div>
  )
}

function Avatar({ name, url, large }) {
  const initial = String(name || '?').trim().charAt(0).toUpperCase()
  if (url) return <img className={large ? 'avatar large' : 'avatar'} src={url} alt="" />
  return <span className={large ? 'avatar large' : 'avatar'}>{initial}</span>
}

function Loading() {
  return <div className="card empty">Загрузка…</div>
}

function Empty({ text }) {
  return <div className="empty">{text}</div>
}

export default App
