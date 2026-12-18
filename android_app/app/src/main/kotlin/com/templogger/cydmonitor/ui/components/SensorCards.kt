package com.templogger.cydmonitor.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.templogger.cydmonitor.model.formatOneDecimal
import com.templogger.cydmonitor.ui.theme.AccentBlue
import com.templogger.cydmonitor.ui.theme.AccentEmerald
import com.templogger.cydmonitor.ui.theme.AccentError
import com.templogger.cydmonitor.ui.theme.CardBorder
import com.templogger.cydmonitor.ui.theme.CardGlass
import com.templogger.cydmonitor.ui.theme.GlassCard
import com.templogger.cydmonitor.ui.theme.TextMuted
import com.templogger.cydmonitor.ui.theme.TextPrimary
import com.templogger.cydmonitor.ui.theme.TextSubtle

@Composable
fun TemperatureCard(
    temp: Float?,
    minT: Float?,
    maxT: Float?,
    sensorError: Boolean,
    hasValidReading: Boolean,
    compact: Boolean = false,
    onResetMinMax: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val borderColor = if (sensorError) AccentError.copy(alpha = 0.75f) else CardBorder.copy(alpha = 0.8f)
    val valueText = when {
        sensorError -> "ERR"
        hasValidReading && temp != null -> formatOneDecimal(temp)
        else -> "--.-"
    }
    val minMaxText = if (hasValidReading && minT != null && maxT != null) {
        "${formatOneDecimal(minT)} - ${formatOneDecimal(maxT)} °C"
    } else {
        "--.- / --.-"
    }

    GlassCard(
        modifier = modifier,
        shape = RoundedCornerShape(22.dp),
        borderColor = borderColor,
        containerColor = CardGlass.copy(alpha = 0.86f),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        listOf(AccentBlue.copy(alpha = 0.09f), Color.Transparent),
                        radius = 450f,
                    )
                )
                .padding(horizontal = if (compact) 16.dp else 16.dp, vertical = if (compact) 14.dp else 16.dp),
        ) {
            Column(
                verticalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxSize(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .width(4.dp)
                                .height(16.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(AccentBlue)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "อุณหภูมิ",
                            color = TextMuted,
                            fontSize = if (compact) 14.sp else 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    if (onResetMinMax != null) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "รีเซ็ต Min/Max",
                            tint = TextSubtle,
                            modifier = Modifier
                                .size(18.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(onClick = onResetMinMax),
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = valueText,
                        color = if (sensorError) AccentError else TextPrimary,
                        fontSize = if (compact) 40.sp else 38.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-1).sp,
                        style = androidx.compose.material3.MaterialTheme.typography.displayLarge.copy(
                            fontSize = if (compact) 40.sp else 38.sp,
                        ),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "°C",
                        color = AccentBlue,
                        fontSize = if (compact) 18.sp else 17.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = minMaxText,
                        color = TextSubtle,
                        fontSize = if (compact) 12.sp else 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@Composable
fun HumidityCard(
    hum: Float?,
    minH: Float?,
    maxH: Float?,
    pcConnected: Boolean,
    sensorError: Boolean,
    hasValidReading: Boolean,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val borderColor = if (sensorError) AccentError.copy(alpha = 0.75f) else CardBorder.copy(alpha = 0.8f)
    val valueText = when {
        sensorError -> "ERR"
        hasValidReading && hum != null -> formatOneDecimal(hum)
        else -> "--.-"
    }
    val minMaxText = if (hasValidReading && minH != null && maxH != null) {
        "${formatOneDecimal(minH)} - ${formatOneDecimal(maxH)} %"
    } else {
        "--.- / --.-"
    }

    GlassCard(
        modifier = modifier,
        shape = RoundedCornerShape(22.dp),
        borderColor = borderColor,
        containerColor = CardGlass.copy(alpha = 0.86f),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        listOf(AccentEmerald.copy(alpha = 0.09f), Color.Transparent),
                        radius = 450f,
                    )
                )
                .padding(horizontal = if (compact) 16.dp else 16.dp, vertical = if (compact) 14.dp else 16.dp),
        ) {
            Column(
                verticalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxSize(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Box(
                        modifier = Modifier
                            .width(4.dp)
                            .height(16.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(AccentEmerald)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "ความชื้น",
                        color = TextMuted,
                        fontSize = if (compact) 14.sp else 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = valueText,
                        color = if (sensorError) AccentError else TextPrimary,
                        fontSize = if (compact) 40.sp else 38.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-1).sp,
                        style = androidx.compose.material3.MaterialTheme.typography.displayLarge.copy(
                            fontSize = if (compact) 40.sp else 38.sp,
                        ),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "%",
                        color = AccentEmerald,
                        fontSize = if (compact) 18.sp else 17.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = minMaxText,
                        color = TextSubtle,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    if (pcConnected) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = AccentEmerald.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, AccentEmerald.copy(alpha = 0.4f)),
                        ) {
                            Text(
                                text = "pc",
                                color = AccentEmerald,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
