package app.yinyu

import android.graphics.BitmapFactory
import android.app.Activity
import android.graphics.Color as AndroidColor
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.yinyu.core.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToLong
import kotlin.math.abs

@Composable
internal fun NowPlayingScreen(
    controller: MediaController,
    tracks: List<Track>,
    loadArtwork: suspend (Track) -> ImageBitmap?,
    loadOriginalArtwork: suspend (Track) -> ByteArray?,
    loadLyrics: suspend (Track) -> String?,
    options: UiOptions,
    lyricsMode: Boolean,
    onLyricsModeChange: (Boolean) -> Unit,
    coverOpacity: () -> Float,
    headerOpacity: () -> Float,
    onMainArtworkBounds: (() -> Rect) -> Unit,
    fallbackArtwork: ImageBitmap?,
    onPlaybackModeChange: (String) -> Unit,
    onQueueOpen: () -> Unit,
    onSwipeDown: (Float) -> Unit,
    onSwipeEnd: (Float, Long) -> Unit,
    onClose: () -> Unit,
) {
    var mediaId by remember(controller) { mutableStateOf(controller.currentMediaItem?.mediaId) }
    var playing by remember(controller) { mutableStateOf(controller.isPlaying) }
    var positionMs by remember(controller) { mutableLongStateOf(controller.currentPosition.coerceAtLeast(0L)) }
    var durationMs by remember(controller) { mutableLongStateOf(controller.duration.coerceAtLeast(0L)) }
    var canSeek by remember(controller) {
        mutableStateOf(controller.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
    }
    var queueRevision by remember(controller) { mutableIntStateOf(0) }
    var seekError by remember(mediaId) { mutableStateOf<String?>(null) }
    var artwork by remember(mediaId) { mutableStateOf<ImageBitmap?>(null) }
    var expandedArtwork by remember(mediaId) { mutableStateOf(false) }
    var fullArtwork by remember(mediaId) { mutableStateOf<ImageBitmap?>(null) }
    var artworkZoom by remember(mediaId) { mutableFloatStateOf(1f) }
    var artworkPan by remember(mediaId) { mutableStateOf(Offset.Zero) }
    val hostView = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentLyricsMode by rememberUpdatedState(lyricsMode)
    val currentLyricsModeChange by rememberUpdatedState(onLyricsModeChange)
    val track = remember(tracks, mediaId) {
        val id = mediaId?.toLongOrNull()
        tracks.firstOrNull { it.id == id }
    }
    var parsedLyrics by remember(mediaId, track?.lyricsOffsetMs) {
        mutableStateOf<List<LyricLine>>(emptyList())
    }
    var lyricsLoaded by remember(mediaId, track?.lyricsOffsetMs) { mutableStateOf(false) }
    val title = track?.title ?: controller.mediaMetadata.title?.toString().orEmpty()
    val artist = track?.artist?.ifBlank { "未知艺术家" }
        ?: controller.mediaMetadata.artist?.toString().orEmpty().ifBlank { "未知艺术家" }
    val duration = durationMs.takeIf { it > 0 } ?: track?.durationMs?.takeIf { it > 0 } ?: 0L
    DisposableEffect(controller) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                mediaId = player.currentMediaItem?.mediaId
                playing = player.isPlaying
                positionMs = player.currentPosition.coerceAtLeast(0L)
                durationMs = player.duration.coerceAtLeast(0L)
                canSeek = player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                if (events.contains(Player.EVENT_TIMELINE_CHANGED)) queueRevision++
            }
        }
        controller.addListener(listener)
        onDispose { controller.removeListener(listener) }
    }
    LaunchedEffect(controller, mediaId, lifecycle, playing) {
        if (!playing) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                positionMs = controller.currentPosition.coerceAtLeast(0L)
                delay(100)
            }
        }
    }
    LaunchedEffect(track?.id, track?.cacheKey, track?.artworkVersion, track?.artworkUri,
        track?.sizeBytes, track?.dateModifiedSeconds) {
        artwork = track?.let { loadArtwork(it) }
    }
    val highDetailArtwork by remember(mediaId) { derivedStateOf { artworkZoom > 1.5f } }
    LaunchedEffect(expandedArtwork, track?.id, highDetailArtwork) {
        if (expandedArtwork && track != null) {
            fullArtwork = loadOriginalArtwork(track)?.let {
                decodeArtwork(it, if (highDetailArtwork) 4096 else 1280)
            }
        } else {
            fullArtwork = null
        }
    }
    LaunchedEffect(track?.id, track?.lyricsOffsetMs) {
        if (track != null) {
            val text = loadLyrics(track)
            parsedLyrics = withContext(Dispatchers.Default) { parseLyrics(text, track.lyricsOffsetMs) }
            lyricsLoaded = true
        }
    }
    LaunchedEffect(seekError) {
        if (seekError != null) {
            delay(2_500)
            seekError = null
        }
    }
    val currentLineIndex by remember(mediaId, parsedLyrics) {
        derivedStateOf { activeLyricIndex(parsedLyrics, positionMs) }
    }
    val currentLine = parsedLyrics.getOrNull(currentLineIndex)?.text.orEmpty()
    val nextLine = parsedLyrics.getOrNull(currentLineIndex + 1)
        ?.takeIf { it.timeMs != null }?.text.orEmpty()
    val hasPrevious = run { queueRevision; controller.currentMediaItemIndex > 0 }
    val hasNext = run { queueRevision; controller.hasNextMediaItem() }
    fun closeExpandedArtwork() {
        expandedArtwork = false
        artworkZoom = 1f
        artworkPan = Offset.Zero
    }
    BackHandler(expandedArtwork) { closeExpandedArtwork() }

    val lyricTransition by animateFloatAsState(
        targetValue = if (lyricsMode) 1f else 0f,
        animationSpec = tween(520, easing = FastOutSlowInEasing),
        label = "封面与歌词切换",
    )
    val density = LocalDensity.current
    var headerHeightPx by remember { mutableIntStateOf(0) }

    val coverBackground = options.playerBackground == "cover"
    val displayImage = artwork ?: fallbackArtwork
    val originalSurface = MaterialTheme.colorScheme.surface
    val originalScheme = MaterialTheme.colorScheme
    val activity = LocalContext.current as? Activity
    DisposableEffect(activity, coverBackground, originalScheme) {
        val window = activity?.window
        val insets = window?.decorView?.let { WindowCompat.getInsetsController(window, it) }
        if (coverBackground) {
            insets?.isAppearanceLightStatusBars = false
            insets?.isAppearanceLightNavigationBars = false
        }
        onDispose {
            val light = originalScheme.background.luminance() > 0.5f
            insets?.isAppearanceLightStatusBars = light
            insets?.isAppearanceLightNavigationBars = light
        }
    }
    MaterialTheme(colorScheme = if (coverBackground) PlayerColors else originalScheme) {
    Box(Modifier.fillMaxSize()) {
    if (coverBackground) CoverBackdrop(displayImage)
    Surface(Modifier.fillMaxSize(), color = if (coverBackground) Color.Transparent else originalSurface,
        contentColor = MaterialTheme.colorScheme.onSurface) {
        Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Column(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxWidth().onSizeChanged { headerHeightPx = it.height }
                    .swipeDownToClose(onSwipeDown, onSwipeEnd)
                    .padding(start = 24.dp, end = 24.dp, top = 8.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        PlayerButton(Glyph.Down, "收起播放页", iconSize = 25.dp, onClick = onClose)
                        Column(Modifier.weight(1f).graphicsLayer { alpha = headerOpacity() },
                            verticalArrangement = Arrangement.spacedBy(0.dp)) {
                            Text(title.ifBlank { "未知歌曲" },
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(artist, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                    val areaWidth = constraints.maxWidth.toFloat()
                    val areaHeight = constraints.maxHeight.toFloat()
                    val largeSize = minOf(maxWidth - 52.dp, maxHeight - 64.dp, 360.dp).coerceAtLeast(1.dp)
                    val smallSize = minOf(104.dp, maxHeight * 0.24f, largeSize)
                    val largePx = with(density) { largeSize.toPx() }
                    val smallPx = with(density) { smallSize.toPx() }
                    val coverStartX = (areaWidth - largePx) / 2f
                    val coverStartY = ((areaHeight - largePx - with(density) { 64.dp.toPx() })
                        * 0.46f).coerceAtLeast(0f)
                    val coverEndX = (areaWidth - smallPx) / 2f
                    val coverEndY = with(density) { 12.dp.toPx() }
                    val mainArtworkBounds = Rect(
                        coverStartX,
                        WindowInsets.statusBars.getTop(density) + headerHeightPx + coverStartY,
                        coverStartX + largePx,
                        WindowInsets.statusBars.getTop(density) + headerHeightPx + coverStartY + largePx,
                    )
                    val smallArtworkBounds = Rect(
                        coverEndX,
                        WindowInsets.statusBars.getTop(density) + headerHeightPx + coverEndY,
                        coverEndX + smallPx,
                        WindowInsets.statusBars.getTop(density) + headerHeightPx + coverEndY + smallPx,
                    )
                    // Read the transition in the drawing layer, without recomposing the player on every frame.
                    val artworkBounds = remember(mainArtworkBounds, smallArtworkBounds) {
                        { androidx.compose.ui.geometry.lerp(mainArtworkBounds, smallArtworkBounds, lyricTransition) }
                    }
                    LaunchedEffect(artworkBounds, headerHeightPx) {
                        if (headerHeightPx > 0) onMainArtworkBounds(artworkBounds)
                    }
                    val lyricsVisible by remember { derivedStateOf { lyricTransition > 0f } }
                    val coverBottom = with(density) { coverStartY.toDp() } + largeSize
                    // Behind the artwork so a pointer hits only one drag handler. Leave the
                    // lyric list and everything below the cover to their own gestures.
                    if (!lyricsMode && !lyricsVisible) {
                        Spacer(Modifier.fillMaxWidth().height(coverBottom)
                            .swipeDownToClose(onSwipeDown, onSwipeEnd))
                    }
                    if (lyricsMode || lyricsVisible) Box(Modifier.fillMaxSize()
                        .padding(horizontal = 24.dp)
                        .padding(top = smallSize + 30.dp, bottom = 14.dp)
                        .graphicsLayer {
                            alpha = ((lyricTransition - 0.18f) / 0.82f).coerceIn(0f, 1f)
                            translationY = (1f - lyricTransition) * 28.dp.toPx()
                        }, contentAlignment = Alignment.Center) {
                        LyricsPane(parsedLyrics, lyricsLoaded, currentLineIndex,
                            { positionMs }, options, lyricsMode) { timeMs ->
                            if (!controller.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) {
                                seekError = "当前歌曲暂不能跳转，请检查来源是否支持分段读取"
                                return@LyricsPane
                            }
                            val target = if (duration > 0) timeMs.coerceIn(0L, duration)
                                else timeMs.coerceAtLeast(0L)
                            positionMs = target
                            controller.seekTo(target)
                        }
                    }
                    Column(Modifier.fillMaxSize()
                        .padding(start = 24.dp, end = 24.dp, top = coverBottom).graphicsLayer {
                            alpha = (1f - lyricTransition * 2.2f).coerceIn(0f, 1f)
                            translationY = -lyricTransition * 20.dp.toPx()
                        }, horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically)) {
                        Text(currentLine.ifBlank { " " }, maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold)
                        Text(nextLine.ifBlank { " " }, maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall)
                    }
                    CoverArtwork(artwork = displayImage, size = largeSize, title = title,
                        onTap = { currentLyricsModeChange(!currentLyricsMode) },
                        onLongPress = { if (displayImage != null) expandedArtwork = true },
                        modifier = Modifier.graphicsLayer {
                            val progress = lyricTransition.coerceIn(0f, 1f)
                            val scale = 1f + (smallPx / largePx - 1f) * progress
                            transformOrigin = TransformOrigin(0f, 0f)
                            scaleX = scale
                            scaleY = scale
                            translationX = coverStartX + (coverEndX - coverStartX) * progress
                            translationY = coverStartY + (coverEndY - coverStartY) * progress
                            alpha = coverOpacity()
                        }.swipeDownToClose(
                            onDrag = { delta ->
                                val visualScale = 1f + (smallPx / largePx - 1f) * lyricTransition
                                onSwipeDown(delta * visualScale)
                            },
                            onEnd = { distance, duration ->
                                val visualScale = 1f + (smallPx / largePx - 1f) * lyricTransition
                                onSwipeEnd(distance * visualScale, duration)
                            },
                        ))
                }
                Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 18.dp)) {
                    seekError?.let {
                        Text(it, color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall)
                    }
                    PlayerProgress(mediaId, duration, canSeek, { positionMs }) { target ->
                        positionMs = target
                        controller.seekTo(target)
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically) {
                        val (modeGlyph, modeLabel) = when (options.playbackMode) {
                            "one" -> Glyph.One to "单曲循环"
                            "random" -> Glyph.Random to "随机播放"
                            else -> Glyph.Sequential to "顺序播放"
                        }
                        PlayerButton(modeGlyph, modeLabel, iconSize = 23.dp) {
                            onPlaybackModeChange(when (options.playbackMode) {
                                "sequential" -> "one"
                                "one" -> "random"
                                else -> "sequential"
                            })
                        }
                        PlayerButton(Glyph.Previous, "上一首", iconSize = 29.dp, enabled = hasPrevious) {
                            hostView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            controller.seekToPreviousMediaItem()
                        }
                        PlayerButton(if (playing) Glyph.Pause else Glyph.Play,
                            if (playing) "暂停" else "播放", size = 68.dp, iconSize = 33.dp,
                            fill = MaterialTheme.colorScheme.primary, tint = MaterialTheme.colorScheme.onPrimary) {
                            hostView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            if (playing) controller.pause() else {
                                if (controller.playbackState == Player.STATE_IDLE) controller.prepare()
                                controller.play()
                            }
                        }
                        PlayerButton(Glyph.Next, "下一首", iconSize = 29.dp, enabled = hasNext) {
                            hostView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            controller.seekToNextMediaItem()
                            if (controller.playbackState == Player.STATE_IDLE) controller.prepare()
                            controller.play()
                        }
                        PlayerButton(Glyph.Queue, "播放列表", iconSize = 25.dp, onClick = onQueueOpen)
                    }
                }
            }
        }
    }
    if (expandedArtwork) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)
            .clickable { closeExpandedArtwork() }, contentAlignment = Alignment.Center) {
            (fullArtwork ?: displayImage)?.let { image ->
                val ratio = image.width.toFloat() / image.height.coerceAtLeast(1)
                val fittedWidth = minOf(maxWidth - 24.dp, (maxHeight - 24.dp) * ratio)
                val fittedHeight = fittedWidth / ratio
                Image(image, contentDescription = "${title}的封面原图",
                    modifier = Modifier.size(fittedWidth, fittedHeight)
                        .graphicsLayer {
                            scaleX = artworkZoom
                            scaleY = artworkZoom
                            translationX = artworkPan.x
                            translationY = artworkPan.y
                        }
                        .pointerInput(image) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                artworkZoom = (artworkZoom * zoom).coerceIn(1f, 4f)
                                artworkPan = if (artworkZoom <= 1f) Offset.Zero else artworkPan + pan
                            }
                        }
                        .pointerInput(image) {
                            detectTapGestures(onTap = {}, onDoubleTap = {
                                artworkZoom = if (artworkZoom > 1f) 1f else 2f
                                artworkPan = Offset.Zero
                            })
                        }, contentScale = ContentScale.Fit)
            }
        }
    }
    }
    }
}

