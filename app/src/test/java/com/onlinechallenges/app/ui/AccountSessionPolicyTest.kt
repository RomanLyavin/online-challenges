package com.onlinechallenges.app.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountSessionPolicyTest {
    @Test
    fun `asks to sign in only after an unauthenticated session is confirmed`() {
        assertFalse(
            AccountSessionPolicy.shouldShowLoginPrompt(
                configured = true,
                state = AccountSessionState.Unknown
            )
        )
        assertFalse(
            AccountSessionPolicy.shouldShowLoginPrompt(
                configured = true,
                state = AccountSessionState.SignedIn
            )
        )
        assertTrue(
            AccountSessionPolicy.shouldShowLoginPrompt(
                configured = true,
                state = AccountSessionState.SignedOut
            )
        )
    }

    @Test
    fun `never asks to sign in when Supabase is not configured`() {
        assertFalse(
            AccountSessionPolicy.shouldShowLoginPrompt(
                configured = false,
                state = AccountSessionState.SignedOut
            )
        )
    }
}
