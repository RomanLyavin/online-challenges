package com.onlinechallenges.app.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.widget.Toast
import com.onlinechallenges.app.data.Attachment

/**
 * Открывает вложение: локальное — через FileProvider, публичное — по URL,
 * приватное — после расшифровки во временную папку.
 */
fun openAttachment(context: Context, attachment: Attachment, challengeId: String, vm: AppViewModel) {
    vm.openAttachment(context, attachment, challengeId)
}

internal fun isAllowedExternalUrl(url: String): Boolean {
    val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
    return uri.scheme.equals("https", ignoreCase = true) || uri.scheme.equals("http", ignoreCase = true)
}

fun openUrl(context: Context, url: String) {
    if (!isAllowedExternalUrl(url)) {
        Toast.makeText(context, "Ссылка отклонена", Toast.LENGTH_SHORT).show()
        return
    }
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (error: ActivityNotFoundException) {
        Toast.makeText(context, "Нет приложения, чтобы открыть ссылку", Toast.LENGTH_SHORT).show()
    } catch (error: SecurityException) {
        Toast.makeText(context, "Нет приложения, чтобы открыть ссылку", Toast.LENGTH_SHORT).show()
    }
}

/** Копирует текст в буфер и помечает его как чувствительный (не показывается в превью). */
fun copySensitiveText(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText(label, text)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
    clipboard.setPrimaryClip(clip)
}
