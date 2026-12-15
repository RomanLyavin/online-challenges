package com.onlinechallenges.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class RemoteFile(val text: String, val sha: String)

data class RemoteBytes(val bytes: ByteArray, val sha: String)

open class GitHubException(message: String) : Exception(message)

class GitHubConflictException(message: String) : GitHubException(message)

private class MissingShaException(message: String) : Exception(message)

private const val MAX_RETRIES = 2

/** Временные ошибки GitHub и прокси: повторяем запрос, чтобы синхронизация не падала на первом 500. */
internal fun isRetryableStatus(code: Int): Boolean = code == 429 || code in 500..599

internal fun retryDelayMs(attempt: Int, retryAfter: String? = null): Long {
    val fallback = 500L * (1L shl attempt.coerceIn(0, 3))
    val seconds = retryAfter?.trim()?.toLongOrNull()
    return if (seconds != null) (seconds * 1000L).coerceIn(0L, 10_000L) else fallback
}

internal fun isMissingShaError(code: Int, sha: String?, responseBody: String): Boolean {
    if (code != 422 || !sha.isNullOrBlank()) return false
    val detail = runCatching { JSONObject(responseBody).optString("message") }.getOrDefault("")
    // GitHub сообщает про отсутствие sha в update-запросах ("sha wasn't supplied").
    val compact = detail.replace("\n", " ").lowercase()
    return compact.contains("sha") && (compact.contains("supplied") || compact.contains("missing"))
}

/** Git blob SHA-1 — тот же sha, который GitHub Contents API возвращает для файла. */
internal fun gitBlobSha1(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-1")
    digest.update("blob ${bytes.size}\u0000".toByteArray(Charsets.UTF_8))
    digest.update(bytes)
    return digest.digest().joinToString("") { "%02x".format(it) }
}

