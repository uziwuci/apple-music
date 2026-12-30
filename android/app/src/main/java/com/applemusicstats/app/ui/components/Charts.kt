package com.applemusicstats.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.applemusicstats.app.data.model.HourlyPoint
import com.applemusicstats.app.data.model.TrendPoint
import com.applemusicstats.app.util.Formatters
import kotlin.math.max

/**
 * Interactive vertical bar chart drawn purely with Compose Canvas.
 * Tapping any bar highlights it and displays exact play count and duration.
 */
@Composable
fun TrendBarChart(
    points: List<TrendPoint>,
    modifier: Modifier = Modifier,
) {
    var selectedIndex by remember(points) { mutableStateOf<Int?>(null) }

    val primaryColor = MaterialTheme.colorScheme.primary
    val secondaryColor = MaterialTheme.colorScheme.secondary
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val barBgColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)

    val maxCount = remember(points) { max(1, points.maxOfOrNull { it.playCount } ?: 0) }
    val selectedPoint = selectedIndex?.let { points.getOrNull(it) }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "听歌趋势",
                style = MaterialTheme.typography.titleMedium,
            )
            if (selectedPoint != null) {
                Box(
                    modifier = Modifier
                        .background(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(10.dp),
                        )
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = "${selectedPoint.label} · ${selectedPoint.playCount} 次 · ${Formatters.formatCompactDuration(selectedPoint.durationMs)}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            } else {
                Text(
                    text = "点击柱状查看详情",
                    style = MaterialTheme.typography.labelSmall,
                    color = labelColor,
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        if (points.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(150.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "暂无趋势数据",
                    style = MaterialTheme.typography.bodyMedium,
                    color = labelColor,
                )
            }
            return
        }

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(156.dp)
                .pointerInput(points) {
                    detectTapGestures { offset ->
                        val count = points.size
                        if (count > 0 && size.width > 0) {
                            val slotWidth = size.width.toFloat() / count
                            val idx = (offset.x / slotWidth).toInt().coerceIn(0, count - 1)
                            selectedIndex = if (selectedIndex == idx) null else idx
                        }
                    }
                },
        ) {
            val chartHeight = size.height - 6.dp.toPx()
            val dashEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)

            // 3 subtle horizontal gridlines
            listOf(0f, 0.5f, 1f).forEach { fraction ->
                val y = chartHeight * (1f - fraction) + 3.dp.toPx()
                drawLine(
                    color = gridColor,
                    start = Offset(0f, y),
                    end = Offset(size.width, y),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = if (fraction == 0f) null else dashEffect,
                )
            }

            val count = points.size
            val slotWidth = size.width / count
            val barWidth = (slotWidth * (if (count <= 8) 0.46f else 0.64f))
                .coerceAtLeast(3.dp.toPx())
                .coerceAtMost(26.dp.toPx())
            val radius = (barWidth / 2f).coerceAtMost(8.dp.toPx())

            points.forEachIndexed { idx, point ->
                val left = idx * slotWidth + (slotWidth - barWidth) / 2f
                val isSelected = selectedIndex == idx
                val hasSelection = selectedIndex != null

                // Subtle slot track when selected
                if (isSelected) {
                    drawRoundRect(
                        color = barBgColor,
                        topLeft = Offset(left - 2.dp.toPx(), 2.dp.toPx()),
                        size = Size(barWidth + 4.dp.toPx(), chartHeight + 1.dp.toPx()),
                        cornerRadius = CornerRadius(radius + 2.dp.toPx(), radius + 2.dp.toPx()),
                    )
                }

                val ratio = (point.playCount.toFloat() / maxCount.toFloat()).coerceIn(0f, 1f)
                val barHeight = if (point.playCount > 0) {
                    max(6.dp.toPx(), chartHeight * ratio)
                } else {
                    2.dp.toPx()
                }
                val top = chartHeight - barHeight + 3.dp.toPx()

                val alpha = when {
                    point.playCount == 0 -> 0.25f
                    !hasSelection -> 0.9f
                    isSelected -> 1f
                    else -> 0.34f
                }

                if (point.playCount > 0) {
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                primaryColor.copy(alpha = alpha),
                                secondaryColor.copy(alpha = alpha * 0.8f),
                            ),
                            startY = top,
                            endY = top + barHeight,
                        ),
                        topLeft = Offset(left, top),
                        size = Size(barWidth, barHeight),
                        cornerRadius = CornerRadius(radius, radius),
                    )
                } else {
                    drawRoundRect(
                        color = gridColor.copy(alpha = 0.7f),
                        topLeft = Offset(left, top),
                        size = Size(barWidth, barHeight),
                        cornerRadius = CornerRadius(radius, radius),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        // Smart non-overlapping X-axis labels
        val step = when {
            points.size <= 7 -> 1
            points.size <= 12 -> 2
            points.size <= 24 -> 4
            else -> 6
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            points.forEachIndexed { idx, point ->
                val show = idx == 0 || idx == points.lastIndex || idx % step == 0
                if (show) {
                    Text(
                        text = point.label,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (selectedIndex == idx) FontWeight.Bold else FontWeight.Normal,
                        color = if (selectedIndex == idx) primaryColor else labelColor,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * 24-hour listening activity distribution chart (0:00 - 23:00) drawn with Compose Canvas.
 */
@Composable
fun HourlyDistributionChart(
    points: List<HourlyPoint>,
    modifier: Modifier = Modifier,
) {
    val normalized = remember(points) {
        val byHour = points.associateBy { it.hour }
        (0..23).map { h -> byHour[h] ?: HourlyPoint(hour = h) }
    }
    val peakIndex = remember(normalized) {
        val maxVal = normalized.maxOfOrNull { it.playCount } ?: 0
        if (maxVal > 0) normalized.indexOfFirst { it.playCount == maxVal } else -1
    }
    var selectedHour by remember(normalized) { mutableStateOf<Int?>(null) }

    val primaryColor = MaterialTheme.colorScheme.primary
    val accentTint = MaterialTheme.colorScheme.secondary
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant

    val maxCount = remember(normalized) { max(1, normalized.maxOfOrNull { it.playCount } ?: 0) }
    val activeHour = selectedHour ?: peakIndex.takeIf { it >= 0 }
    val activePoint = activeHour?.let { normalized.getOrNull(it) }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "24 小时活跃分布",
                style = MaterialTheme.typography.titleMedium,
            )
            if (activePoint != null && activePoint.playCount > 0) {
                val prefix = if (selectedHour != null) "" else "高峰 "
                Box(
                    modifier = Modifier
                        .background(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = RoundedCornerShape(10.dp),
                        )
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = "$prefix${activePoint.hour}:00 · ${activePoint.playCount} 次",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            } else {
                Text(
                    text = "0-23 时",
                    style = MaterialTheme.typography.labelSmall,
                    color = labelColor,
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(116.dp)
                .pointerInput(normalized) {
                    detectTapGestures { offset ->
                        if (size.width > 0) {
                            val slotWidth = size.width.toFloat() / 24f
                            val hr = (offset.x / slotWidth).toInt().coerceIn(0, 23)
                            selectedHour = if (selectedHour == hr) null else hr
                        }
                    }
                },
        ) {
            val chartHeight = size.height - 4.dp.toPx()
            val slotWidth = size.width / 24f
            val barWidth = (slotWidth * 0.62f).coerceAtLeast(3.dp.toPx())
            val corner = barWidth / 2f

            // Baseline
            drawLine(
                color = gridColor,
                start = Offset(0f, chartHeight + 2.dp.toPx()),
                end = Offset(size.width, chartHeight + 2.dp.toPx()),
                strokeWidth = 1.dp.toPx(),
            )

            normalized.forEach { point ->
                val left = point.hour * slotWidth + (slotWidth - barWidth) / 2f
                val ratio = (point.playCount.toFloat() / maxCount.toFloat()).coerceIn(0f, 1f)
                val barHeight = if (point.playCount > 0) {
                    max(5.dp.toPx(), chartHeight * ratio)
                } else {
                    2.dp.toPx()
                }
                val top = chartHeight - barHeight + 2.dp.toPx()
                val isHighlighted = activeHour == point.hour && point.playCount > 0

                val barColor: Color = when {
                    point.playCount == 0 -> gridColor.copy(alpha = 0.65f)
                    isHighlighted -> primaryColor
                    selectedHour != null -> accentTint.copy(alpha = 0.32f)
                    else -> accentTint.copy(alpha = 0.72f)
                }

                drawRoundRect(
                    color = barColor,
                    topLeft = Offset(left, top),
                    size = Size(barWidth, barHeight),
                    cornerRadius = CornerRadius(corner, corner),
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            listOf("0时", "6时", "12时", "18时", "23时").forEach { tick ->
                Text(
                    text = tick,
                    style = MaterialTheme.typography.labelSmall,
                    color = labelColor,
                )
            }
        }
    }
}
