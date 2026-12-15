package com.onlinechallenges.app.data

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale

enum class Gender(val label: String) {
    MALE("Мужской"),
    FEMALE("Женский"),
    UNSPECIFIED("Не указывать");

    companion object {
        fun parse(value: String?): Gender =
            entries.firstOrNull { it.name == value } ?: UNSPECIFIED
    }
}

enum class ProofType(val label: String, val shortLabel: String) {
    PHOTO("Фото", "📷"),
    VIDEO("Видео", "🎬"),
    ANY("Фото или видео", "📎");

    companion object {
        fun parse(value: String?): ProofType =
            entries.firstOrNull { it.name == value } ?: PHOTO
    }
}

enum class ChallengeMode(val label: String) {
    DAILY("Каждый день"),
    INTERVAL("Каждые N дней"),
    TOTAL("Всего за период");

    companion object {
        fun parse(value: String?): ChallengeMode =
            entries.firstOrNull { it.name == value } ?: DAILY
    }
}

enum class ChallengeVisibility(val label: String) {
    PUBLIC("Общий"),
    PRIVATE("Приватный");

    companion object {
        fun parse(value: String?): ChallengeVisibility =
            entries.firstOrNull { it.name == value } ?: PUBLIC
    }
}

enum class AttachmentType { PHOTO, VIDEO }

enum class ChallengeStatus(val label: String) {
    UPCOMING("Скоро"),
    ACTIVE("Идёт"),
    FINISHED("Завершён");

    companion object {
        fun of(challenge: Challenge, today: LocalDate): ChallengeStatus = when {
            today.isBefore(parseDate(challenge.startDate)) -> UPCOMING
            today.isAfter(parseDate(challenge.endDate)) -> FINISHED
            else -> ACTIVE
        }
    }
}

/** Отметки можно ставить в день окончания и ещё один полный день после него. */
fun Challenge.checkInDeadline(): LocalDate = end.plusDays(1)

fun Challenge.canAddCheckIn(today: LocalDate = LocalDate.now()): Boolean =
    !today.isBefore(start) && !today.isAfter(checkInDeadline())

/** Публичный идентификатор email: сам адрес никогда не попадает в общие JSON. */
object EmailHasher {
    fun normalize(email: String): String = email.trim().lowercase(Locale.ROOT)

