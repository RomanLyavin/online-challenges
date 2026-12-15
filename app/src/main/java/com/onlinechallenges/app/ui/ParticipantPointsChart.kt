package com.onlinechallenges.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.onlinechallenges.app.data.Challenge
import com.onlinechallenges.app.data.ChallengeEngine
import com.onlinechallenges.app.data.CheckIn
import com.onlinechallenges.app.data.DEFAULT_CHART_COLOR
import com.onlinechallenges.app.data.PeerConfirmation
import com.onlinechallenges.app.data.Profile
import java.time.LocalDate

const val MAX_PARTICIPANTS = 5
val CHART_COLORS = listOf("#2563eb", "#dc2626", "#059669", "#d97706", "#7c3aed", "#eab308", "#ec4899")

private val chartColorRegex = Regex("^#[0-9a-f]{6}$")

fun isValidChartColor(value: String?): Boolean =
    value != null && chartColorRegex.matches(value.trim().lowercase())

fun normalizeChartColor(value: String?): String =
    value?.trim()?.lowercase()?.takeIf(::isValidChartColor) ?: DEFAULT_CHART_COLOR

fun chartColorOrFallback(value: String?, fallback: Color = Color(0xFF2563EB)): Color {
    val normalized = value?.trim()?.lowercase().orEmpty()
    if (!isValidChartColor(normalized)) return fallback
    return runCatching { Color(android.graphics.Color.parseColor(normalized)) }.getOrDefault(fallback)
}

data class ParticipantPointsSeries(
    val code: String,
    val name: String,
    val color: String,
    val points: List<Int>
)

data class ParticipantPointsChartData(
    val dates: List<String>,
    val series: List<ParticipantPointsSeries>,
    val maxPoints: Int
)

fun participantPointsByDay(
    challenge: Challenge,
    checkIns: List<CheckIn>,
    profiles: List<Profile> = emptyList(),
    confirmations: List<PeerConfirmation> = emptyList(),
    chartColors: Map<String, String> = emptyMap(),
    maxParticipants: Int = MAX_PARTICIPANTS,
    today: LocalDate = LocalDate.now()
): ParticipantPointsChartData {
    val limit = maxParticipants.coerceIn(1, MAX_PARTICIPANTS)
    val validCheckIns = checkIns.filter { checkIn ->
        checkIn.challengeId == challenge.id && isValidCheckInDate(checkIn.date)
    }
    val rankedScores = ChallengeEngine.scoreChallenge(
        challenge = challenge,
        checkIns = validCheckIns,
        profiles = profiles,
        today = today,
        includeFuture = false,
        confirmations = confirmations
    )
    val selectedScores = rankedScores.take(limit)
    val selectedCodes = selectedScores.map { it.code }.toSet()
    val relevant = validCheckIns
        .filter { checkIn -> checkIn.userCode in selectedCodes }
        .sortedBy { it.date }
    val dates = relevant.map { it.date.take(10) }.distinct().sorted()
    val totals = mutableMapOf<String, Int>()

    for (checkIn in relevant) {
        val checkInDate = checkIn.date.take(10)
        val points = completedPoints(challenge, checkIn, confirmations)
        val key = key(checkIn.userCode, checkInDate)
        totals[key] = (totals[key] ?: 0) + points
    }

    val series = selectedScores.mapIndexed { index, score ->
        val customColor = chartColors[score.code]
        val color = if (isValidChartColor(customColor)) customColor!!.trim().lowercase() else CHART_COLORS[index % CHART_COLORS.size]
        ParticipantPointsSeries(
            code = score.code,
            name = score.name,
            color = color,
            points = dates.map { date -> totals[key(score.code, date)] ?: 0 }
        )
    }
    return ParticipantPointsChartData(
        dates = dates,
        series = series,
        maxPoints = (series.flatMap { it.points }.maxOrNull() ?: 0).coerceAtLeast(0)
    )
}

private fun isValidCheckInDate(value: String?): Boolean {
    if (value == null || value.length != 10) return false
    return runCatching { LocalDate.parse(value) }.isSuccess
}

private fun completedPoints(challenge: Challenge, checkIn: CheckIn, confirmations: List<PeerConfirmation>): Int =
    challenge.goals.count { goal ->
        val result = checkIn.resultFor(goal.id) ?: return@count false
        val proofs = ChallengeEngine.validProofs(result.attachments, goal.proofType)
        val peerConfirmations = ChallengeEngine.activeConfirmations(
            challenge = challenge,
            checkIn = checkIn,
            goalId = goal.id,
            actual = result.actual,
            confirmations = confirmations
        )
        result.actual >= goal.target && (proofs.isNotEmpty() || peerConfirmations.isNotEmpty() || result.isTrusted)
    }

