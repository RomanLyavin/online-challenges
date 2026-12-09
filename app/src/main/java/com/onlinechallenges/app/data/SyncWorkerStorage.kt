package com.onlinechallenges.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit

/** Клиент для синхронизации данных. */
class SyncWorkerStorage(private val config: GitHubConfig) : RemoteStorage {

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private val maxRetries = 2
    private val maxRetryDelayMs = 5_000L

    override suspend fun getFile(path: String): RemoteFile? = withContext(Dispatchers.IO) {
        try {
            val response = execute(
                Request.Builder()
                    .url(workerUrl("/v1/file?path=${java.net.URLEncoder.encode(path, "UTF-8").replace("+", "%20")}"))
                    .headers(syncHeaders())
                    .get()
                    .build()
            )
            val responseBody = response.body?.string().orEmpty()
            if (response.code == HttpCodes.NOT_FOUND) {
                response.close()
                return@withContext null
            }
            if (!response.isSuccessful) {
                response.close()
                throw GitHubException("Не удалось прочитать $path: ${errorMessage(response.code, responseBody)}")
            }
            response.close()
            val json = JSONObject(responseBody)
            RemoteFile(String(Base64.getDecoder().decode(json.optString("contentBase64"))), json.optString("sha", ""))
        } catch (e: IOException) {
            readRawFallback(path)?.let { RemoteFile(String(it, Charsets.UTF_8), "") }
                ?: throw GitHubException("Сервер синхронизации недоступен, а публичная копия $path не найдена")
        }
    }

    override suspend fun getFileBytes(path: String): RemoteBytes? = withContext(Dispatchers.IO) {
        try {
            val response = execute(
                Request.Builder()
                    .url(workerUrl("/v1/file?path=${java.net.URLEncoder.encode(path, "UTF-8").replace("+", "%20")}"))
                    .headers(syncHeaders())
                    .get()
                    .build()
            )
            val responseBody = response.body?.string().orEmpty()
            if (response.code == HttpCodes.NOT_FOUND) {
                response.close()
                return@withContext null
            }
            if (!response.isSuccessful) {
                response.close()
                throw GitHubException("Не удалось прочитать $path: ${errorMessage(response.code, responseBody)}")
            }
            response.close()
            val json = JSONObject(responseBody)
            val bytes = Base64.getDecoder().decode(json.optString("contentBase64"))
            RemoteBytes(bytes, json.optString("sha", ""))
        } catch (e: IOException) {
            readRawFallback(path)?.let { RemoteBytes(it, "") }
                ?: throw GitHubException("Сервер синхронизации недоступен, а публичная копия $path не найдена")
        }
    }

    override suspend fun putFile(
        path: String,
        bytes: ByteArray,
        message: String,
        sha: String?
    ): String = withContext(Dispatchers.IO) {
        var currentSha = sha
        var attempt = 0
        while (true) {
            val payload = JSONObject()
                .put("path", path)
                .put("contentBase64", Base64.getEncoder().encodeToString(bytes))
                .put("message", message)
            if (currentSha != null) payload.put("sha", currentSha)
            val response = execute(
                Request.Builder()
                    .url(workerUrl("/v1/file"))
                    .headers(syncHeaders())
                    .put(json(payload))
                    .build()
            )
            val responseBody = response.body?.string().orEmpty()
            if (response.code == HttpCodes.UNAUTHORIZED) {
                response.close()
                throw GitHubException("Не удалось подключиться к серверу синхронизации")
            }
            if (!response.isSuccessful) {
                response.close()
                throw GitHubException("Не удалось загрузить $path: ${errorMessage(response.code, responseBody)}")
            }
            response.close()
            val json = JSONObject(responseBody)
            val resultSha = json.optString("sha", "")
            if (currentSha != null) return@withContext resultSha
            // Новая запись без известного sha: повторяем один раз после получения версии.
            val fresh = getFileSha(path) ?: throw GitHubException("Сервер синхронизации: не удалось получить версию $path")
            currentSha = fresh
            attempt++
            if (attempt > maxRetries) throw GitHubException("Не удалось загрузить $path: слишком много попыток")
        }
        throw GitHubException("Не удалось загрузить $path")
    }

    override suspend fun deleteFile(path: String, message: String): Boolean = withContext(Dispatchers.IO) {
        val payload = JSONObject()
            .put("path", path)
            .put("message", message)
        val response = execute(
            Request.Builder()
                .url(workerUrl("/v1/file"))
                .headers(syncHeaders())
                .delete(json(payload))
                .build()
        )
        val responseBody = response.body?.string().orEmpty()
        if (response.code == HttpCodes.NOT_FOUND) {
            response.close()
            return@withContext false
        }
        if (!response.isSuccessful) {
            response.close()
            throw GitHubException("Не удалось удалить $path: ${errorMessage(response.code, responseBody)}")
        }
        response.close()
        val json = JSONObject(responseBody)
        json.optBoolean("deleted", true)
    }

    override suspend fun testConnection(): String = withContext(Dispatchers.IO) {
        val response = execute(
            Request.Builder()
                .url(workerUrl("/health"))
                .headers(syncHeaders())
                .get()
                .build()
        )
        val responseBody = response.body?.string().orEmpty()
        if (response.code != HttpCodes.OK) {
            response.close()
            throw GitHubException("Сервер синхронизации недоступен: HTTP ${response.code}")
        }
        response.close()
        "Подключено: сервер синхронизации Online Challenges"
    }

