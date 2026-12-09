package com.onlinechallenges.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncWorkerStorageTest {

    @Test
    fun `worker url inserts slash between worker base and api path`() {
        val baseUrl = "https://online-challenges-sync.trackfix-bug-report.workers.dev"

        val result = workerUrl(baseUrl, "/v1/file")

        assertEquals("$baseUrl/v1/file", result)
        assertFalse(result.contains("workers.devv1"))
    }

    @Test
    fun `worker url accepts base trailing slash and path without leading slash`() {
        val baseUrl = "https://online-challenges-sync.trackfix-bug-report.workers.dev/"

        assertEquals(
            "https://online-challenges-sync.trackfix-bug-report.workers.dev/v1/file",
            workerUrl(baseUrl, "v1/file")
        )
        assertEquals(
            "https://online-challenges-sync.trackfix-bug-report.workers.dev/v1/file",
            workerUrl(baseUrl.trimEnd('/'), "/v1/file")
        )
    }

    @Test
    fun `worker url preserves query string and health path`() {
        val baseUrl = "https://online-challenges-sync.trackfix-bug-report.workers.dev/"

        assertEquals(
            "https://online-challenges-sync.trackfix-bug-report.workers.dev/v1/file?path=challenges%2Fmain.json",
            workerUrl(baseUrl, "/v1/file?path=challenges%2Fmain.json")
        )
        assertEquals(
            "https://online-challenges-sync.trackfix-bug-report.workers.dev/health",
            workerUrl(baseUrl, "/health")
        )
    }

    @Test
    fun `worker url generated for real sync request starts with correct domain and slash`() {
        val result = workerUrl(
            "https://online-challenges-sync.trackfix-bug-report.workers.dev",
            "/v1/file?path=challenges%2Fmain.json"
        )

        assertTrue(result.startsWith("https://online-challenges-sync.trackfix-bug-report.workers.dev/"))
        assertFalse(result.contains("workers.devv1"))
    }

    private fun workerUrl(baseUrl: String, path: String): String {
        val storage = SyncWorkerStorage(GitHubConfig(workerUrl = baseUrl))
        val method = SyncWorkerStorage::class.java.getDeclaredMethod("workerUrl", String::class.java)
        method.isAccessible = true
        return method.invoke(storage, path) as String
    }
}
