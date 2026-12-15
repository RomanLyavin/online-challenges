package com.onlinechallenges.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId

enum class HealthConnectAvailability {
    AVAILABLE,
    UPDATE_REQUIRED,
    UNAVAILABLE
}

data class HealthConnectImportOutcome(
    val changed: Boolean,
    val updatedCheckIns: Int,
    val daysWithData: Int,
    val message: String
)

/**
 * Чтение шагов и сна из Google Health Connect («Здоровье и спорт»).
 * Авторизация — системное разрешение Android (PermissionController), без
 * логина/пароля внутри приложения. Сон относится к дате пробуждения
 * (дате окончания сессии сна).
 */
object HealthConnectManager {
    const val PROVIDER_PACKAGE = "com.google.android.apps.healthdata"

    val readPermissions: Set<String> = setOf(
        HealthPermission.getReadPermission(StepsRecord::class),
        HealthPermission.getReadPermission(SleepSessionRecord::class)
    )

    fun availability(context: Context): HealthConnectAvailability {
        return try {
            when (HealthConnectClient.getSdkStatus(context)) {
                HealthConnectClient.SDK_AVAILABLE -> HealthConnectAvailability.AVAILABLE
                HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> HealthConnectAvailability.UPDATE_REQUIRED
                else -> HealthConnectAvailability.UNAVAILABLE
            }
        } catch (error: Throwable) {
            HealthConnectAvailability.UNAVAILABLE
        }
    }

    suspend fun hasPermissions(context: Context): Boolean {
        if (availability(context) != HealthConnectAvailability.AVAILABLE) return false
        return runCatching {
            val client = HealthConnectClient.getOrCreate(context)
            client.permissionController.getGrantedPermissions().containsAll(readPermissions)
        }.getOrDefault(false)
    }

    fun playStoreIntent(context: Context): Intent {
        val uri = "market://details?id=$PROVIDER_PACKAGE&url=healthconnect%3A%2F%2Fonboarding"
        return Intent(Intent.ACTION_VIEW, Uri.parse(uri)).apply {
            setPackage("com.android.vending")
            putExtra("overlay", true)
            putExtra("callerId", context.packageName)
        }
    }

    /**
     * Читает шаги и сон за [startDate]..[endDate] (включительно) по локальному
     * часовому поясу. Нет разрешения/данных — соответствующее поле null.
     */
    suspend fun readDaily(
        context: Context,
        startDate: LocalDate,
        endDate: LocalDate,
        zone: ZoneId = ZoneId.systemDefault()
    ): Map<LocalDate, HealthConnectDay> {
        if (availability(context) != HealthConnectAvailability.AVAILABLE) return emptyMap()
        val client = HealthConnectClient.getOrCreate(context)
        val granted = runCatching { client.permissionController.getGrantedPermissions() }.getOrNull().orEmpty()
        if (!granted.containsAll(readPermissions)) return emptyMap()

        val result = LinkedHashMap<LocalDate, HealthConnectDay>()
        var day = startDate
        while (!day.isAfter(endDate)) {
            val start = day.atStartOfDay(zone).toInstant()
            val end = day.plusDays(1).atStartOfDay(zone).toInstant()
            val steps = runCatching {
                val aggregation = client.aggregate(
                    AggregateRequest(
                        metrics = setOf(StepsRecord.COUNT_TOTAL),
                        timeRangeFilter = TimeRangeFilter.between(start, end)
                    )
                )
                aggregation[StepsRecord.COUNT_TOTAL] ?: 0L
            }.getOrDefault(0L)
            result[day] = HealthConnectDay(steps = steps.toDouble().takeIf { it > 0.0 })
            day = day.plusDays(1)
        }

        // Сессии сна, которые заканчиваются (пробуждение) в пределах периода.
        val sleepRangeStart = startDate.minusDays(1).atStartOfDay(zone).toInstant()
        val sleepRangeEnd = endDate.plusDays(1).atStartOfDay(zone).toInstant()
        val sleepRecords = runCatching {
            client.readRecords(
                ReadRecordsRequest(
                    recordType = SleepSessionRecord::class,
                    timeRangeFilter = TimeRangeFilter.between(sleepRangeStart, sleepRangeEnd)
                )
            ).records
        }.getOrDefault(emptyList())

        val hoursByWakeDate = HashMap<LocalDate, Double>()
        for (record in sleepRecords) {
            val wakeDate = record.endTime.atZone(zone).toLocalDate()
            if (wakeDate.isBefore(startDate) || wakeDate.isAfter(endDate)) continue
            val minutes = Duration.between(record.startTime, record.endTime).toMinutes()
            if (minutes <= 0L) continue
            hoursByWakeDate[wakeDate] = (hoursByWakeDate[wakeDate] ?: 0.0) + minutes / 60.0
        }
        for ((wakeDate, totalHours) in hoursByWakeDate) {
            val rounded = kotlin.math.round(totalHours.coerceAtMost(24.0) * 100.0) / 100.0
            val previous = result[wakeDate] ?: HealthConnectDay()
            result[wakeDate] = previous.copy(sleepHours = rounded.takeIf { it > 0.0 })
        }
        return result
    }
}
