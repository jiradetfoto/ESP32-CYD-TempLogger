package com.templogger.cydmonitor.data

import com.templogger.cydmonitor.model.AppSettings
import com.templogger.cydmonitor.model.DiscoveredDevice
import com.templogger.cydmonitor.model.Esp32Status
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class LanDiscovery {
    private val probeClient = OkHttpClient.Builder()
        .connectTimeout(550, TimeUnit.MILLISECONDS)
        .readTimeout(650, TimeUnit.MILLISECONDS)
        .build()

    suspend fun discover(
        preferredIp: String,
        onProgress: (scanned: Int, total: Int) -> Unit,
    ): List<DiscoveredDevice> = withContext(Dispatchers.IO) {
        val foundByIp = LinkedHashMap<String, DiscoveredDevice>()

        // 1) Try mDNS host (cyd-temp.local)
        val mdnsHost = AppSettings.MDNS_HOST
        runCatching {
            val addr = InetAddress.getByName(mdnsHost)
            val resolvedIp = addr.hostAddress.orEmpty()
            val status = probeEndpoint(mdnsHost)
            if (status != null) {
                val ip = status.ip.ifBlank { resolvedIp }
                foundByIp[ip] = DiscoveredDevice(
                    host = mdnsHost,
                    ip = ip,
                    temp = status.temp,
                    hum = status.hum,
                    viaMdns = true,
                )
            }
        }

        // 2) Determine local /24 subnet candidates
        val subnetPrefixes = detectLocalSubnets(preferredIp)
        val candidateIps = buildList {
            for (prefix in subnetPrefixes) {
                for (hostNum in 1..254) {
                    add("$prefix.$hostNum")
                }
            }
        }.distinct()

        val total = candidateIps.size.coerceAtLeast(1)
        val scanned = AtomicInteger(0)
        onProgress(0, total)

        val semaphore = Semaphore(32)
        val probedResults = coroutineScope {
            candidateIps.map { ip ->
                async {
                    semaphore.withPermit {
                        val status = probeEndpoint(ip)
                        val done = scanned.incrementAndGet()
                        if (done % 12 == 0 || done == total) {
                            onProgress(done, total)
                        }
                        if (status != null) {
                            DiscoveredDevice(
                                host = ip,
                                ip = status.ip.ifBlank { ip },
                                temp = status.temp,
                                hum = status.hum,
                                viaMdns = false,
                            )
                        } else {
                            null
                        }
                    }
                }
            }.awaitAll().filterNotNull()
        }

        for (device in probedResults) {
            if (!foundByIp.containsKey(device.ip)) {
                foundByIp[device.ip] = device
            }
        }

        foundByIp.values.toList()
    }

    private fun probeEndpoint(host: String): Esp32Status? = runCatching {
        val req = Request.Builder()
            .url("http://$host/api/status")
            .get()
            .build()
        probeClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching null
            val body = resp.body?.string().orEmpty()
            val json = JSONObject(body)
            // Verify signature keys belonging to CYD ESP32 firmware
            if (!json.has("mode") || !json.has("brightness") || !json.has("active_mood")) {
                return@runCatching null
            }
            Esp32Status.fromJson(json)
        }
    }.getOrNull()

    private fun detectLocalSubnets(preferredIp: String): List<String> {
        val prefixes = LinkedHashSet<String>()

        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces != null && interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && addr.isSiteLocalAddress) {
                        val hostAddr = addr.hostAddress ?: continue
                        val parts = hostAddr.split('.')
                        if (parts.size == 4) {
                            prefixes.add("${parts[0]}.${parts[1]}.${parts[2]}")
                        }
                    }
                }
            }
        }

        val cleanPreferred = preferredIp.trim()
            .removePrefix("http://")
            .removePrefix("https://")
            .substringBefore("/")
            .substringBefore(":")
        val prefParts = cleanPreferred.split('.')
        if (prefParts.size == 4 && prefParts.all { it.toIntOrNull() in 0..255 }) {
            prefixes.add("${prefParts[0]}.${prefParts[1]}.${prefParts[2]}")
        }

        if (prefixes.isEmpty()) {
            prefixes.add("192.168.0")
            prefixes.add("192.168.1")
        }

        return prefixes.take(2)
    }
}
