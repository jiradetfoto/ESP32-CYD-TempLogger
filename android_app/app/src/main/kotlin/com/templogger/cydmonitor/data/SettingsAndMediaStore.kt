package com.templogger.cydmonitor.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.templogger.cydmonitor.model.AppSettings
import com.templogger.cydmonitor.model.MediaType
import com.templogger.cydmonitor.model.MoodMediaItem
import com.templogger.cydmonitor.model.TempMood
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.util.Locale
import java.util.UUID

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "cyd_monitor_prefs")

class SettingsAndMediaStore(private val context: Context) {

    private object Keys {
        val ESP_HOST = stringPreferencesKey("esp_host")
        val KEEP_SCREEN_ON = booleanPreferencesKey("keep_screen_on")
        val SLIDE_INTERVAL_SEC = intPreferencesKey("slide_interval_sec")
        val SLIDE_SHUFFLE = booleanPreferencesKey("slide_shuffle")
        val VIDEO_MUTED = booleanPreferencesKey("video_muted")
        val USE_LOCAL_THRESHOLDS = booleanPreferencesKey("use_local_thresholds")
        val LOCAL_COLD_MAX = floatPreferencesKey("local_cold_max")
        val LOCAL_HOT_MIN = floatPreferencesKey("local_hot_min")
        val MEDIA_COLD = stringPreferencesKey("media_cold_json")
        val MEDIA_COMFY = stringPreferencesKey("media_comfy_json")
        val MEDIA_HOT = stringPreferencesKey("media_hot_json")
    }

