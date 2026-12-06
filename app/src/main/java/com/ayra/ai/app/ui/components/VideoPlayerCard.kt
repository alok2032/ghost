package com.ayra.ai.app.ui.components

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import android.widget.VideoView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.SubcomposeAsyncImage
import com.ayra.ai.app.data.ExportPaths
import com.ayra.ai.app.data.StorageHelper
import com.ayra.ai.app.security.EncryptedVaultStorage
import com.ayra.ai.app.security.NetworkSecurityHelper
import com.ayra.ai.app.ui.theme.GlassSurfaceDark
import com.ayra.ai.app.ui.theme.NeonCyan
import com.ayra.ai.app.ui.theme.NeonGreen
import com.ayra.ai.app.ui.theme.NeonPurple
import com.ayra.ai.app.ui.theme.NeonRose
import com.ayra.ai.app.ui.theme.TextPrimary
import com.ayra.ai.app.ui.theme.TextSecondary
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.io.File
import java.util.Locale

internal fun sanitizeLocalVideoFile(context: Context, rawPath: String): File? {
    val trimmed = rawPath.trim()
    if (trimmed.isBlank() || trimmed.contains('\u0000') || trimmed.contains("..")) return null
    return runCatching {
        val cleanPath = if (trimmed.startsWith("file:", ignoreCase = true)) {
            Uri.parse(trimmed).path ?: return@runCatching null
        } else {
            trimmed
        }
        val candidate = File(cleanPath).canonicalFile
        val filesCanon = context.filesDir.canonicalPath
        val cacheCanon = context.cacheDir.canonicalPath
        val path = candidate.path
        val confined = path.startsWith("$filesCanon${File.separator}") ||
            path.startsWith("$cacheCanon${File.separator}")
        if (confined && candidate.exists() && candidate.isFile && candidate.length() > 0L) {
            candidate
        } else {
            null
        }
    }.getOrNull()
}

internal fun sanitizeLocalFrameUri(context: Context, rawUri: String): String? {
    val trimmed = rawUri.trim()
    if (trimmed.isBlank()) return null
    val confined = if (trimmed.startsWith("file:", ignoreCase = true) || trimmed.startsWith("/")) {
        sanitizeLocalVideoFile(context, trimmed)
    } else {
        null
    }
    return confined?.let { Uri.fromFile(it).toString() }
}

internal fun isSyntacticallySafeVideoUrl(rawUrl: String): Boolean {
    val trimmed = rawUrl.trim()
    if (trimmed.isBlank()) return false
    return NetworkSecurityHelper.validatePublicHttpsSyntaxOnly(trimmed).allowed
}

@Immutable
private data class ParsedMontageShot(
    val index: Int,
    val title: String,
    val cameraMove: String,
    val durationSec: Float
)

@Immutable
private data class ParsedVideoPayload(
    val title: String = "AI Cinematic Video",
    val previewUrl: String = "",
    val localVideoPath: String = "",
    val videoUrl: String = "",
    val hyperframesHtml: String = "",
    val studioStack: String = "",
    val keyframeUrls: List<String> = emptyList(),
    val shots: List<ParsedMontageShot> = emptyList(),
    val cameraMotion: String = "",
    val lensType: String = "",
    val isPortraitAspect: Boolean = false,
    val durationTotalSeconds: Int = 15
)

