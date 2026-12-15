package com.onlinechallenges.app.ui

/**
 * Состояние Supabase-сессии для UI. [Unknown] — сессия ещё восстанавливается
 * из локального хранилища, поэтому просить войти рано.
 */
enum class AccountSessionState {
    Unknown,
    SignedIn,
    SignedOut
}

object AccountSessionPolicy {
    fun shouldShowLoginPrompt(
        configured: Boolean,
        state: AccountSessionState
    ): Boolean = configured && state == AccountSessionState.SignedOut
}
