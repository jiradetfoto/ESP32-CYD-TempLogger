package com.templogger.cydmonitor.ui.components

import android.content.Context
import android.os.Build
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.Eco
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.decode.VideoFrameDecoder
import coil.request.ImageRequest
import com.templogger.cydmonitor.model.MediaType
import com.templogger.cydmonitor.model.MoodMediaItem
import com.templogger.cydmonitor.model.TempMood
import com.templogger.cydmonitor.model.formatOneDecimal
import com.templogger.cydmonitor.ui.theme.BgObsidian
import com.templogger.cydmonitor.ui.theme.CardGlass
import com.templogger.cydmonitor.ui.theme.GlassCard
import com.templogger.cydmonitor.ui.theme.TextMuted
import com.templogger.cydmonitor.ui.theme.TextPrimary
import com.templogger.cydmonitor.ui.theme.TextSubtle
import com.templogger.cydmonitor.ui.theme.rememberMoodAmbientColor
import java.io.File

@Composable
fun rememberMediaImageLoader(context: Context): ImageLoader = remember(context.applicationContext) {
    ImageLoader.Builder(context.applicationContext)
        .components {
            if (Build.VERSION.SDK_INT >= 28) {
                add(ImageDecoderDecoder.Factory())
            } else {
                add(GifDecoder.Factory())
            }
            add(VideoFrameDecoder.Factory())
        }
        .crossfade(true)
        .build()
}

