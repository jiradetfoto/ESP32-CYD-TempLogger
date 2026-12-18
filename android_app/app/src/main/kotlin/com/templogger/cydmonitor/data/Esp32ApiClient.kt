package com.templogger.cydmonitor.data

import com.templogger.cydmonitor.model.AppSettings
import com.templogger.cydmonitor.model.DisplayMode
import com.templogger.cydmonitor.model.Esp32Status
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class HttpStatusException(val code: Int, message: String) : IOException(message)

class Esp32ApiClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(2000, TimeUnit.MILLISECONDS)
        .readTimeout(2500, TimeUnit.MILLISECONDS)
        .writeTimeout(2500, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun fetchStatus(host: String): Result<Esp32Status> = withContext(Dispatchers.IO) {
        runCatching {
            val baseUrl = normalizeBaseUrl(host)
            val req = Request.Builder()
                .url("$baseUrl/api/status")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw HttpStatusException(resp.code, "HTTP ${resp.code}")
                }
                Esp32Status.fromJson(JSONObject(body))
            }
        }
    }

    suspend fun updateConfig(
        host: String,
        mode: DisplayMode? = null,
        brightness: Int? = null,
        scheduleEnabled: Boolean? = null,
        sleepMin: Int? = null,
        wakeMin: Int? = null,
    ): Result<Esp32Status> = withContext(Dispatchers.IO) {
        runCatching {
            val baseUrl = normalizeBaseUrl(host)
            val payload = JSONObject().apply {
                if (mode != null) put("mode", mode.apiValue)
                if (brightness != null) put("brightness", brightness.coerceIn(1, 100))
                if (scheduleEnabled != null) put("schedule_enabled", scheduleEnabled)
                if (sleepMin != null) put("sleep_min", sleepMin.coerceIn(0, 1439))
                if (wakeMin != null) put("wake_min", wakeMin.coerceIn(0, 1439))
            }
            val req = Request.Builder()
                .url("$baseUrl/api/config?source=mobile")
                .post(payload.toString().toRequestBody(jsonMediaType))
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw HttpStatusException(resp.code, "HTTP ${resp.code}")
                }
                Esp32Status.fromJson(JSONObject(body))
            }
        }
    }

    suspend fun resetMinMax(host: String): Result<Esp32Status> = withContext(Dispatchers.IO) {
        runCatching {
            val baseUrl = normalizeBaseUrl(host)
            val req = Request.Builder()
                .url("$baseUrl/api/minmax/reset")
                .post("".toRequestBody(jsonMediaType))
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw HttpStatusException(resp.code, "HTTP ${resp.code}")
                }
                Esp32Status.fromJson(JSONObject(body))
            }
        }
    }

    companion object {
        fun normalizeBaseUrl(rawHost: String): String {
            val trimmed = rawHost.trim().ifEmpty { AppSettings.DEFAULT_ESP_HOST }
            val withoutTrailing = trimmed.trimEnd('/')
            return if (withoutTrailing.startsWith("http://", ignoreCase = true) ||
                withoutTrailing.startsWith("https://", ignoreCase = true)
            ) {
                withoutTrailing
            } else {
                "http://$withoutTrailing"
            }
        }
    }
}
