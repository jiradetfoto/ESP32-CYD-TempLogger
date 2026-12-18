package com.templogger.cydmonitor.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Monitor
import androidx.compose.material.icons.rounded.PermMedia
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.ScreenLockPortrait
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.templogger.cydmonitor.model.ConnectionState
import com.templogger.cydmonitor.model.DisplayMode
import com.templogger.cydmonitor.model.MediaType
import com.templogger.cydmonitor.model.MoodMediaItem
import com.templogger.cydmonitor.model.TempMood
import com.templogger.cydmonitor.model.formatMinutesOfDay
import com.templogger.cydmonitor.model.formatOneDecimal
import com.templogger.cydmonitor.ui.components.HumidityCard
import com.templogger.cydmonitor.ui.components.MoodMediaPlayer
import com.templogger.cydmonitor.ui.components.TemperatureCard
import com.templogger.cydmonitor.ui.components.rememberMediaImageLoader
import com.templogger.cydmonitor.ui.theme.AccentAmber
import com.templogger.cydmonitor.ui.theme.AccentBlue
import com.templogger.cydmonitor.ui.theme.AccentDanger
import com.templogger.cydmonitor.ui.theme.AccentEmerald
import com.templogger.cydmonitor.ui.theme.AccentError
import com.templogger.cydmonitor.ui.theme.BgObsidian
import com.templogger.cydmonitor.ui.theme.CardBorder
import com.templogger.cydmonitor.ui.theme.CardGlass
import com.templogger.cydmonitor.ui.theme.CardGlassElevated
import com.templogger.cydmonitor.ui.theme.GlassCard
import com.templogger.cydmonitor.ui.theme.MoodAmbientBackground
import com.templogger.cydmonitor.ui.theme.TextMuted
import com.templogger.cydmonitor.ui.theme.TextPrimary
import com.templogger.cydmonitor.ui.theme.TextSubtle
import com.templogger.cydmonitor.ui.theme.moodAccentColor
import com.templogger.cydmonitor.viewmodel.MonitorUiState
import java.io.File
import kotlin.math.roundToInt

enum class PortraitTab(val label: String) {
    HOME("หน้าหลัก"),
    DISPLAY("ควบคุมจอ"),
    MEDIA("คลังสื่อ"),
}