@Composable
private fun CoverBackdrop(image: ImageBitmap?) {
    val neutral = Color(0xFF272332)
    var tones by remember { mutableStateOf(neutral to neutral) }
    LaunchedEffect(image) {
        if (image == null) {
            tones = neutral to neutral
        } else {
            tones = withContext(Dispatchers.Default) {
                val bitmap = image.asAndroidBitmap()
                fun sample(from: Int, to: Int): Color {
                    var red = 0f
                    var green = 0f
                    var blue = 0f
                    var total = 0f
                    val hsv = FloatArray(3)
                    for (y in from until to step ((to - from) / 12).coerceAtLeast(1)) {
                        for (x in 0 until bitmap.width step (bitmap.width / 20).coerceAtLeast(1)) {
                            val pixel = bitmap.getPixel(x, y)
                            AndroidColor.colorToHSV(pixel, hsv)
                            val weight = (0.16f + hsv[1] * hsv[1]) * (0.25f + hsv[2])
                            red += AndroidColor.red(pixel) * weight
                            green += AndroidColor.green(pixel) * weight
                            blue += AndroidColor.blue(pixel) * weight
                            total += weight
                        }
                    }
                    if (total == 0f) return neutral
                    AndroidColor.RGBToHSV((red / total).toInt(), (green / total).toInt(),
                        (blue / total).toInt(), hsv)
                    hsv[1] = (hsv[1] * 1.3f).coerceAtMost(0.85f)
                    hsv[2] = (hsv[2] * 0.62f).coerceIn(0.16f, 0.40f)
                    return Color(AndroidColor.HSVToColor(hsv))
                }
                sample(0, (bitmap.height * 2 / 3).coerceAtLeast(1)) to
                    sample(bitmap.height / 3, bitmap.height)
            }
        }
    }
    val top by androidx.compose.animation.animateColorAsState(tones.first, tween(380), label = "封面上色")
    val bottom by androidx.compose.animation.animateColorAsState(tones.second, tween(380), label = "封面下色")
    Box(Modifier.fillMaxSize().drawWithCache {
        val gradient = Brush.verticalGradient(0f to lerp(top, Color.Black, 0.24f),
            0.38f to top, 0.72f to bottom, 1f to lerp(bottom, Color.Black, 0.44f))
        onDrawBehind { drawRect(gradient) }
    })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayerProgress(mediaId: String?, duration: Long, canSeek: Boolean,
    position: () -> Long, onSeek: (Long) -> Unit) {
    var drag by remember(mediaId) { mutableStateOf<Float?>(null) }
    val elapsed = position()
    val fraction = if (duration > 0L) (elapsed.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val displayedTime = drag?.let { (it * duration).roundToLong() } ?: elapsed
    val active = MaterialTheme.colorScheme.primary
    val inactive = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f)
    val caption = MaterialTheme.colorScheme.onSurfaceVariant
    // Only invalidate the seek track while interpolating between player samples.
    val animated by animateFloatAsState(fraction,
        animationSpec = tween(100, easing = LinearEasing), label = "播放进度")
    Slider(value = drag ?: fraction, onValueChange = { drag = it },
        onValueChangeFinished = {
            drag?.let { onSeek((it * duration).roundToLong()) }
            drag = null
        }, enabled = duration > 0 && canSeek, modifier = Modifier.fillMaxWidth(),
        thumb = { Spacer(Modifier.size(12.dp)) },
        track = {
            Canvas(Modifier.fillMaxWidth().height(14.dp)) {
                val end = size.width * (drag ?: animated)
                val stroke = if (drag != null) 6.dp.toPx() else 4.dp.toPx()
                val start = Offset(0f, center.y)
                val point = Offset(end, center.y)
                drawLine(inactive, start, Offset(size.width, center.y), stroke,
                    cap = androidx.compose.ui.graphics.StrokeCap.Round)
                drawLine(active, start, point, stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round)
                drawCircle(active, if (drag == null) 5.dp.toPx() else 7.dp.toPx(), point)
            }
        })
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(remember(displayedTime / 1000) { formatPlaybackTime(displayedTime) },
            style = MaterialTheme.typography.labelMedium, color = caption)
        Text(remember(duration) { formatPlaybackTime(duration) },
            style = MaterialTheme.typography.labelMedium, color = caption)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlaybackQueueSheet(controller: MediaController?, onDismiss: () -> Unit) {
    var revision by remember(controller) { mutableIntStateOf(0) }
    if (controller != null) DisposableEffect(controller) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.contains(Player.EVENT_TIMELINE_CHANGED) ||
                    events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) revision++
            }
        }
        controller.addListener(listener)
        onDispose { controller.removeListener(listener) }
    }
    val items = remember(controller, revision) {
        if (controller == null) emptyList() else
            (0 until controller.mediaItemCount).map(controller::getMediaItemAt)
    }
    val current = controller?.currentMediaItemIndex ?: -1
    ModalBottomSheet(onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp)) {
            Text("播放队列 · ${items.size} 首", style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold)
            Text("向下轻扫以返回", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            if (items.isEmpty()) Text("播放队列为空", modifier = Modifier.padding(vertical = 20.dp))
            val queueState = rememberLazyListState(initialFirstVisibleItemIndex = current.coerceAtLeast(0))
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 550.dp), state = queueState) {
                itemsIndexed(items) { index, item ->
                    val queued = item.mediaMetadata.extras?.getBoolean("yinyu.queued") == true
                    val selected = index == current
                    val accent = MaterialTheme.colorScheme.primary
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp))
                        .background(if (selected) accent.copy(alpha = 0.10f) else Color.Transparent)
                        .clickable {
                        controller?.seekToDefaultPosition(index)
                        if (controller?.playbackState == Player.STATE_IDLE) controller.prepare()
                        controller?.play()
                        onDismiss()
                    }.padding(vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.width(48.dp), contentAlignment = Alignment.Center) {
                            if (selected) androidx.compose.material3.Icon(Glyph.Playing.image, "当前歌曲",
                                Modifier.size(20.dp), tint = accent)
                            else Text("${index + 1}", style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Column(Modifier.weight(1f).padding(end = 10.dp)) {
                            Text(item.mediaMetadata.title?.toString().orEmpty().ifBlank { "未知歌曲" },
                                color = if (selected) accent else MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOfNotNull(item.mediaMetadata.artist?.toString(),
                                if (queued) "手动加入" else null).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

internal data class LyricSegment(val timeMs: Long, val text: String)
internal data class LyricLine(
    val timeMs: Long?,
    val text: String,
    val translation: String? = null,
    val segments: List<LyricSegment> = emptyList(),
)

// Timed rows are ordered by parseLyrics. Choose the last row at or before the playhead.
internal fun activeLyricIndex(lines: List<LyricLine>, position: Long): Int {
    if (lines.firstOrNull()?.timeMs == null) return -1
    var low = 0
    var high = lines.size
    while (low < high) {
        val mid = (low + high) ushr 1
        if ((lines[mid].timeMs ?: Long.MAX_VALUE) <= position) low = mid + 1 else high = mid
    }
    return low - 1
}

@Composable
internal fun LyricsPane(lines: List<LyricLine>, loaded: Boolean, active: Int, position: () -> Long,
    options: UiOptions, interactive: Boolean,
    listState: LazyListState = rememberLazyListState(initialFirstVisibleItemIndex = active.coerceAtLeast(0)),
    onSeek: (Long) -> Unit) {
    val timed = lines.firstOrNull()?.timeMs != null
    // Timed lists have an empty first slot. Row N + 1 holds lyric N, so aligning
    // row N with the top always leaves exactly one preceding lyric (or the slot).
    val leadingSlots = if (timed) 1 else 0
    val anchor = (active + leadingSlots - 1).coerceAtLeast(0)
    var following by remember(lines) { mutableStateOf(true) }
    var wasVisible by remember(lines) { mutableStateOf(false) }
    // During a manual drag, preview the timed row nearest the middle of the viewport.
    val previewIndex by remember(lines, listState) {
        derivedStateOf {
            val layout = listState.layoutInfo
            val middle = (layout.viewportStartOffset + layout.viewportEndOffset) / 2
            layout.visibleItemsInfo.asSequence()
                .filter { it.index - leadingSlots in lines.indices }
                .minByOrNull { abs(it.offset + it.size / 2 - middle) }
                ?.let { it.index - leadingSlots }
        }
    }
    val manualScroll = remember(lines) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput) following = false
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(lines, anchor, loaded, following, interactive) {
        if (!interactive) {
            wasVisible = false
        } else if (loaded && following && lines.isNotEmpty()) {
            val distance = abs(anchor - listState.firstVisibleItemIndex)
            if (distance != 0 || listState.firstVisibleItemScrollOffset != 0) {
                if (wasVisible && distance <= 3) listState.animateScrollToItem(anchor)
                else listState.scrollToItem(anchor)
            }
            wasVisible = true
        }
    }
    when {
        !loaded -> Text("正在查找歌词…", color = MaterialTheme.colorScheme.onSurfaceVariant)
        lines.isEmpty() -> Text("暂无歌词", color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        else -> BoxWithConstraints(Modifier.fillMaxSize()) {
            val primary = MaterialTheme.colorScheme.primary
            val muted = MaterialTheme.colorScheme.onSurfaceVariant
            val cover = options.playerBackground == "cover"
            val gap = 18.dp
            val topInset = 4.dp
            val rowHeight = with(LocalDensity.current) { (options.lyricsFontSp + 10).sp.toDp() } + 12.dp
            // Let even the final line reach slot two on a tall screen.
            val tail = if (timed) (maxHeight - topInset - rowHeight * 2 - gap).coerceAtLeast(32.dp)
                else 32.dp
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().nestedScroll(manualScroll),
                userScrollEnabled = interactive,
                contentPadding = PaddingValues(top = topInset, bottom = tail),
                horizontalAlignment = if (options.lyricsCentered) Alignment.CenterHorizontally
                    else Alignment.Start,
                verticalArrangement = Arrangement.spacedBy(gap),
            ) {
                if (timed) item(key = "lyric-start") { Spacer(Modifier.height(rowHeight)) }
                itemsIndexed(lines) { index, line ->
                    val current = index == active
                    val secondary = when {
                        !timed -> muted
                        cover -> Color.White.copy(alpha = if (index < active) 0.60f else 0.74f)
                        else -> muted.copy(alpha = if (index < active) 0.84f else 0.96f)
                    }
                    val emphasis by animateFloatAsState(if (current) 1f else 0f,
                        animationSpec = tween(200), label = "当前歌词强调")
                    Column(Modifier.fillMaxWidth()
                        .drawBehind {
                            if (emphasis > 0f) {
                                drawRoundRect(primary.copy(alpha = emphasis * if (cover) 0.12f else 0.09f),
                                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(14.dp.toPx()))
                            }
                        }
                        .semantics { if (timed) selected = current }
                        .clickable(enabled = interactive && line.timeMs != null) {
                            line.timeMs?.let(onSeek)
                            following = true
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalAlignment = if (options.lyricsCentered) Alignment.CenterHorizontally
                            else Alignment.Start) {
                        val translationOnly = options.lyricsTranslation == "translation" && line.translation != null
                        val lyric = if (translationOnly) {
                            androidx.compose.ui.text.AnnotatedString(requireNotNull(line.translation))
                        } else {
                            val segmentTime = if (current && line.segments.isNotEmpty()) {
                                val time by remember(line, position) {
                                    derivedStateOf {
                                        val now = position()
                                        line.segments.lastOrNull { it.timeMs <= now }?.timeMs ?: -1L
                                    }
                                }
                                time
                            } else -1L
                            lyricDisplayText(line, current, segmentTime, primary, secondary)
                        }
                        Text(lyric,
                            style = MaterialTheme.typography.bodyLarge.copy(lineBreak = LineBreak.Heading),
                            fontSize = (options.lyricsFontSp + if (current) 2 else 0).sp,
                            lineHeight = (options.lyricsFontSp + 10).sp,
                            fontWeight = when {
                                current && options.lyricsBold -> FontWeight.ExtraBold
                                current -> FontWeight.SemiBold
                                options.lyricsBold -> FontWeight.Bold
                                else -> FontWeight.Normal
                            },
                            color = if (current) primary else secondary,
                            textAlign = if (options.lyricsCentered) TextAlign.Center else TextAlign.Start)
                        if (options.lyricsTranslation == "both" && line.translation != null) {
                            Spacer(Modifier.height(8.dp))
                            Text(line.translation,
                                style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Heading),
                                fontSize = (options.lyricsFontSp - 2).coerceAtLeast(14).sp,
                                lineHeight = (options.lyricsFontSp + 3).sp,
                                color = if (current) primary.copy(alpha = 0.90f) else secondary,
                                textAlign = if (options.lyricsCentered) TextAlign.Center else TextAlign.Start)
                        }
                    }
                }
            }
            if (options.playerBackground != "cover")
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(24.dp)
                    .background(Brush.verticalGradient(listOf(Color.Transparent,
                        MaterialTheme.colorScheme.surface))))
            if (!following && timed) {
                val preview = previewIndex?.let(lines::getOrNull)
                Surface(Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shadowElevation = 6.dp) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        if (preview?.timeMs != null) {
                            Text("${formatPlaybackTime(preview.timeMs)}  ${preview.text}",
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall)
                        }
                        Row(Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { following = true }) { Text("回到当前歌词") }
                            FilledTonalButton(onClick = {
                                preview?.timeMs?.let(onSeek)
                                following = true
                            }, enabled = preview?.timeMs != null) { Text("播放此处") }
                        }
                    }
                }
            }
        }
    }
}

