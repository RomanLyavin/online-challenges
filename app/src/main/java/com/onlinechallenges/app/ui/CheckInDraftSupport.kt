package com.onlinechallenges.app.ui

import com.onlinechallenges.app.data.Attachment
import com.onlinechallenges.app.data.ChallengeGoal
import com.onlinechallenges.app.data.CheckIn
import java.math.BigDecimal

/**
 * Число для поля ввода: без хвостовых нулей, без локали устройства и без
 * потери точности. BigDecimal берёт кратчайшее представление Double:
 * 10000.0 → "10000", 2.50 → "2.5", 0.001 → "0.001".
 */
internal fun formatDraftNumber(value: Double): String =
    BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()

/**
 * Пустое поле вместо «0»: ноль означает «результата нет», а не введённое
 * значение. Иначе пользователь получает «010000» при попытке ввести 10000.
 */
internal fun draftInputValue(value: Double?): String =
    value?.takeIf { it > 0.0 }?.let(::formatDraftNumber).orEmpty()

internal fun draftValuesFor(
    goals: List<ChallengeGoal>,
    existing: CheckIn?
): Map<String, String> = goals.associate { goal ->
    goal.id to draftInputValue(existing?.resultFor(goal.id)?.actual)
}

internal fun draftAttachmentsFor(
    goals: List<ChallengeGoal>,
    existing: CheckIn?
): Map<String, List<Attachment>> = goals.associate { goal ->
    goal.id to (existing?.resultFor(goal.id)?.attachments ?: emptyList())
}

/**
 * Переносит черновик на другую дату.
 *
 * Если на выбранную дату уже есть сохранённая отметка — показываем её.
 * Если отметки нет — этот helper может сохранить всё, что пользователь ввёл и
 * приложил; решение переносить несохранённый ввод принимает вызывающий код.
 * AppViewModel перед переносом запрашивает «Сохранить?» для грязного черновика.
 */
/**
 * Есть ли реальные отличия от сохранённой отметки.
 * Пустые строки, комментарий, вложения и удалённые вложения сравниваются с исходными.
 */
internal fun checkInDraftDirty(original: CheckInDraft, current: CheckInDraft): Boolean =
    current.values != original.values ||
        current.note != original.note ||
        current.attachments != original.attachments

internal fun CheckInDraft.movedTo(
    newDate: String,
    goals: List<ChallengeGoal>,
    existing: CheckIn?
): CheckInDraft {
    if (existing != null) {
        return copy(
            date = newDate,
            values = draftValuesFor(goals, existing),
            attachments = draftAttachmentsFor(goals, existing),
            note = existing.note,
            deletedAttachmentIds = existing.deletedAttachmentIds,
            existing = true
        )
    }
    return copy(
        date = newDate,
        values = goals.associate { it.id to values[it.id].orEmpty() },
        attachments = goals.associate { it.id to attachments[it.id].orEmpty() },
        deletedAttachmentIds = emptyList(),
        existing = false
    )
}
