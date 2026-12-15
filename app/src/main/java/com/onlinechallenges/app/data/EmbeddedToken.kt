package com.onlinechallenges.app.data

import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Токен синхронизации, сгенерированный при сборке в обфусцированном виде
 * (см. задачу generateEmbeddedToken в app/build.gradle.kts). В исходниках и
 * BuildConfig открытого токена нет; при отсутствии токена возвращается "".
 */
internal object EmbeddedToken {
    val value: String by lazy { deobfuscate() }

    private fun deobfuscate(): String = runCatching {
        val parts = EmbeddedTokenData.parts
        if (parts.isEmpty()) return@runCatching ""
        val total = parts.sumOf { it.size }
        val mixed = IntArray(total)
        var index = 0
        val maxLength = parts.maxOf { it.size }
        for (position in 0 until maxLength) {
            for (part in parts) {
                if (position < part.size) {
                    mixed[index++] = part[position]
                }
            }
        }
        val payload = ByteArray(total) { position ->
            (mixed[position] xor ((0x5A + position * 31) and 0xff)).toByte()
        }
        if (payload.size <= 32 + 12 + 16) return@runCatching ""
        val key = payload.copyOfRange(0, 32)
        val nonce = payload.copyOfRange(32, 44)
        val ciphertext = payload.copyOfRange(44, payload.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }.getOrDefault("")
}