private fun lyricDisplayText(
    line: LyricLine, active: Boolean, positionMs: Long, primary: Color, secondary: Color,
) = buildAnnotatedString {
    if (!active || line.segments.isEmpty()) append(line.text)
    else line.segments.forEach { segment ->
        withStyle(SpanStyle(color = if (positionMs >= segment.timeMs) primary else secondary)) {
            append(segment.text)
        }
    }
}

internal fun parseLyrics(raw: String?, userOffsetMs: Long = 0L): List<LyricLine> {
    if (raw.isNullOrBlank()) return emptyList()
    val timestamp = Regex("\\[(\\d{1,2}):(\\d{2})(?:[.:](\\d{1,3}))?]")
    val wordTimestamp = Regex("<(\\d{1,2}):(\\d{2})(?:[.:](\\d{1,3}))?>")
    val offset = (Regex("(?im)^\\[offset:([+-]?\\d+)]").find(raw)
        ?.groupValues?.get(1)?.toLongOrNull() ?: 0L) + userOffsetMs
    val translatedRow = Regex("(?s)^(.*?)\\s*\\(翻译[:：]\\s*(.*?)\\)$")
    val timed = mutableListOf<LyricLine>()
    raw.lineSequence().forEach { row ->
        val matches = timestamp.findAll(row).toList()
        if (matches.isEmpty()) return@forEach
        val content = timestamp.replace(row, "").trim()
        if (content.isBlank()) return@forEach
        val words = wordTimestamp.findAll(content).toList()
        val segments = if (matches.size == 1 && words.isNotEmpty()) words.mapIndexedNotNull { index, match ->
            val start = match.lyricTimeMs(offset) ?: return@mapIndexedNotNull null
            val end = words.getOrNull(index + 1)?.range?.first ?: content.length
            val word = content.substring(match.range.last + 1, end)
            if (word.isEmpty()) null else LyricSegment(start, word)
        } else emptyList()
        val plain = wordTimestamp.replace(content, "").trim()
        if (plain.isBlank()) return@forEach
        val translated = translatedRow.matchEntire(plain)
        val inlineTranslation = if (translated == null) splitInlineChineseTranslation(plain) else null
        val original = translated?.groupValues?.get(1)?.trim() ?: inlineTranslation?.first ?: plain
        val translation = translated?.groupValues?.get(2)?.trim() ?: inlineTranslation?.second
        matches.forEach { match ->
            val time = match.lyricTimeMs(offset) ?: return@forEach
            timed += LyricLine(time, original, translation, segments)
        }
    }
    if (timed.isNotEmpty()) {
        // Two LRC rows at one timestamp commonly carry the original and translation.
        return timed.groupBy { it.timeMs }.values.flatMap { group ->
            if (group.size == 2 && group[0].translation == null &&
                group[0].text != group[1].text)
                listOf(group[0].copy(translation = group[1].text))
            else group
        }.sortedBy { it.timeMs }
    }
    return raw.lineSequence().map(String::trim)
        .filter { it.isNotEmpty() && !it.startsWith("[") }
        .take(300).map { LyricLine(null, it) }.toList()
}

