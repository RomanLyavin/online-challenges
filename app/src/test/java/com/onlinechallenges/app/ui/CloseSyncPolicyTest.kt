package com.onlinechallenges.app.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloseSyncPolicyTest {
    @Test
    fun `prompts only on root when autoSync off changes exist and sync idle`() {
        assertTrue(CloseSyncPolicy.shouldPrompt(autoSync = false, hasUnsyncedChanges = true, atRoot = true))
        assertFalse(CloseSyncPolicy.shouldPrompt(autoSync = true, hasUnsyncedChanges = true, atRoot = true))
        assertFalse(CloseSyncPolicy.shouldPrompt(autoSync = false, hasUnsyncedChanges = false, atRoot = true))
        assertFalse(CloseSyncPolicy.shouldPrompt(autoSync = false, hasUnsyncedChanges = true, atRoot = false))
        assertFalse(CloseSyncPolicy.shouldPrompt(autoSync = false, hasUnsyncedChanges = true, atRoot = true, syncRunning = true))
    }
}
