package com.templogger.cydmonitor.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.templogger.cydmonitor.data.Esp32ApiClient
import com.templogger.cydmonitor.data.HttpStatusException
import com.templogger.cydmonitor.data.LanDiscovery
import com.templogger.cydmonitor.data.SettingsAndMediaStore
import com.templogger.cydmonitor.model.AppSettings
import com.templogger.cydmonitor.model.ConnectionState
import com.templogger.cydmonitor.model.DiscoveredDevice
import com.templogger.cydmonitor.model.DisplayMode
import com.templogger.cydmonitor.model.Esp32Status
import com.templogger.cydmonitor.model.MediaType
import com.templogger.cydmonitor.model.MoodMediaItem
import com.templogger.cydmonitor.model.TempMood
import com.templogger.cydmonitor.model.computeMoodWithHysteresis
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.random.Random

data class MonitorUiState(
    val settings: AppSettings = AppSettings(),
    val status: Esp32Status? = null,
    val connectionState: ConnectionState = ConnectionState.CONNECTING,
    val lastUpdatedMs: Long? = null,
    val errorMessage: String? = null,
    val effectiveTemp: Float? = null,
    val effectiveHum: Float? = null,
    val effectiveMinT: Float? = null,
    val effectiveMaxT: Float? = null,
    val effectiveMinH: Float? = null,
    val effectiveMaxH: Float? = null,
    val effectiveMood: TempMood = TempMood.COMFY,
    val effectiveColdMax: Float = 30.0f,
    val effectiveHotMin: Float = 33.0f,
    val pcConnected: Boolean = false,
    val sensorError: Boolean = false,
    val hasValidReading: Boolean = false,
    val mediaByMood: Map<TempMood, List<MoodMediaItem>> = mapOf(
        TempMood.COLD to emptyList(),
        TempMood.COMFY to emptyList(),
        TempMood.HOT to emptyList(),
    ),
    val activeSlideIndex: Int = 0,
    val isMuted: Boolean = true,
    val isScanning: Boolean = false,
    val scanProgress: Float = 0f,
    val discoveredDevices: List<DiscoveredDevice> = emptyList(),
    val actionFeedback: String? = null,
) {
    val activePlaylist: List<MoodMediaItem>
        get() = mediaByMood[effectiveMood].orEmpty()

    val activeMediaItem: MoodMediaItem?
        get() = activePlaylist.getOrNull(activeSlideIndex.coerceIn(0, (activePlaylist.size - 1).coerceAtLeast(0)))
}

class MonitorViewModel(application: Application) : AndroidViewModel(application) {
    private val store = SettingsAndMediaStore(application.applicationContext)
    private val api = Esp32ApiClient()
    private val discovery = LanDiscovery()

    private val _uiState = MutableStateFlow(MonitorUiState())
    val uiState: StateFlow<MonitorUiState> = _uiState.asStateFlow()

    private var pollingJob: Job? = null
    private var slideshowJob: Job? = null
    private var foregroundActive = false
    private var lastOffMode: DisplayMode = DisplayMode.SLEEP

    // Fallback session min/max if connected to older ESP32 firmware without min_t/max_t fields
    private var fallbackMinT: Float? = null
    private var fallbackMaxT: Float? = null
    private var fallbackMinH: Float? = null
    private var fallbackMaxH: Float? = null

    init {
        viewModelScope.launch {
            store.settingsFlow.collectLatest { settings ->
                val hostChanged = settings.espHost != _uiState.value.settings.espHost
                _uiState.update { state ->
                    val coldMax = if (settings.useLocalThresholds) settings.localColdMax else (state.status?.coldMax ?: settings.localColdMax)
                    val hotMin = if (settings.useLocalThresholds) settings.localHotMin else (state.status?.hotMin ?: settings.localHotMin)
                    val mood = resolveEffectiveMood(
                        temp = state.effectiveTemp,
                        status = state.status,
                        settings = settings,
                        currentMood = state.effectiveMood,
                        coldMax = coldMax,
                        hotMin = hotMin,
                    )
                    state.copy(
                        settings = settings,
                        isMuted = settings.videoMuted,
                        effectiveColdMax = coldMax,
                        effectiveHotMin = hotMin,
                        effectiveMood = mood,
                    )
                }
                if (hostChanged) {
                    refreshNow()
                }
                restartSlideshowTimer()
            }
        }

        viewModelScope.launch {
            store.mediaByMoodFlow.collectLatest { mediaMap ->
                _uiState.update { state ->
                    val listSize = mediaMap[state.effectiveMood].orEmpty().size
                    val safeIdx = if (listSize == 0) 0 else state.activeSlideIndex.coerceIn(0, listSize - 1)
                    state.copy(
                        mediaByMood = mediaMap,
                        activeSlideIndex = safeIdx,
                    )
                }
                restartSlideshowTimer()
            }
        }
    }