class GitHubClient(
    private val config: GitHubConfig,
    /** При true все чтения идут через GitHub API (без CDN raw) — используется при повторе после конфликта. */
    private val forceApiReads: Boolean = false
) : RemoteStorage {

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { runCatching { cancel() } }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (continuation.isActive) {
                    continuation.resume(response)
                } else {
                    response.close()
                }
            }
        })
    }

    private suspend fun executeWithRetry(newRequest: () -> Request): Response {
        var attempt = 0
        while (true) {
            val response = httpClient.newCall(newRequest()).awaitResponse()
            if (!isRetryableStatus(response.code) || attempt >= MAX_RETRIES) return response
            val retryAfter = response.header("Retry-After")
            response.close()
            delay(retryDelayMs(attempt, retryAfter))
            attempt++
        }
    }

    override suspend fun testConnection(): String {
        val request = request("repos/${config.owner}/${config.repo}")
        return executeWithRetry { request }.use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw GitHubException(errorMessage(response.code, body))
            val json = JSONObject(body)
            val permissions = json.optJSONObject("permissions")
            if (permissions != null && permissions.has("push") && !permissions.optBoolean("push")) {
                throw GitHubException("Токен не имеет права записи в этот репозиторий")
            }
            // Проверка должна соответствовать настройкам синхронизации, а не только главной ветке репозитория.
            val branch = java.net.URLEncoder.encode(config.branch, "UTF-8").replace("+", "%20")
            executeWithRetry { request("repos/${config.owner}/${config.repo}/branches/$branch") }.use { response ->
                if (response.code == 404) {
                    throw GitHubException("GitHub: ветка ${config.branch} не найдена. Исправьте её в настройках.")
                }
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) throw GitHubException(errorMessage(response.code, body))
            }
            "Подключено: ${json.optString("full_name", "${config.owner}/${config.repo}")}, ветка ${config.branch}"
        }
    }

    override suspend fun getFile(path: String): RemoteFile? {
        val remote = getFileBytes(path) ?: return null
        return RemoteFile(String(remote.bytes, Charsets.UTF_8), remote.sha)
    }

    /**
     * Публичные файлы (и шифрованные бандлы приватных челленджей) читаются с
     * raw.githubusercontent.com: это в ~2 раза быстрее Contents API и не тратит
     * лимит GitHub API. SHA считается локально как git blob SHA-1. При ошибке
     * raw — откат на Contents API (в том числе для файлов > 1 МБ).
     */
    override suspend fun getFileBytes(path: String): RemoteBytes? {
        // Индекс всегда читаем через API: он определяет, какие изменения других
        // устройств нужно загрузить, и его устаревшая CDN-копия может привести к
        // пропуску чужих обновлений. После конфликта через API читаем всё.
        if (forceApiReads || path == SYNC_INDEX_PATH) return getFileBytesViaApi(path)
        val baseRaw = rawUrl(path) ?: return getFileBytesViaApi(path)
        // Уникальный query-параметр обходит кэш raw.githubusercontent.com,
        // иначе сразу после чужого коммита можно получить старую версию файла
        // и неверный sha для записи.
        val rawRequest = Request.Builder()
            .url("$baseRaw?v=${System.nanoTime()}")
            .header("User-Agent", "OnlineChallenges-Android")
            .header("Cache-Control", "no-cache")
            .header("Pragma", "no-cache")
            .get()
            .build()
        val rawResult = runCatching { executeWithRetry { rawRequest }.use { response ->
            when {
                response.code == 404 -> RawResult.NotFound
                response.isSuccessful -> {
                    val bytes = response.body?.bytes() ?: ByteArray(0)
                    RawResult.Found(RemoteBytes(bytes, gitBlobSha1(bytes)))
                }
                else -> RawResult.Failed
            }
        } }.getOrElse { if (it is CancellationException) throw it else RawResult.Failed }
        return when (rawResult) {
            is RawResult.Found -> rawResult.data
            RawResult.NotFound -> null
            RawResult.Failed -> getFileBytesViaApi(path)
        }
    }

    private sealed interface RawResult {
        data class Found(val data: RemoteBytes) : RawResult
        data object NotFound : RawResult
        data object Failed : RawResult
    }

    private suspend fun getFileBytesViaApi(path: String): RemoteBytes? {
        val url = "repos/${config.owner}/${config.repo}/contents/${encodePath(path)}?ref=${encodeBranch()}"
        executeWithRetry { request(url) }.use { response ->
            if (response.code == 404) return null
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw GitHubException("Не удалось прочитать $path: ${errorMessage(response.code, body)}")
            }
            val json = JSONObject(body)
            if (json.optString("type") != "file") return null
            val sha = json.optString("sha", "")
            val content = json.optString("content", "")
            if (content.isBlank() || json.optString("encoding") == "none" || json.optLong("size", 0) > 900_000) {
                return downloadRawApi(path, sha)
            }
            val decoded = runCatching {
                Base64.getMimeDecoder().decode(content)
            }.getOrElse { throw GitHubException("Не удалось прочитать $path из GitHub") }
            return RemoteBytes(decoded, sha)
        }
    }

    /** Файлы больше ~1 МБ Contents API отдаёт без content — скачиваем raw-версией. */
    private suspend fun downloadRawApi(path: String, sha: String): RemoteBytes? {
        val url = "https://api.github.com/repos/${config.owner}/${config.repo}/contents/${encodePath(path)}?ref=${encodeBranch()}"
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${config.token}")
            .header("Accept", "application/vnd.github.raw+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "OnlineChallenges-Android")
            .get()
            .build()
        executeWithRetry { request }.use { response ->
            if (response.code == 404) return null
            if (!response.isSuccessful) {
                val body = response.body?.string().orEmpty()
                throw GitHubException("Не удалось прочитать $path: ${errorMessage(response.code, body)}")
            }
            val bytes = response.body?.bytes() ?: ByteArray(0)
            return RemoteBytes(bytes, sha.ifBlank { gitBlobSha1(bytes) })
        }
    }

    override suspend fun putFile(
        path: String,
        bytes: ByteArray,
        message: String,
        sha: String?
    ): String = try {
        try {
            putOnce(path, bytes, message, sha)
        } catch (missingSha: MissingShaException) {
            // Файл уже существует, но мы не знаем его версию. Запрашиваем sha и повторяем один раз.
            val remoteSha = getFileSha(path)
                ?: throw GitHubException(
                    "GitHub: не удалось получить версию файла $path. Повторите синхронизацию."
                )
            putOnce(path, bytes, message, remoteSha)
        }
    } catch (conflict: GitHubConflictException) {
        throw conflict
    } catch (error: GitHubException) {
        throw GitHubException("Не удалось загрузить $path: ${error.message}")
    }

    private suspend fun putOnce(
        path: String,
        bytes: ByteArray,
        message: String,
        sha: String?
    ): String {
        val payload = JSONObject()
            .put("message", message)
            .put("content", Base64.getEncoder().encodeToString(bytes))
            .put("branch", config.branch)
        if (!sha.isNullOrBlank()) payload.put("sha", sha)
        executeWithRetry {
            Request.Builder()
                .url("https://api.github.com/repos/${config.owner}/${config.repo}/contents/${encodePath(path)}")
                .header("Authorization", "Bearer ${config.token}")
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", "OnlineChallenges-Android")
                .put(payload.toString().toRequestBody(jsonType))
                .build()
        }.use { response ->
            val responseBody = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                if (isMissingShaError(response.code, sha, responseBody)) {
                    throw MissingShaException(errorMessage(response.code, responseBody))
                }
                if (response.code == 409 || response.code == 422) {
                    throw GitHubConflictException(errorMessage(response.code, responseBody))
                }
                throw GitHubException(errorMessage(response.code, responseBody))
            }
            return runCatching { JSONObject(responseBody).getJSONObject("content").optString("sha", "") }
                .getOrDefault("")
        }
    }

    private suspend fun getFileSha(path: String): String? {
        val request = request("repos/${config.owner}/${config.repo}/contents/${encodePath(path)}?ref=${encodeBranch()}")
        return executeWithRetry { request }.use { response ->
            if (response.code == 404) return null
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw GitHubException(errorMessage(response.code, body))
            val json = JSONObject(body)
            if (json.optString("type") != "file") return null
            json.optString("sha", "").ifBlank { null }
        }
    }

    suspend fun putText(path: String, text: String, message: String, sha: String?): String =
        putFile(path, text.toByteArray(Charsets.UTF_8), message, sha)

    /** Удаляет файл из репозитория. Если файла уже нет, возвращает false. */
    override suspend fun deleteFile(path: String, message: String): Boolean {
        val sha = getFileSha(path) ?: return false
        val payload = JSONObject()
            .put("message", message)
            .put("sha", sha)
            .put("branch", config.branch)
        return executeWithRetry {
            Request.Builder()
                .url("https://api.github.com/repos/${config.owner}/${config.repo}/contents/${encodePath(path)}")
                .header("Authorization", "Bearer ${config.token}")
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", "OnlineChallenges-Android")
                .delete(payload.toString().toRequestBody(jsonType))
                .build()
        }.use { response ->
            if (response.code == 404) return false
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw GitHubException(errorMessage(response.code, body))
            true
        }
    }

    override fun rawUrl(path: String): String? =
        "https://raw.githubusercontent.com/${config.owner}/${config.repo}/${encodeBranch()}/${encodePath(path.trimStart('/'))}"

    fun pageUrl(path: String): String = config.pagesUrl + path.trimStart('/')

    private fun request(path: String): Request = Request.Builder()
        .url("https://api.github.com/$path")
        .header("Authorization", "Bearer ${config.token}")
        .header("Accept", "application/vnd.github+json")
        .header("X-GitHub-Api-Version", "2022-11-28")
        .header("User-Agent", "OnlineChallenges-Android")
        .get()
        .build()

    private fun encodeBranch(): String =
        java.net.URLEncoder.encode(config.branch, "UTF-8").replace("+", "%20")

    private fun encodePath(path: String): String =
        path.split("/").filter { it.isNotEmpty() }.joinToString("/") {
            java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20")
        }

    internal fun errorMessage(code: Int, body: String): String {
        val apiMessage = runCatching { JSONObject(body).optString("message") }.getOrDefault("")
        val detail = apiMessage.ifBlank { body.take(300) }
        return when {
            code == 401 -> "GitHub: неверный токен (401)"
            code == 403 && detail.contains("rate limit", ignoreCase = true) ->
                "GitHub: превышен лимит запросов, попробуйте позже"
            code == 404 -> "GitHub: репозиторий или файл не найден (404). Проверьте owner/repo/ветку и доступ токена."
            code == 409 || code == 422 ->
                "GitHub: файл изменился на сервере во время синхронизации. Повторите синхронизацию."
            code == 429 -> "GitHub: слишком много запросов (429). Повторите синхронизацию позже."
            code in 500..599 ->
                "GitHub временно недоступен ($code). Попробуйте синхронизировать позже. ${detail.take(120)}"
            else -> "GitHub $code: $detail"
        }
    }

    companion object {
        private const val SYNC_INDEX_PATH = "data/v2/index.json"

        /** Один общий пул соединений на всё приложение. */
        internal val httpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(90, TimeUnit.SECONDS)
                .writeTimeout(90, TimeUnit.SECONDS)
                .dispatcher(Dispatcher().apply { maxRequests = 64; maxRequestsPerHost = 16 })
                .build()
        }
    }
}

/** Создание транспорта синхронизации: прямой GitHub (Cloudflare Worker в РФ недоступен). */
fun remoteStorageFor(config: GitHubConfig, forceApiReads: Boolean = false): RemoteStorage =
    GitHubClient(config, forceApiReads = forceApiReads)
