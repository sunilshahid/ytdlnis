package com.deniscerri.ytdl.ui.play.lyrics.aod

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.lyrics.theme.AodAlbumArtStyle
import com.deniscerri.ytdl.lyrics.theme.AodPhotoMode
import com.deniscerri.ytdl.lyrics.theme.LyricsAlignment
import com.deniscerri.ytdl.ui.compose.components.PicassoImage
import com.deniscerri.ytdl.ui.compose.play.lyrics.angledLinearBrush
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun AodDigitalClockWidget(
    fontFamily: FontFamily,
    modifier: Modifier = Modifier,
    liveTick: Boolean = true,
) {
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    if (liveTick) {
        LaunchedEffect(Unit) {
            while (true) {
                nowMs = System.currentTimeMillis()
                val msIntoMinute = nowMs % 60_000L
                delay((60_000L - msIntoMinute + 150L).coerceAtLeast(1000L))
            }
        }
    }
    val timeStr = remember(nowMs / 60_000L) {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(nowMs))
    }
    val dateStr = remember(nowMs / 60_000L) {
        SimpleDateFormat("EEE, MMM d", Locale.getDefault()).format(Date(nowMs))
    }
    BoxWithConstraints(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        val tight = maxHeight < 66.dp
        val clockSize = (maxHeight.value * (if (tight) 0.56f else 0.44f)).coerceIn(22f, 54f).sp
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = timeStr,
                color = Color.White.copy(alpha = 0.90f),
                fontFamily = fontFamily,
                fontSize = clockSize,
                fontWeight = FontWeight.Light,
                maxLines = 1
            )
            if (!tight) {
                Text(
                    text = dateStr,
                    color = Color.White.copy(alpha = 0.52f),
                    fontFamily = fontFamily,
                    fontSize = 11.sp,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
fun AodAnalogClockWidget(
    accent: Color,
    modifier: Modifier = Modifier,
    liveTick: Boolean = true,
) {
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    if (liveTick) {
        LaunchedEffect(Unit) {
            while (true) {
                nowMs = System.currentTimeMillis()
                delay(1000L)
            }
        }
    }
    Canvas(modifier = modifier.fillMaxSize()) {
        val radius = (minOf(size.width, size.height) * 0.44f).coerceAtLeast(12f)
        val center = Offset(size.width * 0.5f, size.height * 0.5f)
        drawCircle(
            color = Color.White.copy(alpha = 0.24f),
            radius = radius,
            center = center,
            style = Stroke(width = 2.dp.toPx())
        )
        for (i in 0 until 12) {
            val angle = Math.toRadians(i * 30.0 - 90.0)
            val isMajor = i % 3 == 0
            val innerR = radius * (if (isMajor) 0.78f else 0.85f)
            val outerR = radius * 0.94f
            drawLine(
                color = Color.White.copy(alpha = if (isMajor) 0.78f else 0.35f),
                start = Offset(
                    center.x + (innerR * cos(angle)).toFloat(),
                    center.y + (innerR * sin(angle)).toFloat()
                ),
                end = Offset(
                    center.x + (outerR * cos(angle)).toFloat(),
                    center.y + (outerR * sin(angle)).toFloat()
                ),
                strokeWidth = if (isMajor) 2.2f else 1.2f,
                cap = StrokeCap.Round
            )
        }
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val hour = cal.get(Calendar.HOUR)
        val min = cal.get(Calendar.MINUTE)
        val sec = cal.get(Calendar.SECOND)

        val hourAngle = ((hour + min / 60f) * 30f - 90f) * (PI / 180.0)
        val minAngle = ((min + sec / 60f) * 6f - 90f) * (PI / 180.0)
        val secAngle = (sec * 6f - 90f) * (PI / 180.0)

        drawLine(
            color = Color.White.copy(alpha = 0.92f),
            start = center,
            end = Offset(
                center.x + (radius * 0.50f * cos(hourAngle)).toFloat(),
                center.y + (radius * 0.50f * sin(hourAngle)).toFloat()
            ),
            strokeWidth = 3.dp.toPx(),
            cap = StrokeCap.Round
        )
        drawLine(
            color = Color.White.copy(alpha = 0.86f),
            start = center,
            end = Offset(
                center.x + (radius * 0.72f * cos(minAngle)).toFloat(),
                center.y + (radius * 0.72f * sin(minAngle)).toFloat()
            ),
            strokeWidth = 2.dp.toPx(),
            cap = StrokeCap.Round
        )
        if (liveTick) {
            drawLine(
                color = accent,
                start = center,
                end = Offset(
                    center.x + (radius * 0.80f * cos(secAngle)).toFloat(),
                    center.y + (radius * 0.80f * sin(secAngle)).toFloat()
                ),
                strokeWidth = 1.2.dp.toPx(),
                cap = StrokeCap.Round
            )
        }
        drawCircle(color = accent, radius = 3.2.dp.toPx(), center = center)
    }
}

@Composable
fun AodWeatherWidget(
    city: String,
    lat: Double,
    lon: Double,
    useFahrenheit: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    var snapshot by remember(lat, lon, city) {
        mutableStateOf(AodWeatherRepository.peekCached(lat, lon, city))
    }
    LaunchedEffect(lat, lon, city) {
        if (!lat.isNaN() && !lon.isNaN()) {
            snapshot = AodWeatherRepository.fetchWeather(lat, lon, city)
        }
    }
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        val text = when {
            snapshot != null -> {
                val s = snapshot!!
                val cityPart = s.cityLabel.takeIf { it.isNotBlank() }?.substringBefore(",")
                    ?: s.conditionLabel
                "${s.iconEmoji}  ${s.formatTemp(useFahrenheit)} · $cityPart"
            }
            city.isNotBlank() -> "🌤️  $city"
            else -> "🌤️  Weather · Select city"
        }
        Surface(
            shape = CircleShape,
            color = Color.White.copy(alpha = 0.06f),
            border = BorderStroke(1.dp, accent.copy(alpha = 0.25f))
        ) {
            Text(
                text = text,
                color = Color.White.copy(alpha = 0.84f),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
            )
        }
    }
}

@Composable
fun AodAlbumArtWidget(
    artworkUrl: String?,
    fallbackArtworkUri: String?,
    style: AodAlbumArtStyle,
    accent: Color,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
) {
    val shouldSpin = style == AodAlbumArtStyle.SPINNING_DISC && isPlaying
    val rotationState = if (shouldSpin) {
        val transition = rememberInfiniteTransition(label = "aodDiscSpin")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(durationMillis = 14000, easing = LinearEasing)),
            label = "aodDiscRot"
        )
    } else null

    val shape = if (style == AodAlbumArtStyle.SQUARE) {
        RoundedCornerShape(16.dp)
    } else {
        CircleShape
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight(0.90f)
                .aspectRatio(1f, matchHeightConstraintsFirst = true)
                .graphicsLayer { rotationZ = rotationState?.value ?: 0f }
                .clip(shape)
                .background(Color(0xFF161922)),
            contentAlignment = Alignment.Center
        ) {
            if (!artworkUrl.isNullOrBlank() || !fallbackArtworkUri.isNullOrBlank()) {
                PicassoImage(
                    url = artworkUrl,
                    fallbackUri = fallbackArtworkUri,
                    contentDescription = null,
                    placeholderRes = R.drawable.ic_music_rounded,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    painter = painterResource(R.drawable.ic_music_rounded),
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(30.dp)
                )
            }
            if (style != AodAlbumArtStyle.SQUARE) {
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.85f),
                    border = BorderStroke(1.5.dp, Color.White.copy(alpha = 0.28f)),
                    modifier = Modifier.size(16.dp)
                ) {}
            }
        }
    }
}