    override fun rawUrl(path: String): String? =
        "https://raw.githubusercontent.com/${config.owner}/${config.repo}/${config.branch}/${path.trimStart('/')}"

    private suspend fun readRawFallback(path: String): ByteArray? {
        val raw = rawUrl(path) ?: return null
        return try {
            val response = executeOnce(Request.Builder().url(raw).get().build())
            response.use {
                if (it.code == HttpCodes.NOT_FOUND) return null
                if (!it.isSuccessful) return null
                it.body?.bytes()
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

    private fun workerUrl(path: String): String = config.workerUrl.trimEnd('/') + "/" + path.trimStart('/')

    private fun syncHeaders(): Headers = Headers.Builder()
        .add("Content-Type", "application/json; charset=utf-8")
        .add("X-Sync-Key", config.workerKey)
        .build()

    private fun json(body: JSONObject): okhttp3.RequestBody =
        body.toString().toRequestBody(jsonType)

    private suspend fun getFileSha(path: String): String? = withContext(Dispatchers.IO) {
        val response = execute(
            Request.Builder()
                .url(workerUrl("/v1/file?path=${java.net.URLEncoder.encode(path, "UTF-8").replace("+", "%20")}"))
                .headers(syncHeaders())
                .get()
                .build()
        )
        val responseBody = response.body?.string().orEmpty()
        if (response.code == HttpCodes.NOT_FOUND) {
            response.close()
            return@withContext null
        }
        if (!response.isSuccessful) {
            response.close()
            throw GitHubException("Не удалось получить версию $path: ${errorMessage(response.code, responseBody)}")
        }
        response.close()
        val json = JSONObject(responseBody)
        json.optString("sha", "").ifBlank { null }
    }

    private fun errorMessage(code: Int, body: String): String = when (code) {
        HttpCodes.UNAUTHORIZED -> "Не удалось подключиться к серверу синхронизации."
        HttpCodes.TOO_MANY_REQUESTS -> "Сервер синхронизации перегружен. Повторите позже."
        else -> "Не удалось выполнить запрос к серверу синхронизации ($code)"
    }

    private suspend fun execute(request: Request): okhttp3.Response {
        var attempt = 0
        while (true) {
            val response = executeOnce(request.newBuilder().build())
            if (isRetryable(response.code) && attempt < maxRetries) {
                val retryAfter = response.header("Retry-After")
                response.close()
                val requestedDelayMs = if (retryAfter != null) retryAfter.toLongOrNull() ?: 1L else 1L
                val retryDelayMs = requestedDelayMs.coerceIn(0L, maxRetryDelayMs)
                SyncDiagnosticLog.event(
                    "HTTP_RETRY",
                    "${requestLogDetails(request)} status=${response.code} attempt=${attempt + 1} maxRetries=$maxRetries " +
                        "retryAfter=${retryAfter.orEmpty()} delayMs=$retryDelayMs"
                )
                delay(retryDelayMs)
                attempt++
                continue
            }
            return response
        }
    }

    private suspend fun executeOnce(request: Request): okhttp3.Response =
        suspendCancellableCoroutine { continuation ->
            val startedNanos = System.nanoTime()
            val requestDetails = requestLogDetails(request)
            SyncDiagnosticLog.event(
                "HTTP_START",
                "$requestDetails callTimeoutMs=${client.callTimeoutMillis}"
            )
            val call = client.newCall(request)
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: IOException) {
                    val elapsedMs = (System.nanoTime() - startedNanos) / 1_000_000
                    SyncDiagnosticLog.event(
                        "HTTP_ERROR",
                        "$requestDetails elapsedMs=$elapsedMs error=${SyncDiagnosticLog.describe(e)}"
                    )
                    if (continuation.isActive) continuation.resumeWith(Result.failure(e))
                }

                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                    val elapsedMs = (System.nanoTime() - startedNanos) / 1_000_000
                    SyncDiagnosticLog.event(
                        "HTTP_RESPONSE",
                        "$requestDetails status=${response.code} elapsedMs=$elapsedMs " +
                            "contentLength=${response.header("Content-Length").orEmpty()} contentType=${response.header("Content-Type").orEmpty()}"
                    )
                    if (continuation.isActive) {
                        continuation.resumeWith(Result.success(response))
                    } else {
                        response.close()
                    }
                }
            })
            continuation.invokeOnCancellation { call.cancel() }
        }

    private fun requestLogDetails(request: Request): String {
        val queryPath = request.url.queryParameter("path").orEmpty()
        val queryDetail = if (queryPath.isBlank()) "" else " queryPath=$queryPath"
        return "${request.method} ${request.url.encodedPath}$queryDetail host=${request.url.host}"
    }

    private fun isRetryable(code: Int): Boolean = code == 429 || code in 500..599

    private object HttpCodes {
        const val OK = 200
        const val NOT_FOUND = 404
        const val UNAUTHORIZED = 401
        const val TOO_MANY_REQUESTS = 429
    }
}
