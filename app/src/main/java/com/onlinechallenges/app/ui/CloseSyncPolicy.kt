package com.onlinechallenges.app.ui

object CloseSyncPolicy {
    fun shouldPrompt(
        autoSync: Boolean,
        hasUnsyncedChanges: Boolean,
        atRoot: Boolean,
        syncRunning: Boolean = false
    ): Boolean = atRoot && !autoSync && hasUnsyncedChanges && !syncRunning
}