@Composable
fun PortraitScaffold(
    uiState: MonitorUiState,
    selectedTab: PortraitTab,
    onSelectTab: (PortraitTab) -> Unit,
    onOpenSettings: () -> Unit,
    onToggleKeepScreenOn: () -> Unit,
    onTogglePower: () -> Unit,
    onSelectDisplayMode: (DisplayMode) -> Unit,
    onBrightnessChange: (Int) -> Unit,
    onScheduleChange: (Boolean, Int, Int) -> Unit,
    onResetMinMax: () -> Unit,
    onToggleMute: () -> Unit,
    onNextSlide: () -> Unit,
    onVideoEnded: () -> Unit,
    onImportMedia: (TempMood, List<android.net.Uri>) -> Unit,
    onDeleteMedia: (MoodMediaItem) -> Unit,
    onUpdateSlideshowSettings: (Int?, Boolean?, Boolean?) -> Unit,
    onClearFeedback: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uiState.actionFeedback) {
        val msg = uiState.actionFeedback
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            onClearFeedback()
        }
    }

    MoodAmbientBackground(mood = uiState.effectiveMood) {
        Scaffold(
            containerColor = Color.Transparent,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                PortraitTopBar(
                    uiState = uiState,
                    onToggleKeepScreenOn = onToggleKeepScreenOn,
                    onOpenSettings = onOpenSettings,
                )
            },
            bottomBar = {
                Surface(
                    color = BgObsidian.copy(alpha = 0.88f),
                    border = BorderStroke(1.dp, CardBorder.copy(alpha = 0.6f)),
                    modifier = Modifier.navigationBarsPadding(),
                ) {
                    NavigationBar(
                        containerColor = Color.Transparent,
                        tonalElevation = 0.dp,
                    ) {
                        PortraitTab.entries.forEach { tab ->
                            val icon = when (tab) {
                                PortraitTab.HOME -> Icons.Rounded.Home
                                PortraitTab.DISPLAY -> Icons.Rounded.Monitor
                                PortraitTab.MEDIA -> Icons.Rounded.PermMedia
                            }
                            NavigationBarItem(
                                selected = selectedTab == tab,
                                onClick = { onSelectTab(tab) },
                                icon = { Icon(imageVector = icon, contentDescription = tab.label) },
                                label = { Text(text = tab.label, fontSize = 12.sp, fontWeight = FontWeight.Medium) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = AccentBlue,
                                    selectedTextColor = AccentBlue,
                                    indicatorColor = AccentBlue.copy(alpha = 0.16f),
                                    unselectedIconColor = TextSubtle,
                                    unselectedTextColor = TextSubtle,
                                ),
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                when (selectedTab) {
                    PortraitTab.HOME -> HomeTabContent(
                        uiState = uiState,
                        onTogglePower = onTogglePower,
                        onSelectDisplayMode = onSelectDisplayMode,
                        onBrightnessChange = onBrightnessChange,
                        onResetMinMax = onResetMinMax,
                        onToggleMute = onToggleMute,
                        onNextSlide = onNextSlide,
                        onVideoEnded = onVideoEnded,
                        onOpenMediaLibrary = { onSelectTab(PortraitTab.MEDIA) },
                    )
                    PortraitTab.DISPLAY -> DisplayControlTabContent(
                        uiState = uiState,
                        onTogglePower = onTogglePower,
                        onSelectDisplayMode = onSelectDisplayMode,
                        onBrightnessChange = onBrightnessChange,
                        onScheduleChange = onScheduleChange,
                        onResetMinMax = onResetMinMax,
                    )
                    PortraitTab.MEDIA -> MediaLibraryTabContent(
                        uiState = uiState,
                        onImportMedia = onImportMedia,
                        onDeleteMedia = onDeleteMedia,
                        onUpdateSlideshowSettings = onUpdateSlideshowSettings,
                    )
                }
            }
        }
    }
}

@Composable
private fun PortraitTopBar(
    uiState: MonitorUiState,
    onToggleKeepScreenOn: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Column {
            Text(
                text = "CYD Temp Monitor",
                color = TextPrimary,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(2.dp))
            StatusConnectionPill(uiState = uiState)
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val keepOn = uiState.settings.keepScreenOn
            Surface(
                shape = CircleShape,
                color = if (keepOn) AccentAmber.copy(alpha = 0.2f) else CardGlass.copy(alpha = 0.85f),
                border = BorderStroke(
                    1.dp,
                    if (keepOn) AccentAmber.copy(alpha = 0.65f) else CardBorder.copy(alpha = 0.8f),
                ),
            ) {
                IconButton(
                    onClick = onToggleKeepScreenOn,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ScreenLockPortrait,
                        contentDescription = "เปิดจอมือถือค้างไว้",
                        tint = if (keepOn) AccentAmber else TextMuted,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            Surface(
                shape = CircleShape,
                color = CardGlass.copy(alpha = 0.85f),
                border = BorderStroke(1.dp, CardBorder.copy(alpha = 0.8f)),
            ) {
                IconButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = "ตั้งค่าการเชื่อมต่อ",
                        tint = TextMuted,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun StatusConnectionPill(uiState: MonitorUiState) {
    val (dotColor, label) = when (uiState.connectionState) {
        ConnectionState.ONLINE -> {
            val rssi = uiState.status?.rssi ?: 0
            val signal = if (rssi != 0) " · $rssi dBm" else ""
            AccentEmerald to "ออนไลน์ (${uiState.settings.espHost}$signal)"
        }
        ConnectionState.CONNECTING -> AccentAmber to "กำลังเชื่อมต่อ ${uiState.settings.espHost}..."
        ConnectionState.OFFLINE -> AccentDanger to "ออฟไลน์ · ไม่พบ ${uiState.settings.espHost}"
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            color = TextMuted,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun HomeTabContent(
    uiState: MonitorUiState,
    onTogglePower: () -> Unit,
    onSelectDisplayMode: (DisplayMode) -> Unit,
    onBrightnessChange: (Int) -> Unit,
    onResetMinMax: () -> Unit,
    onToggleMute: () -> Unit,
    onNextSlide: () -> Unit,
    onVideoEnded: () -> Unit,
    onOpenMediaLibrary: () -> Unit,
) {
    LazyColumn(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item {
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
                onOpenMediaLibrary = onOpenMediaLibrary,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(250.dp),
            )
        }

        item {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                TemperatureCard(
                    temp = uiState.effectiveTemp,
                    minT = uiState.effectiveMinT,
                    maxT = uiState.effectiveMaxT,
                    sensorError = uiState.sensorError,
                    hasValidReading = uiState.hasValidReading,
                    compact = false,
                    onResetMinMax = onResetMinMax,
                    modifier = Modifier
                        .weight(1f)
                        .height(148.dp),
                )
                HumidityCard(
                    hum = uiState.effectiveHum,
                    minH = uiState.effectiveMinH,
                    maxH = uiState.effectiveMaxH,
                    pcConnected = uiState.pcConnected,
                    sensorError = uiState.sensorError,
                    hasValidReading = uiState.hasValidReading,
                    compact = false,
                    modifier = Modifier
                        .weight(1f)
                        .height(148.dp),
                )
            }
        }

        item {
            QuickDisplayControlCard(
                mode = uiState.status?.mode ?: DisplayMode.ON,
                brightness = uiState.status?.brightness ?: 80,
                scheduleEnabled = uiState.status?.scheduleEnabled ?: false,
                onTogglePower = onTogglePower,
                onSelectMode = onSelectDisplayMode,
                onBrightnessChange = onBrightnessChange,
            )
        }
    }
}

@Composable
private fun QuickDisplayControlCard(
    mode: DisplayMode,
    brightness: Int,
    scheduleEnabled: Boolean,
    onTogglePower: () -> Unit,
    onSelectMode: (DisplayMode) -> Unit,
    onBrightnessChange: (Int) -> Unit,
) {
    val isScreenOn = mode == DisplayMode.ON
    var sliderValue by remember(brightness) { mutableFloatStateOf(brightness.toFloat()) }

    GlassCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(16.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Surface(
                        shape = CircleShape,
                        color = if (isScreenOn) AccentBlue.copy(alpha = 0.18f) else CardGlassElevated,
                        modifier = Modifier.size(38.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.PowerSettingsNew,
                                contentDescription = null,
                                tint = if (isScreenOn) AccentBlue else TextSubtle,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    Column {
                        Text(
                            text = "หน้าจอ ESP32",
                            color = TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "${mode.thaiLabel} · ความสว่าง ${sliderValue.roundToInt()}%" +
                                if (scheduleEnabled) " · ตั้งเวลาอัตโนมัติ" else "",
                            color = TextSubtle,
                            fontSize = 12.sp,
                        )
                    }
                }
                Switch(
                    checked = isScreenOn,
                    onCheckedChange = { onTogglePower() },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = BgObsidian,
                        checkedTrackColor = AccentBlue,
                        uncheckedThumbColor = TextSubtle,
                        uncheckedTrackColor = CardGlassElevated,
                    ),
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                DisplayMode.entries.forEach { option ->
                    val selected = option == mode
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (selected) AccentBlue.copy(alpha = 0.22f) else CardGlassElevated.copy(alpha = 0.7f),
                        border = BorderStroke(
                            1.dp,
                            if (selected) AccentBlue.copy(alpha = 0.7f) else CardBorder.copy(alpha = 0.6f),
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelectMode(option) },
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(vertical = 10.dp),
                        ) {
                            Text(
                                text = option.thaiLabel,
                                color = if (selected) AccentBlue else TextMuted,
                                fontSize = 13.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            )
                        }
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Brightness6,
                    contentDescription = "ความสว่าง",
                    tint = AccentAmber,
                    modifier = Modifier.size(20.dp),
                )
                Slider(
                    value = sliderValue,
                    onValueChange = { sliderValue = it },
                    onValueChangeFinished = { onBrightnessChange(sliderValue.roundToInt()) },
                    valueRange = 1f..100f,
                    colors = SliderDefaults.colors(
                        thumbColor = AccentBlue,
                        activeTrackColor = AccentBlue,
                        inactiveTrackColor = CardBorder,
                    ),
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${sliderValue.roundToInt()}%",
                    color = TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.width(40.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DisplayControlTabContent(
    uiState: MonitorUiState,
    onTogglePower: () -> Unit,
    onSelectDisplayMode: (DisplayMode) -> Unit,
    onBrightnessChange: (Int) -> Unit,
    onScheduleChange: (Boolean, Int, Int) -> Unit,
    onResetMinMax: () -> Unit,
) {
    val status = uiState.status
    val mode = status?.mode ?: DisplayMode.ON
    val brightness = status?.brightness ?: 80
    val scheduleEnabled = status?.scheduleEnabled ?: false
    val sleepMin = status?.sleepMin ?: 0
    val wakeMin = status?.wakeMin ?: 540

    var sliderValue by remember(brightness) { mutableFloatStateOf(brightness.toFloat()) }
    var pickingTimeForSleep by remember { mutableStateOf<Boolean?>(null) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        // Power + Modes
        item {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(16.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column {
                            Text(
                                text = "สถานะหน้าจอ ESP32",
                                color = TextPrimary,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "กำลังทำงานในโหมด: ${mode.thaiLabel}",
                                color = AccentBlue,
                                fontSize = 13.sp,
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (mode == DisplayMode.ON) AccentEmerald.copy(alpha = 0.2f) else AccentDanger.copy(alpha = 0.2f),
                            border = BorderStroke(
                                1.dp,
                                if (mode == DisplayMode.ON) AccentEmerald.copy(alpha = 0.6f) else AccentDanger.copy(alpha = 0.6f),
                            ),
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .clickable(onClick = onTogglePower),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PowerSettingsNew,
                                    contentDescription = null,
                                    tint = if (mode == DisplayMode.ON) AccentEmerald else AccentDanger,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = if (mode == DisplayMode.ON) "ปิดจอ" else "เปิดจอ",
                                    color = TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }

                    DisplayMode.entries.forEach { option ->
                        val selected = option == mode
                        val icon = when (option) {
                            DisplayMode.ON -> Icons.Rounded.Monitor
                            DisplayMode.BACKLIGHT_OFF -> Icons.Rounded.VisibilityOff
                            DisplayMode.SLEEP -> Icons.Rounded.Bedtime
                        }
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = if (selected) AccentBlue.copy(alpha = 0.16f) else CardGlassElevated.copy(alpha = 0.55f),
                            border = BorderStroke(
                                1.dp,
                                if (selected) AccentBlue.copy(alpha = 0.7f) else CardBorder.copy(alpha = 0.5f),
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .clickable { onSelectDisplayMode(option) },
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.padding(14.dp),
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = if (selected) AccentBlue else TextMuted,
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = option.thaiLabel,
                                        color = TextPrimary,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = option.description,
                                        color = TextSubtle,
                                        fontSize = 12.sp,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Brightness card + presets
        item {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(16.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "ความสว่างหน้าจอ ESP32",
                            color = TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "${sliderValue.roundToInt()}%",
                            color = AccentAmber,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Slider(
                        value = sliderValue,
                        onValueChange = { sliderValue = it },
                        onValueChangeFinished = { onBrightnessChange(sliderValue.roundToInt()) },
                        valueRange = 1f..100f,
                        colors = SliderDefaults.colors(
                            thumbColor = AccentAmber,
                            activeTrackColor = AccentAmber,
                            inactiveTrackColor = CardBorder,
                        ),
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        listOf(20, 50, 80, 100).forEach { preset ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (brightness == preset) AccentAmber.copy(alpha = 0.2f) else CardGlassElevated,
                                border = BorderStroke(
                                    1.dp,
                                    if (brightness == preset) AccentAmber.copy(alpha = 0.6f) else CardBorder.copy(alpha = 0.5f),
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        sliderValue = preset.toFloat()
                                        onBrightnessChange(preset)
                                    },
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(vertical = 8.dp),
                                ) {
                                    Text(
                                        text = "$preset%",
                                        color = if (brightness == preset) AccentAmber else TextMuted,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Schedule card
        item {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(16.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Schedule,
                                contentDescription = null,
                                tint = AccentEmerald,
                            )
                            Column {
                                Text(
                                    text = "ตั้งเวลาปิด-เปิดจออัตโนมัติ",
                                    color = TextPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = if (status?.clockValid == false) "รอกล่องซิงค์เวลา NTP" else "ซิงค์เวลาจาก NTP อัตโนมัติ",
                                    color = TextSubtle,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                        Switch(
                            checked = scheduleEnabled,
                            onCheckedChange = { checked ->
                                onScheduleChange(checked, sleepMin, wakeMin)
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = BgObsidian,
                                checkedTrackColor = AccentEmerald,
                            ),
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        TimeSlotCard(
                            label = "เวลาปิดจอ (Sleep)",
                            timeText = formatMinutesOfDay(sleepMin),
                            accent = AccentBlue,
                            onClick = { pickingTimeForSleep = true },
                            modifier = Modifier.weight(1f),
                        )
                        TimeSlotCard(
                            label = "เวลาเปิดจอ (Wake)",
                            timeText = formatMinutesOfDay(wakeMin),
                            accent = AccentEmerald,
                            onClick = { pickingTimeForSleep = false },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        // Device diagnostic & Reset Min/Max
        item {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(16.dp),
                ) {
                    Text(
                        text = "ข้อมูลบอร์ด ESP32 CYD",
                        color = TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    InfoRow("IP บอร์ด", status?.ip?.ifBlank { uiState.settings.espHost } ?: uiState.settings.espHost)
                    InfoRow("สัญญาณ Wi-Fi", if (status != null && status.rssi != 0) "${status.rssi} dBm" else "-")
                    InfoRow("SD Card", if (status?.sdReady == true) "พร้อมใช้งาน" else "ไม่พบ / ไม่พร้อม")
                    InfoRow("การเชื่อมต่อ PC", if (uiState.pcConnected) "เชื่อมต่ออยู่ (pc)" else "ไม่ได้เชื่อมต่อ")
                    InfoRow(
                        "เกณฑ์อุณหภูมิบอร์ด",
                        "เย็น < ${formatOneDecimal(status?.coldMax)}°C · ร้อน > ${formatOneDecimal(status?.hotMin)}°C",
                    )
                    Spacer(Modifier.height(4.dp))
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = AccentBlue.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, AccentBlue.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(onClick = onResetMinMax),
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(vertical = 11.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                tint = AccentBlue,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "รีเซ็ตค่า Min / Max บนหน้าจอ ESP32",
                                color = TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }

    val isSleepPick = pickingTimeForSleep
    if (isSleepPick != null) {
        val initialMinutes = if (isSleepPick) sleepMin else wakeMin
        val timePickerState = rememberTimePickerState(
            initialHour = initialMinutes / 60,
            initialMinute = initialMinutes % 60,
            is24Hour = true,
        )
        AlertDialog(
            onDismissRequest = { pickingTimeForSleep = null },
            containerColor = CardGlass,
            title = {
                Text(
                    text = if (isSleepPick) "เลือกเวลาปิดจอ (Sleep)" else "เลือกเวลาเปิดจอ (Wake)",
                    color = TextPrimary,
                )
            },
            text = { TimePicker(state = timePickerState) },
            confirmButton = {
                TextButton(
                    onClick = {
                        val totalMin = timePickerState.hour * 60 + timePickerState.minute
                        if (isSleepPick) {
                            onScheduleChange(scheduleEnabled, totalMin, wakeMin)
                        } else {
                            onScheduleChange(scheduleEnabled, sleepMin, totalMin)
                        }
                        pickingTimeForSleep = null
                    },
                ) {
                    Text("บันทึก", color = AccentBlue)
                }
            },
            dismissButton = {
                TextButton(onClick = { pickingTimeForSleep = null }) {
                    Text("ยกเลิก", color = TextMuted)
                }
            },
        )
    }
}

@Composable
private fun TimeSlotCard(
    label: String,
    timeText: String,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = CardGlassElevated.copy(alpha = 0.7f),
        border = BorderStroke(1.dp, CardBorder.copy(alpha = 0.7f)),
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(vertical = 12.dp, horizontal = 8.dp),
        ) {
            Text(text = label, color = TextSubtle, fontSize = 11.sp)
            Spacer(Modifier.height(4.dp))
            Text(
                text = timeText,
                color = accent,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(text = label, color = TextSubtle, fontSize = 13.sp)
        Text(text = value, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun MediaLibraryTabContent(
    uiState: MonitorUiState,
    onImportMedia: (TempMood, List<android.net.Uri>) -> Unit,
    onDeleteMedia: (MoodMediaItem) -> Unit,
    onUpdateSlideshowSettings: (Int?, Boolean?, Boolean?) -> Unit,
) {
    var selectedMood by remember { mutableStateOf(TempMood.COMFY) }
    val context = LocalContext.current
    val imageLoader = rememberMediaImageLoader(context)

    val pickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            onImportMedia(selectedMood, uris)
        }
    }

    val items = uiState.mediaByMood[selectedMood].orEmpty()
    val settings = uiState.settings
    var intervalSlider by remember(settings.slideIntervalSec) {
        mutableFloatStateOf(settings.slideIntervalSec.toFloat())
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(14.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Smartphone,
                        contentDescription = null,
                        tint = AccentBlue,
                    )
                    Column {
                        Text(
                            text = "คลังสื่อแสดงผลเฉพาะบนมือถือ",
                            color = TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "รองรับ Photo (JPG/PNG/WebP), GIF และ MP4 แยกอิสระจาก SD Card ของ ESP32",
                            color = TextSubtle,
                            fontSize = 12.sp,
                        )
                    }
                }
            }
        }

        // Mood bucket selector
        item {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                TempMood.selectableMoods.forEach { mood ->
                    val selected = mood == selectedMood
                    val accent = moodAccentColor(mood)
                    val count = uiState.mediaByMood[mood].orEmpty().size
                    val rangeDesc = when (mood) {
                        TempMood.COLD -> "< ${formatOneDecimal(uiState.effectiveColdMax)}°"
                        TempMood.HOT -> "> ${formatOneDecimal(uiState.effectiveHotMin)}°"
                        else -> "${formatOneDecimal(uiState.effectiveColdMax)}–${formatOneDecimal(uiState.effectiveHotMin)}°"
                    }
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (selected) accent.copy(alpha = 0.2f) else CardGlass.copy(alpha = 0.85f),
                        border = BorderStroke(
                            1.dp,
                            if (selected) accent.copy(alpha = 0.75f) else CardBorder.copy(alpha = 0.7f),
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(16.dp))
                            .clickable { selectedMood = mood },
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(vertical = 10.dp, horizontal = 6.dp),
                        ) {
                            Text(
                                text = "${mood.thaiLabel} ($count)",
                                color = if (selected) accent else TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = rangeDesc,
                                color = TextSubtle,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
            }
        }

        // Add media CTA button
        item {
            val accent = moodAccentColor(selectedMood)
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = accent.copy(alpha = 0.18f),
                border = BorderStroke(1.dp, accent.copy(alpha = 0.55f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .clickable {
                        pickerLauncher.launch(arrayOf("image/*", "video/mp4"))
                    },
            ) {
                Row(
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(vertical = 13.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AddPhotoAlternate,
                        contentDescription = null,
                        tint = accent,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "เพิ่มรูป / GIF / MP4 ลงโซน \"${selectedMood.thaiLabel}\"",
                        color = TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        // Media grid rows (2 items per row inside LazyColumn)
        if (items.isEmpty()) {
            item {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 28.dp, horizontal = 16.dp),
                    ) {
                        Text(
                            text = "ยังไม่มีสื่อในโซน \"${selectedMood.thaiLabel}\"",
                            color = TextMuted,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "กดปุ่มด้านบนเพื่อเลือกรูปภาพ, GIF หรือวิดีโอ MP4 จากมือถือ",
                            color = TextSubtle,
                            fontSize = 12.sp,
                        )
                    }
                }
            }
        } else {
            val rows = items.chunked(2)
            items(rows.size) { rowIndex ->
                val pair = rows[rowIndex]
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    pair.forEach { mediaItem ->
                        MediaThumbnailCard(
                            item = mediaItem,
                            imageLoader = imageLoader,
                            onDelete = { onDeleteMedia(mediaItem) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (pair.size == 1) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }

        // Slideshow & playback settings
        item {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(16.dp),
                ) {
                    Text(
                        text = "ตั้งค่าการเล่นสไลด์โชว์ & วิดีโอ",
                        color = TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("เวลาสลับภาพ / GIF", color = TextMuted, fontSize = 13.sp)
                        Text(
                            text = "${intervalSlider.roundToInt()} วินาที",
                            color = AccentBlue,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Slider(
                        value = intervalSlider,
                        onValueChange = { intervalSlider = it },
                        onValueChangeFinished = {
                            onUpdateSlideshowSettings(intervalSlider.roundToInt(), null, null)
                        },
                        valueRange = 3f..60f,
                        colors = SliderDefaults.colors(
                            thumbColor = AccentBlue,
                            activeTrackColor = AccentBlue,
                            inactiveTrackColor = CardBorder,
                        ),
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("สุ่มลำดับสไลด์โชว์ (Shuffle)", color = TextMuted, fontSize = 13.sp)
                        Switch(
                            checked = settings.slideShuffle,
                            onCheckedChange = { onUpdateSlideshowSettings(null, it, null) },
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("ปิดเสียงวิดีโอ MP4 เริ่มต้น", color = TextMuted, fontSize = 13.sp)
                        Switch(
                            checked = settings.videoMuted,
                            onCheckedChange = { onUpdateSlideshowSettings(null, null, it) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaThumbnailCard(
    item: MoodMediaItem,
    imageLoader: coil.ImageLoader,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    GlassCard(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.9f)
                    .background(BgObsidian),
            ) {
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(File(item.filePath))
                        .build(),
                    imageLoader = imageLoader,
                    contentDescription = item.displayName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                if (item.type == MediaType.MP4) {
                    Icon(
                        imageVector = Icons.Rounded.PlayCircle,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.9f),
                        modifier = Modifier
                            .size(36.dp)
                            .align(Alignment.Center),
                    )
                }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = BgObsidian.copy(alpha = 0.78f),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp),
                ) {
                    Text(
                        text = item.type.label,
                        color = AccentBlue,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = BgObsidian.copy(alpha = 0.78f),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .size(30.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onDelete),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "ลบสื่อ",
                            tint = AccentError,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
            Text(
                text = item.displayName,
                color = TextMuted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }
    }
}
