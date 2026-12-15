package com.onlinechallenges.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EmbeddedTokenTest {
    @Test
    fun `embedded token deobfuscates when configured at build time`() {
        val value = EmbeddedToken.value
        if (value.isNotEmpty()) {
            assertEquals(value.trim(), value)
            assertTrue(value.startsWith("github_pat_") || value.startsWith("ghp_"))
            assertTrue(value.length > 20)
        }
    }
}
