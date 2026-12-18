package com.templogger.cydmonitor.model

import org.json.JSONObject
import java.util.Locale

enum class DisplayMode(
    val apiValue: String,
    val thaiLabel: String,
    val description: String,
) {
    ON("on", "เปิดจอ", "แสดงผลเต็มรูปแบบพร้อมไฟหน้าจอ"),
    BACKLIGHT_OFF("backlight_off", "ปิดไฟจอ", "ปิดเฉพาะไฟ Backlight จอพร้อมเปิดทันที"),
    SLEEP("sleep", "พักจอ", "ปิดจอเข้าสู่โหมด Sleep ประหยัดพลังงานสูงสุด");

    companion object {
        fun fromApi(raw: String?): DisplayMode = when (raw?.lowercase(Locale.US)) {
            "backlight_off" -> BACKLIGHT_OFF
            "sleep" -> SLEEP
            else -> ON
        }
    }
}

enum class TempMood(
    val apiValue: String,
    val thaiLabel: String,
    val englishLabel: String,
) {
    COLD("cold", "เย็น", "COLD"),
    COMFY("comfy", "สบาย", "COMFY"),
    HOT("hot", "ร้อน", "HOT"),
    NONE("none", "ปกติ", "SYNC");

    companion object {
        fun fromApi(raw: String?): TempMood = when (raw?.lowercase(Locale.US)) {
            "cold" -> COLD
            "comfy" -> COMFY
            "hot" -> HOT
            else -> NONE
        }

        val selectableMoods: List<TempMood> = listOf(COLD, COMFY, HOT)
    }
}

enum class MediaType(val label: String) {
    PHOTO("IMG"),
    GIF("GIF"),
    MP4("MP4"),
}

data class MoodMediaItem(
    val id: String,
    val mood: TempMood,
    val filePath: String,
    val displayName: String,
    val type: MediaType,
    val addedAtMs: Long,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("mood", mood.apiValue)
        put("filePath", filePath)
        put("displayName", displayName)
        put("type", type.name)
        put("addedAtMs", addedAtMs)
    }

    companion object {
        fun fromJson(obj: JSONObject): MoodMediaItem? {
            val id = obj.optString("id", "")
            val path = obj.optString("filePath", "")
            if (id.isBlank() || path.isBlank()) return null
            val mood = TempMood.fromApi(obj.optString("mood", "comfy"))
                .let { if (it == TempMood.NONE) TempMood.COMFY else it }
            val type = runCatching {
                MediaType.valueOf(obj.optString("type", MediaType.PHOTO.name))
            }.getOrDefault(MediaType.PHOTO)
            return MoodMediaItem(
                id = id,
                mood = mood,
                filePath = path,
                displayName = obj.optString("displayName", "media"),
                type = type,
                addedAtMs = obj.optLong("addedAtMs", 0L),
            )
        }
    }
}

