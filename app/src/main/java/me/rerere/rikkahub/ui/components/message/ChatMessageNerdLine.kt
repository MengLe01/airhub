package me.rerere.rikkahub.ui.components.message

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.datetime.toJavaLocalDateTime
import me.rerere.ai.core.TokenUsage
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupScope
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.utils.formatNumber
import me.rerere.rikkahub.utils.toFixed
import java.text.NumberFormat
import java.time.Duration

/**
 * 消息的技术统计详情（token 用量、缓存命中率、首字、速率、时长）。
 *
 * 以前这些数字直接铺在消息下方，多轮工具调用时几项并排会把操作栏挤得很散，
 * 现在改成操作栏里的一个按钮，点开后才显示完整内容。
 */
@Composable
fun ChatMessageUsageSheet(
    message: UIMessage,
    onDismissRequest: () -> Unit,
) {
    val usage = message.usage ?: return
    val settings = LocalSettings.current
    val stats = remember(message) { message.nerdStats(usage) }
    // 消息里的模型快照不带上下文窗口，只能从设置里按 ID 找；模型被删了就不显示窗口大小
    val contextLength = remember(settings.providers, message.modelId) {
        settings.findModelById(message.modelId)?.contextLength?.takeIf { it > 0 }
    }
    UsageSheet(
        stats = stats,
        contextLength = contextLength,
        onDismiss = onDismissRequest,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UsageSheet(
    stats: NerdStats,
    contextLength: Int?,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.chat_message_usage_title),
                style = MaterialTheme.typography.titleMedium,
            )
            CardGroup {
                contextUsageItem(lastUsage = stats.lastUsage, contextLength = contextLength)
                val total = stats.total
                if (stats.steps > 1) {
                    usageItem(R.string.chat_message_usage_step_count, stats.steps.toString())
                    usageItem(R.string.chat_message_usage_total_input, total.promptTokens.exact())
                    if (total.cachedTokens > 0) usageItem(R.string.chat_message_usage_total_cached, total.cachedTokens.exact())
                    usageItem(R.string.chat_message_usage_total_output, total.completionTokens.exact())
                }
                if (stats.cacheHitRate != null) {
                    usageItem(R.string.chat_message_usage_cache_hit, "${(stats.cacheHitRate * 100).toFixed(2)}%")
                }
                if (stats.firstTokenMillis != null) {
                    usageItem(R.string.chat_message_usage_first_token, "${(stats.firstTokenMillis / 1000f).toFixed(2)}s")
                }
                if (stats.tps != null) usageItem(R.string.chat_message_usage_speed, "${stats.tps.toFixed(1)} tok/s")
                if (stats.durationMillis != null) {
                    usageItem(R.string.chat_message_usage_duration, "${(stats.durationMillis / 1000f).toFixed(1)}s")
                }
            }
        }
    }
}

private fun CardGroupScope.usageItem(@StringRes label: Int, value: String) = item(
    trailingContent = { UsageValue(value) },
    headlineContent = { Text(stringResource(label)) },
)

@Composable
private fun UsageValue(text: String, color: Color = Color.Unspecified) {
    Text(
        text = text,
        color = color,
        // 等宽数字，各行的数值对得齐
        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
    )
}

private data class UsageSegment(val label: String, val tokens: Int, val color: Color)

/**
 * 最后一次请求的上下文占用：缓存命中、未命中的输入、输出依次排开，剩下的是窗口里的空余
 */
private fun CardGroupScope.contextUsageItem(
    lastUsage: TokenUsage,
    contextLength: Int?,
) {
    val contextTokens = lastUsage.promptTokens + lastUsage.completionTokens
    formItem(
        headlineContent = { Text(stringResource(R.string.chat_message_usage_context)) },
        trailingContent = {
            if (contextLength != null) {
                val fraction = contextTokens.toFloat() / contextLength
                UsageValue(
                    text = "${contextTokens.formatNumber()} / ${contextLength.formatNumber()} · ${(fraction * 100).toFixed(0)}%",
                    color = if (fraction >= 0.9f) MaterialTheme.colorScheme.error else Color.Unspecified,
                )
            } else {
                UsageValue(contextTokens.exact())
            }
        },
    ) {
        ContextUsageBar(lastUsage = lastUsage, contextLength = contextLength)
    }
}