    fun setForegroundActive(active: Boolean) {
        if (foregroundActive == active) return
        foregroundActive = active
        if (active) {
            startPolling()
            restartSlideshowTimer()
        } else {
            pollingJob?.cancel()
            pollingJob = null
            slideshowJob?.cancel()
            slideshowJob = null
        }
    }

    private fun startPolling() {
        pollingJob?.cancel()
        pollingJob = viewModelScope.launch {
            while (isActive && foregroundActive) {
                fetchStatusOnce()
                delay(2500L)
            }
        }
    }

    fun refreshNow() {
        viewModelScope.launch {
            fetchStatusOnce()
        }
    }

    private suspend fun fetchStatusOnce() {
        val host = _uiState.value.settings.espHost
        val result = api.fetchStatus(host)
        result.onSuccess { status ->
            applyStatusUpdate(status)
        }.onFailure { err ->
            _uiState.update { state ->
                state.copy(
                    connectionState = ConnectionState.OFFLINE,
                    errorMessage = err.message ?: "ไม่สามารถเชื่อมต่อ ESP32 ($host) ได้",
                )
            }
        }
    }

    private fun applyStatusUpdate(status: Esp32Status) {
        if (status.mode != DisplayMode.ON) {
            lastOffMode = status.mode
        }

        val t = status.temp
        val h = status.hum
        if (!status.hasFirmwareMinMax && !status.sensorError && t != null && h != null) {
            fallbackMinT = fallbackMinT?.let { minOf(it, t) } ?: t
            fallbackMaxT = fallbackMaxT?.let { maxOf(it, t) } ?: t
            fallbackMinH = fallbackMinH?.let { minOf(it, h) } ?: h
            fallbackMaxH = fallbackMaxH?.let { maxOf(it, h) } ?: h
        }

        val prevMood = _uiState.value.effectiveMood
        val settings = _uiState.value.settings
        val coldMax = if (settings.useLocalThresholds) settings.localColdMax else status.coldMax
        val hotMin = if (settings.useLocalThresholds) settings.localHotMin else status.hotMin
        val nextMood = resolveEffectiveMood(
            temp = t,
            status = status,
            settings = settings,
            currentMood = prevMood,
            coldMax = coldMax,
            hotMin = hotMin,
        )

        val moodChanged = nextMood != prevMood
        _uiState.update { state ->
            val playlist = state.mediaByMood[nextMood].orEmpty()
            val nextIdx = if (moodChanged) {
                if (settings.slideShuffle && playlist.size > 1) Random.nextInt(playlist.size) else 0
            } else {
                if (playlist.isEmpty()) 0 else state.activeSlideIndex.coerceIn(0, playlist.size - 1)
            }
            state.copy(
                status = status,
                connectionState = ConnectionState.ONLINE,
                lastUpdatedMs = System.currentTimeMillis(),
                errorMessage = null,
                effectiveTemp = t,
                effectiveHum = h,
                effectiveMinT = if (status.hasFirmwareMinMax) status.minT else fallbackMinT,
                effectiveMaxT = if (status.hasFirmwareMinMax) status.maxT else fallbackMaxT,
                effectiveMinH = if (status.hasFirmwareMinMax) status.minH else fallbackMinH,
                effectiveMaxH = if (status.hasFirmwareMinMax) status.maxH else fallbackMaxH,
                effectiveMood = nextMood,
                effectiveColdMax = coldMax,
                effectiveHotMin = hotMin,
                pcConnected = status.pcConnected ?: false,
                sensorError = status.sensorError,
                hasValidReading = status.hasValidReading,
                activeSlideIndex = nextIdx,
            )
        }
        if (moodChanged) {
            restartSlideshowTimer()
        }
    }

    private fun resolveEffectiveMood(
        temp: Float?,
        status: Esp32Status?,
        settings: AppSettings,
        currentMood: TempMood,
        coldMax: Float,
        hotMin: Float,
    ): TempMood {
        if (!settings.useLocalThresholds && status != null && status.activeMood != TempMood.NONE) {
            return status.activeMood
        }
        return computeMoodWithHysteresis(
            temp = temp,
            currentMood = currentMood,
            coldMax = coldMax,
            hotMin = hotMin,
        )
    }

