package com.onlinechallenges.app.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.mutableStateListOf
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.onlinechallenges.app.BuildConfig
import com.onlinechallenges.app.data.AppData
import com.onlinechallenges.app.data.AppRepository
import com.onlinechallenges.app.data.Attachment
import com.onlinechallenges.app.data.AuthManager
import com.onlinechallenges.app.data.AuthResult
import com.onlinechallenges.app.data.AuthRules
import com.onlinechallenges.app.data.Awards
import com.onlinechallenges.app.data.Challenge
import com.onlinechallenges.app.data.ChallengeEngine
import com.onlinechallenges.app.data.ChallengeStatus
import com.onlinechallenges.app.data.ChallengeGoal
import com.onlinechallenges.app.data.ChallengeMode
import com.onlinechallenges.app.data.ChallengeVisibility
import com.onlinechallenges.app.data.CheckIn
import com.onlinechallenges.app.data.CryptoBox
import com.onlinechallenges.app.data.Dates
import com.onlinechallenges.app.data.DemoData
import com.onlinechallenges.app.data.EmailHasher
import com.onlinechallenges.app.data.Gender
import com.onlinechallenges.app.data.GitHubClient
import com.onlinechallenges.app.data.GitHubConfig
import com.onlinechallenges.app.data.GoalResult
import com.onlinechallenges.app.data.HEALTH_IMPORT_WINDOW_DAYS
import com.onlinechallenges.app.data.HEALTH_SLEEP_ACTIVITY_ID
import com.onlinechallenges.app.data.HEALTH_STEPS_ACTIVITY_ID
import com.onlinechallenges.app.data.HealthConnectAvailability
import com.onlinechallenges.app.data.HealthConnectImporter
import com.onlinechallenges.app.data.HealthConnectManager
import com.onlinechallenges.app.data.InviteCodes
import com.onlinechallenges.app.data.TrustedSources
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.onlinechallenges.app.data.MediaException
import com.onlinechallenges.app.data.MediaManager
import com.onlinechallenges.app.data.RemoteStorage
import com.onlinechallenges.app.data.PeerConfirmation
import com.onlinechallenges.app.data.PrivateBundle
import com.onlinechallenges.app.data.Profile
import com.onlinechallenges.app.data.ProofType
import com.onlinechallenges.app.data.PublicProfileLookup
import com.onlinechallenges.app.data.ReactionRepository
import com.onlinechallenges.app.data.ReactionSummary
import com.onlinechallenges.app.data.ReactionType
import com.onlinechallenges.app.data.SupabaseAuth
import com.onlinechallenges.app.data.SyncDiagnosticLog
import com.onlinechallenges.app.data.SyncManager
import com.onlinechallenges.app.data.SyncPrefs
import com.onlinechallenges.app.data.UserAccount
import com.onlinechallenges.app.data.VerificationCodes
import com.onlinechallenges.app.data.checkInDeadline
import com.onlinechallenges.app.data.isoNow
import com.onlinechallenges.app.data.parseDate
import com.onlinechallenges.app.data.parseDateOrNull
import com.onlinechallenges.app.data.remoteStorageFor
import com.onlinechallenges.app.update.ApkVerifier
import com.onlinechallenges.app.update.GitHubRelease
import com.onlinechallenges.app.update.GitHubUpdate
import com.onlinechallenges.app.update.UpdateState
import io.github.jan.supabase.auth.OtpType
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.status.SessionStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate

sealed interface Screen {
    data object Auth : Screen
    data object Verify : Screen
    data object ForgotPassword : Screen
    data object ResetPassword : Screen
    data object SetupProfile : Screen
    data object Home : Screen
    data object Catalog : Screen
    data object ProfileScreen : Screen
    data object Settings : Screen
    data object CreateChallenge : Screen
    data class ChallengeDetail(val challengeId: String) : Screen
    data class CheckInScreen(val challengeId: String, val date: String) : Screen
    data class Statistics(val challengeId: String, val selectedCode: String? = null) : Screen
    data class MedalDetails(val challengeId: String, val place: Int) : Screen
}

data class CheckInDraft(
    val challengeId: String,
    val date: String,
    val values: Map<String, String> = emptyMap(),
    val attachments: Map<String, List<Attachment>> = emptyMap(),
    val note: String = "",
    val deletedAttachmentIds: List<String> = emptyList(),
    val existing: Boolean = false
)

sealed interface CheckInPendingAction {
    data class DraftDate(val date: String) : CheckInPendingAction
    data object Back : CheckInPendingAction
    data class SelectTab(val screen: Screen) : CheckInPendingAction
    data class Navigate(val screen: Screen) : CheckInPendingAction
}

data class SyncUiState(
    val running: Boolean = false,
    val message: String? = null,
    val error: Boolean = false,
    val lastSync: String? = null
)

private const val KEY_HEALTH_CONNECT_AUTO = "health_connect_auto"

data class HealthConnectUiState(
    val availability: HealthConnectAvailability = HealthConnectAvailability.UNAVAILABLE,
    val connected: Boolean = false,
    val autoImport: Boolean = true,
    val importing: Boolean = false,
    val lastSync: String? = null,
    val message: String? = null
)

class AppViewModel(application: Application) : AndroidViewModel(application) {
    val repository = AppRepository(application)
    private val auth = AuthManager(repository)
    private val media = MediaManager(application, repository)
    private val syncPrefs = SyncPrefs(application)
    private val syncManager = SyncManager(repository, syncPrefs)

