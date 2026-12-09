package com.onlinechallenges.app.data

/**
 * Единый доступ к удалённым данным репозитория (GitHub Contents API для
 * пользовательского токена/форка или Cloudflare Worker).
 */
interface RemoteStorage {
    /** Текстовый файл; null, если файла нет. */
    suspend fun getFile(path: String): RemoteFile?

    /** Бинарный файл (зашифрованный бандл, вложения); null, если файла нет. */
    suspend fun getFileBytes(path: String): RemoteBytes?

    /**
     * Записывает файл. [sha] — версия последней записи на сервере; при её
     * расхождении операция завершается ошибкой конфликта. Возвращает sha
     * результата.
     */
    suspend fun putFile(
        path: String,
        bytes: ByteArray,
        message: String,
        sha: String? = null
    ): String

    /** Удаляет файл; если файла нет, возвращает false. */
    suspend fun deleteFile(path: String, message: String): Boolean

    /** Проверка доступности хранилища. */
    suspend fun testConnection(): String

    fun rawUrl(path: String): String?
}

suspend fun RemoteStorage.putText(
    path: String,
    text: String,
    message: String,
    sha: String? = null
): String = putFile(path, text.toByteArray(Charsets.UTF_8), message, sha)