    val settingsFlow: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        val cold = prefs[Keys.LOCAL_COLD_MAX] ?: 30.0f
        val hot = (prefs[Keys.LOCAL_HOT_MIN] ?: 33.0f).coerceAtLeast(cold + 0.5f)
        AppSettings(
            espHost = prefs[Keys.ESP_HOST]?.takeIf { it.isNotBlank() } ?: AppSettings.DEFAULT_ESP_HOST,
            keepScreenOn = prefs[Keys.KEEP_SCREEN_ON] ?: false,
            slideIntervalSec = (prefs[Keys.SLIDE_INTERVAL_SEC] ?: 8).coerceIn(3, 120),
            slideShuffle = prefs[Keys.SLIDE_SHUFFLE] ?: false,
            videoMuted = prefs[Keys.VIDEO_MUTED] ?: true,
            useLocalThresholds = prefs[Keys.USE_LOCAL_THRESHOLDS] ?: false,
            localColdMax = cold,
            localHotMin = hot,
        )
    }

    val mediaByMoodFlow: Flow<Map<TempMood, List<MoodMediaItem>>> = context.dataStore.data.map { prefs ->
        mapOf(
            TempMood.COLD to parseMediaList(prefs[Keys.MEDIA_COLD]),
            TempMood.COMFY to parseMediaList(prefs[Keys.MEDIA_COMFY]),
            TempMood.HOT to parseMediaList(prefs[Keys.MEDIA_HOT]),
        )
    }

    suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
        context.dataStore.edit { prefs ->
            val currentCold = prefs[Keys.LOCAL_COLD_MAX] ?: 30.0f
            val currentHot = (prefs[Keys.LOCAL_HOT_MIN] ?: 33.0f).coerceAtLeast(currentCold + 0.5f)
            val current = AppSettings(
                espHost = prefs[Keys.ESP_HOST] ?: AppSettings.DEFAULT_ESP_HOST,
                keepScreenOn = prefs[Keys.KEEP_SCREEN_ON] ?: false,
                slideIntervalSec = (prefs[Keys.SLIDE_INTERVAL_SEC] ?: 8).coerceIn(3, 120),
                slideShuffle = prefs[Keys.SLIDE_SHUFFLE] ?: false,
                videoMuted = prefs[Keys.VIDEO_MUTED] ?: true,
                useLocalThresholds = prefs[Keys.USE_LOCAL_THRESHOLDS] ?: false,
                localColdMax = currentCold,
                localHotMin = currentHot,
            )
            val updated = transform(current)
            val safeCold = updated.localColdMax.coerceIn(-20f, 75f)
            val safeHot = updated.localHotMin.coerceIn(safeCold + 0.5f, 80f)
            prefs[Keys.ESP_HOST] = updated.espHost.trim().ifBlank { AppSettings.DEFAULT_ESP_HOST }
            prefs[Keys.KEEP_SCREEN_ON] = updated.keepScreenOn
            prefs[Keys.SLIDE_INTERVAL_SEC] = updated.slideIntervalSec.coerceIn(3, 120)
            prefs[Keys.SLIDE_SHUFFLE] = updated.slideShuffle
            prefs[Keys.VIDEO_MUTED] = updated.videoMuted
            prefs[Keys.USE_LOCAL_THRESHOLDS] = updated.useLocalThresholds
            prefs[Keys.LOCAL_COLD_MAX] = safeCold
            prefs[Keys.LOCAL_HOT_MIN] = safeHot
        }
    }

    suspend fun importMediaUris(mood: TempMood, uris: List<Uri>): List<MoodMediaItem> =
        withContext(Dispatchers.IO) {
            if (uris.isEmpty()) return@withContext emptyList()
            val targetMood = if (mood == TempMood.NONE) TempMood.COMFY else mood
            val moodDir = File(context.filesDir, "mood_media/${targetMood.apiValue}").apply {
                if (!exists()) mkdirs()
            }

            val imported = mutableListOf<MoodMediaItem>()
            for (uri in uris) {
                val displayName = resolveDisplayName(uri)
                val mime = context.contentResolver.getType(uri).orEmpty().lowercase(Locale.US)
                val detected = detectMediaTypeAndExt(mime, displayName) ?: continue
                val (mediaType, ext) = detected
                val id = UUID.randomUUID().toString()
                val destFile = File(moodDir, "$id.$ext")

                val copied = runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        destFile.outputStream().use { output ->
                            input.copyTo(output)
                        }
                    } != null && destFile.exists() && destFile.length() > 0L
                }.getOrDefault(false)

                if (copied) {
                    imported.add(
                        MoodMediaItem(
                            id = id,
                            mood = targetMood,
                            filePath = destFile.absolutePath,
                            displayName = displayName,
                            type = mediaType,
                            addedAtMs = System.currentTimeMillis(),
                        )
                    )
                } else {
                    destFile.delete()
                }
            }

            if (imported.isNotEmpty()) {
                val key = keyForMood(targetMood)
                context.dataStore.edit { prefs ->
                    val existing = parseMediaList(prefs[key])
                    val merged = existing + imported
                    prefs[key] = serializeMediaList(merged)
                }
            }
            imported
        }

    suspend fun deleteMediaItem(item: MoodMediaItem) {
        withContext(Dispatchers.IO) {
            runCatching { File(item.filePath).delete() }
        }
        val key = keyForMood(item.mood)
        context.dataStore.edit { prefs ->
            val filtered = parseMediaList(prefs[key]).filterNot { it.id == item.id }
            prefs[key] = serializeMediaList(filtered)
        }
    }

    private fun keyForMood(mood: TempMood): Preferences.Key<String> = when (mood) {
        TempMood.COLD -> Keys.MEDIA_COLD
        TempMood.HOT -> Keys.MEDIA_HOT
        else -> Keys.MEDIA_COMFY
    }

    private fun parseMediaList(raw: String?): List<MoodMediaItem> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val item = MoodMediaItem.fromJson(arr.getJSONObject(i)) ?: continue
                    if (File(item.filePath).exists()) {
                        add(item)
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun serializeMediaList(items: List<MoodMediaItem>): String {
        val arr = JSONArray()
        items.forEach { arr.put(it.toJson()) }
        return arr.toString()
    }

    private fun resolveDisplayName(uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = cursor.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: "media_file"
    }

    private fun detectMediaTypeAndExt(mime: String, name: String): Pair<MediaType, String>? {
        val lowerName = name.lowercase(Locale.US)
        return when {
            mime == "image/gif" || lowerName.endsWith(".gif") -> MediaType.GIF to "gif"
            mime.startsWith("video/") || lowerName.endsWith(".mp4") || lowerName.endsWith(".m4v") ->
                MediaType.MP4 to "mp4"
            mime == "image/png" || lowerName.endsWith(".png") -> MediaType.PHOTO to "png"
            mime == "image/webp" || lowerName.endsWith(".webp") -> MediaType.PHOTO to "webp"
            mime.startsWith("image/") || lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg") ->
                MediaType.PHOTO to "jpg"
            else -> null
        }
    }
}
