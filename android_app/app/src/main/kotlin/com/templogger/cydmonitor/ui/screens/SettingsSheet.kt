package com.templogger.cydmonitor.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.ScreenLockPortrait
import androidx.compose.material.icons.rounded.WifiFind
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import com.templogger.cydmonitor.model.AppSettings
import com.templogger.cydmonitor.model.formatOneDecimal
import com.templogger.cydmonitor.ui.theme.AccentAmber
import com.templogger.cydmonitor.ui.theme.AccentBlue
import com.templogger.cydmonitor.ui.theme.AccentEmerald
import com.templogger.cydmonitor.ui.theme.BgObsidian
import com.templogger.cydmonitor.ui.theme.CardBorder
import com.templogger.cydmonitor.ui.theme.CardGlass
import com.templogger.cydmonitor.ui.theme.CardGlassElevated
import com.templogger.cydmonitor.ui.theme.TextMuted
import com.templogger.cydmonitor.ui.theme.TextPrimary
import com.templogger.cydmonitor.ui.theme.TextSubtle
import com.templogger.cydmonitor.viewmodel.MonitorUiState
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    uiState: MonitorUiState,
    onDismiss: () -> Unit,
    onSaveHost: (String) -> Unit,
    onStartScan: () -> Unit,
    onSetKeepScreenOn: (Boolean) -> Unit,
    onUpdateLocalThresholds: (Boolean, Float, Float) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var hostInput by remember(uiState.settings.espHost) { mutableStateOf(uiState.settings.espHost) }
    var useLocalThr by remember(uiState.settings.useLocalThresholds) {
        mutableStateOf(uiState.settings.useLocalThresholds)
    }
    var coldMaxVal by remember(uiState.settings.localColdMax) {
        mutableFloatStateOf(uiState.settings.localColdMax)
    }
    var hotMinVal by remember(uiState.settings.localHotMin) {
        mutableFloatStateOf(uiState.settings.localHotMin)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = CardGlass,
        contentColor = TextPrimary,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 10.dp),
        ) {
            Text(
                text = "ตั้งค่าการเชื่อมต่อ & แอปมือถือ",
                color = TextPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
            )

            // ESP32 Host Input
            OutlinedTextField(
                value = hostInput,
                onValueChange = { hostInput = it },
                label = { Text("IP หรือ Hostname ของ ESP32") },
                placeholder = { Text("เช่น 192.168.0.107 หรือ cyd-temp.local") },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = AccentBlue,
                    unfocusedBorderColor = CardBorder,
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary,
                    focusedLabelColor = AccentBlue,
                    unfocusedLabelColor = TextSubtle,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = AccentBlue.copy(alpha = 0.2f),
                    border = BorderStroke(1.dp, AccentBlue.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSaveHost(hostInput) },
                ) {
                    Row(
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(vertical = 12.dp),
                    ) {
                        Text(
                            text = "บันทึกและเชื่อมต่อ",
                            color = TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = CardGlassElevated,
                    border = BorderStroke(1.dp, CardBorder),
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            hostInput = AppSettings.MDNS_HOST
                            onSaveHost(AppSettings.MDNS_HOST)
                        },
                ) {
                    Row(
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        Text(
                            text = "cyd-temp.local",
                            color = AccentEmerald,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            // LAN Auto-Discovery Button
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = AccentEmerald.copy(alpha = 0.16f),
                border = BorderStroke(1.dp, AccentEmerald.copy(alpha = 0.5f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(enabled = !uiState.isScanning, onClick = onStartScan),
            ) {
                Row(
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(vertical = 12.dp),
                ) {
                    Icon(
                        imageVector = if (uiState.isScanning) Icons.Rounded.Radar else Icons.Rounded.WifiFind,
                        contentDescription = null,
                        tint = AccentEmerald,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (uiState.isScanning) {
                            "กำลังค้นหา ESP32 ใน Wi-Fi... ${(uiState.scanProgress * 100).roundToInt()}%"
                        } else {
                            "ค้นหา ESP32 อัตโนมัติ (mDNS + สแกน Wi-Fi)"
                        },
                        color = TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            if (uiState.isScanning) {
                LinearProgressIndicator(
                    progress = { uiState.scanProgress },
                    color = AccentEmerald,
                    trackColor = CardBorder,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (uiState.discoveredDevices.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "อุปกรณ์ที่พบ (แตะเพื่อเลือก)",
                        color = TextMuted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    uiState.discoveredDevices.forEach { dev ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = CardGlassElevated,
                            border = BorderStroke(1.dp, AccentEmerald.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    hostInput = dev.host
                                    onSaveHost(dev.host)
                                },
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            ) {
                                Column {
                                    Text(
                                        text = if (dev.viaMdns) "${dev.host} (${dev.ip})" else dev.ip,
                                        color = TextPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = if (dev.viaMdns) "พบผ่าน mDNS" else "พบผ่าน LAN Scan",
                                        color = AccentEmerald,
                                        fontSize = 11.sp,
                                    )
                                }
                                Text(
                                    text = "${formatOneDecimal(dev.temp)}°C · ${formatOneDecimal(dev.hum)}%",
                                    color = AccentBlue,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = CardBorder.copy(alpha = 0.6f))

            // Keep Screen On toggle
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ScreenLockPortrait,
                        contentDescription = null,
                        tint = AccentAmber,
                    )
                    Column {
                        Text(
                            text = "เปิดหน้าจอมือถือค้างไว้ (Keep Screen On)",
                            color = TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "เหมาะสำหรับวางมือถือตั้งโต๊ะแสดงผลตลอดเวลา",
                            color = TextSubtle,
                            fontSize = 12.sp,
                        )
                    }
                }
                Switch(
                    checked = uiState.settings.keepScreenOn,
                    onCheckedChange = onSetKeepScreenOn,
                )
            }

            HorizontalDivider(color = CardBorder.copy(alpha = 0.6f))

            // Local threshold override toggle
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "ตั้งเกณฑ์ย่านอุณหภูมิแยกเฉพาะมือถือ",
                        color = TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (useLocalThr) {
                            "ใช้เกณฑ์ของมือถือเองสำหรับการสลับรูป/GIF/MP4"
                        } else {
                            "ตาม ESP32 อัตโนมัติ (เย็น < ${formatOneDecimal(uiState.status?.coldMax ?: 30f)}°C · ร้อน > ${formatOneDecimal(uiState.status?.hotMin ?: 33f)}°C)"
                        },
                        color = TextSubtle,
                        fontSize = 12.sp,
                    )
                }
                Switch(
                    checked = useLocalThr,
                    onCheckedChange = { checked ->
                        useLocalThr = checked
                        onUpdateLocalThresholds(checked, coldMaxVal, hotMinVal)
                    },
                )
            }

            if (useLocalThr) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("เกณฑ์เย็นสูงสุด (Cold Max)", color = AccentBlue, fontSize = 12.sp)
                        Text("${formatOneDecimal(coldMaxVal)} °C", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    Slider(
                        value = coldMaxVal,
                        onValueChange = {
                            val snapped = (it * 2f).roundToInt() / 2f
                            coldMaxVal = snapped
                            if (hotMinVal < snapped + 0.5f) {
                                hotMinVal = snapped + 0.5f
                            }
                        },
                        onValueChangeFinished = {
                            onUpdateLocalThresholds(useLocalThr, coldMaxVal, hotMinVal)
                        },
                        valueRange = 15f..35f,
                        colors = SliderDefaults.colors(
                            thumbColor = AccentBlue,
                            activeTrackColor = AccentBlue,
                            inactiveTrackColor = BgObsidian,
                        ),
                    )
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("เกณฑ์ร้อนต่ำสุด (Hot Min)", color = AccentAmber, fontSize = 12.sp)
                        Text("${formatOneDecimal(hotMinVal)} °C", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    Slider(
                        value = hotMinVal,
                        onValueChange = {
                            val snapped = ((it * 2f).roundToInt() / 2f).coerceAtLeast(coldMaxVal + 0.5f)
                            hotMinVal = snapped
                        },
                        onValueChangeFinished = {
                            onUpdateLocalThresholds(useLocalThr, coldMaxVal, hotMinVal)
                        },
                        valueRange = 20f..45f,
                        colors = SliderDefaults.colors(
                            thumbColor = AccentAmber,
                            activeTrackColor = AccentAmber,
                            inactiveTrackColor = BgObsidian,
                        ),
                    )
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}
