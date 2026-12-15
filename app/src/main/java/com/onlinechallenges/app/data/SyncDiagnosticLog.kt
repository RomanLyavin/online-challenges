package com.onlinechallenges.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Bounded, secret-safe diagnostic timeline for one sync/test attempt. */
object SyncDiagnosticLog {
    private const val MAX_ENTRIES = 300
    private const val MAX_DETAILS_LENGTH = 600

    private val _entries = MutableStateFlow<List<String>>(emptyList())
    val entries = _entries.asStateFlow()

    private val timeFormatter = DateTimeFormatter
        .ofPattern("HH:mm:ss.SSS")
        .withZone(ZoneId.systemDefault())

    fun clear() {
        _entries.value = emptyList()
    }

    fun event(stage: String, details: String = "") {
        val safeStage = sanitize(stage).replace('\n', ' ').replace('\r', ' ').take(100).ifBlank { "EVENT" }
        val safeDetails = sanitize(details).replace('\n', ' ').replace('\r', ' ').take(MAX_DETAILS_LENGTH)
        val timestamp = timeFormatter.format(Instant.now())
        val line = buildString {
            append(timestamp)
            append(' ')
            append(safeStage)
            if (safeDetails.isNotBlank()) {
                append(" | ")
                append(safeDetails)
            }
        }
        _entries.update { current -> (current + line).takeLast(MAX_ENTRIES) }
    }

    fun describe(error: Throwable): String {
        val type = error::class.java.simpleName.ifBlank { error::class.java.name }
        val message = sanitize(error.message.orEmpty()).take(300)
        val cause = error.cause
        val causeDescription = if (cause == null) "" else {
            val causeType = cause::class.java.simpleName.ifBlank { cause::class.java.name }
            val causeMessage = sanitize(cause.message.orEmpty()).take(200)
            if (causeMessage.isBlank()) " cause=$causeType" else " cause=$causeType:$causeMessage"
        }
        return if (message.isBlank()) "$type$causeDescription" else "$type: $message$causeDescription"
    }

    internal fun sanitize(value: String): String {
        if (value.isBlank()) return ""
        var safe = value
        safe = safe.replace(
            Regex("(?s)-----BEGIN[A-Z ]*PRIVATE KEY-----.*?-----END[A-Z ]*PRIVATE KEY-----"),
            "<redacted-private-key>"
        )
        safe = safe.replace(Regex("github_pat_[A-Za-z0-9_]+"), "<redacted>")
        safe = safe.replace(Regex("gh[pousr]_[A-Za-z0-9]{10,}"), "<redacted>")
        safe = safe.replace(Regex("(?i)Bearer\\s+[A-Za-z0-9._~+/=-]+"), "Bearer <redacted>")
        safe = safe.replace(
            Regex(
                "(?i)\\b(X-Sync-Key|X_Sync_Key|Authorization|Bearer|GITHUB_TOKEN_B64|GITHUB_TOKEN|SYNC_KEY|" +
                    "CLOUDFLARE_API_TOKEN|CF_API_TOKEN|sync_worker_key|access_token|refresh_token|apikey|api-key|" +
                    "token|key|password|private_key|api_key|secret|service_role)" +
                    "\\s*[:=]\\s*[^\\s,;&]+"
            )
        ) { match -> "${match.groupValues[1]}=<redacted>" }
        safe = safe.replace(
            Regex("(?i)([?&](?:access_token|refresh_token|token|key|apikey|sig|signature|secret)=)[^&#\\s]+")
        ) { match -> "${match.groupValues[1]}<redacted>" }
        return safe
    }
}