    fun togglePower() {
        val currentMode = _uiState.value.status?.mode ?: DisplayMode.ON
        val targetMode = if (currentMode == DisplayMode.ON) lastOffMode else DisplayMode.ON
        setDisplayMode(targetMode)
    }

    fun setDisplayMode(mode: DisplayMode) {
        if (mode != DisplayMode.ON) {
            lastOffMode = mode
        }
        val prevStatus = _uiState.value.status
        if (prevStatus != null) {
            _uiState.update { it.copy(status = prevStatus.copy(mode = mode)) }
        }
        viewModelScope.launch {
            val host = _uiState.value.settings.espHost
            api.updateConfig(host = host, mode = mode)
                .onSuccess { applyStatusUpdate(it) }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            status = prevStatus,
                            actionFeedback = "สั่งงานจอไม่สำเร็จ: ${err.message}",
                        )
                    }
                }
        }
    }

    fun setBrightness(brightness: Int) {
        val clamped = brightness.coerceIn(1, 100)
        val prevStatus = _uiState.value.status
        if (prevStatus != null) {
            _uiState.update { it.copy(status = prevStatus.copy(brightness = clamped, mode = DisplayMode.ON)) }
        }
        viewModelScope.launch {
            val host = _uiState.value.settings.espHost
            api.updateConfig(host = host, brightness = clamped, mode = DisplayMode.ON)
                .onSuccess { applyStatusUpdate(it) }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            status = prevStatus,
                            actionFeedback = "ปรับความสว่างไม่สำเร็จ: ${err.message}",
                        )
                    }
                }
        }
    }

    fun updateSchedule(enabled: Boolean, sleepMin: Int, wakeMin: Int) {
        val prevStatus = _uiState.value.status
        if (prevStatus != null) {
            _uiState.update {
                it.copy(
                    status = prevStatus.copy(
                        scheduleEnabled = enabled,
                        sleepMin = sleepMin.coerceIn(0, 1439),
                        wakeMin = wakeMin.coerceIn(0, 1439),
                    )
                )
            }
        }
        viewModelScope.launch {
            val host = _uiState.value.settings.espHost
            api.updateConfig(
                host = host,
                scheduleEnabled = enabled,
                sleepMin = sleepMin,
                wakeMin = wakeMin,
            ).onSuccess {
                applyStatusUpdate(it)
                _uiState.update { s -> s.copy(actionFeedback = "บันทึกตารางเวลาเปิด-ปิดจอแล้ว") }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        status = prevStatus,
                        actionFeedback = "ตั้งเวลาเปิด-ปิดจอไม่สำเร็จ: ${err.message}",
                    )
                }
            }
        }
    }

    fun resetMinMax() {
        viewModelScope.launch {
            val host = _uiState.value.settings.espHost
            api.resetMinMax(host)
                .onSuccess {
                    applyStatusUpdate(it)
                    _uiState.update { s -> s.copy(actionFeedback = "รีเซ็ตค่า Min/Max บน ESP32 แล้ว") }
                }
                .onFailure { err ->
                    if (err is HttpStatusException && err.code == 404) {
                        val t = _uiState.value.effectiveTemp
                        val h = _uiState.value.effectiveHum
                        fallbackMinT = t
                        fallbackMaxT = t
                        fallbackMinH = h
                        fallbackMaxH = h
                        _uiState.update {
                            it.copy(
                                effectiveMinT = t,
                                effectiveMaxT = t,
                                effectiveMinH = h,
                                effectiveMaxH = h,
                                actionFeedback = "รีเซ็ตค่า Min/Max บนมือถือแล้ว (เฟิร์มแวร์ ESP32 เดิมยังไม่รองรับรีเซ็ตฝั่งบอร์ด)",
                            )
                        }
                    } else {
                        _uiState.update { it.copy(actionFeedback = "รีเซ็ตค่า Min/Max ไม่สำเร็จ: ${err.message}") }
                    }
                }
        }
    }

    fun setEspHost(newHost: String) {
        val clean = newHost.trim().ifBlank { AppSettings.DEFAULT_ESP_HOST }
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    connectionState = ConnectionState.CONNECTING,
                    errorMessage = null,
                )
            }
            store.updateSettings { it.copy(espHost = clean) }
            fetchStatusOnce()
        }
    }

    fun toggleKeepScreenOn() {
        val next = !_uiState.value.settings.keepScreenOn
        viewModelScope.launch {
            store.updateSettings { it.copy(keepScreenOn = next) }
            _uiState.update {
                it.copy(
                    actionFeedback = if (next) "เปิดหน้าจอมือถือค้างไว้ตลอดเวลา" else "ปิดโหมดเปิดหน้าจอมือถือค้างไว้"
                )
            }
        }
    }

    fun setKeepScreenOn(enabled: Boolean) {
        viewModelScope.launch {
            store.updateSettings { it.copy(keepScreenOn = enabled) }
        }
    }

    fun updateSlideshowSettings(intervalSec: Int? = null, shuffle: Boolean? = null, defaultMuted: Boolean? = null) {
        viewModelScope.launch {
            store.updateSettings { current ->
                current.copy(
                    slideIntervalSec = intervalSec?.coerceIn(3, 120) ?: current.slideIntervalSec,
                    slideShuffle = shuffle ?: current.slideShuffle,
                    videoMuted = defaultMuted ?: current.videoMuted,
                )
            }
        }
    }

    fun updateLocalThresholdSettings(useLocal: Boolean, coldMax: Float, hotMin: Float) {
        viewModelScope.launch {
            store.updateSettings { current ->
                val c = coldMax.coerceIn(-20f, 75f)
                val h = hotMin.coerceIn(c + 0.5f, 80f)
                current.copy(
                    useLocalThresholds = useLocal,
                    localColdMax = c,
                    localHotMin = h,
                )
            }
        }
    }

    fun toggleMute() {
        _uiState.update { it.copy(isMuted = !it.isMuted) }
    }

    fun nextSlide() {
        advanceSlide()
        restartSlideshowTimer()
    }

    fun onVideoEnded() {
        val playlistSize = _uiState.value.activePlaylist.size
        if (playlistSize > 1) {
            advanceSlide()
            restartSlideshowTimer()
        }
    }

    private fun advanceSlide() {
        _uiState.update { state ->
            val playlist = state.activePlaylist
            if (playlist.size <= 1) return@update state
            val nextIdx = if (state.settings.slideShuffle) {
                var candidate = Random.nextInt(playlist.size)
                if (candidate == state.activeSlideIndex) {
                    candidate = (state.activeSlideIndex + 1) % playlist.size
                }
                candidate
            } else {
                (state.activeSlideIndex + 1) % playlist.size
            }
            state.copy(activeSlideIndex = nextIdx)
        }
    }

    private fun restartSlideshowTimer() {
        slideshowJob?.cancel()
        if (!foregroundActive) return
        val state = _uiState.value
        val activeItem = state.activeMediaItem
        if (state.activePlaylist.size <= 1 || activeItem?.type == MediaType.MP4) {
            return
        }
        val intervalMs = state.settings.slideIntervalSec.coerceIn(3, 120) * 1000L
        slideshowJob = viewModelScope.launch {
            delay(intervalMs)
            if (isActive && foregroundActive) {
                advanceSlide()
                restartSlideshowTimer()
            }
        }
    }

    fun importMedia(mood: TempMood, uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val imported = store.importMediaUris(mood, uris)
            val msg = if (imported.isNotEmpty()) {
                "เพิ่มสื่อ ${imported.size} ไฟล์ลงหมวด ${mood.thaiLabel} แล้ว"
            } else {
                "ไม่สามารถนำเข้าไฟล์ที่เลือกได้ (รองรับ JPG, PNG, WebP, GIF, MP4)"
            }
            _uiState.update { it.copy(actionFeedback = msg) }
        }
    }

    fun deleteMedia(item: MoodMediaItem) {
        viewModelScope.launch {
            store.deleteMediaItem(item)
            _uiState.update { it.copy(actionFeedback = "ลบไฟล์ ${item.displayName} แล้ว") }
        }
    }

    fun startLanScan() {
        if (_uiState.value.isScanning) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isScanning = true,
                    scanProgress = 0f,
                    discoveredDevices = emptyList(),
                )
            }
            val devices = discovery.discover(
                preferredIp = _uiState.value.settings.espHost,
                onProgress = { scanned, total ->
                    _uiState.update {
                        it.copy(scanProgress = (scanned.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                    }
                },
            )
            _uiState.update {
                it.copy(
                    isScanning = false,
                    scanProgress = 1f,
                    discoveredDevices = devices,
                    actionFeedback = if (devices.isEmpty()) {
                        "ไม่พบ ESP32 ในเครือข่าย Wi-Fi เดียวกัน"
                    } else {
                        "พบ ESP32 จำนวน ${devices.size} อุปกรณ์"
                    },
                )
            }
        }
    }

    fun clearFeedback() {
        _uiState.update { it.copy(actionFeedback = null) }
    }
}
