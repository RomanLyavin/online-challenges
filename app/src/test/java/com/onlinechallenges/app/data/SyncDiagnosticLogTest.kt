package com.onlinechallenges.app.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class SyncDiagnosticLogTest {

    @Test
    fun `sanitize removes keys tokens authorization and private keys`() {
        val raw = """
            X-Sync-Key: super-secret-key
            Authorization: Bearer abc.def.ghi
            github_pat_1234567890abcdef
            key=hidden-key password=hidden-password token=hidden-token
            -----BEGIN PRIVATE KEY-----
            secret
            -----END PRIVATE KEY-----
        """.trimIndent()

        val safe = SyncDiagnosticLog.sanitize(raw)

        assertFalse(safe.contains("super-secret-key"))
        assertFalse(safe.contains("abc.def.ghi"))
        assertFalse(safe.contains("github_pat_1234567890abcdef"))
        assertFalse(safe.contains("hidden-key"))
        assertFalse(safe.contains("hidden-password"))
        assertFalse(safe.contains("hidden-token"))
        assertFalse(safe.contains("secret"))
        assertTrue(safe.contains("<redacted>") || safe.contains("<redacted-private-key>"))
    }

    @Test
    fun `events are bounded and contain safe details`() {
        SyncDiagnosticLog.clear()
        repeat(305) { index ->
            SyncDiagnosticLog.event("STEP_$index", "path=data/v2/index.json X-Sync-Key=secret-$index")
        }

        val entries = SyncDiagnosticLog.entries.value

        assertEquals(300, entries.size)
        assertTrue(entries.first().contains("STEP_5"))
        assertTrue(entries.last().contains("STEP_304"))
        assertTrue(entries.all { it.contains("path=data/v2/index.json") })
        assertTrue(entries.none { it.contains("secret-") })
    }

    @Test
    fun `remote storage logs failed operation with sanitized exception and no payload`() = runBlocking {
        val remote = SyncDiagnosticRemoteStorage(
            delegate = object : RemoteStorage {
                override suspend fun getFile(path: String): RemoteFile =
                    throw IOException("X-Sync-Key: hidden-key github_pat_hidden123 path=$path")
                override suspend fun getFileBytes(path: String): RemoteBytes? = null
                override suspend fun putFile(path: String, bytes: ByteArray, message: String, sha: String?): String = ""
                override suspend fun deleteFile(path: String, message: String): Boolean = false
                override suspend fun testConnection(): String = "ok"
                override fun rawUrl(path: String): String? = null
            },
            backend = "test"
        )

        SyncDiagnosticLog.clear()
        val failed = runCatching { remote.getFile("data/catalog.json") }

        assertTrue(failed.isFailure)
        val log = SyncDiagnosticLog.entries.value.joinToString("\n")
        assertTrue(log.contains("REMOTE_GET_FILE_ERROR"))
        assertTrue(log.contains("path=data/catalog.json"))
        assertTrue(log.contains("IOException"))
        assertFalse(log.contains("hidden-key"))
        assertFalse(log.contains("github_pat_hidden123"))
    }

    @Test
    fun `remote storage logs successful and failed operations without payloads`() = runBlocking {
        val secret = "super-secret-request-value"
        val remote = SyncDiagnosticRemoteStorage(
            delegate = object : RemoteStorage {
                override suspend fun getFile(path: String): RemoteFile = RemoteFile("payload", "sha")
                override suspend fun getFileBytes(path: String): RemoteBytes = RemoteBytes(secret.toByteArray(), "sha")
                override suspend fun putFile(path: String, bytes: ByteArray, message: String, sha: String?): String = "new-sha"
                override suspend fun deleteFile(path: String, message: String): Boolean = true
                override suspend fun testConnection(): String = "ok"
                override fun rawUrl(path: String): String? = null
            },
            backend = "test"
        )

        SyncDiagnosticLog.clear()
        remote.getFile("data/catalog.json")
        remote.getFileBytes("data/private/example.enc")
        remote.putFile("data/catalog.json", secret.toByteArray(), "Sync catalog", "sha")
        remote.deleteFile("data/private/example.enc", "Delete")
        remote.testConnection()

        val log = SyncDiagnosticLog.entries.value.joinToString("\n")
        assertTrue(log.contains("REMOTE_GET_FILE_START"))
        assertTrue(log.contains("REMOTE_GET_FILE_DONE"))
        assertTrue(log.contains("REMOTE_GET_BYTES_START"))
        assertTrue(log.contains("REMOTE_GET_BYTES_DONE"))
        assertTrue(log.contains("REMOTE_PUT_FILE_START"))
        assertTrue(log.contains("REMOTE_PUT_FILE_DONE"))
        assertTrue(log.contains("REMOTE_DELETE_FILE_START"))
        assertTrue(log.contains("REMOTE_DELETE_FILE_DONE"))
        assertTrue(log.contains("REMOTE_TEST_CONNECTION_START"))
        assertTrue(log.contains("REMOTE_TEST_CONNECTION_DONE"))
        assertTrue(log.contains("path=data/catalog.json"))
        assertTrue(log.contains("path=data/private/example.enc"))
        assertFalse(log.contains(secret))
        assertFalse(log.contains("payload"))
    }
}