@Composable
fun VideoPlayerCard(
    jsonPayload: String,
    onExpand: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val parsed = remember(jsonPayload) {
        try {
            val json = JSONObject(jsonPayload)
            val parsedPreview = json.optString("previewUrl", "")
            val arr = json.optJSONArray("keyframes")
            val parsedFrames = mutableListOf<String>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val u = arr.optString(i, "")
                    if (u.isNotBlank()) parsedFrames.add(u)
                }
            }
            if (parsedFrames.isEmpty() && parsedPreview.isNotBlank()) {
                parsedFrames.add(parsedPreview)
            }
            val shotsArr = json.optJSONArray("montageShots")
            val parsedShots = mutableListOf<ParsedMontageShot>()
            if (shotsArr != null) {
                for (i in 0 until shotsArr.length()) {
                    val s = shotsArr.optJSONObject(i) ?: continue
                    val t = s.optString("title", "").trim()
                    if (t.isNotBlank()) {
                        parsedShots.add(
                            ParsedMontageShot(
                                index = s.optInt("index", i + 1),
                                title = t,
                                cameraMove = s.optString("cameraMove", ""),
                                durationSec = s.optDouble("durationSec", 4.0).toFloat()
                            )
                        )
                    }
                }
            }
            val dur = json.optString("duration", "0:15")
            val parsedDurSec = if (dur.contains(":")) {
                val parts = dur.split(":")
                parts[0].toIntOrNull()?.times(60)?.plus(parts.getOrNull(1)?.toIntOrNull() ?: 15) ?: 15
            } else {
                dur.toIntOrNull() ?: 15
            }
            ParsedVideoPayload(
                title = json.optString("title", "AI Cinematic Video"),
                previewUrl = parsedPreview,
                localVideoPath = json.optString("localVideoPath", ""),
                videoUrl = json.optString("videoUrl", ""),
                hyperframesHtml = json.optString("hyperframesHtml", ""),
                studioStack = json.optString("studioStack", ""),
                keyframeUrls = parsedFrames,
                shots = parsedShots,
                cameraMotion = json.optString("cameraMotion", ""),
                lensType = json.optString("lensType", ""),
                isPortraitAspect = json.optString("aspectRatio", "16:9") == "9:16",
                durationTotalSeconds = parsedDurSec.coerceAtLeast(4)
            )
        } catch (e: Exception) {
            ParsedVideoPayload()
        }
    }

    val title = parsed.title
    val localVideoPath = parsed.localVideoPath
    val videoUrl = parsed.videoUrl
    val hyperframesHtml = parsed.hyperframesHtml
    val localFrames = remember(parsed.keyframeUrls, parsed.previewUrl) {
        (parsed.keyframeUrls + parsed.previewUrl)
            .mapNotNull { sanitizeLocalFrameUri(context, it) }
            .distinct()
    }
    val httpsFrames = remember(parsed.keyframeUrls) {
        parsed.keyframeUrls.filter { isSyntacticallySafeVideoUrl(it) }
    }
    val safeHttpsPreviewUrl = remember(parsed.previewUrl) {
        parsed.previewUrl.trim().takeIf { isSyntacticallySafeVideoUrl(it) }.orEmpty()
    }
    val cameraMotion = parsed.cameraMotion
    val lensType = parsed.lensType
    var isPortraitAspect by remember(parsed) { mutableStateOf(parsed.isPortraitAspect) }
    var durationTotalSeconds by remember(parsed) { mutableIntStateOf(parsed.durationTotalSeconds) }
    var retryTick by remember(parsed) { mutableIntStateOf(0) }
    var nextShotTrigger by remember { mutableIntStateOf(0) }

    var verifiedRemoteVideoUrl by remember(videoUrl) { mutableStateOf<String?>(null) }
    var verifiedHttpsPreviewUrl by remember(safeHttpsPreviewUrl) { mutableStateOf<String?>(null) }
    var verifiedHttpsKeyframes by remember(httpsFrames) { mutableStateOf<List<String>>(emptyList()) }

    LaunchedEffect(videoUrl, safeHttpsPreviewUrl, httpsFrames) {
        verifiedRemoteVideoUrl = videoUrl.trim().takeIf { candidate ->
            isSyntacticallySafeVideoUrl(candidate) &&
                NetworkSecurityHelper.validatePublicHttpsUrlAsync(candidate).allowed
        }
        verifiedHttpsPreviewUrl = safeHttpsPreviewUrl.takeIf { candidate ->
            candidate.isNotBlank() &&
                NetworkSecurityHelper.validatePublicHttpsUrlAsync(candidate).allowed
        }
        verifiedHttpsKeyframes = httpsFrames.filter { frame ->
            NetworkSecurityHelper.validatePublicHttpsUrlAsync(frame).allowed
        }
    }

    val allPlayableFrames = remember(localFrames, verifiedHttpsKeyframes, verifiedHttpsPreviewUrl) {
        (localFrames + verifiedHttpsKeyframes + listOfNotNull(verifiedHttpsPreviewUrl))
            .filter { it.isNotBlank() }
            .distinct()
    }

    val playableVideoUri = remember(localVideoPath, verifiedRemoteVideoUrl) {
        val confinedLocalFile = sanitizeLocalVideoFile(context, localVideoPath)
        when {
            confinedLocalFile != null -> Uri.fromFile(confinedLocalFile)
            !verifiedRemoteVideoUrl.isNullOrBlank() -> Uri.parse(verifiedRemoteVideoUrl)
            else -> null
        }
    }

    val hasHyperframesPlayer = hyperframesHtml.isNotBlank()
    var videoPlaybackFailed by remember(playableVideoUri) { mutableStateOf(false) }
    var isPlaying by remember { mutableStateOf(true) }
    var isVideoBuffering by remember(playableVideoUri) { mutableStateOf(false) }
    var videoViewRef by remember(playableVideoUri) { mutableStateOf<VideoView?>(null) }
    var currentSeconds by remember { mutableIntStateOf(0) }
    var activeKeyframeIndex by remember(allPlayableFrames) { mutableIntStateOf(0) }
    val activeFrameUrl = remember(allPlayableFrames, activeKeyframeIndex) {
        if (allPlayableFrames.isNotEmpty()) {
            allPlayableFrames[activeKeyframeIndex % allPlayableFrames.size]
        } else {
            ""
        }
    }

    LaunchedEffect(isPlaying, playableVideoUri, videoPlaybackFailed, hasHyperframesPlayer, durationTotalSeconds, allPlayableFrames.size) {
        if (!isPlaying) return@LaunchedEffect
        if (playableVideoUri != null && !videoPlaybackFailed) {
            while (isPlaying && !videoPlaybackFailed) {
                delay(250L)
                val vv = videoViewRef
                if (vv != null && vv.isPlaying) {
                    isVideoBuffering = false
                    currentSeconds = (vv.currentPosition / 1000).coerceIn(0, durationTotalSeconds.coerceAtLeast(1))
                }
            }
        } else if (hasHyperframesPlayer) {
            while (isPlaying) {
                delay(1000L)
                currentSeconds = (currentSeconds + 1) % (durationTotalSeconds.coerceAtLeast(1) + 1)
            }
        } else if (allPlayableFrames.size > 1) {
            while (isPlaying) {
                delay(3800L)
                activeKeyframeIndex = (activeKeyframeIndex + 1) % allPlayableFrames.size
            }
        }
    }

    val infiniteTransition = rememberInfiniteTransition(label = "video_motion")
    val motionScale by infiniteTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "motion_scale"
    )
    val scanOffset by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "scan"
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(GlassSurfaceDark)
            .border(
                1.3.dp,
                Brush.linearGradient(listOf(NeonCyan, NeonPurple, NeonRose)),
                RoundedCornerShape(18.dp)
            )
            .padding(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(NeonPurple.copy(alpha = 0.25f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Videocam,
                        contentDescription = null,
                        tint = NeonCyan,
                        modifier = Modifier.size(18.dp)
                    )
                }

                Spacer(modifier = Modifier.width(10.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary,
                        fontSize = 13.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = when {
                            playableVideoUri != null -> "Real MP4 Video Stream Playback"
                            hasHyperframesPlayer -> "${parsed.studioStack.ifBlank { "Hyperframes × OpenMontage × Higgsfield" }} Storyboard"
                            else -> "AI Motion Storyboard Preview"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = NeonCyan,
                        fontSize = 10.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xFF131B2E))
                        .padding(horizontal = 7.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = when {
                            playableVideoUri != null && isPortraitAspect -> "MP4 9:16"
                            playableVideoUri != null -> "MP4 16:9"
                            hasHyperframesPlayer && isPortraitAspect -> "HF 9:16"
                            hasHyperframesPlayer -> "HF 16:9"
                            isPortraitAspect -> "Storyboard 9:16"
                            else -> "Storyboard 16:9"
                        },
                        color = NeonGreen,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = listOfNotNull(
                        cameraMotion.takeIf { it.isNotBlank() },
                        lensType.takeIf { it.isNotBlank() }
                    ).joinToString(" • ").ifBlank { "Open-Higgsfield Cinema Optics" },
                    color = TextSecondary,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Box(
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xFF1E293B))
                        .border(0.8.dp, NeonCyan.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
                        .clickable { isPortraitAspect = !isPortraitAspect }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (isPortraitAspect) "9:16 Reels" else "16:9 Cinema",
                        color = NeonCyan,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isPortraitAspect) 300.dp else 215.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.Black)
                    .border(1.dp, Color(0x3300FFFF), RoundedCornerShape(14.dp))
                    .clickable { isPlaying = !isPlaying }
            ) {
                if (playableVideoUri != null && !videoPlaybackFailed) {
                    AndroidView(
                        factory = { ctx ->
                            VideoView(ctx).apply {
                                isVideoBuffering = true
                                setVideoURI(playableVideoUri)
                                setOnPreparedListener { mp ->
                                    mp.isLooping = true
                                    isVideoBuffering = false
                                    val sec = (mp.duration / 1000).coerceAtLeast(1)
                                    durationTotalSeconds = sec
                                    mp.setOnInfoListener { _, what, _ ->
                                        when (what) {
                                            android.media.MediaPlayer.MEDIA_INFO_BUFFERING_START -> isVideoBuffering = true
                                            android.media.MediaPlayer.MEDIA_INFO_BUFFERING_END,
                                            android.media.MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START -> isVideoBuffering = false
                                        }
                                        false
                                    }
                                    if (isPlaying) start()
                                }
                                setOnErrorListener { _, _, _ ->
                                    isVideoBuffering = false
                                    videoPlaybackFailed = true
                                    isPlaying = hasHyperframesPlayer || activeFrameUrl.isNotBlank()
                                    true
                                }
                            }.also { videoViewRef = it }
                        },
                        update = { view ->
                            videoViewRef = view
                            if (view.tag != playableVideoUri.toString()) {
                                view.tag = playableVideoUri.toString()
                                isVideoBuffering = true
                                view.setVideoURI(playableVideoUri)
                            }
                            if (isPlaying && !view.isPlaying) {
                                view.start()
                            } else if (!isPlaying && view.isPlaying) {
                                view.pause()
                            }
                        },
                        modifier = Modifier.fillMaxSize().testTag("real_video_player_view")
                    )
                } else if (hasHyperframesPlayer) {
                    HyperframesWebViewStage(
                        html = hyperframesHtml,
                        isPlaying = isPlaying,
                        nextShotTrigger = nextShotTrigger,
                        modifier = Modifier.fillMaxSize().testTag("hyperframes_video_player_view")
                    )
                } else if (activeFrameUrl.isNotBlank()) {
                    val isRemoteHttp = activeFrameUrl.startsWith("https://", ignoreCase = true)
                    val activeModelUrl: Any = if (isRemoteHttp && retryTick > 0) {
                        val sep = if (activeFrameUrl.contains("?")) "&" else "?"
                        "${activeFrameUrl}${sep}retry=$retryTick"
                    } else {
                        StorageHelper.resolveCoilImageModel(context, activeFrameUrl) ?: activeFrameUrl
                    }
                    SubcomposeAsyncImage(
                        model = activeModelUrl,
                        contentDescription = "Video Keyframe",
                        modifier = Modifier
                            .fillMaxSize()
                            .scale(if (isPlaying) motionScale else 1.0f),
                        contentScale = ContentScale.Crop,
                        loading = {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(32.dp),
                                    color = NeonCyan,
                                    strokeWidth = 2.5.dp
                                )
                            }
                        },
                        error = {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Brush.radialGradient(listOf(Color(0xFF1E1B4B), Color(0xFF030712))))
                                    .clickable { retryTick++ },
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(Icons.Default.Videocam, contentDescription = null, tint = NeonCyan, modifier = Modifier.size(36.dp))
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text("Preview image unavailable • Tap to retry", color = TextSecondary, fontSize = 11.sp)
                                }
                            }
                        }
                    )
                }

                if (isPlaying && !hasHyperframesPlayer) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val y = size.height * scanOffset
                        drawLine(
                            brush = Brush.horizontalGradient(listOf(Color.Transparent, NeonCyan, NeonPurple, Color.Transparent)),
                            start = androidx.compose.ui.geometry.Offset(0f, y),
                            end = androidx.compose.ui.geometry.Offset(size.width, y),
                            strokeWidth = 2.5f
                        )
                    }
                }

                if (isVideoBuffering && playableVideoUri != null && !videoPlaybackFailed) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(34.dp),
                            color = NeonCyan,
                            strokeWidth = 2.5.dp
                        )
                    }
                }

                if (!isPlaying && !hasHyperframesPlayer) {
                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.65f))
                            .border(1.5.dp, NeonCyan, CircleShape)
                            .align(Alignment.Center),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = "Play",
                            tint = NeonCyan,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (!hasHyperframesPlayer) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(
                                    when {
                                        isVideoBuffering && playableVideoUri != null && !videoPlaybackFailed -> NeonPurple.copy(alpha = 0.85f)
                                        isPlaying -> NeonRose.copy(alpha = 0.85f)
                                        else -> Color.Black.copy(alpha = 0.6f)
                                    }
                                )
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = when {
                                    isVideoBuffering && playableVideoUri != null && !videoPlaybackFailed -> "⏳ BUFFERING"
                                    !isPlaying -> "PAUSED"
                                    playableVideoUri != null -> "▶ MP4 LIVE"
                                    else -> "STORYBOARD"
                                },
                                color = Color.White,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    } else {
                        Spacer(modifier = Modifier.width(1.dp))
                    }

                    val expandTarget = allPlayableFrames.firstOrNull()
                    if (onExpand != null && !expandTarget.isNullOrBlank()) {
                        IconButton(
                            onClick = { onExpand(expandTarget) },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.6f))
                                .testTag("video_fullscreen_button")
                        ) {
                            Icon(Icons.Default.Fullscreen, contentDescription = "Fullscreen", tint = Color.White, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }

            if (parsed.shots.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    parsed.shots.forEach { shot ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFF131B2E))
                                .border(0.7.dp, NeonPurple.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "${shot.index}. ${shot.title} • ${shot.cameraMove}",
                                color = TextSecondary,
                                fontSize = 9.5.sp,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            val progress = if (playableVideoUri != null || hasHyperframesPlayer) {
                (currentSeconds.toFloat() / durationTotalSeconds.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
            } else if (allPlayableFrames.size > 1) {
                ((activeKeyframeIndex + 1).toFloat() / allPlayableFrames.size.toFloat()).coerceIn(0f, 1f)
            } else {
                1f
            }
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp)),
                color = NeonCyan,
                trackColor = Color(0xFF1E283F)
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { isPlaying = !isPlaying },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF131B2E))
                            .testTag("video_play_pause_button")
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = "Toggle Play",
                            tint = NeonCyan,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    if (hasHyperframesPlayer) {
                        Spacer(modifier = Modifier.width(4.dp))
                        IconButton(
                            onClick = {
                                nextShotTrigger++
                                val step = (durationTotalSeconds / parsed.shots.size.coerceAtLeast(1)).coerceAtLeast(1)
                                currentSeconds = (currentSeconds + step) % durationTotalSeconds.coerceAtLeast(1)
                            },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF131B2E))
                                .testTag("video_next_shot_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.SkipNext,
                                contentDescription = "Next Scene",
                                tint = NeonPurple,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    val statusOrTimeLabel = when {
                        playableVideoUri != null || hasHyperframesPlayer -> {
                            val curStr = String.format(Locale.US, "%d:%02d", currentSeconds / 60, currentSeconds % 60)
                            val totStr = String.format(Locale.US, "%d:%02d", durationTotalSeconds / 60, durationTotalSeconds % 60)
                            "$curStr / $totStr"
                        }
                        allPlayableFrames.size > 1 -> "Keyframe ${(activeKeyframeIndex % allPlayableFrames.size) + 1}/${allPlayableFrames.size}"
                        else -> "Storyboard Preview"
                    }
                    Text(
                        text = statusOrTimeLabel,
                        color = TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                if (hasHyperframesPlayer) {
                    IconButton(
                        onClick = {
                            runCatching {
                                val bytes = hyperframesHtml.toByteArray(Charsets.UTF_8)
                                try {
                                    EncryptedVaultStorage.storeEncryptedBytes(
                                        context = context,
                                        folder = ExportPaths.GENERATED_VIDEOS,
                                        originalName = StorageHelper.sanitizeFileName("${title}_${System.currentTimeMillis()}.html"),
                                        mimeType = "text/html",
                                        plaintextBytes = bytes
                                    )
                                } finally {
                                    bytes.fill(0)
                                }
                            }.onSuccess { savedFile ->
                                Toast.makeText(context, "Saved Hyperframes Vault: ${savedFile.name}", Toast.LENGTH_SHORT).show()
                            }.onFailure { err ->
                                Toast.makeText(context, "Save failed: ${err.message}", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF131B2E))
                            .testTag("video_save_hyperframes_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Download,
                            contentDescription = "Save Hyperframes Bundle",
                            tint = NeonGreen,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                } else {
                    Text(
                        text = if (playableVideoUri != null) "Tap to play/pause" else "Tap to animate motion",
                        color = TextSecondary,
                        fontSize = 10.sp
                    )
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun HyperframesWebViewStage(
    html: String,
    isPlaying: Boolean,
    nextShotTrigger: Int,
    modifier: Modifier = Modifier
) {
    var lastShotTrigger by remember(html) { mutableIntStateOf(0) }
    AndroidView(
        factory = { ctx ->
            WebView(ctx).apply {
                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = false
                    allowFileAccess = false
                    allowContentAccess = false
                    blockNetworkLoads = true
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    @Suppress("DEPRECATION")
                    allowFileAccessFromFileURLs = false
                    @Suppress("DEPRECATION")
                    allowUniversalAccessFromFileURLs = false
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = true
                    @Suppress("DEPRECATION")
                    override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean = true
                }
                setBackgroundColor(0xFF040711.toInt())
                loadDataWithBaseURL("https://local.ayra.render", html, "text/html", "UTF-8", null)
            }
        },
        update = { webView ->
            webView.evaluateJavascript("window.hyperframesSetPlaying && window.hyperframesSetPlaying($isPlaying);", null)
            if (nextShotTrigger != lastShotTrigger) {
                lastShotTrigger = nextShotTrigger
                webView.evaluateJavascript("window.hyperframesNextShot && window.hyperframesNextShot();", null)
            }
        },
        onRelease = { webView ->
            webView.stopLoading()
            webView.destroy()
        },
        modifier = modifier
    )
}
