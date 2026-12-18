package com.templogger.cydmonitor

import com.templogger.cydmonitor.data.Esp32ApiClient
import com.templogger.cydmonitor.model.DisplayMode
import com.templogger.cydmonitor.model.Esp32Status
import com.templogger.cydmonitor.model.TempMood
import com.templogger.cydmonitor.model.computeMoodWithHysteresis
import com.templogger.cydmonitor.model.formatMinutesOfDay
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreLogicTest {

    @Test
    fun `parses new firmware status payload with min max and pc status`() {
        val raw = """
            {
              "ip": "192.168.0.107",
              "rssi": -52,
              "sd_ready": true,
              "mode": "backlight_off",
              "brightness": 65,
              "cold_max": 29.5,
              "hot_min": 33.0,
              "active_mood": "comfy",
              "temp": 30.8,
              "hum": 58.4,
              "min_t": 27.1,
              "max_t": 31.9,
              "min_h": 49.0,
              "max_h": 64.2,
              "pc_connected": true,
              "sensor_error": false,
              "has_valid_reading": true,
              "clock_valid": true,
              "pending_offline": 0,
              "slide_sec": 8,
              "slide_shuffle": true,
              "schedule_enabled": true,
              "sleep_min": 30,
              "wake_min": 540
            }
        """.trimIndent()

        val status = Esp32Status.fromJson(JSONObject(raw))
        assertEquals("192.168.0.107", status.ip)
        assertEquals(-52, status.rssi)
        assertEquals(DisplayMode.BACKLIGHT_OFF, status.mode)
        assertEquals(65, status.brightness)
        assertEquals(TempMood.COMFY, status.activeMood)
        assertEquals(30.8f, status.temp!!, 0.01f)
        assertEquals(58.4f, status.hum!!, 0.01f)
        assertEquals(27.1f, status.minT!!, 0.01f)
        assertEquals(31.9f, status.maxT!!, 0.01f)
        assertEquals(49.0f, status.minH!!, 0.01f)
        assertEquals(64.2f, status.maxH!!, 0.01f)
        assertEquals(true, status.pcConnected)
        assertFalse(status.sensorError)
        assertTrue(status.hasValidReading)
        assertTrue(status.hasFirmwareMinMax)
        assertTrue(status.scheduleEnabled)
        assertEquals(30, status.sleepMin)
        assertEquals(540, status.wakeMin)
    }

    @Test
    fun `parses legacy firmware status payload without min max safely`() {
        val raw = """
            {
              "ip": "192.168.0.107",
              "rssi": -60,
              "sd_ready": false,
              "mode": "sleep",
              "brightness": 80,
              "cold_max": 30.0,
              "hot_min": 33.0,
              "active_mood": "cold",
              "temp": null,
              "hum": null,
              "clock_valid": false,
              "pending_offline": 3,
              "schedule_enabled": false,
              "sleep_min": 0,
              "wake_min": 540
            }
        """.trimIndent()

        val status = Esp32Status.fromJson(JSONObject(raw))
        assertEquals(DisplayMode.SLEEP, status.mode)
        assertEquals(TempMood.COLD, status.activeMood)
        assertNull(status.temp)
        assertNull(status.hum)
        assertNull(status.minT)
        assertNull(status.maxT)
        assertNull(status.pcConnected)
        assertFalse(status.hasFirmwareMinMax)
        assertFalse(status.hasValidReading)
    }

    @Test
    fun `computeMoodWithHysteresis matches ESP32 transitions`() {
        val coldMax = 30.0f
        val hotMin = 33.0f

        assertEquals(TempMood.COLD, computeMoodWithHysteresis(28.0f, TempMood.NONE, coldMax, hotMin))
        assertEquals(TempMood.COMFY, computeMoodWithHysteresis(31.0f, TempMood.NONE, coldMax, hotMin))
        assertEquals(TempMood.HOT, computeMoodWithHysteresis(34.0f, TempMood.NONE, coldMax, hotMin))

        // Hysteresis prevents flickering right at boundary
        assertEquals(TempMood.COMFY, computeMoodWithHysteresis(29.9f, TempMood.COMFY, coldMax, hotMin))
        assertEquals(TempMood.COLD, computeMoodWithHysteresis(29.7f, TempMood.COMFY, coldMax, hotMin))
        assertEquals(TempMood.HOT, computeMoodWithHysteresis(32.9f, TempMood.HOT, coldMax, hotMin))
        assertEquals(TempMood.COMFY, computeMoodWithHysteresis(32.7f, TempMood.HOT, coldMax, hotMin))
    }

    @Test
    fun `formatMinutesOfDay and normalizeBaseUrl behave properly`() {
        assertEquals("00:00", formatMinutesOfDay(0))
        assertEquals("09:00", formatMinutesOfDay(540))
        assertEquals("23:59", formatMinutesOfDay(1439))

        assertEquals("http://192.168.0.107", Esp32ApiClient.normalizeBaseUrl("192.168.0.107"))
        assertEquals("http://cyd-temp.local", Esp32ApiClient.normalizeBaseUrl("http://cyd-temp.local/"))
    }
}