@Composable
fun MoodMediaPlayer(
    mood: TempMood,
    coldMax: Float,
    hotMin: Float,
    activeItem: MoodMediaItem?,
    activeIndex: Int,
    playlistSize: Int,
    isMuted: Boolean,
    onToggleMute: () -> Unit,
    onNextSlide: () -> Unit,
    onVideoEnded: () -> Unit,
    onOpenMediaLibrary: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val imageLoader = rememberMediaImageLoader(context)
    val moodColor = rememberMoodAmbientColor(mood)

    GlassCard(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        borderColor = moodColor.copy(alpha = 0.45f),
        borderWidth = 1.2.dp,
        containerColor = CardGlass.copy(alpha = 0.90f),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(24.dp))
                .background(
                    Brush.verticalGradient(
                        listOf(
                            moodColor.copy(alpha = 0.14f),
                            BgObsidian.copy(alpha = 0.92f),
                        )
                    )
                ),
        ) {
            if (activeItem == null) {
                MoodFallbackContent(
                    mood = mood,
                    moodColor = moodColor,
                    coldMax = coldMax,
                    hotMin = hotMin,
                    onOpenMediaLibrary = onOpenMediaLibrary,
                )
            } else {
                AnimatedContent(
                    targetState = activeItem,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    label = "moodMediaTransition",
                ) { item ->
                    when (item.type) {
                        MediaType.MP4 -> {
                            Mp4LoopPlayer(
                                filePath = item.filePath,
                                isMuted = isMuted,
                                loopSingle = playlistSize <= 1,
                                onVideoEnded = onVideoEnded,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        MediaType.GIF, MediaType.PHOTO -> {
                            AsyncImage(
                                model = ImageRequest.Builder(context)
                                    .data(File(item.filePath))
                                    .build(),
                                imageLoader = imageLoader,
                                contentDescription = item.displayName,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            }

            // Subtle bottom gradient scrim for readability of overlay badges
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, BgObsidian.copy(alpha = 0.72f))
                        )
                    )
            )

            // Top-left Mood pill badge
            Surface(
                shape = RoundedCornerShape(50),
                color = BgObsidian.copy(alpha = 0.70f),
                border = BorderStroke(1.dp, moodColor.copy(alpha = 0.5f)),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    Icon(
                        imageVector = when (mood) {
                            TempMood.COLD -> Icons.Rounded.AcUnit
                            TempMood.HOT -> Icons.Rounded.WbSunny
                            else -> Icons.Rounded.Eco
                        },
                        contentDescription = null,
                        tint = moodColor,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "${mood.thaiLabel} · ${mood.englishLabel}",
                        color = TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            // Top-right Playlist counter & media type pill
            if (activeItem != null) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = BgObsidian.copy(alpha = 0.68f),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(12.dp),
                ) {
                    Text(
                        text = "${activeItem.type.label} · ${activeIndex + 1}/$playlistSize",
                        color = TextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }

            // Bottom-right quick controls (Mute/Unmute for MP4, Next for multi-item playlist)
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(12.dp),
            ) {
                if (activeItem?.type == MediaType.MP4) {
                    OverlayIconPill(
                        icon = if (isMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                        contentDescription = if (isMuted) "เปิดเสียงวิดีโอ" else "ปิดเสียงวิดีโอ",
                        onClick = onToggleMute,
                    )
                }
                if (playlistSize > 1) {
                    OverlayIconPill(
                        icon = Icons.Rounded.SkipNext,
                        contentDescription = "สื่อถัดไป",
                        onClick = onNextSlide,
                    )
                }
            }
        }
    }
}

@Composable
private fun OverlayIconPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
) {
    Surface(
        shape = CircleShape,
        color = BgObsidian.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = TextPrimary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun MoodFallbackContent(
    mood: TempMood,
    moodColor: Color,
    coldMax: Float,
    hotMin: Float,
    onOpenMediaLibrary: () -> Unit,
) {
    val rangeText = when (mood) {
        TempMood.COLD -> "ต่ำกว่า ${formatOneDecimal(coldMax)}°C"
        TempMood.HOT -> "สูงกว่า ${formatOneDecimal(hotMin)}°C"
        else -> "${formatOneDecimal(coldMax)} - ${formatOneDecimal(hotMin)}°C"
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp),
    ) {
        Surface(
            shape = CircleShape,
            color = moodColor.copy(alpha = 0.15f),
            border = BorderStroke(1.dp, moodColor.copy(alpha = 0.4f)),
            modifier = Modifier.size(64.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = when (mood) {
                        TempMood.COLD -> Icons.Rounded.AcUnit
                        TempMood.HOT -> Icons.Rounded.WbSunny
                        else -> Icons.Rounded.Eco
                    },
                    contentDescription = null,
                    tint = moodColor,
                    modifier = Modifier.size(32.dp),
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = mood.englishLabel,
            color = moodColor,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 2.sp,
        )
        Text(
            text = "โซน${mood.thaiLabel} ($rangeText)",
            color = TextMuted,
            fontSize = 13.sp,
        )
        Spacer(Modifier.height(14.dp))
        Surface(
            shape = RoundedCornerShape(50),
            color = moodColor.copy(alpha = 0.18f),
            border = BorderStroke(1.dp, moodColor.copy(alpha = 0.45f)),
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .clickable(onClick = onOpenMediaLibrary),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.AddPhotoAlternate,
                    contentDescription = null,
                    tint = moodColor,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "เพิ่มรูป / GIF / MP4",
                    color = TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = "แสดงผลเฉพาะบนมือถือ",
            color = TextSubtle,
            fontSize = 11.sp,
        )
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun Mp4LoopPlayer(
    filePath: String,
    isMuted: Boolean,
    loopSingle: Boolean,
    onVideoEnded: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnEnded by rememberUpdatedState(onVideoEnded)
    val currentLoopSingle by rememberUpdatedState(loopSingle)

    val player = remember(context) {
        ExoPlayer.Builder(context).build().apply {
            playWhenReady = true
        }
    }

    LaunchedEffect(filePath) {
        player.setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(File(filePath))))
        player.prepare()
        player.playWhenReady = true
    }

    LaunchedEffect(isMuted) {
        player.volume = if (isMuted) 0f else 1f
    }

    LaunchedEffect(loopSingle) {
        player.repeatMode = if (loopSingle) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED && !currentLoopSingle) {
                    currentOnEnded()
                }
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    DisposableEffect(lifecycleOwner, player) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> player.pause()
                Lifecycle.Event.ON_START -> player.play()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                useController = false
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                this.player = player
            }
        },
        update = { view ->
            if (view.player !== player) {
                view.player = player
            }
        },
        modifier = modifier,
    )
}