private fun key(code: String, date: String): String = "$code\u0000$date"

/**
 * Разводит по вертикали точки разных участников, которые попали в одну и ту
 * же (или почти одну) координату, чтобы линии не сливались в один цвет.
 * Порядок серий сохраняется; общий сдвиг группы удерживается в пределах графика.
 */
internal fun spreadCollidingChartYs(
    baseYs: List<Float>,
    minGap: Float,
    minY: Float,
    maxY: Float
): List<Float> {
    if (baseYs.size <= 1 || minGap <= 0f) return baseYs
    val result = baseYs.toMutableList()
    val order = baseYs.indices.sortedBy { baseYs[it] }
    var start = 0
    while (start < order.size) {
        var end = start + 1
        while (end < order.size && baseYs[order[end]] - baseYs[order[end - 1]] <= minGap) {
            end++
        }
        val group = order.subList(start, end)
        if (group.size > 1) {
            val center = group.map { baseYs[it] }.average().toFloat()
            val first = center - (group.size - 1) * minGap / 2f
            val last = first + (group.size - 1) * minGap
            var shift = 0f
            if (first < minY) shift += minY - first
            if (last + shift > maxY) shift -= last + shift - maxY
            if (first + shift < minY) shift += minY - (first + shift)
            group.forEachIndexed { index, original ->
                result[original] = first + index * minGap + shift
            }
        }
        start = end
    }
    return result
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChallengeParticipantPointsChart(
    challenge: Challenge,
    checkIns: List<CheckIn>,
    profiles: List<Profile>,
    confirmations: List<PeerConfirmation>,
    today: LocalDate = LocalDate.now(),
    modifier: Modifier = Modifier
) {
    var showChart by rememberSaveable(challenge.id) { mutableStateOf(true) }
    val chartColors = profiles.associate { it.code to it.chartColor }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = showChart, onCheckedChange = { showChart = it })
            Text("Показывать график", style = MaterialTheme.typography.bodyMedium)
        }
        if (showChart) {
            val chart = remember(challenge.id, challenge.updatedAt, checkIns, confirmations, profiles, today) {
                participantPointsByDay(
                    challenge = challenge,
                    checkIns = checkIns,
                    profiles = profiles,
                    confirmations = confirmations,
                    chartColors = chartColors,
                    today = today
                )
            }
            if (chart.dates.isNotEmpty() && chart.series.isNotEmpty()) {
                ParticipantPointsChart(chart = chart)
            } else {
                Text(
                    "Пока нет отметок для графика",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 12.dp, bottom = 8.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ParticipantPointsChart(chart: ParticipantPointsChartData, modifier: Modifier = Modifier) {
    if (chart.dates.isEmpty() || chart.series.isEmpty()) return
    val widthDp = maxOf(320, chart.dates.size * 34)
    val heightDp = 180
    val left = 28f
    val right = 10f
    val top = 12f
    val bottom = 28f
    val maxPoints = chart.maxPoints.coerceAtLeast(1)
    val axisColor = MaterialTheme.colorScheme.outlineVariant
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val textMeasurer = rememberTextMeasurer()

    Column(modifier = modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Баллы по дням", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Text("до 5 участников", style = MaterialTheme.typography.labelSmall, color = labelColor)
        }
        Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            Canvas(modifier = Modifier.width(widthDp.dp).height(heightDp.dp)) {
                val plotWidth = size.width - left - right
                val plotHeight = size.height - top - bottom
                val x = { index: Int ->
                    if (chart.dates.size == 1) left + plotWidth / 2f
                    else left + (index.toFloat() / (chart.dates.size - 1).toFloat()) * plotWidth
                }
                val y = { value: Int -> top + plotHeight - (value.toFloat() / maxPoints.toFloat()) * plotHeight }
                val labelStyle = TextStyle(color = labelColor, fontSize = 9.sp)
                // Точки с одинаковым баллом за день получают небольшой
                // вертикальный разброс, иначе линии и цвета накладываются.
                val minGap = 3.dp.toPx()
                val pointYs = chart.dates.indices.map { index ->
                    spreadCollidingChartYs(
                        baseYs = chart.series.map { y(it.points[index]) },
                        minGap = minGap,
                        minY = top,
                        maxY = top + plotHeight
                    )
                }

                drawLine(axisColor, Offset(left, top + plotHeight), Offset(size.width - right, top + plotHeight), strokeWidth = 1f)
                drawLine(axisColor, Offset(left, top), Offset(left, top + plotHeight), strokeWidth = 1f)
                drawText(textMeasurer, maxPoints.toString(), Offset(0f, top - 2f), labelStyle)
                drawText(textMeasurer, "0", Offset(0f, top + plotHeight - 10f), labelStyle)

                for (seriesIndex in chart.series.indices) {
                    val participant = chart.series[seriesIndex]
                    val color = chartColorOrFallback(participant.color)
                    val path = Path()
                    participant.points.forEachIndexed { index, _ ->
                        val point = Offset(x(index), pointYs[index][seriesIndex])
                        if (index == 0) path.moveTo(point.x, point.y) else path.lineTo(point.x, point.y)
                    }
                    drawPath(path = path, color = color, style = Stroke(width = 2f))
                }
                // Точки рисуем после всех линий, чтобы они не прятались под
                // линией следующего участника.
                for (seriesIndex in chart.series.indices) {
                    val participant = chart.series[seriesIndex]
                    val color = chartColorOrFallback(participant.color)
                    participant.points.forEachIndexed { index, _ ->
                        drawCircle(
                            color = color,
                            radius = 3f,
                            center = Offset(x(index), pointYs[index][seriesIndex])
                        )
                    }
                }

                chart.dates.forEachIndexed { index, date ->
                    val label = if (date.length >= 10) date.substring(5, 10) else date
                    drawText(textMeasurer, label, Offset(x(index) - 12f, size.height - 18f), labelStyle)
                }
            }
        }
        FlowRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (participant in chart.series) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                    Surface(
                        color = chartColorOrFallback(participant.color),
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.size(8.dp)
                    ) {}
                    Spacer(Modifier.width(4.dp))
                    Text(participant.name, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChartColorChoice(selectedColor: String, onColorSelected: (String) -> Unit) {
    var hexDraft by remember(selectedColor) { mutableStateOf(normalizeChartColor(selectedColor)) }
    val current = normalizeChartColor(selectedColor)
    val fieldColor = chartColorOrFallback(hexDraft.takeIf(::isValidChartColor) ?: current, chartColorOrFallback(current))
    val contentColor = if (0.299f * fieldColor.red + 0.587f * fieldColor.green + 0.114f * fieldColor.blue > 0.55f) Color.Black else Color.White

    Column(modifier = Modifier.fillMaxWidth()) {
        Text("Цвет графика", style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (color in CHART_COLORS) {
                val selected = current == color
                Surface(
                    color = chartColorOrFallback(color),
                    shape = RoundedCornerShape(50),
                    tonalElevation = if (selected) 4.dp else 0.dp,
                    modifier = Modifier.size(if (selected) 34.dp else 30.dp),
                    onClick = { hexDraft = color; onColorSelected(color) }
                ) {}
            }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = hexDraft,
            onValueChange = { input ->
                hexDraft = input
                val normalized = input.trim().lowercase()
                if (isValidChartColor(normalized)) onColorSelected(normalized)
            },
            label = { Text("Свой цвет #RRGGBB") },
            singleLine = true,
            isError = hexDraft.isNotBlank() && !isValidChartColor(hexDraft),
            modifier = Modifier.fillMaxWidth(),
            colors = OutlinedTextFieldDefaults.colors(
                unfocusedContainerColor = fieldColor,
                focusedContainerColor = fieldColor,
                errorContainerColor = fieldColor,
                disabledContainerColor = fieldColor,
                unfocusedTextColor = contentColor,
                focusedTextColor = contentColor,
                errorTextColor = contentColor,
                disabledTextColor = contentColor,
                unfocusedLabelColor = contentColor.copy(alpha = 0.78f),
                focusedLabelColor = contentColor,
                errorLabelColor = contentColor,
                disabledLabelColor = contentColor.copy(alpha = 0.78f),
                unfocusedBorderColor = contentColor.copy(alpha = 0.35f),
                focusedBorderColor = contentColor,
                errorBorderColor = contentColor,
                disabledBorderColor = contentColor.copy(alpha = 0.35f)
            )
        )
    }
}
