package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.data.LanguageOption
import com.example.ui.theme.ElectricBlue
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.LuminousViolet
import com.example.ui.theme.NeonCyan
import com.example.voice.LiveVoicePhase
import com.example.voice.VoiceUiState

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceConversationOverlay(
    voiceState: VoiceUiState,
    isGenerating: Boolean,
    streamingText: String,
    lastResponseText: String?,
    selectedLanguageCode: String,
    onStartLiveSession: () -> Unit,
    onPauseSession: () -> Unit,
    onResumeSession: () -> Unit,
    onInterruptAndListen: () -> Unit,
    onEndSession: () -> Unit
) {
    BackHandler { onEndSession() }

    val targetScale = when {
        voiceState.livePhase == LiveVoicePhase.LISTENING || voiceState.isListening ->
            (1.0f + (voiceState.rmsDb.coerceIn(0f, 12f) / 38f))
        voiceState.livePhase == LiveVoicePhase.SPEAKING || voiceState.speakingMessageId != null -> 1.12f
        voiceState.livePhase == LiveVoicePhase.THINKING || isGenerating -> 1.06f
        else -> 1.0f
    }
    val animatedScale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = tween(180),
        label = "voice_orb_scale"
    )

    val prefLang = LanguageOption.fromCode(selectedLanguageCode)
    val activeLangLabel = if (voiceState.activeLanguageCode != "auto" && voiceState.activeLanguageDisplay.isNotBlank()) {
        voiceState.activeLanguageDisplay
    } else {
        prefLang.displayName
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Color(0xFF090E1C),
                            Color(0xFF141D38),
                            Color(0xFF090E1C)
                        )
                    )
                )
                .windowInsetsPadding(WindowInsets.safeDrawing)
        ) {
            val isCompactHeight = maxHeight < 580.dp
            val orbOuterSize = if (isCompactHeight) 144.dp else 196.dp
            val orbInnerSize = if (isCompactHeight) 114.dp else 154.dp

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 720.dp)
                    .align(Alignment.Center)
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Header Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = Color.White.copy(alpha = 0.08f)
                        ) {
                            Text(
                                text = "Live Voice • $activeLangLabel",
                                style = MaterialTheme.typography.labelMedium.copy(color = NeonCyan),
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = if (voiceState.isOfflineSpeechActive) {
                                LuminousViolet.copy(alpha = 0.25f)
                            } else {
                                ElectricBlue.copy(alpha = 0.2f)
                            }
                        ) {
                            Text(
                                text = voiceState.speechEngineLabel,
                                style = MaterialTheme.typography.labelSmall.copy(color = Color.White),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
                            )
                        }
                    }

                    IconButton(
                        onClick = onEndSession,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("close_voice_mode_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "End and exit live voice mode",
                            tint = Color.White
                        )
                    }
                }

                Spacer(modifier = Modifier.height(if (isCompactHeight) 8.dp else 16.dp))

                // Interactive Animated Voice Orb (tapping while speaking/thinking interrupts!)
                Box(
                    modifier = Modifier
                        .size(orbOuterSize)
                        .scale(animatedScale)
                        .clip(CircleShape)
                        .clickable {
                            when (voiceState.livePhase) {
                                LiveVoicePhase.IDLE -> onStartLiveSession()
                                LiveVoicePhase.PAUSED, LiveVoicePhase.ERROR -> onResumeSession()
                                LiveVoicePhase.SPEAKING, LiveVoicePhase.THINKING -> onInterruptAndListen()
                                LiveVoicePhase.LISTENING -> Unit
                            }
                        }
                        .testTag("voice_orb_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(orbOuterSize)
                            .clip(CircleShape)
                            .background(
                                Brush.radialGradient(
                                    listOf(
                                        when (voiceState.livePhase) {
                                            LiveVoicePhase.LISTENING -> EmeraldSuccess.copy(alpha = 0.42f)
                                            LiveVoicePhase.SPEAKING -> NeonCyan.copy(alpha = 0.45f)
                                            LiveVoicePhase.PAUSED -> Color.Gray.copy(alpha = 0.25f)
                                            else -> ElectricBlue.copy(alpha = 0.42f)
                                        },
                                        LuminousViolet.copy(alpha = 0.2f),
                                        Color.Transparent
                                    )
                                )
                            )
                    )
                    AsyncImage(
                        model = R.drawable.img_myai_orb_1796030816756,
                        contentDescription = "MY AI Live Voice Orb",
                        modifier = Modifier
                            .size(orbInnerSize)
                            .clip(CircleShape)
                            .border(
                                2.dp,
                                Brush.linearGradient(listOf(NeonCyan, ElectricBlue, LuminousViolet)),
                                CircleShape
                            ),
                        contentScale = ContentScale.Crop
                    )
                    if (voiceState.livePhase == LiveVoicePhase.THINKING || isGenerating) {
                        CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 3.dp,
                            modifier = Modifier.size(orbInnerSize + 12.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(if (isCompactHeight) 8.dp else 14.dp))

                // Live Audio Waveform Visualizer
                val rmsNormalized = (voiceState.rmsDb / 12f).coerceIn(0.08f, 1f)
                val barMultipliers = listOf(0.45f, 0.72f, 1.0f, 0.85f, 0.55f, 0.92f, 0.65f, 0.4f)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.height(28.dp)
                ) {
                    barMultipliers.forEach { weightFactor ->
                        val activeHeight = when {
                            voiceState.livePhase == LiveVoicePhase.LISTENING || voiceState.isListening ->
                                (6f + 22f * rmsNormalized * weightFactor)
                            voiceState.livePhase == LiveVoicePhase.SPEAKING || voiceState.speakingMessageId != null ->
                                (8f + 16f * weightFactor)
                            else -> 6f
                        }
                        Box(
                            modifier = Modifier
                                .width(5.dp)
                                .height(activeHeight.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(
                                    Brush.verticalGradient(
                                        listOf(NeonCyan, ElectricBlue, LuminousViolet)
                                    )
                                )
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                val statusLabel = when {
                    !voiceState.isSpeechRecognitionAvailable ->
                        "Speech recognition unavailable on this device"
                    voiceState.wakeWordStandby && (voiceState.livePhase == LiveVoicePhase.LISTENING || voiceState.isListening) ->
                        "Wake-word standby — say \"Hey MY AI…\""
                    voiceState.livePhase == LiveVoicePhase.LISTENING || voiceState.isListening ->
                        "Listening… Speak naturally in any language"
                    voiceState.livePhase == LiveVoicePhase.THINKING || isGenerating ->
                        "MY AI is thinking… (tap orb to interrupt)"
                    voiceState.livePhase == LiveVoicePhase.SPEAKING || voiceState.speakingMessageId != null ->
                        "Speaking… (tap Interrupt to reply anytime)"
                    voiceState.livePhase == LiveVoicePhase.PAUSED ->
                        "Conversation Paused"
                    voiceState.livePhase == LiveVoicePhase.ERROR ->
                        "Voice connection paused"
                    else -> "Ready for Live Voice Conversation"
                }

                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.titleMedium.copy(
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold
                    ),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("voice_status_label")
                )

                Spacer(modifier = Modifier.height(12.dp))

                // Live Transcript & Response Box
                val displayTranscript = when {
                    voiceState.partialTranscript.isNotBlank() &&
                        (voiceState.livePhase == LiveVoicePhase.LISTENING || voiceState.isListening) ->
                        voiceState.partialTranscript
                    streamingText.isNotBlank() -> streamingText
                    !lastResponseText.isNullOrBlank() -> lastResponseText
                    else -> ""
                }

                if (displayTranscript.isNotBlank()) {
                    Surface(
                        color = Color.White.copy(alpha = 0.06f),
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .heightIn(min = 90.dp)
                            .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(18.dp))
                    ) {
                        Column(
                            modifier = Modifier
                                .verticalScroll(rememberScrollState())
                                .padding(16.dp)
                        ) {
                            MarkdownMessageView(
                                markdown = displayTranscript,
                                textColor = Color(0xFFE2E8F0)
                            )
                        }
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "MY AI automatically detects Urdu, English, Punjabi, Arabic, Hindi & more—and keeps listening seamlessly after replying.",
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = Color(0xFF94A3B8)
                            ),
                            textAlign = TextAlign.Center,
                            modifier = Modifier.widthIn(max = 420.dp)
                        )
                    }
                }

                if (voiceState.errorMessage != null) {
                    Surface(
                        color = Color(0xFF7F1D1D).copy(alpha = 0.45f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp)
                    ) {
                        Text(
                            text = voiceState.errorMessage,
                            style = MaterialTheme.typography.bodySmall.copy(color = Color(0xFFFCA5A5)),
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Real Functional Session Controls (Start / Pause / Resume / Interrupt / End)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    when (voiceState.livePhase) {
                        LiveVoicePhase.IDLE -> {
                            Button(
                                onClick = onStartLiveSession,
                                shape = RoundedCornerShape(28.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = ElectricBlue,
                                    contentColor = Color.White
                                ),
                                modifier = Modifier
                                    .height(52.dp)
                                    .testTag("voice_start_button")
                            ) {
                                Icon(Icons.Filled.Mic, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Start Live Chat")
                            }
                        }

                        LiveVoicePhase.PAUSED, LiveVoicePhase.ERROR -> {
                            Button(
                                onClick = onResumeSession,
                                shape = RoundedCornerShape(28.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = EmeraldSuccess,
                                    contentColor = Color.White
                                ),
                                modifier = Modifier
                                    .height(52.dp)
                                    .testTag("voice_resume_button")
                            ) {
                                Icon(Icons.Filled.PlayArrow, contentDescription = null)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Resume")
                            }

                            OutlinedButton(
                                onClick = onEndSession,
                                shape = RoundedCornerShape(28.dp),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFCA5A5)),
                                modifier = Modifier
                                    .height(52.dp)
                                    .testTag("voice_end_button")
                            ) {
                                Icon(Icons.Filled.CallEnd, contentDescription = null)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("End")
                            }
                        }

                        LiveVoicePhase.LISTENING, LiveVoicePhase.THINKING, LiveVoicePhase.SPEAKING -> {
                            OutlinedButton(
                                onClick = onPauseSession,
                                shape = RoundedCornerShape(28.dp),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                                modifier = Modifier
                                    .height(52.dp)
                                    .testTag("voice_pause_button")
                            ) {
                                Icon(Icons.Filled.Pause, contentDescription = null)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Pause")
                            }

                            if (voiceState.livePhase == LiveVoicePhase.SPEAKING ||
                                voiceState.livePhase == LiveVoicePhase.THINKING ||
                                isGenerating ||
                                voiceState.speakingMessageId != null
                            ) {
                                Button(
                                    onClick = onInterruptAndListen,
                                    shape = RoundedCornerShape(28.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = ElectricBlue,
                                        contentColor = Color.White
                                    ),
                                    modifier = Modifier
                                        .height(52.dp)
                                        .testTag("voice_interrupt_button")
                                ) {
                                    Icon(Icons.Filled.RecordVoiceOver, contentDescription = null)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Interrupt & Speak")
                                }
                            }

                            Button(
                                onClick = onEndSession,
                                shape = RoundedCornerShape(28.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFFEF4444),
                                    contentColor = Color.White
                                ),
                                modifier = Modifier
                                    .height(52.dp)
                                    .testTag("voice_end_button")
                            ) {
                                Icon(Icons.Filled.CallEnd, contentDescription = null)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("End")
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
            }
        }
    }
}
