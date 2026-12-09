package com.onlinechallenges.app.data

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class SyncWorkerStorageRetryTest {

    @Test
    fun `retryable 429 responses stop after bounded retries`() {
        verifyRetryableResponseStops(429, "HTTP 429")
    }

    @Test
    fun `retryable 503 responses stop after bounded retries`() {
        verifyRetryableResponseStops(503, "HTTP 503")
    }

    @Test
    fun `retryable response succeeds when later attempt succeeds`() = runBlocking {
        val requests = AtomicInteger(0)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val requestNumber = requests.incrementAndGet()
                response(chain.request(), if (requestNumber == 1) 503 else 200)
            }
            .build()
        val storage = storageWith(client)

        assertEquals("Подключено: сервер синхронизации Online Challenges", storage.testConnection())
        assertEquals(2, requests.get())
    }

    @Test
    fun `client has total call timeout`() {
        val storage = SyncWorkerStorage(GitHubConfig(workerUrl = "http://localhost"))
        val field = SyncWorkerStorage::class.java.getDeclaredField("client")
        field.isAccessible = true
        val client = field.get(storage) as OkHttpClient

        assertEquals(30_000, client.callTimeoutMillis)
    }

    @Test
    fun `network error finishes with exception instead of leaving call pending`() {
        val client = OkHttpClient.Builder()
            .addInterceptor { throw IOException("network reset") }
            .build()
        val storage = storageWith(client)

        assertThrows(IOException::class.java) {
            runBlocking { storage.testConnection() }
        }
    }

    private fun verifyRetryableResponseStops(status: Int, messagePart: String) {
        val requests = AtomicInteger(0)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                requests.incrementAndGet()
                response(chain.request(), status)
            }
            .build()
        val storage = storageWith(client)

        val error = assertThrows(GitHubException::class.java) {
            runBlocking { storage.testConnection() }
        }

        assertTrue(error.message.orEmpty().contains(messagePart))
        // Первый запрос + maxRetries повторных попыток, без бесконечной рекурсии.
        assertEquals(3, requests.get())
    }

    private fun storageWith(client: OkHttpClient): SyncWorkerStorage {
        val storage = SyncWorkerStorage(GitHubConfig(workerUrl = "http://localhost", workerKey = "test-key"))
        val field = SyncWorkerStorage::class.java.getDeclaredField("client")
        field.isAccessible = true
        field.set(storage, client)
        return storage
    }

    private fun response(request: okhttp3.Request, status: Int): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(status)
            .message("test")
            .body("".toResponseBody(null))
            .build()
}