    fun hash(email: String): String {
        val bytes = MessageDigest.getInstance("SHA-256")
            .digest(("online-challenges:email:" + normalize(email)).toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}

data class UserAccount(
    val id: String,
    val email: String,
    val passwordHash: String,
    val salt: String,
    val code: String,
    val createdAt: String,
    val provider: String = "local",
    val supabaseUserId: String = "",
    val emailHash: String = ""
) {
    val isSupabase: Boolean get() = provider == "supabase"

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("email", email)
        .put("passwordHash", passwordHash)
        .put("salt", salt)
        .put("code", code)
        .put("createdAt", createdAt)
        .put("provider", provider)
        .put("supabaseUserId", supabaseUserId)
        .put("emailHash", emailHash.ifBlank { EmailHasher.hash(email) })

    companion object {
        fun fromJson(json: JSONObject): UserAccount {
            val emailValue = json.getString("email")
            return UserAccount(
                id = json.getString("id"),
                email = emailValue,
                passwordHash = json.optString("passwordHash", ""),
                salt = json.optString("salt", ""),
                code = json.getString("code"),
                createdAt = json.optString("createdAt", isoNow()),
                provider = json.optString("provider", "local"),
                supabaseUserId = json.optString("supabaseUserId", ""),
                emailHash = json.optString("emailHash", "").ifBlank {
                    if (emailValue.isBlank()) "" else EmailHasher.hash(emailValue)
                }
            )
        }
    }
}

data class PendingVerification(
    val email: String,
    val passwordHash: String,
    val salt: String,
    val code: String,
    val expiresAt: String
) {
    fun toJson(): JSONObject = JSONObject()
        .put("email", email)
        .put("passwordHash", passwordHash)
        .put("salt", salt)
        .put("code", code)
        .put("expiresAt", expiresAt)

    fun isExpired(): Boolean = runCatching { Instant.parse(expiresAt).isBefore(Instant.now()) }.getOrDefault(true)

    companion object {
        fun fromJson(json: JSONObject): PendingVerification = PendingVerification(
            email = json.getString("email"),
            passwordHash = json.getString("passwordHash"),
            salt = json.getString("salt"),
            code = json.getString("code"),
            expiresAt = json.getString("expiresAt")
        )
    }
}

data class Medal(
    val challengeId: String,
    val challengeTitle: String,
    val place: Int,
    val earnedAt: String
) {
    val key: String get() = "$challengeId#$place"
    val emoji: String get() = when (place) {
        1 -> "🥇"
        2 -> "🥈"
        3 -> "🥉"
        else -> "🏅"
    }
    val label: String get() = when (place) {
        1 -> "1 место"
        2 -> "2 место"
        3 -> "3 место"
        else -> "$place место"
    }

    fun toJson(): JSONObject = JSONObject()
        .put("challengeId", challengeId)
        .put("challengeTitle", challengeTitle)
        .put("place", place)
        .put("earnedAt", earnedAt)

    companion object {
        fun fromJson(json: JSONObject): Medal = Medal(
            challengeId = json.getString("challengeId"),
            challengeTitle = json.optString("challengeTitle", "Челлендж"),
            place = json.optInt("place", 0),
            earnedAt = json.optString("earnedAt", "")
        )
    }
}

const val DEFAULT_CHART_COLOR = "#2563eb"

private val chartColorRegex = Regex("^#[0-9a-f]{6}$")

data class Profile(
    val code: String,
    val name: String,
    val birthDate: String = "",
    val gender: Gender = Gender.UNSPECIFIED,
    val avatarLocalPath: String? = null,
    val avatarRepoPath: String? = null,
    val medals: List<Medal> = emptyList(),
    val updatedAt: String = isoNow(),
    val isDemo: Boolean = false,
    val email: String = "",
    val emailHash: String = "",
    val provider: String = "local",
    val supabaseUserId: String = "",
    /** Новый email ожидает подтверждения по ссылке из письма. */
    val pendingEmail: String = "",
    /** Цвет линии участника в графиках, `#RRGGBB`. */
    val chartColor: String = DEFAULT_CHART_COLOR
) {
    val isComplete: Boolean
        get() = name.isNotBlank() && birthDate.isNotBlank() && gender != Gender.UNSPECIFIED

    val initials: String
        get() = name.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
            .take(2).joinToString("") { it.take(1).uppercase() }.ifBlank { "Я" }

    fun withMedals(medals: List<Medal>): Profile = copy(
        medals = medals.distinctBy { it.key }.sortedBy { it.earnedAt },
        updatedAt = isoNow()
    )

    fun toJson(): JSONObject = JSONObject()
        .put("code", code)
        .put("name", name)
        .put("birthDate", birthDate)
        .put("gender", gender.name)
        .put("avatarLocalPath", avatarLocalPath ?: JSONObject.NULL)
        .put("avatarRepoPath", avatarRepoPath ?: JSONObject.NULL)
        .put("medals", JSONArray(medals.map { it.toJson() }))
        .put("updatedAt", updatedAt)
        .put("isDemo", isDemo)
        .put("email", email)
        .put(
            "emailHash",
            if (emailHash.isNotBlank() && !emailHash.equals("null", ignoreCase = true)) {
                emailHash
            } else if (email.isBlank()) {
                ""
            } else {
                EmailHasher.hash(email)
            }
        )
        .put("provider", provider)
        .put("supabaseUserId", supabaseUserId)
        .put("pendingEmail", pendingEmail)
        .put("chartColor", chartColor)

    /**
     * Публичная версия профиля: без email, emailHash, даты рождения и пола.
     * Эти поля остаются только в локальном хранилище устройства.
     */
    fun toSyncJson(): JSONObject = JSONObject()
        .put("code", code)
        .put("name", name)
        .put("avatarRepoPath", avatarRepoPath ?: JSONObject.NULL)
        .put("medals", JSONArray(medals.map { it.toJson() }))
        .put("updatedAt", updatedAt)
        .put("chartColor", chartColor)

    companion object {
        fun fromJson(json: JSONObject): Profile = Profile(
            code = json.getString("code"),
            name = json.optString("name", "Участник"),
            birthDate = json.optString("birthDate", ""),
            gender = Gender.parse(json.optString("gender", null)),
            avatarLocalPath = json.optStringOrNull("avatarLocalPath"),
            avatarRepoPath = json.optStringOrNull("avatarRepoPath"),
            medals = json.optJSONArray("medals").toList { Medal.fromJson(it) },
            updatedAt = json.optString("updatedAt", isoNow()),
            isDemo = json.optBoolean("isDemo", false),
            email = json.optString("email", ""),
            emailHash = json.optString("emailHash", "").takeUnless { it.equals("null", ignoreCase = true) }.orEmpty(),
            provider = json.optString("provider", "local"),
            supabaseUserId = json.optString("supabaseUserId", ""),
            pendingEmail = json.optString("pendingEmail", ""),
            chartColor = json.optString("chartColor", DEFAULT_CHART_COLOR)
                .trim()
                .lowercase()
                .takeIf { chartColorRegex.matches(it) } ?: DEFAULT_CHART_COLOR
        )
    }
}

data class ActivityType(
    val id: String,
    val name: String,
    val unit: String,
    val emoji: String,
    val defaultTarget: Double,
    val proofType: ProofType,
    val createdByCode: String? = null,
    val updatedAt: String = "2026-01-01T00:00:00Z",
    val isDefault: Boolean = false,
    /** Путь к фотографии-иконке в публичном репозитории. */
    val iconPath: String? = null,
    /** Путь к локальному файлу-иконке; на другие устройства не передаётся. */
    val iconLocalPath: String? = null
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("unit", unit)
        .put("emoji", emoji)
        .put("defaultTarget", defaultTarget)
        .put("proofType", proofType.name)
        .put("createdByCode", createdByCode ?: JSONObject.NULL)
        .put("updatedAt", updatedAt)
        .put("isDefault", isDefault)
        .put("iconPath", iconPath ?: JSONObject.NULL)
        .put("iconLocalPath", iconLocalPath ?: JSONObject.NULL)

    fun toSyncJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("unit", unit)
        .put("emoji", emoji)
        .put("defaultTarget", defaultTarget)
        .put("proofType", proofType.name)
        .put("createdByCode", createdByCode ?: JSONObject.NULL)
        .put("updatedAt", updatedAt)
        .put("isDefault", isDefault)
        .put("iconPath", iconPath ?: JSONObject.NULL)

    companion object {
        fun fromJson(json: JSONObject): ActivityType = ActivityType(
            id = json.getString("id"),
            name = json.optString("name", "Активность"),
            unit = json.optString("unit", ""),
            emoji = json.optString("emoji", "🎯"),
            defaultTarget = json.optDouble("defaultTarget", 1.0),
            proofType = ProofType.parse(json.optString("proofType", null)),
            createdByCode = json.optStringOrNull("createdByCode"),
            updatedAt = json.optString("updatedAt", "2026-01-01T00:00:00Z"),
            isDefault = json.optBoolean("isDefault", false),
            iconPath = json.optStringOrNull("iconPath"),
            iconLocalPath = json.optStringOrNull("iconLocalPath")
        )
    }
}

data class ChallengeGoal(
    val id: String,
    val activityId: String,
    val name: String,
    val unit: String,
    val emoji: String,
    val target: Double,
    val proofType: ProofType,
    val iconPath: String? = null
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("activityId", activityId)
        .put("name", name)
        .put("unit", unit)
        .put("emoji", emoji)
        .put("target", target)
        .put("proofType", proofType.name)
        .put("iconPath", iconPath ?: JSONObject.NULL)

    companion object {
        fun fromJson(json: JSONObject): ChallengeGoal = ChallengeGoal(
            id = json.getString("id"),
            activityId = json.optString("activityId", ""),
            name = json.optString("name", "Цель"),
            unit = json.optString("unit", ""),
            emoji = json.optString("emoji", "🎯"),
            target = json.optDouble("target", 1.0).coerceAtLeast(0.0001),
            proofType = ProofType.parse(json.optString("proofType", null)),
            iconPath = json.optStringOrNull("iconPath")
        )
    }
}

data class Challenge(
    val id: String,
    val title: String,
    val description: String,
    val startDate: String,
    val endDate: String,
    val mode: ChallengeMode,
    val intervalDays: Int,
    val goals: List<ChallengeGoal>,
    val creatorCode: String,
    val creatorName: String,
    val participantCodes: List<String>,
    val createdAt: String,
    val updatedAt: String,
    val isDemo: Boolean = false,
    val visibility: ChallengeVisibility = ChallengeVisibility.PUBLIC,
    /**
     * Ключ шифрования приватного челленджа. Хранится только на устройствах
     * участников и никогда не попадает в публичные JSON.
     */
    val privateKey: String? = null
) {
    val start: LocalDate get() = parseDate(startDate)
    val end: LocalDate get() = parseDate(endDate)
    val isPrivate: Boolean get() = visibility == ChallengeVisibility.PRIVATE

    fun status(today: LocalDate = LocalDate.now()): ChallengeStatus = ChallengeStatus.of(this, today)

    fun modeDescription(): String = when (mode) {
        ChallengeMode.DAILY -> "Цели нужно выполнять каждый день"
        ChallengeMode.INTERVAL -> "Цели нужно выполнять каждые $intervalDays дн."
        ChallengeMode.TOTAL -> "Цели можно выполнять в любой день — важен общий результат"
    }

    /** Полный доступ: общий челлендж или приватный, в котором пользователь участвует. */
    fun hasAccess(code: String?): Boolean =
        !isPrivate || (code != null && (code == creatorCode || participantCodes.contains(code)))

    /** Управлять челленджем может только его организатор. */
    fun isManagedBy(code: String?): Boolean =
        code != null && creatorCode.isNotBlank() && creatorCode == code

    /** Приглашение можно показать только автору, у которого есть ключ. */
    fun inviteCode(): String? =
        if (isPrivate && !privateKey.isNullOrBlank()) InviteCodes.create(id, privateKey) else null

    fun withParticipant(code: String): Challenge {
        if (participantCodes.contains(code)) return this
        return copy(participantCodes = participantCodes + code, updatedAt = isoNow())
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("description", description)
        .put("startDate", startDate)
        .put("endDate", endDate)
        .put("mode", mode.name)
        .put("intervalDays", intervalDays)
        .put("goals", JSONArray(goals.map { it.toJson() }))
        .put("creatorCode", creatorCode)
        .put("creatorName", creatorName)
        .put("participantCodes", JSONArray(participantCodes))
        .put("createdAt", createdAt)
        .put("updatedAt", updatedAt)
        .put("isDemo", isDemo)
        .put("visibility", visibility.name)
        .put("privateKey", privateKey ?: JSONObject.NULL)

    /**
     * Публичная версия для data/challenges.json. У приватного челленджа
     * раскрываются только название и метка видимости.
     */
    fun toSyncJson(): JSONObject = if (isPrivate) stubJson() else fullSyncJson()

    /** Полная версия для шифрованного бандла приватного челленджа. */
    fun toBundleJson(): JSONObject = fullSyncJson()

    private fun stubJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("visibility", visibility.name)
        .put("updatedAt", updatedAt)

    private fun fullSyncJson(): JSONObject = toJson().apply {
        remove("isDemo")
        remove("privateKey")
    }

    companion object {
        const val DEFAULT_ORGANIZER_CODE = "U-5DLSEU"
        const val DEFAULT_ORGANIZER_NAME = "Ромка"

        fun fromJson(json: JSONObject): Challenge {
            val goals = json.optJSONArray("goals").toList { ChallengeGoal.fromJson(it) }
                .distinctBy { it.id }
            val participantCodes = json.optJSONArray("participantCodes").toStringList().distinct()
            val visibility = ChallengeVisibility.parse(json.optString("visibility", null))
            val rawCreatorCode = json.optString("creatorCode", "").trim()
            // Старые общие челленджи создавались без явного организатора.
            // Приватные заглушки не получают организатора по умолчанию: иначе
            // любой владелец этого кода увидел бы закрытый челлендж.
            val creatorCode = rawCreatorCode.ifBlank {
                if (visibility == ChallengeVisibility.PUBLIC ||
                    goals.isNotEmpty() || participantCodes.isNotEmpty()
                ) {
                    DEFAULT_ORGANIZER_CODE
                } else {
                    ""
                }
            }
            val creatorName = json.optString("creatorName", "").ifBlank {
                if (creatorCode == DEFAULT_ORGANIZER_CODE) DEFAULT_ORGANIZER_NAME else "Организатор"
            }
            return Challenge(
                id = json.getString("id"),
                title = json.optString("title", "Челлендж"),
                description = json.optString("description", ""),
                startDate = json.optString("startDate", LocalDate.now().toString()),
                endDate = json.optString("endDate", LocalDate.now().plusDays(7).toString()),
                mode = ChallengeMode.parse(json.optString("mode", null)),
                intervalDays = json.optInt("intervalDays", 1).coerceIn(1, 30),
                goals = goals,
                creatorCode = creatorCode,
                creatorName = creatorName,
                participantCodes = participantCodes,
                createdAt = json.optString("createdAt", isoNow()),
                updatedAt = json.optString("updatedAt", isoNow()),
                isDemo = json.optBoolean("isDemo", false),
                visibility = visibility,
                privateKey = json.optStringOrNull("privateKey")
            )
        }
    }
}

/**
 * Убирает дубликаты челленджей по id. При конфликте приватная версия важнее
 * публичной: иначе старая ошибочная публичная копия снова открывает данные
 * приватного челленджа. Среди приватных версий побеждает более полная.
 */
fun normalizeChallenges(challenges: List<Challenge>): List<Challenge> {
    val result = LinkedHashMap<String, Challenge>()
    for (challenge in challenges) {
        val current = result[challenge.id]
        result[challenge.id] = when {
            current == null -> challenge
            challenge.isPrivate && !current.isPrivate -> challenge
            !challenge.isPrivate && current.isPrivate -> current
            challenge.goals.size != current.goals.size ->
                if (challenge.goals.size > current.goals.size) challenge else current
            challenge.updatedAt > current.updatedAt -> challenge
            else -> current
        }
    }
    return result.values.toList()
}

data class Attachment(
    val id: String,
    val fileName: String,
    val mime: String,
    val type: AttachmentType,
    val sizeBytes: Long,
    val localPath: String? = null,
    val remotePath: String? = null,
    val uploadedAt: String? = null
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("fileName", fileName)
        .put("mime", mime)
        .put("type", type.name)
        .put("sizeBytes", sizeBytes)
        .put("localPath", localPath ?: JSONObject.NULL)
        .put("remotePath", remotePath ?: JSONObject.NULL)
        .put("uploadedAt", uploadedAt ?: JSONObject.NULL)

    fun toSyncJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("fileName", fileName)
        .put("mime", mime)
        .put("type", type.name)
        .put("sizeBytes", sizeBytes)
        .put("remotePath", remotePath ?: JSONObject.NULL)
        .put("uploadedAt", uploadedAt ?: JSONObject.NULL)

    companion object {
        fun fromJson(json: JSONObject): Attachment = Attachment(
            id = json.optString("id", java.util.UUID.randomUUID().toString()),
            fileName = json.optString("fileName", ""),
            mime = json.optString("mime", "application/octet-stream"),
            type = runCatching { AttachmentType.valueOf(json.optString("type", "PHOTO")) }.getOrDefault(AttachmentType.PHOTO),
            sizeBytes = json.optLong("sizeBytes", 0L),
            localPath = json.optStringOrNull("localPath"),
            remotePath = json.optStringOrNull("remotePath"),
            uploadedAt = json.optStringOrNull("uploadedAt")
        )
    }
}

/** Источники доверенных результатов, не требующих фото/подтверждения. */
object TrustedSources {
    const val HEALTH_CONNECT = "health_connect"
    const val MANUAL = "manual"
}

data class GoalResult(
    val goalId: String,
    val actual: Double,
    val attachments: List<Attachment> = emptyList(),
    /** null — обычное правило доказательств; health_connect/manual — цель засчитана без фото. */
    val trustedSource: String? = null
) {
    val isTrusted: Boolean get() = !trustedSource.isNullOrBlank()

    fun toJson(): JSONObject = JSONObject()
        .put("goalId", goalId)
        .put("actual", actual)
        .put("attachments", JSONArray(attachments.map { it.toJson() }))
        .put("trustedSource", trustedSource ?: JSONObject.NULL)

    fun toSyncJson(): JSONObject = JSONObject()
        .put("goalId", goalId)
        .put("actual", actual)
        .put("attachments", JSONArray(attachments.map { it.toSyncJson() }))
        .put("trustedSource", trustedSource ?: JSONObject.NULL)

    companion object {
        fun fromJson(json: JSONObject): GoalResult = GoalResult(
            goalId = json.getString("goalId"),
            actual = json.optDouble("actual", 0.0),
            attachments = json.optJSONArray("attachments").toList { Attachment.fromJson(it) },
            trustedSource = json.optStringOrNull("trustedSource")
        )
    }
}

data class CheckIn(
    val id: String,
    val challengeId: String,
    val userCode: String,
    val date: String,
    val results: List<GoalResult>,
    val note: String = "",
    val deletedAttachmentIds: List<String> = emptyList(),
    val createdAt: String = isoNow(),
    val updatedAt: String = isoNow(),
    val isDemo: Boolean = false
) {
    val localDate: LocalDate get() = parseDate(date)

    fun resultFor(goalId: String): GoalResult? = results.firstOrNull { it.goalId == goalId }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("challengeId", challengeId)
        .put("userCode", userCode)
        .put("date", date)
        .put("results", JSONArray(results.map { it.toJson() }))
        .put("note", note)
        .put("deletedAttachmentIds", JSONArray(deletedAttachmentIds))
        .put("createdAt", createdAt)
        .put("updatedAt", updatedAt)
        .put("isDemo", isDemo)

    fun toSyncJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("challengeId", challengeId)
        .put("userCode", userCode)
        .put("date", date)
        .put("results", JSONArray(results.map { it.toSyncJson() }))
        .put("note", note)
        .put("deletedAttachmentIds", JSONArray(deletedAttachmentIds))
        .put("createdAt", createdAt)
        .put("updatedAt", updatedAt)

    companion object {
        fun fromJson(json: JSONObject): CheckIn = CheckIn(
            id = json.optString("id", java.util.UUID.randomUUID().toString()),
            challengeId = json.getString("challengeId"),
            userCode = json.getString("userCode"),
            date = json.getString("date"),
            results = json.optJSONArray("results").toList { GoalResult.fromJson(it) },
            note = json.optString("note", ""),
            deletedAttachmentIds = json.optJSONArray("deletedAttachmentIds").toStringList().distinct(),
            createdAt = json.optString("createdAt", isoNow()),
            updatedAt = json.optString("updatedAt", isoNow()),
            isDemo = json.optBoolean("isDemo", false)
        )
    }
}

/**
 * Подтверждение чужой отметки другим участником челленджа.
 * Хранится отдельно от отметки, чтобы подтверждающий не перезаписывал чужие данные.
 */
data class PeerConfirmation(
    val challengeId: String,
    val checkInUserCode: String,
    val date: String,
    val goalId: String,
    val confirmerCode: String,
    val actual: Double,
    val createdAt: String = isoNow(),
    val updatedAt: String = isoNow(),
    val revoked: Boolean = false,
    val isDemo: Boolean = false
) {
    val key: String get() = "$challengeId|$checkInUserCode|$date|$goalId|$confirmerCode"

    fun toJson(): JSONObject = JSONObject()
        .put("challengeId", challengeId)
        .put("checkInUserCode", checkInUserCode)
        .put("date", date)
        .put("goalId", goalId)
        .put("confirmerCode", confirmerCode)
        .put("actual", actual)
        .put("createdAt", createdAt)
        .put("updatedAt", updatedAt)
        .put("revoked", revoked)
        .put("isDemo", isDemo)

    fun toSyncJson(): JSONObject = toJson().apply { remove("isDemo") }

    companion object {
        fun fromJson(json: JSONObject): PeerConfirmation = PeerConfirmation(
            challengeId = json.optString("challengeId", ""),
            checkInUserCode = json.optString("checkInUserCode", ""),
            date = json.optString("date", ""),
            goalId = json.optString("goalId", ""),
            confirmerCode = json.optString("confirmerCode", ""),
            actual = json.optDouble("actual", 0.0),
            createdAt = json.optString("createdAt", isoNow()),
            updatedAt = json.optString("updatedAt", isoNow()),
            revoked = json.optBoolean("revoked", false),
            isDemo = json.optBoolean("isDemo", false)
        )
    }
}

/** Всё, что приложение хранит локально. */
data class AppData(
    val accounts: List<UserAccount> = emptyList(),
    val pending: PendingVerification? = null,
    val pendingEmail: String? = null,
    val sessionCode: String? = null,
    val profiles: List<Profile> = emptyList(),
    val activities: List<ActivityType> = defaultActivities(),
    val challenges: List<Challenge> = emptyList(),
    val checkIns: List<CheckIn> = emptyList(),
    val confirmations: List<PeerConfirmation> = emptyList(),
    /**
     * Tombstone-идентификаторы удалённых челленджей. Список публикуется в
     * challenges.json, чтобы удаление не откатилось синхронизацией с другого
     * устройства.
     */
    val deletedChallengeIds: List<String> = emptyList()
) {
    fun profile(code: String?): Profile? = profiles.firstOrNull { it.code == code }
    fun account(email: String): UserAccount? = accounts.firstOrNull { it.email.equals(email, ignoreCase = true) }
    fun currentProfile(): Profile? = profile(sessionCode)
    fun challenge(id: String): Challenge? =
        normalizeChallenges(challenges.filter { it.id == id }).firstOrNull()
    fun checkInsFor(challengeId: String, code: String): List<CheckIn> =
        checkIns.filter { it.challengeId == challengeId && it.userCode == code }

    fun checkIn(challengeId: String, code: String, date: String): CheckIn? =
        checkIns.firstOrNull { it.challengeId == challengeId && it.userCode == code && it.date == date }

    fun confirmationsFor(challengeId: String, code: String, date: String): List<PeerConfirmation> =
        confirmations.filter {
            it.challengeId == challengeId && it.checkInUserCode == code && it.date == date
        }

    fun withProfile(updated: Profile): AppData {
        val exists = profiles.any { it.code == updated.code }
        return copy(profiles = if (exists) profiles.map { if (it.code == updated.code) updated else it } else profiles + updated)
    }

    fun withChallenge(updated: Challenge): AppData {
        // Удаляем все прежние копии с тем же id: после старых ошибок синхронизации
        // в локальном списке могли оказаться публичная и приватная версии сразу.
        return copy(challenges = challenges.filterNot { it.id == updated.id } + updated)
    }

    fun withoutChallenge(id: String): AppData = copy(
        challenges = challenges.filterNot { it.id == id },
        checkIns = checkIns.filterNot { it.challengeId == id },
        confirmations = confirmations.filterNot { it.challengeId == id },
        profiles = profiles.map { profile ->
            if (profile.medals.none { it.challengeId == id }) {
                profile
            } else {
                profile.copy(
                    medals = profile.medals.filterNot { it.challengeId == id },
                    updatedAt = isoNow()
                )
            }
        },
        deletedChallengeIds = (deletedChallengeIds + id).distinct()
    )

    fun withCheckIn(updated: CheckIn): AppData {
        val exists = checkIns.any { it.id == updated.id }
        return copy(checkIns = if (exists) checkIns.map { if (it.id == updated.id) updated else it } else checkIns + updated)
    }
}

fun isoNow(): String = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString()

fun parseDate(value: String): LocalDate =
    runCatching { LocalDate.parse(value) }.getOrElse { LocalDate.now() }

fun parseDateOrNull(value: String): LocalDate? = runCatching { LocalDate.parse(value) }.getOrNull()

fun defaultActivities(): List<ActivityType> = listOf(
    ActivityType("steps", "Шаги", "шагов", "👟", 10_000.0, ProofType.PHOTO, isDefault = true),
    ActivityType("running", "Пробежка", "км", "🏃", 5.0, ProofType.PHOTO, isDefault = true),
    ActivityType("sleep", "Сон", "ч", "😴", 8.0, ProofType.PHOTO, isDefault = true),
    ActivityType("pushups", "Отжимания", "раз", "💪", 50.0, ProofType.VIDEO, isDefault = true),
    ActivityType("squats", "Приседания", "раз", "🦵", 50.0, ProofType.VIDEO, isDefault = true),
    ActivityType("plank", "Планка", "мин", "🧘", 2.0, ProofType.VIDEO, isDefault = true),
    ActivityType("abs", "Пресс", "раз", "🔥", 50.0, ProofType.VIDEO, isDefault = true),
    ActivityType("teeth", "Чистка зубов", "раз", "🪥", 2.0, ProofType.PHOTO, isDefault = true),
    ActivityType("homework", "Домашняя работа", "мин", "📚", 30.0, ProofType.PHOTO, isDefault = true),
    ActivityType("dancing", "Танцы", "мин", "💃", 20.0, ProofType.VIDEO, isDefault = true),
    ActivityType("football", "Футбол", "мин", "⚽", 60.0, ProofType.VIDEO, isDefault = true),
    ActivityType("skiing", "Лыжи", "км", "⛷️", 5.0, ProofType.PHOTO, isDefault = true),
    ActivityType("skating", "Коньки", "км", "⛸️", 5.0, ProofType.PHOTO, isDefault = true)
)

fun challengeGoalId(challengeId: String, activityId: String): String = "$challengeId-$activityId"

internal fun JSONObject.optStringOrNull(key: String): String? {
    if (!has(key) || isNull(key)) return null
    return optString(key).takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
}

internal fun <T> JSONArray?.toList(mapper: (JSONObject) -> T): List<T> {
    if (this == null) return emptyList()
    val result = ArrayList<T>(length())
    for (i in 0 until length()) {
        optJSONObject(i)?.let { result += mapper(it) }
    }
    return result
}

internal fun JSONArray?.toStringList(): List<String> {
    if (this == null) return emptyList()
    val result = ArrayList<String>(length())
    for (i in 0 until length()) {
        val value = optString(i)
        if (value.isNotBlank()) result += value
    }
    return result
}