data class Esp32Status(
    val ip: String,
    val rssi: Int,
    val sdReady: Boolean,
    val mode: DisplayMode,
    val brightness: Int,
    val coldMax: Float,
    val hotMin: Float,
    val activeMood: TempMood,
    val temp: Float?,
    val hum: Float?,
    val minT: Float?,
    val maxT: Float?,
    val minH: Float?,
    val maxH: Float?,
    val pcConnected: Boolean?,
    val sensorError: Boolean,
    val hasValidReading: Boolean,
    val clockValid: Boolean,
    val pendingOffline: Int,
    val scheduleEnabled: Boolean,
    val sleepMin: Int,
    val wakeMin: Int,
    val hasFirmwareMinMax: Boolean,
) {
    companion object {
        fun fromJson(json: JSONObject): Esp32Status {
            val temp = json.optNullableFloat("temp")
            val hum = json.optNullableFloat("hum")
            val minT = json.optNullableFloat("min_t")
            val maxT = json.optNullableFloat("max_t")
            val minH = json.optNullableFloat("min_h")
            val maxH = json.optNullableFloat("max_h")
            val hasFirmwareMinMax = json.has("min_t") || json.has("max_t") ||
                json.has("min_h") || json.has("max_h")
            val pcConnected = if (json.has("pc_connected") && !json.isNull("pc_connected")) {
                json.optBoolean("pc_connected", false)
            } else {
                null
            }
            val sensorError = if (json.has("sensor_error") && !json.isNull("sensor_error")) {
                json.optBoolean("sensor_error", false)
            } else {
                false
            }
            val hasValidReading = if (json.has("has_valid_reading") && !json.isNull("has_valid_reading")) {
                json.optBoolean("has_valid_reading", temp != null && hum != null)
            } else {
                temp != null && hum != null
            }

            return Esp32Status(
                ip = json.optString("ip", ""),
                rssi = json.optInt("rssi", 0),
                sdReady = json.optBoolean("sd_ready", false),
                mode = DisplayMode.fromApi(json.optString("mode", "on")),
                brightness = json.optInt("brightness", 80).coerceIn(1, 100),
                coldMax = json.optDouble("cold_max", 30.0).toFloat(),
                hotMin = json.optDouble("hot_min", 33.0).toFloat(),
                activeMood = TempMood.fromApi(json.optString("active_mood", "none")),
                temp = temp,
                hum = hum,
                minT = minT,
                maxT = maxT,
                minH = minH,
                maxH = maxH,
                pcConnected = pcConnected,
                sensorError = sensorError,
                hasValidReading = hasValidReading,
                clockValid = json.optBoolean("clock_valid", false),
                pendingOffline = json.optInt("pending_offline", 0),
                scheduleEnabled = json.optBoolean("schedule_enabled", false),
                sleepMin = json.optInt("sleep_min", 0).coerceIn(0, 1439),
                wakeMin = json.optInt("wake_min", 540).coerceIn(0, 1439),
                hasFirmwareMinMax = hasFirmwareMinMax,
            )
        }
    }
}

private fun JSONObject.optNullableFloat(key: String): Float? {
    if (!has(key) || isNull(key)) return null
    val value = optDouble(key, Double.NaN)
    return if (value.isNaN() || value.isInfinite()) null else value.toFloat()
}

data class AppSettings(
    val espHost: String = DEFAULT_ESP_HOST,
    val keepScreenOn: Boolean = false,
    val slideIntervalSec: Int = 8,
    val slideShuffle: Boolean = false,
    val videoMuted: Boolean = true,
    val useLocalThresholds: Boolean = false,
    val localColdMax: Float = 30.0f,
    val localHotMin: Float = 33.0f,
) {
    companion object {
        const val DEFAULT_ESP_HOST = "192.168.0.107"
        const val MDNS_HOST = "cyd-temp.local"
    }
}

data class DiscoveredDevice(
    val host: String,
    val ip: String,
    val temp: Float?,
    val hum: Float?,
    val viaMdns: Boolean,
)

enum class ConnectionState {
    CONNECTING,
    ONLINE,
    OFFLINE,
}

/**
 * Mirrors ESP32 firmware `computeMood(float t)` with 0.2C hysteresis.
 */
fun computeMoodWithHysteresis(
    temp: Float?,
    currentMood: TempMood,
    coldMax: Float,
    hotMin: Float,
    hyst: Float = 0.2f,
): TempMood {
    if (temp == null || temp.isNaN()) {
        return if (currentMood == TempMood.NONE) TempMood.COMFY else currentMood
    }
    return when (currentMood) {
        TempMood.COLD -> when {
            temp > hotMin -> TempMood.HOT
            temp >= coldMax -> TempMood.COMFY
            else -> TempMood.COLD
        }
        TempMood.COMFY -> when {
            temp < (coldMax - hyst) -> TempMood.COLD
            temp > hotMin -> TempMood.HOT
            else -> TempMood.COMFY
        }
        TempMood.HOT -> when {
            temp < (coldMax - hyst) -> TempMood.COLD
            temp <= (hotMin - hyst) -> TempMood.COMFY
            else -> TempMood.HOT
        }
        TempMood.NONE -> when {
            temp < coldMax -> TempMood.COLD
            temp > hotMin -> TempMood.HOT
            else -> TempMood.COMFY
        }
    }
}

fun formatMinutesOfDay(mins: Int): String {
    val safe = mins.coerceIn(0, 1439)
    val h = safe / 60
    val m = safe % 60
    return String.format(Locale.US, "%02d:%02d", h, m)
}

fun formatOneDecimal(value: Float?): String =
    if (value == null || value.isNaN()) "--.-" else String.format(Locale.US, "%.1f", value)
