package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ai.local.LocalEngineState
import com.example.ai.local.LocalInferenceDebugInfo
import com.example.media.AttachmentProcessor
import com.example.ui.theme.ElectricBlue
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.NeonCyan
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OfflineDebugTelemetryCard(
    debugInfo: LocalInferenceDebugInfo,
    engineState: LocalEngineState,
    modifier: Modifier = Modifier
) {
    val startTimeText = remember(debugInfo.inferenceStartEpochMs) {
        if (debugInfo.inferenceStartEpochMs > 0L) {
            SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(debugInfo.inferenceStartEpochMs))
        } else {
            "—"
        }
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
            .testTag("offline_debug_telemetry_card")
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.Speed,
                        contentDescription = null,
                        tint = NeonCyan,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Offline Inference Debug Telemetry",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }
                if (debugInfo.modelId.isNotBlank()) {
                    Text(
                        text = debugInfo.backendUsed.ifBlank { engineState.backendLabel },
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = ElectricBlue,
                            fontWeight = FontWeight.SemiBold
                        )
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (debugInfo.modelId.isBlank() && debugInfo.lastError.isNullOrBlank()) {
                Text(
                    text = "No offline model run recorded yet. Load, test, or send an offline prompt to inspect real init latency, TTFT, prompt/output tokens, and tok/s.",
                    style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                )
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    TelemetryChip("Init Time", formatMs(debugInfo.modelInitTimeMs), NeonCyan)
                    TelemetryChip("Start Time", startTimeText, ElectricBlue)
                    TelemetryChip("TTFT", formatMs(debugInfo.timeToFirstTokenMs), ElectricBlue)
                    TelemetryChip("Total Time", formatMs(debugInfo.totalResponseTimeMs), EmeraldSuccess)
                    TelemetryChip("Prompt Tokens", debugInfo.promptTokenCount.toString(), NeonCyan)
                    TelemetryChip("Output Tokens", debugInfo.generatedTokenCount.toString(), EmeraldSuccess)
                    TelemetryChip(
                        "Speed",
                        if (debugInfo.decodeTokensPerSec > 0f) {
                            "${"%.1f".format(debugInfo.decodeTokensPerSec)} tok/s"
                        } else {
                            "—"
                        },
                        EmeraldSuccess
                    )
                    TelemetryChip(
                        "Prefill Rate",
                        if (debugInfo.prefillTokensPerSec > 0f) {
                            "${"%.1f".format(debugInfo.prefillTokensPerSec)} tok/s"
                        } else {
                            "—"
                        },
                        ElectricBlue
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                val contextText = if (debugInfo.maxContextTokensConfigured > 0) {
                    "${debugInfo.totalConversationTokens}/${debugInfo.maxContextTokensConfigured} ctx tokens"
                } else {
                    "—"
                }
                val kvMode = if (debugInfo.conversationReused) "KV cache reused" else "Fresh session"
                val thinkingLabel = if (debugInfo.supportsThinking) {
                    if (debugInfo.thinkingEnabled) "Thinking ON" else "Thinking OFF (fast)"
                } else {
                    "Standard model"
                }
                val ramText = if (debugInfo.deviceTotalRamBytes > 0L) {
                    "${AttachmentProcessor.formatFileSize(debugInfo.deviceAvailableRamBytes)} free / ${AttachmentProcessor.formatFileSize(debugInfo.deviceTotalRamBytes)} RAM"
                } else {
                    ""
                }

                Text(
                    text = listOfNotNull(
                        debugInfo.modelName.takeIf { it.isNotBlank() },
                        debugInfo.quantization.takeIf { it.isNotBlank() },
                        kvMode,
                        thinkingLabel,
                        contextText,
                        ramText.takeIf { it.isNotBlank() }
                    ).joinToString(" • "),
                    style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                )

                if (debugInfo.thoughtTokensSkipped > 0) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Suppressed ${debugInfo.thoughtTokensSkipped} inline <think> chars to keep replies clean.",
                        style = MaterialTheme.typography.labelSmall.copy(color = Color(0xFFF59E0B))
                    )
                }
            }

            if (!debugInfo.hardwareWarning.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = debugInfo.hardwareWarning,
                    style = MaterialTheme.typography.bodySmall.copy(color = Color(0xFFF59E0B)),
                    modifier = Modifier.testTag("offline_telemetry_ram_warning")
                )
            }

            val err = debugInfo.lastError ?: engineState.errorMessage
            if (!err.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Error: $err",
                    style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("offline_telemetry_error")
                )
            }
        }
    }
}

@Composable
fun OfflineTelemetryStrip(
    debugInfo: LocalInferenceDebugInfo,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    modifier: Modifier = Modifier
) {
    val speedLabel = if (debugInfo.decodeTokensPerSec > 0f) {
        "${"%.1f".format(debugInfo.decodeTokensPerSec)} tok/s"
    } else null
    val timeLabel = if (debugInfo.totalResponseTimeMs > 0L) {
        formatMs(debugInfo.totalResponseTimeMs)
    } else null
    val hasError = !debugInfo.lastError.isNullOrBlank()
    val hasWarn = !debugInfo.hardwareWarning.isNullOrBlank()

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(
                    when {
                        hasError -> MaterialTheme.colorScheme.error.copy(alpha = 0.12f)
                        hasWarn -> Color(0xFFF59E0B).copy(alpha = 0.12f)
                        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                    }
                )
                .clickable { onToggleExpanded() }
                .padding(horizontal = 10.dp, vertical = 6.dp)
                .testTag("offline_telemetry_strip_toggle"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Filled.Speed,
                    contentDescription = null,
                    tint = if (hasError) MaterialTheme.colorScheme.error else NeonCyan,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                val summary = listOfNotNull(
                    "Offline Telemetry",
                    if (debugInfo.modelInitTimeMs > 0L) "Init ${formatMs(debugInfo.modelInitTimeMs)}" else null,
                    speedLabel,
                    timeLabel,
                    if (debugInfo.generatedTokenCount > 0) "${debugInfo.generatedTokenCount} tok" else null,
                    if (hasError) "Error" else if (hasWarn) "Low RAM" else null
                ).joinToString(" • ")
                Text(
                    text = summary,
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = if (hasError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.Medium
                    )
                )
            }
            Icon(
                imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = if (expanded) "Collapse offline telemetry" else "Expand offline telemetry",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
        }

        AnimatedVisibility(visible = expanded) {
            Column {
                Spacer(modifier = Modifier.height(6.dp))
                OfflineDebugTelemetryCard(
                    debugInfo = debugInfo,
                    engineState = LocalEngineState()
                )
            }
        }
    }
}

@Composable
private fun TelemetryChip(
    label: String,
    value: String,
    accent: Color
) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(accent.copy(alpha = 0.10f))
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium.copy(
                color = accent,
                fontWeight = FontWeight.Bold
            )
        )
    }
}

private fun formatMs(ms: Long): String {
    if (ms <= 0L) return "—"
    return if (ms >= 1000L) {
        "${"%.2f".format(ms / 1000.0)}s"
    } else {
        "${ms}ms"
    }
}
