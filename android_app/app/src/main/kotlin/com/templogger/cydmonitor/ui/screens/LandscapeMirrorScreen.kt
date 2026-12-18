package com.templogger.cydmonitor.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.ScreenLockPortrait
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.templogger.cydmonitor.model.DisplayMode
import com.templogger.cydmonitor.ui.components.HumidityCard
import com.templogger.cydmonitor.ui.components.MoodMediaPlayer
import com.templogger.cydmonitor.ui.components.TemperatureCard
import com.templogger.cydmonitor.ui.theme.AccentAmber
import com.templogger.cydmonitor.ui.theme.AccentBlue
import com.templogger.cydmonitor.ui.theme.AccentEmerald
import com.templogger.cydmonitor.ui.theme.BgObsidian
import com.templogger.cydmonitor.ui.theme.CardBorder
import com.templogger.cydmonitor.ui.theme.CardGlass
import com.templogger.cydmonitor.ui.theme.GlassCard
import com.templogger.cydmonitor.ui.theme.MoodAmbientBackground
import com.templogger.cydmonitor.ui.theme.TextMuted
import com.templogger.cydmonitor.ui.theme.TextPrimary
import com.templogger.cydmonitor.viewmodel.MonitorUiState
import kotlin.math.roundToInt

/**
 * Landscape mode mirrors the iconic 3-Zone ESP32 CYD screen layout:
 * - Left (~56%): Mood Media Player (Photo / GIF / MP4)
 * - Top-Right (~44%): Temperature + Min/Max
 * - Bottom-Right (~44%): Humidity + Min/Max + pc status
 */
@Composable
fun LandscapeMirrorScreen(
    uiState: MonitorUiState,
    onTogglePower: () -> Unit,
    onBrightnessChange: (Int) -> Unit,
    onToggleKeepScreenOn: () -> Unit,
    onResetMinMax: () -> Unit,
    onToggleMute: () -> Unit,
    onNextSlide: () -> Unit,
    onVideoEnded: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenMediaLibraryInPortrait: () -> Unit,
) {
    var showQuickOverlay by remember { mutableStateOf(false) }
    val mode = uiState.status?.mode ?: DisplayMode.ON
    val brightness = uiState.status?.brightness ?: 80
    var sliderVal by remember(brightness) { mutableFloatStateOf(brightness.toFloat()) }

    MoodAmbientBackground(mood = uiState.effectiveMood) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(12.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                // Zone 1 (Left ~56%): Media Player
                MoodMediaPlayer(
                    mood = uiState.effectiveMood,
                    coldMax = uiState.effectiveColdMax,
                    hotMin = uiState.effectiveHotMin,
                    activeItem = uiState.activeMediaItem,
                    activeIndex = uiState.activeSlideIndex,
                    playlistSize = uiState.activePlaylist.size,
                    isMuted = uiState.isMuted,
                    onToggleMute = onToggleMute,
                    onNextSlide = onNextSlide,
                    onVideoEnded = onVideoEnded,
                    onOpenMediaLibrary = onOpenMediaLibraryInPortrait,
                    modifier = Modifier
                        .weight(0.56f)
                        .fillMaxHeight(),
                )

                // Zones 2 & 3 (Right ~44%): Temp on top, Humidity on bottom
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .weight(0.44f)
                        .fillMaxHeight(),
                ) {
                    TemperatureCard(
                        temp = uiState.effectiveTemp,
                        minT = uiState.effectiveMinT,
                        maxT = uiState.effectiveMaxT,
                        sensorError = uiState.sensorError,
                        hasValidReading = uiState.hasValidReading,
                        compact = true,
                        onResetMinMax = onResetMinMax,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    )
                    HumidityCard(
                        hum = uiState.effectiveHum,
                        minH = uiState.effectiveMinH,
                        maxH = uiState.effectiveMaxH,
                        pcConnected = uiState.pcConnected,
                        sensorError = uiState.sensorError,
                        hasValidReading = uiState.hasValidReading,
                        compact = true,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    )
                }
            }

            // Unobtrusive floating pill trigger in bottom-left of Zone 1 or top-right overlay
            Surface(
                shape = CircleShape,
                color = BgObsidian.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, CardBorder),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(12.dp)
                    .size(38.dp)
                    .clip(CircleShape)
                    .clickable { showQuickOverlay = !showQuickOverlay },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (showQuickOverlay) Icons.Rounded.Close else Icons.Rounded.Tune,
                        contentDescription = "เมนูลัดควบคุมจอ",
                        tint = TextPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            AnimatedVisibility(
                visible = showQuickOverlay,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 58.dp, bottom = 12.dp),
            ) {
                GlassCard(
                    shape = RoundedCornerShape(18.dp),
                    containerColor = CardGlass.copy(alpha = 0.94f),
                    borderColor = AccentBlue.copy(alpha = 0.45f),
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .width(320.dp)
                            .padding(12.dp),
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            QuickActionChip(
                                icon = Icons.Rounded.PowerSettingsNew,
                                label = if (mode == DisplayMode.ON) "ปิดจอ" else "เปิดจอ",
                                active = mode == DisplayMode.ON,
                                activeColor = AccentEmerald,
                                onClick = onTogglePower,
                                modifier = Modifier.weight(1f),
                            )
                            QuickActionChip(
                                icon = Icons.Rounded.ScreenLockPortrait,
                                label = "เปิดจอค้าง",
                                active = uiState.settings.keepScreenOn,
                                activeColor = AccentAmber,
                                onClick = onToggleKeepScreenOn,
                                modifier = Modifier.weight(1f),
                            )
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = BgObsidian.copy(alpha = 0.7f),
                                border = BorderStroke(1.dp, CardBorder),
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        showQuickOverlay = false
                                        onOpenSettings()
                                    },
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Rounded.Settings,
                                        contentDescription = "ตั้งค่า",
                                        tint = TextMuted,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Brightness6,
                                contentDescription = null,
                                tint = AccentAmber,
                                modifier = Modifier.size(18.dp),
                            )
                            Slider(
                                value = sliderVal,
                                onValueChange = { sliderVal = it },
                                onValueChangeFinished = { onBrightnessChange(sliderVal.roundToInt()) },
                                valueRange = 1f..100f,
                                colors = SliderDefaults.colors(
                                    thumbColor = AccentBlue,
                                    activeTrackColor = AccentBlue,
                                    inactiveTrackColor = CardBorder,
                                ),
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "${sliderVal.roundToInt()}%",
                                color = TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickActionChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean,
    activeColor: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (active) activeColor.copy(alpha = 0.2f) else BgObsidian.copy(alpha = 0.7f),
        border = BorderStroke(1.dp, if (active) activeColor.copy(alpha = 0.65f) else CardBorder),
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 8.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (active) activeColor else TextMuted,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = label,
                color = TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}