@Composable
fun AodPhotoWidget(
    photoUris: List<String>,
    mode: AodPhotoMode,
    cycleSec: Int,
    accent: Color,
    emptyHint: String,
    modifier: Modifier = Modifier,
) {
    var index by remember(photoUris) { mutableIntStateOf(0) }
    LaunchedEffect(photoUris, mode, cycleSec) {
        if (mode == AodPhotoMode.ALBUM && photoUris.size > 1) {
            val intervalMs = (cycleSec.coerceIn(5, 300) * 1000L)
            while (true) {
                delay(intervalMs)
                index = (index + 1) % photoUris.size
            }
        } else {
            index = 0
        }
    }

    val activeUri = photoUris.getOrNull(index)
    Box(
        modifier = modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = 0.04f)),
        contentAlignment = Alignment.Center
    ) {
        if (activeUri != null) {
            Crossfade(targetState = activeUri, label = "aodPhotoFade") { uri ->
                PicassoImage(
                    url = uri,
                    contentDescription = null,
                    placeholderRes = R.drawable.ic_image,
                    modifier = Modifier.fillMaxSize()
                )
            }
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_image),
                    contentDescription = null,
                    tint = accent.copy(alpha = 0.78f),
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = emptyHint,
                    color = Color.White.copy(alpha = 0.55f),
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
fun AodProgressBarWidget(
    positionMs: () -> Long,
    durationMs: Long,
    activeColors: List<Color>,
    modifier: Modifier = Modifier,
) {
    val accent = activeColors.firstOrNull() ?: Color(0xFFFF7A6B)
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 10.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(10.dp)
        ) {
            val dur = durationMs.coerceAtLeast(1L).toFloat()
            val fraction = (positionMs().toFloat() / dur).coerceIn(0f, 1f)
            val trackH = 3.dp.toPx()
            val y = (size.height - trackH) * 0.5f
            drawRoundRect(
                color = Color.White.copy(alpha = 0.16f),
                topLeft = Offset(0f, y),
                size = Size(size.width, trackH),
                cornerRadius = CornerRadius(trackH * 0.5f)
            )
            val fillW = (size.width * fraction).coerceAtLeast(trackH)
            val brush = if (activeColors.size >= 2) {
                Brush.horizontalGradient(activeColors)
            } else {
                Brush.horizontalGradient(listOf(accent, accent))
            }
            drawRoundRect(
                brush = brush,
                topLeft = Offset(0f, y),
                size = Size(fillW, trackH),
                cornerRadius = CornerRadius(trackH * 0.5f)
            )
            val thumbR = 4.dp.toPx()
            val maxThumbX = (size.width - thumbR).coerceAtLeast(thumbR)
            drawCircle(
                color = Color.White,
                radius = thumbR,
                center = Offset(fillW.coerceIn(thumbR, maxThumbX), size.height * 0.5f)
            )
        }
        Spacer(Modifier.height(2.dp))
        val elapsedSec by remember {
            androidx.compose.runtime.derivedStateOf { (positionMs() / 1000L).coerceAtLeast(0L) }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = formatAodMs(elapsedSec * 1000L),
                color = Color.White.copy(alpha = 0.58f),
                fontSize = 10.sp
            )
            Text(
                text = formatAodMs(durationMs),
                color = Color.White.copy(alpha = 0.58f),
                fontSize = 10.sp
            )
        }
    }
}

@Composable
fun AodSongInfoWidget(
    title: String,
    artist: String,
    activeColors: List<Color>,
    alignment: LyricsAlignment,
    fontFamily: FontFamily,
    angleDeg: Float,
    modifier: Modifier = Modifier,
) {
    val textAlign = when (alignment) {
        LyricsAlignment.LEFT -> TextAlign.Start
        LyricsAlignment.CENTER -> TextAlign.Center
        LyricsAlignment.RIGHT -> TextAlign.End
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 8.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = title.ifBlank { "Now Playing" },
            style = TextStyle(
                fontFamily = fontFamily,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                brush = angledLinearBrush(activeColors, 400f, 40f, angleDeg)
            ),
            textAlign = textAlign,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth()
        )
        if (artist.isNotBlank()) {
            Text(
                text = artist,
                color = Color.White.copy(alpha = 0.62f),
                fontFamily = fontFamily,
                fontSize = 11.sp,
                textAlign = textAlign,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

private fun formatAodMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return String.format(Locale.US, "%02d:%02d", min, sec)
}
