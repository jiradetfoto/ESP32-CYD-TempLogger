package com.templogger.cydmonitor

import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.templogger.cydmonitor.ui.screens.LandscapeMirrorScreen
import com.templogger.cydmonitor.ui.screens.PortraitScaffold
import com.templogger.cydmonitor.ui.screens.PortraitTab
import com.templogger.cydmonitor.ui.screens.SettingsSheet
import com.templogger.cydmonitor.ui.theme.CYDTempMonitorTheme
import com.templogger.cydmonitor.viewmodel.MonitorViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )

        setContent {
            val viewModel: MonitorViewModel = viewModel()
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            val lifecycleOwner = LocalLifecycleOwner.current
            val configuration = LocalConfiguration.current

            var selectedTab by rememberSaveable { mutableStateOf(PortraitTab.HOME) }
            var showSettings by remember { mutableStateOf(false) }

            // Manage Keep Screen On window flag dynamically
            LaunchedEffect(uiState.settings.keepScreenOn) {
                if (uiState.settings.keepScreenOn) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            // Pause ESP32 polling when app goes to background
            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_START -> viewModel.setForegroundActive(true)
                        Lifecycle.Event.ON_STOP -> viewModel.setForegroundActive(false)
                        else -> Unit
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose {
                    lifecycleOwner.lifecycle.removeObserver(observer)
                    viewModel.setForegroundActive(false)
                }
            }

            CYDTempMonitorTheme {
                val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                if (isLandscape) {
                    LandscapeMirrorScreen(
                        uiState = uiState,
                        onTogglePower = viewModel::togglePower,
                        onBrightnessChange = viewModel::setBrightness,
                        onToggleKeepScreenOn = viewModel::toggleKeepScreenOn,
                        onResetMinMax = viewModel::resetMinMax,
                        onToggleMute = viewModel::toggleMute,
                        onNextSlide = viewModel::nextSlide,
                        onVideoEnded = viewModel::onVideoEnded,
                        onOpenSettings = { showSettings = true },
                        onOpenMediaLibraryInPortrait = {
                            selectedTab = PortraitTab.MEDIA
                            showSettings = false
                        },
                    )
                } else {
                    PortraitScaffold(
                        uiState = uiState,
                        selectedTab = selectedTab,
                        onSelectTab = { selectedTab = it },
                        onOpenSettings = { showSettings = true },
                        onToggleKeepScreenOn = viewModel::toggleKeepScreenOn,
                        onTogglePower = viewModel::togglePower,
                        onSelectDisplayMode = viewModel::setDisplayMode,
                        onBrightnessChange = viewModel::setBrightness,
                        onScheduleChange = viewModel::updateSchedule,
                        onResetMinMax = viewModel::resetMinMax,
                        onToggleMute = viewModel::toggleMute,
                        onNextSlide = viewModel::nextSlide,
                        onVideoEnded = viewModel::onVideoEnded,
                        onImportMedia = viewModel::importMedia,
                        onDeleteMedia = viewModel::deleteMedia,
                        onUpdateSlideshowSettings = viewModel::updateSlideshowSettings,
                        onClearFeedback = viewModel::clearFeedback,
                    )
                }

                if (showSettings) {
                    SettingsSheet(
                        uiState = uiState,
                        onDismiss = { showSettings = false },
                        onSaveHost = { host -> viewModel.setEspHost(host) },
                        onStartScan = viewModel::startLanScan,
                        onSetKeepScreenOn = viewModel::setKeepScreenOn,
                        onUpdateLocalThresholds = viewModel::updateLocalThresholdSettings,
                    )
                }
            }
        }
    }
}