@Composable
private fun ContextUsageBar(
    lastUsage: TokenUsage,
    contextLength: Int?,
) {
    val colorScheme = MaterialTheme.colorScheme
    val segments = listOf(
        UsageSegment(stringResource(R.string.chat_message_usage_cached), lastUsage.cachedTokens, colorScheme.primary),
        UsageSegment(
            stringResource(R.string.chat_message_usage_input),
            (lastUsage.promptTokens - lastUsage.cachedTokens).coerceAtLeast(0),
            colorScheme.primary.copy(alpha = 0.45f),
        ),
        UsageSegment(stringResource(R.string.chat_message_usage_output), lastUsage.completionTokens, colorScheme.tertiary),
    ).filter { it.tokens > 0 }
    val contextTokens = lastUsage.promptTokens + lastUsage.completionTokens
    // 窗口未知或已经超出时，占用本身铺满整条
    val capacity = maxOf(contextLength ?: 0, contextTokens, 1)
    val hasFreeSpace = capacity > contextTokens
    val trackColor = colorScheme.surfaceContainerHighest

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
        ) {
            val gap = 2.dp.toPx()
            val radius = CornerRadius(size.height / 2)
            // 每段之间留出间隔；还有空余时最后一段和空余之间也要留
            val gaps = if (hasFreeSpace) segments.size else segments.size - 1
            val available = size.width - gap * gaps
            var x = 0f
            segments.forEach { segment ->
                if (x >= size.width) return@forEach
                // 太小的段至少画成一个圆点，不然看不出来
                val width = (segment.tokens.toFloat() / capacity * available).coerceAtLeast(size.height)
                drawRoundRect(
                    color = segment.color,
                    topLeft = Offset(x, 0f),
                    size = Size(width.coerceAtMost(size.width - x), size.height),
                    cornerRadius = radius,
                )
                x += width + gap
            }
            if (hasFreeSpace && x < size.width) {
                drawRoundRect(
                    color = trackColor,
                    topLeft = Offset(x, 0f),
                    size = Size(size.width - x, size.height),
                    cornerRadius = radius,
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            segments.forEach { segment ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .background(segment.color, CircleShape)
                    )
                    Text(
                        text = "${segment.label} ${segment.tokens.exact()}",
                        style = MaterialTheme.typography.labelMedium,
                        color = colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private data class NerdStats(
    val total: TokenUsage,
    val lastUsage: TokenUsage,
    val steps: Int,
    val durationMillis: Long?,
    val tps: Float?,
    val cacheHitRate: Float?,
    val firstTokenMillis: Long?,
)

private fun UIMessage.nerdStats(usage: TokenUsage): NerdStats {
    val last = lastRequestUsage() ?: usage
    // 旧消息没有记录生成耗时，退回用创建到完成的总时长估算
    val durationMillis = finishedAt?.let { finishedAt ->
        generationTimeMs ?: Duration.between(
            createdAt.toJavaLocalDateTime(),
            finishedAt.toJavaLocalDateTime()
        ).toMillis()
    }?.takeIf { it > 0 }
    return NerdStats(
        total = usage,
        lastUsage = last,
        steps = stepCount ?: 1,
        durationMillis = durationMillis,
        tps = durationMillis?.let { usage.completionTokens.toFloat() / it * 1000 },
        // 命中率只按最后一次请求算：累计值会被早期没命中缓存的步骤稀释，
        // 而且用户关心的是「最近这一步复用得多好」，第一步命中、第二步没命中就该显示 0%
        cacheHitRate = last.promptTokens.takeIf { it > 0 }?.let { last.cachedTokens.toFloat() / it },
        // 旧消息和非流式请求都没有这个值，取到 null 时不显示
        firstTokenMillis = firstTokenMs?.takeIf { it > 0 },
    )
}

private fun Int.exact(): String = NumberFormat.getIntegerInstance().format(this)