class SyncDiagnosticRemoteStorage(
    private val delegate: RemoteStorage,
    private val backend: String
) : RemoteStorage {

    override suspend fun getFile(path: String): RemoteFile? {
        val startedNanos = System.nanoTime()
        SyncDiagnosticLog.event("REMOTE_GET_FILE_START", "backend=$backend path=$path")
        try {
            val result = delegate.getFile(path)
            SyncDiagnosticLog.event(
                "REMOTE_GET_FILE_DONE",
                "backend=$backend path=$path found=${result != null} " +
                    "chars=${result?.text?.length ?: 0} shaPresent=${!result?.sha.isNullOrBlank()} " +
                    "elapsedMs=${elapsedMs(startedNanos)}"
            )
            return result
        } catch (error: CancellationException) {
            SyncDiagnosticLog.event(
                "REMOTE_GET_FILE_CANCELLED",
                "backend=$backend path=$path elapsedMs=${elapsedMs(startedNanos)} error=${SyncDiagnosticLog.describe(error)}"
            )
            throw error
        } catch (error: Exception) {
            SyncDiagnosticLog.event(
                "REMOTE_GET_FILE_ERROR",
                "backend=$backend path=$path elapsedMs=${elapsedMs(startedNanos)} error=${SyncDiagnosticLog.describe(error)}"
            )
            throw error
        }
    }

    override suspend fun getFileBytes(path: String): RemoteBytes? {
        val startedNanos = System.nanoTime()
        SyncDiagnosticLog.event("REMOTE_GET_BYTES_START", "backend=$backend path=$path")
        try {
            val result = delegate.getFileBytes(path)
            SyncDiagnosticLog.event(
                "REMOTE_GET_BYTES_DONE",
                "backend=$backend path=$path found=${result != null} bytes=${result?.bytes?.size ?: 0} " +
                    "shaPresent=${!result?.sha.isNullOrBlank()} elapsedMs=${elapsedMs(startedNanos)}"
            )
            return result
        } catch (error: CancellationException) {
            SyncDiagnosticLog.event(
                "REMOTE_GET_BYTES_CANCELLED",
                "backend=$backend path=$path elapsedMs=${elapsedMs(startedNanos)} error=${SyncDiagnosticLog.describe(error)}"
            )
            throw error
        } catch (error: Exception) {
            SyncDiagnosticLog.event(
                "REMOTE_GET_BYTES_ERROR",
                "backend=$backend path=$path elapsedMs=${elapsedMs(startedNanos)} error=${SyncDiagnosticLog.describe(error)}"
            )
            throw error
        }
    }

    override suspend fun putFile(
        path: String,
        bytes: ByteArray,
        message: String,
        sha: String?
    ): String {
        val startedNanos = System.nanoTime()
        SyncDiagnosticLog.event(
            "REMOTE_PUT_FILE_START",
            "backend=$backend path=$path bytes=${bytes.size} shaPresent=${!sha.isNullOrBlank()} message=$message"
        )
        try {
            val resultSha = delegate.putFile(path, bytes, message, sha)
            SyncDiagnosticLog.event(
                "REMOTE_PUT_FILE_DONE",
                "backend=$backend path=$path returnedShaPresent=${resultSha.isNotBlank()} elapsedMs=${elapsedMs(startedNanos)}"
            )
            return resultSha
        } catch (error: CancellationException) {
            SyncDiagnosticLog.event(
                "REMOTE_PUT_FILE_CANCELLED",
                "backend=$backend path=$path elapsedMs=${elapsedMs(startedNanos)} error=${SyncDiagnosticLog.describe(error)}"
            )
            throw error
        } catch (error: Exception) {
            SyncDiagnosticLog.event(
                "REMOTE_PUT_FILE_ERROR",
                "backend=$backend path=$path elapsedMs=${elapsedMs(startedNanos)} error=${SyncDiagnosticLog.describe(error)}"
            )
            throw error
        }
    }

    override suspend fun deleteFile(path: String, message: String): Boolean {
        val startedNanos = System.nanoTime()
        SyncDiagnosticLog.event("REMOTE_DELETE_FILE_START", "backend=$backend path=$path message=$message")
        try {
            val deleted = delegate.deleteFile(path, message)
            SyncDiagnosticLog.event(
                "REMOTE_DELETE_FILE_DONE",
                "backend=$backend path=$path deleted=$deleted elapsedMs=${elapsedMs(startedNanos)}"
            )
            return deleted
        } catch (error: CancellationException) {
            SyncDiagnosticLog.event(
                "REMOTE_DELETE_FILE_CANCELLED",
                "backend=$backend path=$path elapsedMs=${elapsedMs(startedNanos)} error=${SyncDiagnosticLog.describe(error)}"
            )
            throw error
        } catch (error: Exception) {
            SyncDiagnosticLog.event(
                "REMOTE_DELETE_FILE_ERROR",
                "backend=$backend path=$path elapsedMs=${elapsedMs(startedNanos)} error=${SyncDiagnosticLog.describe(error)}"
            )
            throw error
        }
    }

    override suspend fun testConnection(): String {
        val startedNanos = System.nanoTime()
        SyncDiagnosticLog.event("REMOTE_TEST_CONNECTION_START", "backend=$backend")
        try {
            val result = delegate.testConnection()
            SyncDiagnosticLog.event(
                "REMOTE_TEST_CONNECTION_DONE",
                "backend=$backend elapsedMs=${elapsedMs(startedNanos)} result=$result"
            )
            return result
        } catch (error: CancellationException) {
            SyncDiagnosticLog.event(
                "REMOTE_TEST_CONNECTION_CANCELLED",
                "backend=$backend elapsedMs=${elapsedMs(startedNanos)} error=${SyncDiagnosticLog.describe(error)}"
            )
            throw error
        } catch (error: Exception) {
            SyncDiagnosticLog.event(
                "REMOTE_TEST_CONNECTION_ERROR",
                "backend=$backend elapsedMs=${elapsedMs(startedNanos)} error=${SyncDiagnosticLog.describe(error)}"
            )
            throw error
        }
    }

    override fun rawUrl(path: String): String? = delegate.rawUrl(path)

    private fun elapsedMs(startedNanos: Long): Long = (System.nanoTime() - startedNanos) / 1_000_000
}