    val data: StateFlow<AppData> = repository.data
    val hasUnsyncedChanges: StateFlow<Boolean> = repository.hasUnsyncedChanges
    val screenStack = mutableStateListOf<Screen>()
    val config = MutableStateFlow(GitHubConfig())
    val accountSessionState = MutableStateFlow(
        if (SupabaseAuth.isConfigured) AccountSessionState.Unknown else AccountSessionState.SignedOut
    )
    val syncState = MutableStateFlow(
        SyncUiState(
            message = syncPrefs.lastMessage(),
            error = !syncPrefs.lastSuccess() && syncPrefs.lastMessage() != null,
            lastSync = syncPrefs.lastSync()
        )
    )
    val draft = MutableStateFlow<CheckInDraft?>(null)
    private val draftCache = mutableMapOf<String, CheckInDraft>()
    val checkInSavePrompt = MutableStateFlow<CheckInPendingAction?>(null)
    val avatarDraft = MutableStateFlow<String?>(null)
    val uiMessage = MutableStateFlow<String?>(null)
    val reactions = MutableStateFlow(ReactionSummary())
    val reactionError = MutableStateFlow<String?>(null)
    val authError = MutableStateFlow<String?>(null)
    val authBusy = MutableStateFlow(false)
    val passwordResetRequested = MutableStateFlow(false)
    val passwordResetSent = MutableStateFlow(false)
    val mediaBusyGoal = MutableStateFlow<String?>(null)
    val avatarBusy = MutableStateFlow(false)
    val privateJoinBusy = MutableStateFlow(false)
    val activityIconBusy = MutableStateFlow<String?>(null)
    val initialized = MutableStateFlow(false)
    val updateState = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val healthConnectState = MutableStateFlow(HealthConnectUiState())
    private val healthImportMutex = Mutex()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                repository.loadFromDisk()
                config.value = syncPrefs.load()
                refreshHealthConnectStatusBlocking()
                DemoData.seedIfNeeded(repository)
                Awards.awardFinishedChallenges(repository)
                migrateProfileEmails()
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                uiMessage.value = error.message ?: "Не удалось загрузить данные"
            } finally {
                withContext(Dispatchers.Main) {
                    runCatching { initializeNavigation() }
                    initialized.value = true
                    if (SupabaseAuth.isConfigured) observeSupabaseSession()
                    if (healthConnectState.value.autoImport && healthConnectState.value.connected) {
                        importHealthConnect(silent = true)
                    }
                    if (config.value.autoSync) syncNow()
                }
            }
        }
    }

    // ---------- Google Health Connect (шаги и сон) ----------

    private fun healthPrefs() =
        getApplication<Application>().getSharedPreferences(DemoData.PREFS, Context.MODE_PRIVATE)

    private fun loadHealthAutoImport(): Boolean =
        healthPrefs().getBoolean(KEY_HEALTH_CONNECT_AUTO, true)

    fun isHealthConnectConnected(): Boolean = healthConnectState.value.connected

    fun isHealthTrustedGoal(goal: ChallengeGoal): Boolean =
        healthConnectState.value.connected &&
            (goal.activityId == HEALTH_STEPS_ACTIVITY_ID || goal.activityId == HEALTH_SLEEP_ACTIVITY_ID)

    private suspend fun refreshHealthConnectStatusBlocking() {
        val app = getApplication<Application>()
        val availability = HealthConnectManager.availability(app)
        val connected = availability == HealthConnectAvailability.AVAILABLE &&
            HealthConnectManager.hasPermissions(app)
        healthConnectState.value = healthConnectState.value.copy(
            availability = availability,
            connected = connected,
            autoImport = loadHealthAutoImport()
        )
    }

    fun refreshHealthConnectStatus() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { refreshHealthConnectStatusBlocking() }
        }
    }

    fun setHealthConnectAutoImport(enabled: Boolean) {
        healthPrefs().edit().putBoolean(KEY_HEALTH_CONNECT_AUTO, enabled).apply()
        healthConnectState.value = healthConnectState.value.copy(autoImport = enabled)
    }

    fun onHealthConnectPermissionsResult(granted: Boolean) {
        healthConnectState.value = healthConnectState.value.copy(
            connected = granted,
            message = if (granted) {
                "Health Connect подключён: шаги и сон будут загружаться автоматически."
            } else {
                "Разрешение Health Connect не выдано."
            }
        )
        if (granted) {
            importHealthConnect(silent = false, syncAfter = true)
        } else {
            refreshHealthConnectStatus()
        }
    }

    fun importHealthConnect(silent: Boolean = false, syncAfter: Boolean = false) {
        viewModelScope.launch {
            val changed = importHealthConnectInternal(silent = silent)
            if (changed && (syncAfter || (silent && config.value.autoSync && config.value.isConfigured))) {
                syncNow()
            }
        }
    }

    /** Обновление главного экрана: сначала импорт Health Connect, затем синхронизация. */
    fun refreshAll() {
        if (syncState.value.running) return
        viewModelScope.launch {
            importHealthConnectInternal(silent = true)
            syncNow()
        }
    }

    private suspend fun importHealthConnectInternal(silent: Boolean): Boolean = healthImportMutex.withLock {
        val app = getApplication<Application>()
        if (!silent) {
            healthConnectState.value = healthConnectState.value.copy(
                importing = true,
                message = "Загружаем шаги и сон из Health Connect…"
            )
        }
        try {
            val availability = withContext(Dispatchers.IO) { HealthConnectManager.availability(app) }
            val connected = availability == HealthConnectAvailability.AVAILABLE &&
                withContext(Dispatchers.IO) { HealthConnectManager.hasPermissions(app) }
            val autoImport = loadHealthAutoImport()
            if (availability != HealthConnectAvailability.AVAILABLE) {
                healthConnectState.value = healthConnectState.value.copy(
                    availability = availability,
                    connected = false,
                    autoImport = autoImport,
                    importing = false,
                    message = if (!silent) {
                        "Health Connect недоступен. Установите «Здоровье и спорт» из Play Маркета."
                    } else {
                        healthConnectState.value.message
                    }
                )
                return@withLock false
            }
            if (!connected) {
                healthConnectState.value = healthConnectState.value.copy(
                    availability = availability,
                    connected = false,
                    autoImport = autoImport,
                    importing = false,
                    message = if (!silent) {
                        "Подключите Health Connect и разрешите чтение шагов и сна."
                    } else {
                        healthConnectState.value.message
                    }
                )
                return@withLock false
            }
            if (silent && !autoImport) {
                healthConnectState.value = healthConnectState.value.copy(
                    availability = availability,
                    connected = true,
                    autoImport = false,
                    importing = false
                )
                return@withLock false
            }
            val today = LocalDate.now()
            val startDate = today.minusDays((HEALTH_IMPORT_WINDOW_DAYS - 1).toLong())
            val daily = withContext(Dispatchers.IO) {
                HealthConnectManager.readDaily(app, startDate, today)
            }
            val snapshot = repository.snapshot()
            val profile = snapshot.currentProfile()
            if (profile == null) {
                healthConnectState.value = healthConnectState.value.copy(importing = false)
                return@withLock false
            }
            val result = HealthConnectImporter.apply(snapshot, profile.code, daily, today, HEALTH_IMPORT_WINDOW_DAYS)
            if (result.changed) {
                repository.replace(result.data)
                withContext(Dispatchers.IO) { Awards.awardFinishedChallenges(repository) }
            }
            val message = when {
                result.daysWithData == 0 -> "В Health Connect пока нет данных о шагах и сне за последние 30 дней."
                result.changed -> "Health Connect: обновлено отметок — ${result.updatedCheckIns}, дней с данными — ${result.daysWithData}."
                else -> "Health Connect: данные уже актуальны (дней с данными — ${result.daysWithData})."
            }
            healthConnectState.value = healthConnectState.value.copy(
                availability = HealthConnectAvailability.AVAILABLE,
                connected = true,
                autoImport = autoImport,
                importing = false,
                lastSync = if (result.changed) isoNow() else healthConnectState.value.lastSync,
                message = message
            )
            if (!silent) uiMessage.value = message
            result.changed
        } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            healthConnectState.value = healthConnectState.value.copy(
                importing = false,
                message = error.message ?: "Не удалось загрузить данные Health Connect"
            )
            false
        }
    }

    /** Профили старых версий не хранили email — восстанавливаем его из локального аккаунта. */
    private fun migrateProfileEmails() {
        repository.updateSilently { state ->
            val profiles = state.profiles.map { profile ->
                if (profile.email.isNotBlank()) return@map profile
                val account = state.accounts.firstOrNull { it.code == profile.code } ?: return@map profile
                profile.copy(
                    email = account.email,
                    emailHash = account.emailHash.ifBlank { EmailHasher.hash(account.email) },
                    provider = account.provider,
                    supabaseUserId = account.supabaseUserId
                )
            }
            state.copy(profiles = profiles)
        }
    }

    private fun initializeNavigation() {
        val state = repository.snapshot()
        screenStack.clear()
        val profile = state.currentProfile()
        when {
            profile != null && !profile.isComplete -> screenStack += Screen.SetupProfile
            profile != null -> screenStack += Screen.Home
            state.pending != null -> screenStack += Screen.Verify
            else -> screenStack += Screen.Auth
        }
    }

    fun currentProfile(): Profile? = repository.snapshot().currentProfile()

    fun currentScreen(): Screen? = screenStack.lastOrNull()

    fun navigate(screen: Screen) {
        if (checkInSavePrompt.value != null) return
        if (currentScreenHasUnsavedCheckIn()) {
            checkInSavePrompt.value = CheckInPendingAction.Navigate(screen)
            return
        }
        navigateInternal(screen)
    }

    fun back() {
        if (checkInSavePrompt.value != null) {
            cancelCheckInSavePrompt()
            return
        }
        if (currentScreenHasUnsavedCheckIn()) {
            checkInSavePrompt.value = CheckInPendingAction.Back
            return
        }
        backInternal()
    }

    fun selectTab(screen: Screen) {
        if (checkInSavePrompt.value != null) return
        if (currentScreenHasUnsavedCheckIn()) {
            checkInSavePrompt.value = CheckInPendingAction.SelectTab(screen)
            return
        }
        selectTabInternal(screen)
    }

    fun cancelCheckInSavePrompt() {
        checkInSavePrompt.value = null
    }

    /** @param saveChanges true — сохранить отметку, false — отбросить несохранённые изменения. */
    fun answerCheckInSavePrompt(saveChanges: Boolean) {
        val pending = checkInSavePrompt.value ?: return
        checkInSavePrompt.value = null

        if (saveChanges) {
            val error = saveCheckIn()
            if (error != null) {
                uiMessage.value = error
                return
            }
        } else {
            discardCurrentDraftChanges()
        }

        when (pending) {
            CheckInPendingAction.Back -> backInternal()
            is CheckInPendingAction.DraftDate -> setDraftDateInternal(pending.date, preserveCurrent = false)
            is CheckInPendingAction.Navigate -> navigateInternal(pending.screen)
            is CheckInPendingAction.SelectTab -> selectTabInternal(pending.screen)
        }
    }

    private fun navigateInternal(screen: Screen) {
        if (screenStack.lastOrNull() == screen) return
        screenStack += screen
    }

    private fun backInternal() {
        if (screenStack.size <= 1) return
        val removed = screenStack.removeAt(screenStack.lastIndex)
        if (removed is Screen.CheckInScreen) {
            draft.value = null
            draftCache.keys.removeAll { it.startsWith("${removed.challengeId}|") }
        }
    }

    private fun selectTabInternal(screen: Screen) {
        if (currentProfile()?.isComplete != true) {
            screenStack.clear()
            screenStack += Screen.SetupProfile
            return
        }
        screenStack.clear()
        screenStack += screen
    }

    private fun currentScreenHasUnsavedCheckIn(): Boolean =
        currentScreen() is Screen.CheckInScreen && isCurrentDraftDirty()

    private fun isCurrentDraftDirty(): Boolean {
        val current = draft.value ?: return false
        val original = originalCheckInDraft(current.challengeId, current.date) ?: return false
        return checkInDraftDirty(original, current)
    }

    private fun originalCheckInDraft(challengeId: String, date: String): CheckInDraft? {
        val state = repository.snapshot()
        val challenge = state.challenge(challengeId) ?: return null
        val profile = state.currentProfile() ?: return null
        val existing = state.checkIn(challengeId, profile.code, date)
        return CheckInDraft(
            challengeId = challengeId,
            date = date,
            values = draftValuesFor(challenge.goals, existing),
            attachments = draftAttachmentsFor(challenge.goals, existing),
            note = existing?.note ?: "",
            existing = existing != null
        )
    }

    private fun discardCurrentDraftChanges() {
        val current = draft.value ?: return
        val original = originalCheckInDraft(current.challengeId, current.date)
        val key = draftKey(current.challengeId, current.date)
        draftCache.remove(key)
        draft.value = original?.copy(deletedAttachmentIds = emptyList()) ?: current
    }

    fun openChallenge(id: String) = navigate(Screen.ChallengeDetail(id))
    fun openStatistics(id: String, selectedCode: String? = null) =
        navigate(Screen.Statistics(id, selectedCode))
    fun openMedalDetails(challengeId: String, place: Int) =
        navigate(Screen.MedalDetails(challengeId, place))
    fun openCreateChallenge() = navigate(Screen.CreateChallenge)
    fun openSettings() = navigate(Screen.Settings)
    fun openProfile() = navigate(Screen.ProfileScreen)

    /** Открыть вход в аккаунт, не разлогинивая локальный профиль. */
    fun openAccountLogin() {
        authError.value = null
        navigate(Screen.Auth)
    }

    // ---------- Регистрация и вход ----------

    private var handledSessionUserId: String? = null

    private fun authMessage(error: Throwable): String {
        val message = error.message.orEmpty()
        return when {
            message.contains("Email not confirmed", ignoreCase = true) ->
                "Подтвердите email по ссылке из письма"
            message.contains("Invalid login credentials", ignoreCase = true) ||
                message.contains("Invalid email or password", ignoreCase = true) ->
                "Неверный email или пароль Supabase"
            message.contains("User already registered", ignoreCase = true) ||
                message.contains("already registered", ignoreCase = true) ||
                message.contains("already exists", ignoreCase = true) ->
                "Аккаунт в Supabase уже есть, но войти не удалось"
            message.contains("password", ignoreCase = true) && message.contains("least", ignoreCase = true) ->
                "Пароль Supabase не принят: $message"
            message.contains("rate limit", ignoreCase = true) || message.contains("too many", ignoreCase = true) ->
                "Слишком много попыток. Подождите и попробуйте снова"
            message.contains("network", ignoreCase = true) || message.contains("timeout", ignoreCase = true) ->
                "Нет сети. Проверьте подключение и попробуйте снова"
            message.isNotBlank() -> message
            else -> "Не удалось выполнить вход: ${error::class.simpleName ?: "ошибка"}"
        }
    }

    private fun openAfterLogin() {
        val profile = repository.snapshot().currentProfile()
        screenStack.clear()
        screenStack += if (profile?.isComplete == true) Screen.Home else Screen.SetupProfile
    }

    private fun emailAlreadyKnown(email: String): Boolean {
        val state = repository.snapshot()
        return AuthRules.emailAlreadyKnown(email, state.accounts, state.profiles)
    }

    /** Локальная регистрация без реальной почты: восстановление пароля будет недоступно. */
    fun registerLocal(email: String, password: String, confirm: String): String? {
        if (password != confirm) return "Пароли не совпадают"
        val normalized = EmailHasher.normalize(email)
        if (!AuthManager.isEmailValid(normalized)) return "Введите корректный email"
        if (emailAlreadyKnown(normalized)) {
            return "Аккаунт с такой почтой уже есть — войдите или восстановите пароль"
        }
        val result = auth.register(email, password)
        if (result is AuthResult.Error) return result.message
        handledSessionUserId = null
        openAfterLogin()
        uiMessage.value = "Локальный аккаунт создан. Добавьте email в профиль для восстановления пароля"
        return null
    }

    fun register(email: String, password: String, confirm: String): String? {
        if (password != confirm) return "Пароли не совпадают"
        val normalized = EmailHasher.normalize(email)
        if (!AuthManager.isEmailValid(normalized)) return "Введите корректный email"
        if (password.length < 6) return "Пароль должен быть не короче 6 символов"
        if (emailAlreadyKnown(normalized)) {
            return "Аккаунт с такой почтой уже есть — войдите или восстановите пароль"
        }
        if (!SupabaseAuth.isConfigured) return registerLocal(email, password, confirm)

        authBusy.value = true
        authError.value = null
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val user = SupabaseAuth.signUp(normalized, password)
                // Supabase скрывает факт существования почты, но для существующего
                // аккаунта возвращает старую дату создания или пользователя без identities.
                val createdLongAgo = user?.createdAt?.epochSeconds?.let { created ->
                    created * 1000 < System.currentTimeMillis() - 6 * 60 * 60 * 1000
                } == true
                if (user != null && (createdLongAgo || (user.identities.isNullOrEmpty() && !SupabaseAuth.isSignedIn()))) {
                    withContext(Dispatchers.Main) {
                        authError.value = "Аккаунт с такой почтой уже есть — войдите или восстановите пароль"
                    }
                    return@launch
                }
                repository.update { it.copy(pendingEmail = normalized, pending = null) }
                withContext(Dispatchers.Main) {
                    screenStack.clear()
                    screenStack += Screen.Verify
                    uiMessage.value = "Письмо подтверждения отправлено на $normalized"
                }
            } catch (error: Exception) {
                withContext(Dispatchers.Main) { authError.value = authMessage(error) }
            } finally {
                withContext(Dispatchers.Main) { authBusy.value = false }
            }
        }
        return null
    }

    fun resendConfirmation(): String? {
        val email = repository.snapshot().pendingEmail
        if (email.isNullOrBlank()) return "Не найден email для подтверждения"
        if (!SupabaseAuth.isConfigured) return "Подтверждение через почту недоступно"
        authBusy.value = true
        authError.value = null
        viewModelScope.launch(Dispatchers.IO) {
            try {
                SupabaseAuth.resendConfirmation(email)
                withContext(Dispatchers.Main) { uiMessage.value = "Письмо подтверждения отправлено повторно" }
            } catch (error: Exception) {
                withContext(Dispatchers.Main) { authError.value = authMessage(error) }
            } finally {
                withContext(Dispatchers.Main) { authBusy.value = false }
            }
        }
        return null
    }

    fun verifySignupCode(code: String): String? {
        val email = repository.snapshot().pendingEmail
        if (email.isNullOrBlank()) return "Не найден email для подтверждения"
        val normalizedCode = code.trim()
        if (normalizedCode.length != 6 || normalizedCode.any { !it.isDigit() }) {
            return "Введите шестизначный код из письма"
        }
        if (!SupabaseAuth.isConfigured) return "Подтверждение через почту недоступно"
        authBusy.value = true
        authError.value = null
        viewModelScope.launch(Dispatchers.IO) {
            try {
                SupabaseAuth.verifyEmailCode(OtpType.Email.EMAIL, email, normalizedCode)
                withContext(Dispatchers.Main) {
                    screenStack.clear()
                    screenStack += Screen.Auth
                    uiMessage.value = "Email подтверждён. Теперь войдите с паролем"
                }
            } catch (error: Exception) {
                withContext(Dispatchers.Main) { authError.value = authMessage(error) }
            } finally {
                withContext(Dispatchers.Main) { authBusy.value = false }
            }
        }
        return null
    }

    fun completeEmailCheck() {
        screenStack.clear()
        screenStack += Screen.Auth
        uiMessage.value = "Теперь войдите с вашим email и паролем"
    }

    fun cancelVerification() {
        auth.cancelPending()
        screenStack.clear()
        screenStack += Screen.Auth
    }

    fun login(email: String, password: String): String? {
        val normalized = EmailHasher.normalize(email)
        if (!SupabaseAuth.isConfigured) {
            val result = auth.login(normalized, password)
            if (result is AuthResult.Error) return result.message
            openAfterLogin()
            return null
        }

        authBusy.value = true
        authError.value = null
        viewModelScope.launch(Dispatchers.IO) {
            try {
                SupabaseAuth.signIn(normalized, password)
                val user = SupabaseAuth.currentUser()
                if (user != null) {
                    adoptSupabaseUser(normalized, user.id)
                } else {
                    withContext(Dispatchers.Main) { authError.value = "Не удалось войти" }
                }
            } catch (error: Exception) {
                val local = auth.login(normalized, password)
                if (local is AuthResult.Success) {
                    if (!SupabaseAuth.isSignedIn()) {
                        val repaired = runCatching { SupabaseAuth.signIn(normalized, password) }
                            .mapCatching {
                                val user = SupabaseAuth.currentUser()
                                    ?: error("Supabase sign-in не вернул пользователя")
                                if (!SupabaseAuth.isSignedIn()) error("Supabase сессия не создана после входа")
                                user
                            }
                            .onSuccess { user ->
                                adoptSupabaseUser(normalized, user.id)
                            }
                        if (repaired.isSuccess) return@launch
                        repaired.onFailure { supaError ->
                                // Аккаунта в Supabase может не быть (старый локальный пользователь) —
                                // пробуем создать его теми же учетными данными.
                                runCatching { SupabaseAuth.signUp(normalized, password) }
                                    .onSuccess { created ->
                                        val createdLongAgo = created?.createdAt?.epochSeconds?.let { ts ->
                                            ts * 1000 < System.currentTimeMillis() - 6 * 60 * 60 * 1000
                                        } == true
                                        if (created != null && (createdLongAgo || (created.identities.isNullOrEmpty() && !SupabaseAuth.isSignedIn()))) {
                                            // Аккаунт в Supabase уже существует, но пароль не подошёл.
                                            val resetSent = runCatching { SupabaseAuth.requestPasswordReset(normalized) }.isSuccess
                                            withContext(Dispatchers.Main) {
                                                openAfterLogin()
                                                val msg = if (resetSent) {
                                                    "Вход выполнен локально. Supabase-пароль отличается: ссылка для сброса отправлена на $normalized. Проверьте почту и папку «Спам», затем войдите снова."
                                                } else {
                                                    "Вход выполнен локально. Для реакций войдите в Supabase-аккаунт: " +
                                                        (supaError.message ?: "проверьте пароль или восстановите пароль")
                                                }
                                                uiMessage.value = msg
                                                authError.value = msg
                                            }
                                            return@launch
                                        }
                                        if (SupabaseAuth.isSignedIn()) {
                                            val user = SupabaseAuth.currentUser()
                                            if (user != null) {
                                                adoptSupabaseUser(normalized, user.id)
                                                return@launch
                                            }
                                        }
                                        // Confirm email ON: сессии нет, письмо подтверждения отправлено.
                                        repository.update { it.copy(pendingEmail = normalized, pending = null) }
                                        withContext(Dispatchers.Main) {
                                            openAfterLogin()
                                            screenStack += Screen.Verify
                                            uiMessage.value = "Для реакций подтвердите email: письмо отправлено на $normalized. Проверьте почту и папку «Спам»."
                                        }
                                        return@launch
                                    }
                                    .onFailure { signUpError ->
                                        withContext(Dispatchers.Main) {
                                            openAfterLogin()
                                            val msg = "Вход выполнен локально. Supabase вход: ${authMessage(supaError)}. Регистрация в Supabase: ${authMessage(signUpError)}"
                                            uiMessage.value = msg
                                            authError.value = msg
                                        }
                                        return@launch
                                    }
                            }
                    }
                    withContext(Dispatchers.Main) {
                        openAfterLogin()
                        if (!SupabaseAuth.isSignedIn()) {
                            val msg = "Вход выполнен локально. Для реакций не удалось подключить Supabase-сессию; попробуйте войти ещё раз или восстановите пароль."
                            uiMessage.value = msg
                            authError.value = msg
                        }
                    }
                } else {
                    withContext(Dispatchers.Main) { authError.value = authMessage(error) }
                }
            } finally {
                withContext(Dispatchers.Main) { authBusy.value = false }
            }
        }
        return null
    }

    fun clearAuthError() {
        authError.value = null
    }

    fun openForgotPassword() {
        authError.value = null
        passwordResetSent.value = false
        screenStack += Screen.ForgotPassword
    }

    fun requestPasswordReset(email: String): String? {
        val normalized = EmailHasher.normalize(email)
        if (!AuthManager.isEmailValid(normalized)) return "Введите корректный email"
        if (!SupabaseAuth.isConfigured) return "Восстановление доступно только с подключённым Supabase"
        authBusy.value = true
        authError.value = null
        viewModelScope.launch(Dispatchers.IO) {
            try {
                SupabaseAuth.requestPasswordReset(normalized)
                withContext(Dispatchers.Main) {
                    uiMessage.value = "Ссылка для сброса отправлена на $normalized"
                    passwordResetSent.value = true
                    authError.value = null
                }
            } catch (error: Exception) {
                withContext(Dispatchers.Main) { authError.value = authMessage(error) }
            } finally {
                withContext(Dispatchers.Main) { authBusy.value = false }
            }
        }
        return null
    }

    fun updatePassword(password: String, confirm: String): String? {
        if (password != confirm) return "Пароли не совпадают"
        if (password.length < 6) return "Пароль должен быть не короче 6 символов"
        if (!SupabaseAuth.isConfigured || !SupabaseAuth.isSignedIn()) {
            return "Откройте ссылку из письма для сброса пароля"
        }
        authBusy.value = true
        authError.value = null
        viewModelScope.launch(Dispatchers.IO) {
            try {
                SupabaseAuth.updatePassword(password)
                SupabaseAuth.clearRecoveryFlag()
                passwordResetRequested.value = false
                withContext(Dispatchers.Main) {
                    uiMessage.value = "Пароль обновлён"
                    openAfterLogin()
                }
            } catch (error: Exception) {
                withContext(Dispatchers.Main) { authError.value = authMessage(error) }
            } finally {
                withContext(Dispatchers.Main) { authBusy.value = false }
            }
        }
        return null
    }

    private var lastHandledAuthIntent: String? = null

    /** Deep link из письма подтверждения, сброса пароля или смены email. */
    fun handleAuthIntent(intent: Intent) {
        val raw = intent.dataString ?: return
        if (raw == lastHandledAuthIntent) return
        lastHandledAuthIntent = raw
        SupabaseAuth.handleDeeplinks(intent)
        SupabaseAuth.redirectError(raw)?.let { authError.value = "Ссылка недействительна: $it" }
        if (SupabaseAuth.recoveryRedirectPending) {
            passwordResetRequested.value = true
            handledSessionUserId = null
        }
        val tokenHash = SupabaseAuth.paramValue(raw, "token_hash")
        if (SupabaseAuth.isConfigured && !tokenHash.isNullOrBlank()) {
            val type = when {
                SupabaseAuth.isRecoveryRedirect(raw) -> OtpType.Email.RECOVERY
                SupabaseAuth.isEmailChangeRedirect(raw) -> OtpType.Email.EMAIL_CHANGE
                else -> OtpType.Email.EMAIL
            }
            authBusy.value = true
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    SupabaseAuth.verifyEmailOtp(type, tokenHash)
                } catch (error: Exception) {
                    withContext(Dispatchers.Main) { authError.value = authMessage(error) }
                } finally {
                    withContext(Dispatchers.Main) { authBusy.value = false }
                }
            }
        }
    }

    private fun observeSupabaseSession() {
        val client = SupabaseAuth.clientOrNull ?: return
        viewModelScope.launch(Dispatchers.IO) {
            client.auth.sessionStatus.collect { status ->
                when (status) {
                    is SessionStatus.Initializing -> {
                        accountSessionState.value = AccountSessionState.Unknown
                    }
                    is SessionStatus.NotAuthenticated -> {
                        accountSessionState.value = AccountSessionState.SignedOut
                    }
                    is SessionStatus.RefreshFailure -> {
                        // Сессия ещё может быть в хранилище: не просим войти,
                        // пока клиент не подтвердит, что её действительно нет.
                    }
                    is SessionStatus.Authenticated -> {
                        accountSessionState.value = AccountSessionState.SignedIn
                        val user = status.session.user ?: return@collect
                        if (user.id == handledSessionUserId) return@collect
                        val email = user.email.orEmpty()
                        if (email.isBlank()) return@collect
                        if (passwordResetRequested.value || SupabaseAuth.recoveryRedirectPending) {
                            handledSessionUserId = user.id
                            withContext(Dispatchers.Main) {
                                screenStack.clear()
                                screenStack += Screen.ResetPassword
                            }
                        } else {
                            handledSessionUserId = user.id
                            val wasEmailChange = SupabaseAuth.emailChangePending
                            SupabaseAuth.clearEmailChangeFlag()
                            adoptSupabaseUser(email, user.id)
                            if (wasEmailChange) {
                                withContext(Dispatchers.Main) { uiMessage.value = "Email изменён на $email" }
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun adoptSupabaseUser(email: String, userId: String) {
        handledSessionUserId = userId
        accountSessionState.value = AccountSessionState.SignedIn
        val hash = EmailHasher.hash(email)
        val state = repository.snapshot()
        val existing = state.accounts.firstOrNull { it.supabaseUserId == userId }
            ?: state.accounts.firstOrNull { it.email.equals(email, ignoreCase = true) }
        // Публичные профили больше не содержат emailHash/дату рождения/пол,
        // поэтому связывание идёт по локальному аккаунту или уже известному коду.
        val takenCodes = state.accounts.map { it.code }.toSet() +
            state.profiles.map { it.code }.toSet()
        val code = existing?.code ?: VerificationCodes.newUserCode(takenCodes)
        val localProfile = state.profiles.firstOrNull { it.code == code }
        val baseProfile = localProfile
        val displayName = email.substringBefore("@").replaceFirstChar { it.uppercase() }
        val profile = (baseProfile ?: Profile(code = code, name = displayName.ifBlank { "Участник" })).copy(
            email = email,
            emailHash = hash,
            provider = "supabase",
            supabaseUserId = userId,
            isDemo = false
        )
        val account = (existing ?: UserAccount(
            id = userId,
            email = email,
            passwordHash = "",
            salt = "",
            code = code,
            createdAt = isoNow()
        )).copy(
            email = email,
            emailHash = hash,
            provider = "supabase",
            supabaseUserId = userId,
            code = code
        )
        repository.updateSilently { current ->
            val accounts = if (current.accounts.any { it.id == account.id }) {
                current.accounts.map { if (it.id == account.id) account else it }
            } else current.accounts + account
            val profiles = if (current.profiles.any { it.code == profile.code }) {
                current.profiles.map { if (it.code == profile.code) profile else it }
            } else current.profiles + profile
            current.copy(
                accounts = accounts,
                profiles = profiles,
                sessionCode = code,
                pending = null,
                pendingEmail = null
            )
        }
        withContext(Dispatchers.Main) { openAfterLogin() }
    }

    fun logout() {
        authBusy.value = true
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { SupabaseAuth.signOut() }
            clearPrivateMediaCache()
            auth.logout()
            handledSessionUserId = null
            accountSessionState.value = AccountSessionState.SignedOut
            SupabaseAuth.clearRecoveryFlag()
            passwordResetRequested.value = false
            withContext(Dispatchers.Main) {
                draft.value = null
                draftCache.clear()
                screenStack.clear()
                screenStack += Screen.Auth
                authBusy.value = false
            }
        }
    }

    // ---------- Профиль ----------

    fun beginProfileEdit() {
        val profile = currentProfile() ?: return
        avatarDraft.value = profile.avatarLocalPath
        if (screenStack.lastOrNull() != Screen.SetupProfile) screenStack += Screen.SetupProfile
    }

    fun pickAvatar(uri: Uri) {
        val profile = currentProfile() ?: return
        viewModelScope.launch {
            avatarBusy.value = true
            try {
                val path = withContext(Dispatchers.IO) { media.importAvatar(uri, profile.code) }
                avatarDraft.value = path
            } catch (error: MediaException) {
                uiMessage.value = error.message
            } catch (error: Exception) {
                uiMessage.value = "Не удалось загрузить фото: ${error.message}"
            } finally {
                avatarBusy.value = false
            }
        }
    }

    /** Сохраняет профиль и, если почта изменилась, обновляет её в Supabase. */
    fun saveProfile(name: String, birthDate: String, gender: Gender, emailInput: String, chartColor: String): String? {
        val current = currentProfile() ?: return "Профиль не найден"
        val normalized = EmailHasher.normalize(emailInput)
        if (!AuthManager.isEmailValid(normalized)) return "Введите корректный email"
        val normalizedChartColor = chartColor.trim().lowercase()
        if (!isValidChartColor(normalizedChartColor)) return "Цвет графика: #RRGGBB"
        val state = repository.snapshot()
        if (!normalized.equals(current.email, ignoreCase = true) &&
            AuthRules.emailAlreadyKnown(normalized, state.accounts, state.profiles, current.code)
        ) {
            return "Эта почта уже привязана к другому аккаунту"
        }
        val changed = !normalized.equals(current.email, ignoreCase = true)
        val avatar = avatarDraft.value

        fun finishLocal(pendingEmail: String, message: String) {
            val result = auth.updateProfile(
                name = name,
                birthDate = birthDate,
                gender = gender,
                avatarLocalPath = avatar,
                email = if (pendingEmail.isBlank()) normalized else null,
                emailHash = if (pendingEmail.isBlank()) EmailHasher.hash(normalized) else null,
                emailPending = pendingEmail,
                chartColor = normalizedChartColor
            )
            if (result is AuthResult.Error) {
                authError.value = result.message
                return
            }
            avatarDraft.value = null
            screenStack.clear()
            screenStack += Screen.Home
            uiMessage.value = message
            autoSyncIfEnabled()
        }

        if (!changed || !SupabaseAuth.isConfigured || !SupabaseAuth.isSignedIn()) {
            finishLocal("", "Профиль сохранён")
            return null
        }

        authBusy.value = true
        authError.value = null
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val user = SupabaseAuth.updateEmail(normalized)
                val pending = if (user.newEmail != null) normalized else ""
                withContext(Dispatchers.Main) {
                    authBusy.value = false
                    finishLocal(
                        pending,
                        if (pending.isBlank()) "Профиль сохранён"
                        else "На $normalized отправлено письмо подтверждения — перейдите по ссылке"
                    )
                }
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    authBusy.value = false
                    authError.value = authMessage(error)
                }
            }
        }
        return null
    }

    // ---------- Каталог ----------

    fun addActivity(
        name: String,
        unit: String,
        emoji: String,
        target: String,
        proofType: ProofType
    ): String? {
        if (name.isBlank()) return "Введите название"
        if (unit.isBlank()) return "Укажите единицу измерения"
        val targetValue = parseNumber(target) ?: return "Некорректная цель"
        if (targetValue <= 0) return "Цель должна быть больше нуля"
        val profile = currentProfile() ?: return "Сначала войдите"
        val activity = com.onlinechallenges.app.data.ActivityType(
            id = "custom-${System.currentTimeMillis()}",
            name = name.trim(),
            unit = unit.trim(),
            emoji = emoji.ifBlank { "🎯" },
            defaultTarget = targetValue,
            proofType = proofType,
            createdByCode = profile.code,
            updatedAt = isoNow(),
            isDefault = false
        )
        repository.update { it.copy(activities = it.activities + activity) }
        uiMessage.value = "Активность добавлена в общий каталог"
        autoSyncIfEnabled()
        return null
    }

    fun setActivityIcon(activityId: String, uri: Uri) {
        if (activityIconBusy.value != null) return
        val activity = repository.snapshot().activities.firstOrNull { it.id == activityId } ?: return
        viewModelScope.launch {
            activityIconBusy.value = activityId
            try {
                val path = withContext(Dispatchers.IO) { media.importActivityIcon(uri, activity.id) }
                repository.update { data ->
                    data.copy(activities = data.activities.map {
                        if (it.id == activityId) {
                            it.copy(iconLocalPath = path, iconPath = null, updatedAt = isoNow())
                        } else {
                            it
                        }
                    })
                }
                uiMessage.value = "Иконка «${activity.name}» обновлена"
                autoSyncIfEnabled()
            } catch (error: MediaException) {
                uiMessage.value = error.message
            } catch (error: Exception) {
                uiMessage.value = "Не удалось обновить иконку: ${error.message}"
            } finally {
                activityIconBusy.value = null
            }
        }
    }

    /**
     * Возвращает стандартную (эмодзи) иконку активности и убирает своё фото
     * из общего каталога. Сброс синхронизируется как обычное изменение.
     */
    fun resetActivityIcon(activityId: String) {
        if (activityIconBusy.value != null) return
        val activity = repository.snapshot().activities.firstOrNull { it.id == activityId } ?: return
        if (activity.iconPath.isNullOrBlank() && activity.iconLocalPath.isNullOrBlank()) {
            uiMessage.value = "У «${activity.name}» уже стандартная иконка"
            return
        }
        repository.update { data ->
            data.copy(activities = data.activities.map {
                if (it.id == activityId) {
                    it.copy(iconPath = null, iconLocalPath = null, updatedAt = isoNow())
                } else {
                    it
                }
            })
        }
        uiMessage.value = "Иконка «${activity.name}» снова стандартная"
        autoSyncIfEnabled()
    }

    fun activityIconModel(activityId: String, fallbackPath: String? = null): Any? {
        val activity = repository.snapshot().activities.firstOrNull { it.id == activityId }
        val local = repository.fileFor(activity?.iconLocalPath)
        if (local != null) return local
        val path = activity?.iconPath ?: fallbackPath
        if (path.isNullOrBlank()) return null
        return config.value.pagesUrl + path
    }

    // ---------- Челленджи ----------

    fun createChallenge(
        title: String,
        description: String,
        startDate: String,
        endDate: String,
        mode: ChallengeMode,
        intervalDays: Int,
        goals: List<ChallengeGoal>,
        visibility: ChallengeVisibility = ChallengeVisibility.PUBLIC
    ): String? {
        val profile = currentProfile() ?: return "Сначала войдите"
        if (title.isBlank()) return "Введите название челленджа"
        val start = parseDate(startDate)
        val end = parseDate(endDate)
        if (end.isBefore(start)) return "Дата окончания раньше даты начала"
        if (end.isBefore(LocalDate.now())) return "Дата окончания уже прошла"
        if (goals.isEmpty()) return "Выберите хотя бы одну цель"
        if (goals.any { it.target <= 0 }) return "Все цели должны быть больше нуля"
        val challenge = Challenge(
            id = "ch-${System.currentTimeMillis()}",
            title = title.trim(),
            description = description.trim(),
            startDate = start.toString(),
            endDate = end.toString(),
            mode = mode,
            intervalDays = if (mode == ChallengeMode.INTERVAL) intervalDays.coerceIn(1, 30) else 1,
            goals = goals,
            creatorCode = profile.code,
            creatorName = profile.name,
            participantCodes = listOf(profile.code),
            createdAt = isoNow(),
            updatedAt = isoNow(),
            visibility = visibility,
            privateKey = if (visibility == ChallengeVisibility.PRIVATE) CryptoBox.newKey() else null
        )
        repository.update { it.withChallenge(challenge) }
        screenStack += Screen.ChallengeDetail(challenge.id)
        uiMessage.value = if (visibility == ChallengeVisibility.PRIVATE) {
            "Приватный челлендж создан. Код приглашения — на странице челленджа"
        } else {
            "Челлендж создан"
        }
        autoSyncIfEnabled()
        return null
    }

    fun joinChallenge(id: String): String? {
        val profile = currentProfile() ?: return "Сначала войдите"
        val challenge = repository.snapshot().challenge(id) ?: return "Челлендж не найден"
        if (challenge.isPrivate) return "Это приватный челлендж — введите код приглашения"
        if (challenge.participantCodes.contains(profile.code)) return "Вы уже участвуете"
        if (challenge.status() == com.onlinechallenges.app.data.ChallengeStatus.FINISHED) {
            return "Челлендж уже завершён"
        }
        repository.update { it.withChallenge(challenge.withParticipant(profile.code)) }
        uiMessage.value = "Вы присоединились к челленджу"
        autoSyncIfEnabled()
        return null
    }

    fun joinPrivateChallenge(rawCode: String) {
        if (privateJoinBusy.value) return
        val profile = currentProfile() ?: run {
            uiMessage.value = "Сначала войдите"
            return
        }
        val parsed = InviteCodes.parse(rawCode) ?: run {
            uiMessage.value = "Неверный код приглашения"
            return
        }
        if (parsed.challengeId in repository.snapshot().deletedChallengeIds) {
            uiMessage.value = "Этот челлендж удалён организатором"
            return
        }
        val config = config.value
        if (!config.isConfigured) {
            uiMessage.value = "Синхронизация не настроена"
            return
        }
        privateJoinBusy.value = true
        viewModelScope.launch {
            try {
                val joined = withContext(Dispatchers.IO) {
                    val client: RemoteStorage = remoteStorageFor(config)
                    val path = SyncManager.privateBundlePath(parsed.challengeId)
                    val remote = client.getFileBytes(path)
                        ?: throw IllegalStateException("Челлендж не найден в репозитории")
                    val text = CryptoBox.decryptText(remote.bytes, parsed.key)
                        ?: throw IllegalStateException("Код не подходит к этому челленджу")
                    val bundle = PrivateBundle.fromJson(text)
                        ?: throw IllegalStateException("Не удалось прочитать данные челленджа")
                    if (bundle.challenge.id != parsed.challengeId) {
                        throw IllegalStateException("Код относится к другому челленджу")
                    }
                    if (!bundle.challenge.isPrivate) {
                        throw IllegalStateException("Это не приватный челлендж")
                    }
                    val existing = repository.snapshot().challenge(parsed.challengeId)
                    // В локальном состоянии может быть только публичная заглушка
                    // без целей. Полные данные всегда берём из расшифрованного бандла.
                    val base = if (existing != null && existing.goals.isNotEmpty()) {
                        existing
                    } else {
                        bundle.challenge
                    }
                    val alreadyParticipant = existing?.goals?.isNotEmpty() == true &&
                        existing.hasAccess(profile.code)
                    val challenge = base.copy(
                        visibility = ChallengeVisibility.PRIVATE,
                        privateKey = parsed.key,
                        participantCodes = (
                            base.participantCodes + bundle.challenge.participantCodes +
                                (existing?.participantCodes ?: emptyList())
                            ).distinct(),
                        isDemo = false
                    ).withParticipant(profile.code)
                    val mergedCheckIns = mergePrivateCheckIns(
                        repository.snapshot().checkIns.filter { it.challengeId == challenge.id },
                        bundle.checkIns
                    )
                    val mergedConfirmations = mergePrivateConfirmations(
                        repository.snapshot().confirmations.filter { it.challengeId == challenge.id },
                        bundle.confirmations
                    )
                    val updatedBundle = PrivateBundle(challenge, mergedCheckIns, mergedConfirmations)
                    // Повторный ввод того же кода не должен перезаписывать бандл.
                    // Иначе два устройства затирают отметки друг друга и получают
                    // конфликт версий при синхронизации.
                    if (!alreadyParticipant &&
                        updatedBundle.toJson().toString() != bundle.toJson().toString()
                    ) {
                        client.putFile(
                            path,
                            CryptoBox.encryptText(updatedBundle.toJson().toString(), parsed.key),
                            "Join private challenge",
                            remote.sha
                        )
                    }
                    updatedBundle to alreadyParticipant
                }
                repository.update { current ->
                    current
                        .withChallenge(joined.first.challenge)
                        .copy(
                            checkIns = current.checkIns.filterNot { it.challengeId == joined.first.challenge.id } +
                                joined.first.checkIns,
                            confirmations = current.confirmations.filterNot {
                                it.challengeId == joined.first.challenge.id
                            } + joined.first.confirmations
                        )
                }
                uiMessage.value = if (joined.second) {
                    "Вы уже участвуете в этом челлендже"
                } else {
                    "Вы присоединились к приватному челленджу"
                }
                syncNow()
            } catch (error: Exception) {
                uiMessage.value = error.message ?: "Не удалось присоединиться"
            } finally {
                privateJoinBusy.value = false
            }
        }
    }

    /** Меняет дату окончания. Доступно только организатору челленджа. */
    fun updateChallengeEndDate(challengeId: String, newEndDate: String): String? {
        val profile = currentProfile() ?: return "Сначала войдите"
        val challenge = repository.snapshot().challenge(challengeId) ?: return "Челлендж не найден"
        if (challenge.isDemo) return "Демо-челлендж нельзя изменить"
        if (!challenge.isManagedBy(profile.code)) return "Менять дату может только организатор"
        val newEnd = parseDateOrNull(newEndDate) ?: return "Введите корректную дату"
        if (newEnd.isBefore(challenge.start)) return "Дата окончания раньше даты начала"
        if (newEnd.isBefore(LocalDate.now())) return "Дата окончания уже прошла"
        val updated = challenge.copy(endDate = newEnd.toString(), updatedAt = isoNow())
        repository.update { current -> current.withChallenge(updated) }
        uiMessage.value = "Дата окончания изменена"
        viewModelScope.launch(Dispatchers.IO) {
            Awards.awardFinishedChallenges(repository)
            autoSyncIfEnabled()
        }
        return null
    }

    /** Удаляет челлендж и связанные с ним отметки. Доступно организатору. */
    fun deleteChallenge(challengeId: String): String? {
        val profile = currentProfile() ?: return "Сначала войдите"
        val state = repository.snapshot()
        val challenge = state.challenge(challengeId) ?: return "Челлендж не найден"
        if (challenge.isDemo) return "Демо-челлендж нельзя удалить"
        if (!challenge.isManagedBy(profile.code)) return "Удалять может только организатор"
        val remoteFiles = state.checkIns
            .filter { it.challengeId == challengeId }
            .flatMap { checkIn -> checkIn.results.flatMap { it.attachments } }
            .mapNotNull { it.remotePath }
            .filter { it.isNotBlank() }
            .distinct()
        repository.update { it.withoutChallenge(challengeId) }
        uiMessage.value = "Челлендж удалён"
        val config = config.value
        if (config.isConfigured) {
            viewModelScope.launch {
                val paths = if (challenge.isPrivate) {
                    listOf(SyncManager.privateBundlePath(challengeId)) + remoteFiles
                } else {
                    remoteFiles
                }
                val failed = withContext(Dispatchers.IO) {
                    val client: RemoteStorage = remoteStorageFor(config)
                    var count = 0
                    for (path in paths.distinct()) {
                        try {
                            client.deleteFile(path, "Delete challenge")
                        } catch (error: Exception) {
                            count++
                        }
                    }
                    count
                }
                if (failed > 0) {
                    uiMessage.value = "Челлендж удалён, но не все файлы удалось убрать"
                }
            }
        }
        autoSyncIfEnabled()
        return null
    }

    // ---------- Отметки ----------

    fun openCheckIn(challengeId: String, date: String) {
        val state = repository.snapshot()
        val challenge = state.challenge(challengeId) ?: return
        val profile = state.currentProfile() ?: return
        if (!challenge.participantCodes.contains(profile.code)) {
            uiMessage.value = "Сначала присоединитесь к челленджу"
            return
        }
        val today = LocalDate.now()
        if (today.isAfter(challenge.checkInDeadline())) {
            uiMessage.value = "Челлендж завершён — отметки закрыты"
            return
        }
        if (challenge.start.isAfter(today)) {
            uiMessage.value = "Челлендж ещё не начался"
            return
        }
        val requested = Dates.clamp(parseDate(date), challenge.start, minOf(challenge.end, today))
        val original = originalCheckInDraft(challengeId, requested.toString()) ?: return
        draftCache.keys.removeAll { it.startsWith("$challengeId|") }
        draft.value = original
        if (screenStack.lastOrNull() !is Screen.CheckInScreen) {
            screenStack += Screen.CheckInScreen(challengeId, requested.toString())
        }
    }

    fun setDraftDate(date: String) {
        val current = draft.value ?: return
        if (checkInSavePrompt.value != null) return
        val challenge = repository.snapshot().challenge(current.challengeId) ?: return
        val today = LocalDate.now()
        val requested = Dates.clamp(parseDate(date), challenge.start, minOf(challenge.end, today))
        if (today.isAfter(challenge.checkInDeadline())) {
            uiMessage.value = "Время для отметок истекло: можно успеть только до ${Dates.long(challenge.checkInDeadline())}"
            draft.value = null
            backInternal()
            return
        }
        val targetDate = requested.toString()
        if (targetDate == current.date) return

        if (isCurrentDraftDirty()) {
            checkInSavePrompt.value = CheckInPendingAction.DraftDate(targetDate)
            return
        }
        setDraftDateInternal(targetDate, preserveCurrent = true)
    }

    private fun setDraftDateInternal(date: String, preserveCurrent: Boolean = true) {
        val current = draft.value ?: return
        val challenge = repository.snapshot().challenge(current.challengeId) ?: return
        val today = LocalDate.now()
        val requested = Dates.clamp(parseDate(date), challenge.start, minOf(challenge.end, today))
        val targetDate = requested.toString()
        if (targetDate == current.date) return

        // Запоминаем черновик текущей даты и не теряем ввод при повторном выборе.
        draftCache[draftKey(current.challengeId, current.date)] = current

        val targetKey = draftKey(current.challengeId, targetDate)
        val cached = draftCache[targetKey]
        if (cached != null) {
            draft.value = cached
        } else if (preserveCurrent) {
            val state = repository.snapshot()
            val profile = state.currentProfile() ?: return
            val existing = state.checkIn(current.challengeId, profile.code, targetDate)
            draft.value = current.movedTo(targetDate, challenge.goals, existing)
        } else {
            draft.value = originalCheckInDraft(current.challengeId, targetDate)
                ?: current.movedTo(targetDate, challenge.goals, existing = null)
        }

        val screen = screenStack.lastOrNull()
        if (screen is Screen.CheckInScreen) {
            screenStack[screenStack.lastIndex] = Screen.CheckInScreen(current.challengeId, targetDate)
        }
    }

    private fun draftKey(challengeId: String, date: String): String = "$challengeId|$date"

    fun setDraftValue(goalId: String, value: String) {
        val current = draft.value ?: return
        draft.value = current.copy(values = current.values + (goalId to value))
    }

    fun setDraftNote(note: String) {
        draft.value = draft.value?.copy(note = note)
    }

    fun attachMedia(uri: Uri, goalId: String) {
        val current = draft.value ?: return
        val challenge = repository.snapshot().challenge(current.challengeId) ?: return
        val goal = challenge.goals.firstOrNull { it.id == goalId } ?: return
        val profile = repository.snapshot().currentProfile() ?: return
        if ((current.attachments[goalId]?.size ?: 0) >= 4) {
            uiMessage.value = "К одной цели можно приложить не больше 4 файлов"
            return
        }
        viewModelScope.launch {
            mediaBusyGoal.value = goalId
            try {
                val attachment = withContext(Dispatchers.IO) {
                    media.importProof(
                        uri = uri,
                        userCode = profile.code,
                        challengeId = challenge.id,
                        date = current.date,
                        goalId = goalId,
                        preferredType = goal.proofType
                    )
                }
                if (!ChallengeEngine.proofMatches(attachment.type, goal.proofType)) {
                    withContext(Dispatchers.IO) { media.deleteAttachment(attachment) }
                    uiMessage.value = "Для цели «${goal.name}» нужно ${goal.proofType.label.lowercase()}"
                    return@launch
                }
                val latest = draft.value ?: return@launch
                // Файл мог обрабатываться, пока пользователь переключил дату:
                // прикладываем его к текущему черновику того же челленджа.
                if (latest.challengeId != current.challengeId) return@launch
                val list = latest.attachments[goalId].orEmpty() + attachment
                draft.value = latest.copy(attachments = latest.attachments + (goalId to list))
            } catch (error: MediaException) {
                uiMessage.value = error.message
            } catch (error: Exception) {
                uiMessage.value = "Не удалось приложить файл: ${error.message}"
            } finally {
                mediaBusyGoal.value = null
            }
        }
    }

    fun removeDraftAttachment(goalId: String, attachmentId: String) {
        val current = draft.value ?: return
        val currentList = current.attachments[goalId].orEmpty()
        val list = currentList.filterNot { it.id == attachmentId }
        val removedAttachmentId = currentList.firstOrNull { it.id == attachmentId }?.id
        val originallySavedIds = originalCheckInDraft(current.challengeId, current.date)
            ?.attachments?.get(goalId).orEmpty().map { it.id }.toSet()
        val deleted = if (removedAttachmentId == null || removedAttachmentId !in originallySavedIds) {
            current.deletedAttachmentIds
        } else {
            (current.deletedAttachmentIds + removedAttachmentId).distinct()
        }
        draft.value = current.copy(attachments = current.attachments + (goalId to list), deletedAttachmentIds = deleted)
    }

    fun saveCheckIn(): String? {
        val current = draft.value ?: return "Черновик не найден"
        val state = repository.snapshot()
        val challenge = state.challenge(current.challengeId) ?: return "Челлендж не найден"
        val profile = state.currentProfile() ?: return "Сначала войдите"
        if (LocalDate.now().isAfter(challenge.checkInDeadline())) {
            draft.value = null
            return "Время для отметок истекло: можно успеть только до ${Dates.long(challenge.checkInDeadline())}"
        }
        val results = mutableListOf<GoalResult>()
        val existing = state.checkIn(challenge.id, profile.code, current.date)
        val healthActive = healthConnectState.value.connected
        for (goal in challenge.goals) {
            val raw = current.values[goal.id].orEmpty().trim()
            val actual = if (raw.isBlank()) 0.0 else parseNumber(raw)
                ?: return "Некорректное значение для «${goal.name}»"
            if (actual < 0) return "Значение не может быть отрицательным"
            if (actual > 10_000_000) return "Слишком большое значение для «${goal.name}»"
            val before = existing?.resultFor(goal.id)
            val isHealthGoal = goal.activityId == HEALTH_STEPS_ACTIVITY_ID ||
                goal.activityId == HEALTH_SLEEP_ACTIVITY_ID
            val trustedSource: String? = when {
                actual <= 0.0 -> null
                isHealthGoal && healthActive -> {
                    if (before != null &&
                        before.trustedSource == TrustedSources.HEALTH_CONNECT &&
                        kotlin.math.abs(before.actual - actual) < 0.0001
                    ) {
                        TrustedSources.HEALTH_CONNECT
                    } else {
                        TrustedSources.MANUAL
                    }
                }
                before?.isTrusted == true && kotlin.math.abs(before.actual - actual) < 0.0001 -> before.trustedSource
                else -> null
            }
            results += GoalResult(
                goalId = goal.id,
                actual = actual,
                attachments = current.attachments[goal.id].orEmpty(),
                trustedSource = trustedSource
            )
        }
        if (results.all { it.actual <= 0.0 && it.attachments.isEmpty() }) {
            return "Отметьте хотя бы одну цель"
        }
        val now = isoNow()
        val changedGoalIds = if (existing == null) emptySet() else challenge.goals
            .filter { goal ->
                val before = existing.resultFor(goal.id)
                val after = results.first { it.goalId == goal.id }
                val beforeActual = before?.actual ?: 0.0
                val actualChanged = kotlin.math.abs(beforeActual - after.actual) >= 0.0001
                val beforeProof = before?.attachments.orEmpty().map { it.id to (it.remotePath ?: it.localPath ?: "") }.toSet()
                val afterProof = after.attachments.map { it.id to (it.remotePath ?: it.localPath ?: "") }.toSet()
                actualChanged || beforeProof != afterProof
            }
            .map { it.id }
            .toSet()
        val deletedAttachmentIds = (existing?.deletedAttachmentIds.orEmpty() + current.deletedAttachmentIds).distinct()
        val checkIn = existing?.copy(
            results = results,
            note = current.note.trim(),
            deletedAttachmentIds = deletedAttachmentIds,
            updatedAt = now
        ) ?: CheckIn(
            id = java.util.UUID.randomUUID().toString(),
            challengeId = challenge.id,
            userCode = profile.code,
            date = current.date,
            results = results,
            note = current.note.trim(),
            deletedAttachmentIds = deletedAttachmentIds,
            createdAt = now,
            updatedAt = now
        )
        repository.update { data ->
            val confirmations = if (changedGoalIds.isEmpty()) data.confirmations else data.confirmations.map { confirmation ->
                if (confirmation.challengeId == checkIn.challengeId &&
                    confirmation.checkInUserCode == checkIn.userCode &&
                    confirmation.date == checkIn.date &&
                    confirmation.goalId in changedGoalIds &&
                    !confirmation.revoked
                ) {
                    confirmation.copy(revoked = true, updatedAt = now)
                } else {
                    confirmation
                }
            }
            data.withCheckIn(checkIn).copy(confirmations = confirmations)
        }
        viewModelScope.launch(Dispatchers.IO) { Awards.awardFinishedChallenges(repository) }
        // Не закрываем экран: пользователь может сразу выбрать другую дату
        // и сохранить ещё одну отметку, не возвращаясь в челлендж.
        val actualByGoal = results.associateBy { it.goalId }
        val savedDraft = current.copy(
            values = challenge.goals.associate { goal ->
                goal.id to draftInputValue(actualByGoal[goal.id]?.actual)
            },
            note = current.note.trim(),
            deletedAttachmentIds = emptyList(),
            existing = true
        )
        draft.value = savedDraft
        draftCache[draftKey(challenge.id, current.date)] = savedDraft
        uiMessage.value = if (existing == null) {
            "Отметка сохранена. Можно выбрать другую дату и продолжить."
        } else {
            "Отметка обновлена. Можно продолжить."
        }
        autoSyncIfEnabled()
        return null
    }

    /**
     * Ставит или снимает галочку подтверждения чужой цели.
     * Подтверждать можно только до окончания челленджа и только участникам.
     */
    fun toggleConfirmation(checkIn: CheckIn, goalId: String, actual: Double): String? {
        val state = repository.snapshot()
        val profile = state.currentProfile() ?: return "Сначала войдите"
        val challenge = state.challenge(checkIn.challengeId) ?: return "Челлендж не найден"
        val today = LocalDate.now()
        if (today.isAfter(challenge.checkInDeadline())) return "Челлендж завершён — подтверждения закрыты"
        if (!challenge.participantCodes.contains(profile.code)) return "Вы не участвуете в челлендже"
        if (checkIn.userCode == profile.code) return "Нельзя подтверждать свою отметку"
        if (!challenge.participantCodes.contains(checkIn.userCode)) return "Участник не найден"
        val goal = challenge.goals.firstOrNull { it.id == goalId } ?: return "Цель не найдена"
        if (actual <= 0.0) return "Нет результата для подтверждения"
        val now = isoNow()
        val existing = state.confirmations.firstOrNull {
            it.challengeId == challenge.id &&
                it.checkInUserCode == checkIn.userCode &&
                it.date == checkIn.date &&
                it.goalId == goal.id &&
                it.confirmerCode == profile.code
        }
        val alreadyActive = existing != null &&
            !existing.revoked &&
            kotlin.math.abs(existing.actual - actual) < 0.0001
        val updated = when {
            alreadyActive -> existing!!.copy(revoked = true, updatedAt = now)
            existing == null -> PeerConfirmation(
                challengeId = challenge.id,
                checkInUserCode = checkIn.userCode,
                date = checkIn.date,
                goalId = goal.id,
                confirmerCode = profile.code,
                actual = actual,
                createdAt = now,
                updatedAt = now
            )
            else -> existing.copy(actual = actual, revoked = false, updatedAt = now)
        }
        repository.update { data ->
            data.copy(confirmations = data.confirmations.filterNot { it.key == updated.key } + updated)
        }
        uiMessage.value = if (updated.revoked) "Подтверждение снято" else "Результат подтверждён"
        autoSyncIfEnabled()
        return null
    }

    // ---------- Реакции ----------

    fun loadReactions(checkIns: List<CheckIn>) {
        if (!ReactionRepository.isConfigured || checkIns.isEmpty()) return
        val ids = checkIns.map {
            ReactionRepository.checkInId(it.challengeId, it.userCode, it.date)
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { ReactionRepository.load(ids) }
                .onSuccess { reactions.value = it }
                .onFailure { error ->
                    reactionError.value = error.message ?: "Не удалось загрузить реакции"
                }
        }
    }

    fun toggleReaction(checkIn: CheckIn, type: ReactionType) {
        if (!SupabaseAuth.isConfigured) {
            reactionError.value = "Сервер реакций не настроен в приложении"
            return
        }
        if (!SupabaseAuth.isSignedIn()) {
            reactionError.value = "Войдите с email и паролем, чтобы ставить реакции"
            return
        }
        if (checkIn.userCode == currentProfile()?.code) {
            reactionError.value = "Нельзя ставить реакцию на свою отметку"
            return
        }
        val challenge = repository.snapshot().challenges.firstOrNull { it.id == checkIn.challengeId }
        val profileCode = currentProfile()?.code
        if (challenge == null || profileCode == null || !challenge.participantCodes.contains(profileCode)) {
            reactionError.value = "Реакции могут ставить только участники этого челленджа"
            return
        }
        if (challenge.status() == ChallengeStatus.FINISHED) {
            reactionError.value = "В завершённом челлендже реакции недоступны"
            return
        }
        val id = ReactionRepository.checkInId(checkIn.challengeId, checkIn.userCode, checkIn.date)
        reactionError.value = null
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { ReactionRepository.toggle(id, type) }
                .onSuccess {
                    val ids = (reactions.value.counts.keys + id).distinct()
                    runCatching { ReactionRepository.load(ids) }
                        .onSuccess { reactions.value = it }
                }
                .onFailure { error ->
                    reactionError.value = error.message ?: "Не удалось сохранить реакцию"
                }
        }
    }

    fun clearReactionError() {
        reactionError.value = null
    }

    // ---------- Синхронизация ----------

    fun shouldPromptSyncOnClose(atRoot: Boolean = true): Boolean =
        CloseSyncPolicy.shouldPrompt(
            autoSync = config.value.autoSync,
            hasUnsyncedChanges = repository.hasUnsyncedChanges.value,
            atRoot = atRoot,
            syncRunning = syncState.value.running
        )

    fun saveSyncSettings(autoSync: Boolean): String? {
        val current = syncPrefs.load()
        syncPrefs.save(
            current.copy(
                autoSync = autoSync
            )
        )
        config.value = syncPrefs.load()
        uiMessage.value = "Настройки синхронизации сохранены"
        return null
    }

    fun testConnection() {
        val current = config.value
        if (!current.isConfigured) {
            SyncDiagnosticLog.clear()
            SyncDiagnosticLog.event("TEST_CONNECTION_ERROR", "Sync is not configured")
            syncState.value = syncState.value.copy(message = "Синхронизация не настроена", error = true)
            return
        }
        viewModelScope.launch {
            SyncDiagnosticLog.clear()
            SyncDiagnosticLog.event(
                "TEST_CONNECTION_START",
                "backend=GitHubClient/direct directToken=${current.token.isNotBlank()}"
            )
            syncState.value = syncState.value.copy(running = true, message = "Проверяем подключение…", error = false)
            try {
                val message = withContext(Dispatchers.IO) {
                    remoteStorageFor(current).testConnection()
                }
                SyncDiagnosticLog.event("TEST_CONNECTION_SUCCESS", message)
                syncState.value = syncState.value.copy(running = false, message = message, error = false)
            } catch (error: Exception) {
                SyncDiagnosticLog.event("TEST_CONNECTION_ERROR", SyncDiagnosticLog.describe(error))
                syncState.value = syncState.value.copy(
                    running = false,
                    message = error.message ?: "Не удалось подключиться",
                    error = true
                )
            } finally {
                syncState.value = syncState.value.copy(running = false)
            }
        }
    }

    fun syncNow() {
        if (syncState.value.running) return
        val current = config.value
        if (!current.isConfigured) {
            uiMessage.value = "Синхронизация не настроена"
            return
        }
        viewModelScope.launch { performSync() }
    }

    /** Close-time sync awaits SyncManager.sync itself; callers must not finish before it returns. */
    suspend fun syncForClose(): Boolean {
        if (syncState.value.running) return false
        val current = config.value
        if (!current.isConfigured) {
            syncState.value = syncState.value.copy(message = "Синхронизация не настроена", error = true)
            uiMessage.value = "Синхронизация не настроена"
            return false
        }
        return performSync()
    }

    private suspend fun performSync(): Boolean {
        syncState.value = SyncUiState(
            running = true,
            message = "Синхронизация...",
            error = false,
            lastSync = syncState.value.lastSync
        )
        return try {
            val revisionBefore = repository.currentRevision()
            val summary = withContext(Dispatchers.IO) { syncManager.sync() }
            config.value = withContext(Dispatchers.IO) { syncPrefs.load() }
            if (summary.warnings.isEmpty()) {
                repository.clearUnsyncedChangesIfRevision(revisionBefore)
            } else {
                // Частичная синхронизация: локальные изменения не считаются опубликованными.
                repository.markUnsyncedAfterPartialSync()
            }
            withContext(Dispatchers.IO) { Awards.awardFinishedChallenges(repository) }
            withContext(Dispatchers.IO) { repository.flush() }
            syncState.value = SyncUiState(
                running = false,
                message = buildString {
                    append("Готово: ${summary.challenges} челленджей, ${summary.checkIns} отметок")
                    if (summary.uploadedMedia > 0) append(", файлов: ${summary.uploadedMedia}")
                    if (summary.warnings.isNotEmpty()) append(". Предупреждений: ${summary.warnings.size}")
                },
                error = summary.warnings.isNotEmpty(),
                lastSync = syncPrefs.lastSync()
            )
            if (summary.warnings.isNotEmpty()) {
                uiMessage.value = summary.warnings.first()
            }
            true
        } catch (error: Exception) {
            syncState.value = SyncUiState(
                running = false,
                message = error.message ?: "Ошибка синхронизации",
                error = true,
                lastSync = syncState.value.lastSync
            )
            false
        } finally {
            syncState.value = syncState.value.copy(running = false)
        }
    }

    private fun autoSyncIfEnabled() {
        val current = config.value
        if (current.autoSync && current.isConfigured) syncNow()
    }

    // ---------- Обновления ----------

    fun checkForUpdates() {
        when (updateState.value) {
            is UpdateState.Checking, is UpdateState.Downloading -> return
            else -> Unit
        }
        val currentVersion = BuildConfig.VERSION_NAME
        updateState.value = UpdateState.Checking
        viewModelScope.launch {
            try {
                val release = withContext(Dispatchers.IO) {
                    GitHubUpdate.fetchLatest(currentVersion)
                }
                updateState.value = when {
                    !GitHubUpdate.isNewer(release.version, currentVersion) ->
                        UpdateState.UpToDate(currentVersion)
                    release.apkUrl.isNullOrBlank() -> UpdateState.Error(
                        title = "Обновление недоступно",
                        message = "В последнем релизе на GitHub не найден APK-файл.",
                        retry = UpdateState.Retry.Check
                    )
                    else -> UpdateState.Available(release)
                }
            } catch (error: Exception) {
                updateState.value = UpdateState.Error(
                    title = "Не удалось проверить обновления",
                    message = "Не удалось получить данные с GitHub. " +
                        "Проверьте подключение к интернету и попробуйте ещё раз.",
                    retry = UpdateState.Retry.Check
                )
            }
        }
    }

    fun downloadUpdate(release: GitHubRelease) {
        val url = release.apkUrl ?: return
        if (updateState.value is UpdateState.Downloading) return
        val currentVersion = BuildConfig.VERSION_NAME
        val app = getApplication<Application>()
        updateState.value = UpdateState.Downloading(release.version, 0)
        viewModelScope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    val directory = File(app.cacheDir, "updates").apply { mkdirs() }
                    directory.listFiles()?.forEach { it.delete() }
                    val target = File(directory, "OnlineChallenges-${release.version}.apk")
                    GitHubUpdate.downloadApk(
                        url = url,
                        target = target,
                        expectedSize = release.apkSize,
                        currentVersion = currentVersion
                    ) { percent ->
                        updateState.value = UpdateState.Downloading(release.version, percent)
                    }
                    val archiveVersion = ApkVerifier.versionName(app, target)
                    val archiveCode = ApkVerifier.versionCode(app, target)
                    if (!ApkVerifier.isSameApp(app, target) ||
                        archiveVersion != release.version ||
                        (archiveCode ?: 0L) <= BuildConfig.VERSION_CODE.toLong()
                    ) {
                        target.delete()
                        throw InvalidUpdateApkException()
                    }
                    target
                }
                updateState.value = UpdateState.Ready(release, file)
            } catch (error: InvalidUpdateApkException) {
                updateState.value = UpdateState.Error(
                    title = "Не удалось скачать обновление",
                    message = "Скачанный файл не подходит: это не APK «Онлайн челленджей» " +
                        "или его подпись не совпадает с установленной версией.",
                    retry = UpdateState.Retry.Download(release)
                )
            } catch (error: Exception) {
                updateState.value = UpdateState.Error(
                    title = "Не удалось скачать обновление",
                    message = "Не удалось скачать APK. Проверьте подключение к интернету " +
                        "и попробуйте ещё раз.",
                    retry = UpdateState.Retry.Download(release)
                )
            }
        }
    }

    fun retryUpdate() {
        when (val state = updateState.value) {
            is UpdateState.Error -> when (val retry = state.retry) {
                is UpdateState.Retry.Check -> checkForUpdates()
                is UpdateState.Retry.Download -> downloadUpdate(retry.release)
            }
            else -> Unit
        }
    }

    fun dismissUpdate() {
        if (updateState.value is UpdateState.Downloading) return
        updateState.value = UpdateState.Idle
    }

    fun consumeReadyUpdate() {
        if (updateState.value is UpdateState.Ready) updateState.value = UpdateState.Idle
    }

    // ---------- Демо и утилиты ----------

    fun clearDemoData() {
        DemoData.clear(repository)
        uiMessage.value = "Демо-данные удалены"
    }

    fun consumeMessage() {
        uiMessage.value = null
    }

    fun attachmentModel(attachment: Attachment): Any? {
        val local = repository.fileFor(attachment.localPath)
        if (local != null) return local
        val remote = attachment.remotePath
        if (!remote.isNullOrBlank() && !isPrivateMediaPath(remote)) {
            return publicAttachmentUrl(remote)
        }
        return null
    }

    fun attachmentLocalFile(attachment: Attachment): File? = repository.fileFor(attachment.localPath)

    fun remotePageUrl(attachment: Attachment): String? {
        val remote = attachment.remotePath ?: return null
        if (isPrivateMediaPath(remote)) return null
        return publicAttachmentUrl(remote)
    }

    /** Публичные медиа читаются с raw.githubusercontent.com (быстрее GitHub Pages и не требует сборки сайта). */
    private fun publicAttachmentUrl(remote: String): String? {
        val config = config.value
        if (!config.isConfigured) return null
        if (remote.contains("..") || remote.startsWith("/") || remote.contains("\\")) return null
        return GitHubClient(config).rawUrl(remote)
    }

    private fun isPrivateMediaPath(path: String): Boolean =
        path.startsWith("data/private/", ignoreCase = true)

    /**
     * Локальные файлы открываются сразу, публичные — через GitHub Pages,
     * приватные скачиваются и расшифровываются во временную папку.
     */
    fun openAttachment(context: Context, attachment: Attachment, challengeId: String) {
        val allowedMime = attachment.mime.takeIf {
            it.startsWith("image/") || it.startsWith("video/") || it == "application/pdf" || it.startsWith("text/")
        } ?: "application/octet-stream"
        val local = repository.fileFor(attachment.localPath)
        if (local != null) {
            openLocalFile(context, local, allowedMime)
            return
        }
        val remote = attachment.remotePath
        if (remote.isNullOrBlank()) {
            Toast.makeText(context, "Файл ещё не загружен", Toast.LENGTH_SHORT).show()
            return
        }
        val challenge = repository.snapshot().challenge(challengeId)
        if (challenge?.isPrivate != true || !isPrivateMediaPath(remote)) {
            val publicUrl = publicAttachmentUrl(remote)
            if (publicUrl == null) {
                Toast.makeText(context, "Ссылка на файл недоступна", Toast.LENGTH_SHORT).show()
            } else {
                openUrl(context, publicUrl, allowedMime)
            }
            return
        }
        val key = challenge.privateKey
        if (key.isNullOrBlank()) {
            Toast.makeText(context, "Нет ключа для расшифровки файла", Toast.LENGTH_SHORT).show()
            return
        }
        viewModelScope.launch {
            try {
                val dir = File(getApplication<Application>().cacheDir, "private-media").apply { mkdirs() }
                val safeName = attachment.fileName.ifBlank { attachment.id }
                    .replace(Regex("[^A-Za-z0-9._-]"), "_")
                    .trimStart('.')
                    .take(120)
                    .ifBlank { "file" }
                val safeId = attachment.id
                    .replace(Regex("[^A-Za-z0-9._-]"), "_")
                    .trimStart('.')
                    .take(48)
                    .ifBlank { "attachment" }
                val target = File(dir, "${safeId}_$safeName")
                val expectedSize = attachment.sizeBytes.takeIf { it > 0 }
                val cached = target.exists() && target.length() > 0 && (expectedSize == null || target.length() == expectedSize)
                if (!cached) {
                    Toast.makeText(context, "Скачиваем файл…", Toast.LENGTH_SHORT).show()
                }
                val file = withContext(Dispatchers.IO) {
                    // Кэш: если файл уже скачан/расшифрован и его размер совпадает с текущим вложением,
                    // открываем локальную копию без повторного скачивания.
                    if (cached) return@withContext target

                    val client: RemoteStorage = remoteStorageFor(config.value)
                    val remoteFile = client.getFileBytes(remote)
                        ?: throw IllegalStateException("Файл не найден в репозитории")
                    val bytes = CryptoBox.decryptBytes(remoteFile.bytes, key)
                        ?: throw IllegalStateException("Не удалось расшифровать файл")

                    // Пишем атомарно, чтобы не оставить битый кэш при сбое.
                    val tmp = File(dir, "${target.name}.tmp")
                    tmp.writeBytes(bytes)
                    if (!tmp.renameTo(target)) {
                        target.writeBytes(bytes)
                        tmp.delete()
                    }
                    target
                }
                openLocalFile(context, file, allowedMime)
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                Toast.makeText(
                    context,
                    error.message ?: "Не удалось открыть файл",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun openLocalFile(context: Context, file: File, mime: String) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        openUrl(context, uri.toString(), mime, grantRead = true)
    }

    private fun openUrl(context: Context, url: String, mime: String, grantRead: Boolean = false) {
        if (!grantRead && !isAllowedExternalUrl(url)) {
            Toast.makeText(context, "Ссылка отклонена", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(url), mime)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (grantRead) addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { context.startActivity(intent) }.onFailure {
            Toast.makeText(context, "Нет приложения для этого файла", Toast.LENGTH_SHORT).show()
        }
    }

    private fun clearPrivateMediaCache() {
        val dir = File(getApplication<Application>().cacheDir, "private-media")
        runCatching { dir.listFiles()?.forEach { it.delete() } }
    }

    private fun mergePrivateCheckIns(local: List<CheckIn>, remote: List<CheckIn>): List<CheckIn> {
        val map = LinkedHashMap<String, CheckIn>()
        local.forEach { map["${it.challengeId}|${it.userCode}|${it.date}"] = it }
        remote.forEach { candidate ->
            val key = "${candidate.challengeId}|${candidate.userCode}|${candidate.date}"
            val current = map[key]
            map[key] = if (current == null || candidate.updatedAt > current.updatedAt) {
                candidate.copy(isDemo = false)
            } else {
                current
            }
        }
        return map.values.toList()
    }

    private fun mergePrivateConfirmations(
        local: List<PeerConfirmation>,
        remote: List<PeerConfirmation>
    ): List<PeerConfirmation> {
        val map = LinkedHashMap<String, PeerConfirmation>()
        local.forEach { map[it.key] = it }
        remote.forEach { candidate ->
            val current = map[candidate.key]
            map[candidate.key] = if (current == null || candidate.updatedAt > current.updatedAt) {
                candidate.copy(isDemo = false)
            } else {
                current
            }
        }
        return map.values.toList()
    }

    fun avatarModel(profile: Profile?): Any? {
        if (profile == null) return null
        val local = repository.fileFor(profile.avatarLocalPath)
        if (local != null) return local
        val remote = profile.avatarRepoPath
        if (!remote.isNullOrBlank()) return config.value.pagesUrl + remote
        return null
    }

    private fun parseNumber(value: String): Double? =
        value.trim().replace(',', '.').toDoubleOrNull()

    fun userCode(): String = currentProfile()?.code ?: ""
}

private class InvalidUpdateApkException : Exception()