private fun splitInlineChineseTranslation(value: String): Pair<String, String>? {
    val start = value.indexOfFirst { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }
    if (start <= 0) return null
    val original = value.substring(0, start).trim()
    val translated = value.substring(start).trim()
    if (original.length < 4 || translated.isBlank() ||
        original.none { it in 'A'..'Z' || it in 'a'..'z' }) return null
    return original to translated
}

private fun MatchResult.lyricTimeMs(offset: Long): Long? {
    val minutes = groupValues[1].toLongOrNull() ?: return null
    val seconds = groupValues[2].toLongOrNull()?.takeIf { it < 60 } ?: return null
    val fraction = groupValues[3]
    val millis = when (fraction.length) {
        1 -> fraction.toLong() * 100
        2 -> fraction.toLong() * 10
        3 -> fraction.toLong()
        else -> 0L
    }
    return ((minutes * 60 + seconds) * 1000 + millis + offset).coerceAtLeast(0L)
}

@Composable
internal fun CoverArtwork(artwork: ImageBitmap?, size: androidx.compose.ui.unit.Dp, title: String,
    onTap: () -> Unit, onLongPress: () -> Unit, modifier: Modifier = Modifier) {
    val start = MaterialTheme.colorScheme.primaryContainer
    val end = MaterialTheme.colorScheme.tertiaryContainer
    val currentTap by rememberUpdatedState(onTap)
    val currentLongPress by rememberUpdatedState(onLongPress)
    Surface(modifier.size(size).pointerInput(Unit) {
        detectTapGestures(onTap = { currentTap() }, onLongPress = { currentLongPress() })
    }, shape = RoundedCornerShape(24.dp), shadowElevation = 8.dp) {
        if (artwork != null) {
            Image(artwork, contentDescription = "${title}的封面，点击查看歌词",
                contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Box(
                Modifier.fillMaxSize().background(Brush.linearGradient(listOf(start, end))),
                contentAlignment = Alignment.Center,
            ) {
                Text("♫", fontSize = 72.sp, color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }
    }
}

@Composable
internal fun Modifier.swipeDownToClose(onDrag: (Float) -> Unit,
    onEnd: (Float, Long) -> Unit): Modifier {
    val currentDrag by rememberUpdatedState(onDrag)
    val currentEnd by rememberUpdatedState(onEnd)
    return pointerInput(Unit) {
    var downwardDrag = 0f
    var startedAt = 0L
    detectVerticalDragGestures(
        onDragStart = {
            downwardDrag = 0f
            startedAt = android.os.SystemClock.uptimeMillis()
        },
        onVerticalDrag = { change, delta ->
            downwardDrag = (downwardDrag + delta).coerceAtLeast(0f)
            currentDrag(delta)
            change.consume()
        },
        onDragEnd = { currentEnd(downwardDrag, android.os.SystemClock.uptimeMillis() - startedAt) },
        onDragCancel = { currentEnd(downwardDrag, Long.MAX_VALUE) },
    )
    }
}

internal suspend fun decodeArtwork(bytes: ByteArray, maxDimension: Int = 900): ImageBitmap? = withContext(Dispatchers.Default) {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    var sample = 1
    while (options.outWidth / sample > maxDimension || options.outHeight / sample > maxDimension) sample *= 2
    options.inJustDecodeBounds = false
    options.inSampleSize = sample
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.also { it.prepareToDraw() }?.asImageBitmap()
}

private fun formatPlaybackTime(milliseconds: Long): String {
    val seconds = milliseconds.coerceAtLeast(0L) / 1000
    return "%d:%02d".format(seconds / 60, seconds % 60)
}
