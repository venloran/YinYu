package app.yinyu

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.ViewTreeObserver
import android.provider.MediaStore
import android.provider.Settings
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.result.IntentSenderRequest
import android.content.Intent
import android.view.HapticFeedbackConstants
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.yinyu.core.model.Track
import app.yinyu.core.data.WebDavDraft
import app.yinyu.core.data.WebDavDirectory
import app.yinyu.core.data.WebDavAddResult
import app.yinyu.core.data.WebDavScanProgress
import app.yinyu.core.data.SourceEntity
import app.yinyu.playback.PlaybackService
import app.yinyu.playback.CacheStats
import app.yinyu.playback.PlaybackCache
import app.yinyu.playback.PinTask
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.lifecycle.lifecycleScope

class MainActivity : ComponentActivity() {
    private val model by viewModels<LibraryViewModel> { LibraryViewModel.factory(application as YinYuApplication) }
    private val uiPreferences by lazy { (application as YinYuApplication).uiPreferences }
    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasAudioPermission.value = granted
        if (granted) model.scanLocal(uiPreferences.options.value.ignoreShortAudio)
    }
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private val hasAudioPermission = mutableStateOf(false)
    private val controllerState = mutableStateOf<MediaController?>(null)
    private var controllerFuture: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null
    @Volatile private var homeReady = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Keep the system splash until Compose has a real library snapshot to draw.
        // Removing it from a Compose SideEffect exposes one empty frame on cold start.
        window.decorView.viewTreeObserver.addOnPreDrawListener(
            object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (!homeReady) return false
                    window.decorView.viewTreeObserver.removeOnPreDrawListener(this)
                    return true
                }
            },
        )
        hasAudioPermission.value = checkAudioPermission()
        setContent {
            val displayOptions by uiPreferences.options.collectAsStateWithLifecycle()
            val library by model.librarySnapshot.collectAsStateWithLifecycle()
            val dark = when (displayOptions.themeMode) {
                "dark" -> true
                "light" -> false
                else -> isSystemInDarkTheme()
            }
            YinYuTheme(dark) {
                val background = MaterialTheme.colorScheme.background.toArgb()
                DisposableEffect(dark, background) {
                    window.statusBarColor = background
                    window.navigationBarColor = background
                    window.isNavigationBarContrastEnforced = false
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !dark
                        isAppearanceLightNavigationBars = !dark
                    }
                    onDispose { }
                }
                Surface(color = MaterialTheme.colorScheme.background,
                    modifier = Modifier.fillMaxSize()) {
                    val snapshot = library
                    if (snapshot != null) {
                        LibraryScreen(
                            model = model,
                            library = snapshot,
                            permissionGranted = hasAudioPermission.value,
                            requestPermission = { permissionLauncher.launch(audioPermission()) },
                            requestDownloadNotifications = ::requestDownloadNotifications,
                            controllerState = controllerState,
                            preferences = uiPreferences,
                        )
                        SideEffect {
                            homeReady = true
                        }
                    }
                }
            }
        }
        if (hasAudioPermission.value) lifecycleScope.launch {
            kotlinx.coroutines.delay(450)
            model.scanLocal(uiPreferences.options.value.ignoreShortAudio, onlyIfChanged = true)
        }
    }

    override fun onStart() {
        super.onStart()
        if (controllerFuture != null) return
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener({
            if (controllerFuture === future && !future.isCancelled) runCatching { future.get() }
                .onSuccess { controllerState.value = it }
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onDestroy() {
        controllerState.value = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        super.onDestroy()
    }

    private fun audioPermission(): String = if (Build.VERSION.SDK_INT >= 33) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

    private fun checkAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, audioPermission()) == PackageManager.PERMISSION_GRANTED

    private fun requestDownloadNotifications() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

private fun resolveDefaultSource(sources: List<SourceEntity>, setting: String): String? =
    when (setting) {
        "all" -> null
        "first_webdav" -> sources.firstOrNull { it.kind == "webdav" }?.id
        else -> sources.firstOrNull { it.id == setting }?.id
            ?: sources.firstOrNull { it.kind == "webdav" }?.id
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibraryScreen(
    model: LibraryViewModel,
    library: LibrarySnapshot,
    permissionGranted: Boolean,
    requestPermission: () -> Unit,
    requestDownloadNotifications: () -> Unit,
    controllerState: State<MediaController?>,
    preferences: UiPreferences,
) {
    val controller = controllerState.value
    val tracks = library.tracks
    val pinTasks by model.pinTasks.collectAsStateWithLifecycle()
    val sources = library.sources
    val scanState by model.scanState.collectAsStateWithLifecycle()
    val options by preferences.options.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    var lyricMatches by remember { mutableStateOf<Set<Long>>(emptySet()) }
    LaunchedEffect(query) {
        lyricMatches = emptySet()
        lyricMatches = model.searchLyrics(query.trim())
    }
    var selectedSource by rememberSaveable {
        mutableStateOf(resolveDefaultSource(sources, options.defaultSource))
    }
    var sourceTouched by rememberSaveable { mutableStateOf(false) }
    var showWebDavDialog by remember { mutableStateOf(false) }
    var sourceToEdit by remember { mutableStateOf<SourceEntity?>(null) }
    var showSourceManager by remember { mutableStateOf(false) }
    var showCacheManager by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var sourceToRemove by remember { mutableStateOf<SourceEntity?>(null) }
    var removingSource by remember { mutableStateOf(false) }
    var sourceError by remember { mutableStateOf<String?>(null) }
    var showPlayer by rememberSaveable { mutableStateOf(false) }
    var playerReveal by remember { mutableFloatStateOf(if (showPlayer) 1f else 0f) }
    var viewportSize by remember { mutableStateOf(IntSize(1, 1)) }
    var miniArtworkBounds by remember { mutableStateOf<Rect?>(null) }
    var miniTextBounds by remember { mutableStateOf<Rect?>(null) }
    var playerArtworkBounds by remember { mutableStateOf<(() -> Rect)?>(null) }
    var closingArtworkBounds by remember { mutableStateOf<Rect?>(null) }
    var sharedCoverOpening by remember { mutableStateOf(false) }
    var playerTransitionJob by remember { mutableStateOf<Job?>(null) }
    var showQueue by remember { mutableStateOf(false) }
    var searchExpanded by remember { mutableStateOf(false) }
    val searchFocus = remember { FocusRequester() }
    var showSortMenu by remember { mutableStateOf(false) }
    var searchFocused by remember { mutableStateOf(false) }
    var navLetter by remember { mutableStateOf<Char?>(null) }
    var navHeight by remember { mutableIntStateOf(1) }
    var navScrollJob by remember { mutableStateOf<Job?>(null) }
    var locateTrackId by remember { mutableStateOf<Long?>(null) }
    var flashTrackId by remember { mutableStateOf<Long?>(null) }
    val lastPlayedTrackId by preferences.lastPlayedTrackId.collectAsStateWithLifecycle()
    var lyricsMode by rememberSaveable(lastPlayedTrackId) { mutableStateOf(false) }
    val transitionTrack = remember(tracks, lastPlayedTrackId) {
        tracks.firstOrNull { it.id == lastPlayedTrackId }
    }
    var transitionArtwork by remember(transitionTrack?.id, transitionTrack?.cacheKey,
        transitionTrack?.artworkVersion, transitionTrack?.artworkUri, transitionTrack?.dateModifiedSeconds) {
        mutableStateOf(transitionTrack?.let(model::memoryArtworkThumbnail))
    }
    var editingTrack by remember { mutableStateOf<Track?>(null) }
    var detailsTrack by remember { mutableStateOf<Track?>(null) }
    var songDetails by remember { mutableStateOf<SongDetails?>(null) }
    var lyricSearchTrack by remember { mutableStateOf<Track?>(null) }
    var pendingLocalWrite by remember { mutableStateOf<LocalWrite?>(null) }
    val appContext = LocalContext.current
    val playbackQueue = (appContext.applicationContext as YinYuApplication).playbackQueue
    val localWriteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val pending = pendingLocalWrite
        pendingLocalWrite = null
        if (result.resultCode == Activity.RESULT_OK && pending != null)
            model.writeLocalSource(pending.id, pending.title, pending.artist, pending.album)
    }
    val artworkPicker = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) editingTrack?.let { track ->
            runCatching { appContext.contentResolver.takePersistableUriPermission(uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            model.setArtwork(track.id, uri.toString())
        }
    }
    val lyricsPicker = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) editingTrack?.let { track ->
            runCatching { appContext.contentResolver.takePersistableUriPermission(uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            model.setLyricsFile(track.id, uri.toString())
        }
    }
    val scope = rememberCoroutineScope()
    LaunchedEffect(detailsTrack?.id) {
        songDetails = null
        val selected = detailsTrack
        if (selected != null) songDetails = model.songDetails(selected)
    }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val hostView = LocalView.current
    val density = LocalDensity.current
    fun settlePlayer(target: Float) {
        playerTransitionJob?.cancel()
        if (target == 0f && showPlayer) {
            closingArtworkBounds = closingArtworkBounds ?: playerArtworkBounds?.invoke()
            sharedCoverOpening = true
        }
        playerTransitionJob = scope.launch {
            Animatable(playerReveal).animateTo(target,
                spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow)) {
                playerReveal = value
            }
            sharedCoverOpening = false
            closingArtworkBounds = null
            if (target == 0f) {
                showPlayer = false
                playerArtworkBounds = null
                lyricsMode = false
            }
        }
    }
    fun ensurePlayerItem(): Boolean {
        val active = controllerState.value ?: return false
        if (active.currentMediaItem == null) {
            tracks.firstOrNull { it.id == lastPlayedTrackId }?.let { track ->
                active.setMediaItem(track.toMediaItem())
                active.prepare()
            }
        }
        return active.currentMediaItem != null
    }
    fun revealPlayerByDrag(deltaY: Float, fromMiniPlayer: Boolean) {
        if (!showPlayer && (deltaY >= 0f || !ensurePlayerItem())) return
        playerTransitionJob?.cancel()
        if (!fromMiniPlayer && !sharedCoverOpening) {
            closingArtworkBounds = playerArtworkBounds?.invoke()
        }
        sharedCoverOpening = true
        showPlayer = true
        playerReveal = (playerReveal - deltaY / viewportSize.height.coerceAtLeast(1)).coerceIn(0f, 1f)
    }
    LaunchedEffect(showPlayer) {
        if (showPlayer) {
            keyboard?.hide()
            focusManager.clearFocus(force = true)
        }
    }
    LaunchedEffect(searchExpanded) {
        if (searchExpanded) {
            searchFocus.requestFocus()
            keyboard?.show()
        }
    }
    LaunchedEffect(sources, options.defaultSource, sourceTouched) {
        if (!sourceTouched || selectedSource != null && sources.none { it.id == selectedSource }) {
            selectedSource = resolveDefaultSource(sources, options.defaultSource)
            sourceTouched = false
        }
    }
    val indexed = library.indexed
    val visibleIndexed = remember(indexed, query, selectedSource, lyricMatches) {
        val matches = SongIndex.matcher(query)
        indexed.filter { (selectedSource == null || it.track.sourceId == selectedSource) &&
            (matches(it) || it.track.id in lyricMatches) }
    }
    val visible = remember(visibleIndexed) { visibleIndexed.map(IndexedSong::track) }
    val listState = rememberLazyListState()
    LaunchedEffect(locateTrackId, visible) {
        val target = locateTrackId ?: return@LaunchedEffect
        val index = visible.indexOfFirst { it.id == target }
        if (index >= 0) {
            listState.scrollToItem(index)
            repeat(2) {
                flashTrackId = target
                kotlinx.coroutines.delay(230)
                flashTrackId = null
                kotlinx.coroutines.delay(170)
            }
            locateTrackId = null
        }
    }
    val alphabeticalSort = options.sortMode in setOf("title", "filename", "artist")
    fun indexLetter(song: IndexedSong): Char = when (options.sortMode) {
        "artist" -> SongIndex.letterOf(song.artistKey)
        "filename" -> SongIndex.letterOf(song.fileNameKey)
        else -> song.letter
    }
    fun navigate(letter: Char) {
        if (navLetter != letter) {
            navLetter = letter
            hostView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            val index = visibleIndexed.indexOfFirst { song ->
                val key = indexLetter(song)
                key != '#' && if (options.sortDescending) key <= letter else key >= letter
            }
            if (index >= 0) {
                navScrollJob?.cancel()
                navScrollJob = scope.launch { listState.scrollToItem(index) }
            }
        }
    }
    LaunchedEffect(options.sortMode, options.sortDescending, selectedSource) {
        listState.scrollToItem(0)
    }
    if (showWebDavDialog || sourceToEdit != null) {
        AddWebDavDialog(
            initial = sourceToEdit,
            onDismiss = { showWebDavDialog = false; sourceToEdit = null },
            onAdd = model::addWebDav,
            onUpdate = model::updateWebDav,
            onBrowse = { draft, url -> model.browseWebDav(draft, url, sourceToEdit?.id) },
        )
    }
    if (showSourceManager) {
        AlertDialog(
            onDismissRequest = {
                if (!removingSource) {
                    if (sourceToRemove != null) sourceToRemove = null else showSourceManager = false
                }
            },
            title = { Text(if (sourceToRemove == null) "管理 WebDAV 来源" else "移除来源？") },
            text = {
                val selected = sourceToRemove
                if (selected != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("将从 App 移除“${selected.name}”及其歌曲记录、固定缓存。WebDAV 上的文件不会删除。")
                        sourceError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                } else {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        val webDavSources = sources.filter { it.kind == "webdav" }
                        if (webDavSources.isEmpty()) Text("尚未添加 WebDAV 来源")
                        webDavSources.forEach { source ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Column(Modifier.weight(1f)) {
                                    Text(source.name)
                                    Text(source.baseUrl.orEmpty(), style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                TextButton(onClick = {
                                    sourceToEdit = source
                                    showSourceManager = false
                                }) { Text("编辑") }
                                TextButton(onClick = {
                                    sourceToRemove = source
                                    sourceError = null
                                }) { Text("移除") }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (sourceToRemove == null) TextButton(onClick = { showSourceManager = false }) { Text("完成") }
                else TextButton(enabled = !removingSource, onClick = {
                    val selected = sourceToRemove ?: return@TextButton
                    removingSource = true
                    sourceError = null
                    scope.launch {
                        model.removeWebDav(selected.id)
                            .onSuccess {
                                if (selectedSource == selected.id) selectedSource = null
                                val removedIds = tracks.filter { it.sourceId == selected.id }
                                    .mapTo(HashSet()) { it.id.toString() }
                                if (controller != null && (0 until controller.mediaItemCount).any {
                                    controller.getMediaItemAt(it).mediaId in removedIds
                                }) controller.clearMediaItems()
                                sourceToRemove = null
                            }
                            .onFailure { sourceError = it.localizedMessage ?: "移除失败" }
                        removingSource = false
                    }
                }) { Text(if (removingSource) "移除中…" else "确认移除") }
            },
            dismissButton = {
                if (sourceToRemove != null) TextButton(onClick = { sourceToRemove = null },
                    enabled = !removingSource) { Text("返回") }
                else TextButton(onClick = {
                    showSourceManager = false
                    showWebDavDialog = true
                }) { Text("添加 WebDAV") }
            },
        )
    }
    if (detailsTrack != null) {
        AlertDialog(
            onDismissRequest = { detailsTrack = null },
            title = { Text("歌曲详情") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (songDetails == null) Text("正在读取歌曲信息…")
                    songDetails?.rows?.forEach { (label, value) ->
                        Text(label, style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary)
                        Text(value, style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(10.dp))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { detailsTrack = null }) { Text("关闭") }
            },
        )
    }
    if (showCacheManager) {
        CacheManagerDialog(
            controller = controller,
            onDismiss = { showCacheManager = false },
            loadStats = model::cacheStats,
            clearNormal = model::clearNormalCache,
            setLimits = model::setCacheLimits,
            pinTasks = pinTasks,
            tracks = tracks,
            onPinTask = { id ->
                if (pinTasks.firstOrNull { it.trackId == id }?.active != true)
                    requestDownloadNotifications()
                model.togglePinned(id)
            },
            onClearTask = model::clearPinDownload,
        )
    }
    if (showSettings) SettingsDialog(options, sources, onChange = {
        val scanLimitChanged = it.ignoreShortAudio != options.ignoreShortAudio
        if (it.desktopLyrics && !options.desktopLyrics &&
            !Settings.canDrawOverlays(appContext)) {
            appContext.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${appContext.packageName}")))
        }
        if ((it.notificationLyrics && !options.notificationLyrics) ||
            (it.lockscreenLyrics && !options.lockscreenLyrics)) requestDownloadNotifications()
        preferences.update(it)
        if (scanLimitChanged && permissionGranted) model.scanLocal(it.ignoreShortAudio)
        sourceTouched = false
    }, onDismiss = { showSettings = false })
    editingTrack?.let { track ->
        TrackEditorDialog(track, options, onDismiss = { editingTrack = null },
            onSave = { title, artist, album, offset, sync ->
                if (sync && controller?.currentMediaItem?.mediaId == track.id.toString())
                    controller.stop()
                val isLocal = !track.sourceId.startsWith("webdav:")
                val result = model.editMetadata(track.id, title, artist, album,
                    sync && !isLocal)
                if (result.isSuccess) model.setLyricsOffset(track.id, offset)
                if (result.isSuccess && sync && isLocal) {
                    runCatching {
                        pendingLocalWrite = LocalWrite(track.id, title, artist, album)
                        val intent = MediaStore.createWriteRequest(appContext.contentResolver,
                            listOf(Uri.parse(track.uri)))
                        localWriteLauncher.launch(IntentSenderRequest.Builder(intent.intentSender).build())
                    }.onFailure { return@TrackEditorDialog Result.failure(it) }
                }
                result
            }, onPickArtwork = { artworkPicker.launch(arrayOf("image/*")) },
            onClearArtwork = { model.setArtwork(track.id, null) },
            onPickLyrics = { lyricsPicker.launch(arrayOf("*/*")) },
            onClearLyrics = { model.setLyricsFile(track.id, null) },
            onFindLyrics = { lyricSearchTrack = track; editingTrack = null })
    }
    lyricSearchTrack?.let { track ->
        LyricsSearchDialog(track, model::searchOnlineLyrics,
            onSelect = { model.chooseOnlineLyrics(track.id, it.text); lyricSearchTrack = null },
            onDismiss = { lyricSearchTrack = null })
    }
    BackHandler(showPlayer && !showQueue) { settlePlayer(0f) }
    BackHandler(searchExpanded && !showPlayer && !showQueue) {
        query = ""
        searchExpanded = false
        keyboard?.hide()
        focusManager.clearFocus()
    }
    Box(Modifier.fillMaxSize().onSizeChanged { viewportSize = it }) {
    Scaffold(
        modifier = Modifier.graphicsLayer(),
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        IslandMark()
                        Text("音屿", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                        Text("${visible.size} 首", style = MaterialTheme.typography.labelLarge,
                            maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                actions = {
                    PlayerButton(Glyph.Scan, "扫描") {
                        if (permissionGranted) model.scanLocal(options.ignoreShortAudio)
                        model.scanWebDav()
                    }
                    PlayerButton(Glyph.Settings, "设置") { showSettings = true }
                    PlayerButton(if (searchExpanded) Glyph.Close else Glyph.Search,
                        if (searchExpanded) "关闭搜索" else "搜索歌曲",
                        size = 42.dp, tint = MaterialTheme.colorScheme.primary,
                        fill = MaterialTheme.colorScheme.primaryContainer) {
                        if (searchExpanded) {
                            query = ""
                            searchExpanded = false
                            keyboard?.hide()
                            focusManager.clearFocus(force = true)
                        } else searchExpanded = true
                    }
                    Spacer(Modifier.width(10.dp))
                },
            )
        },
        bottomBar = { MiniPlayer(controller, tracks, model::artworkThumbnail,
            model::memoryArtworkThumbnail, preferences,
            onArtworkBounds = { miniArtworkBounds = it },
            onThumbnail = { id, bitmap -> if (id == transitionTrack?.id) transitionArtwork = bitmap },
            onTextBounds = { miniTextBounds = it },
            hideSharedText = { showPlayer && sharedCoverOpening && miniTextBounds != null },
            reveal = { playerReveal },
            onQueueOpen = { showQueue = true },
            onDrag = { delta -> revealPlayerByDrag(delta, true) },
            onDragEnd = { distance, duration ->
                val fast = distance > 32.dp.value * appContext.resources.displayMetrics.density && duration < 260
                settlePlayer(if (playerReveal > 0.25f || fast) 1f else 0f)
            }) {
            keyboard?.hide()
            focusManager.clearFocus(force = true)
            if (ensurePlayerItem()) {
                sharedCoverOpening = true
                showPlayer = true
                settlePlayer(1f)
            }
        } },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 12.dp)) {
            if (searchExpanded) OutlinedTextField(query, { query = it },
                placeholder = { Text("搜索歌曲、艺术家、专辑") },
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp)
                    .focusRequester(searchFocus).onFocusChanged { searchFocused = it.isFocused },
                singleLine = true)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())
                    .padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SourcePill("全部", selectedSource == null) {
                        selectedSource = null
                        sourceTouched = true
                    }
                    sources.forEach { source ->
                        SourcePill(source.name, selectedSource == source.id) {
                            selectedSource = source.id
                            sourceTouched = true
                        }
                    }
                    TextButton(onClick = { showSourceManager = true },
                        contentPadding = PaddingValues(horizontal = 6.dp)) { Text("管理来源") }
                    TextButton(onClick = { showCacheManager = true },
                        contentPadding = PaddingValues(horizontal = 6.dp)) { Text("缓存") }
                }
                Box {
                    PlayerButton(Glyph.Sort, "排序歌曲") { showSortMenu = true }
                    DropdownMenu(expanded = showSortMenu,
                        onDismissRequest = { showSortMenu = false }) {
                        listOf("title" to "歌曲标题", "filename" to "文件名",
                            "artist" to "艺术家", "size" to "文件大小",
                            "duration" to "时长", "modified" to "修改时间")
                            .plus("added" to "添加时间")
                            .forEach { (mode, label) ->
                                DropdownMenuItem(text = { Text(if (options.sortMode == mode)
                                    "✓ $label" else label) }, onClick = {
                                    preferences.update(options.copy(sortMode = mode))
                                    showSortMenu = false
                                })
                            }
                        DropdownMenuItem(text = { Text(if (options.sortDescending)
                            "降序 ↓" else "升序 ↑") }, onClick = {
                            preferences.update(options.copy(sortDescending = !options.sortDescending))
                            showSortMenu = false
                        })
                    }
                }
            }
            if (!permissionGranted) {
                Text("允许读取音频后，即可扫描本地音乐；WebDAV 仍可使用。")
                Spacer(Modifier.height(12.dp))
                Button(onClick = requestPermission) { Text("允许访问音频") }
            }
            scanState?.let { status ->
                var visibleStatus by remember(status) { mutableStateOf(true) }
                LaunchedEffect(status) {
                    if (!status.startsWith("正在") && !status.contains("失败") &&
                        !status.contains("未完成") && !status.contains("待扫")) {
                        kotlinx.coroutines.delay(4000)
                        visibleStatus = false
                    }
                }
                if (visibleStatus) Text(status, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp))
            }
            Spacer(Modifier.height(4.dp))
            if (visible.isEmpty()) {
                Text(if (tracks.isEmpty()) "还没有歌曲。扫描本地音乐或添加 WebDAV。" else "没有找到歌曲。")
            } else {
                Box(Modifier.fillMaxSize()) {
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize()
                    .padding(end = if (alphabeticalSort) 12.dp else 0.dp),
                    contentPadding = PaddingValues(bottom = 8.dp)) {
                    itemsIndexed(visible, key = { _, track -> track.id },
                        contentType = { _, _ -> "song" }) { _, track ->
                        TrackRow(track, pinTasks.firstOrNull { it.trackId == track.id },
                            flash = flashTrackId == track.id, current = lastPlayedTrackId == track.id,
                            loadThumbnail = model::artworkThumbnail,
                            memoryThumbnail = model::memoryArtworkThumbnail,
                            deferArtwork = { listState.isScrollInProgress }, onPlay = {
                            keyboard?.hide()
                            focusManager.clearFocus(force = true)
                            playbackQueue.playNow(track)
                            preferences.rememberPlayedTrack(track.id)
                            if (track.sourceId.startsWith("webdav:")) model.loadMetadataOnTap(track.id)
                        }, onFavorite = { model.toggleFavorite(track.id) },
                            onQueue = {
                                playbackQueue.queueNext(track)
                                hostView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            },
                            onPin = {
                                if (!track.pinned && pinTasks.firstOrNull { it.trackId == track.id }?.active != true)
                                    requestDownloadNotifications()
                                model.togglePinned(track.id)
                            }, onEdit = { editingTrack = track },
                            onDetails = { detailsTrack = track })
                    }
                }
                if (alphabeticalSort && !searchFocused) {
                    Box(Modifier.align(Alignment.CenterEnd).width(12.dp).fillMaxHeight()
                        .padding(top = 14.dp, bottom = 56.dp)
                        .onSizeChanged { navHeight = it.height }) {
                        Column(Modifier.align(Alignment.CenterEnd).width(9.dp).fillMaxHeight()) {
                            ('A'..'Z').forEach { letter ->
                                Box(Modifier.weight(1f).fillMaxWidth(),
                                    contentAlignment = Alignment.Center) {
                                    Text(letter.toString(), fontSize = 9.sp, lineHeight = 10.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                        Box(Modifier.fillMaxSize().pointerInput(visibleIndexed, navHeight,
                            options.sortMode, options.sortDescending) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                fun select(y: Float) {
                                    val index = ((y / navHeight.coerceAtLeast(1)) * 26).toInt()
                                        .coerceIn(0, 25)
                                    navigate(('A'.code + index).toChar())
                                }
                                select(down.position.y)
                                while (true) {
                                    val change = awaitPointerEvent().changes
                                        .firstOrNull { it.id == down.id } ?: break
                                    select(change.position.y)
                                    if (!change.pressed) break
                                    change.consume()
                                }
                                navLetter = null
                            }
                        })
                    }
                }
                if (!searchFocused && lastPlayedTrackId != null) {
                    Surface(Modifier.align(Alignment.BottomEnd).padding(end = 3.dp, bottom = 8.dp)
                        .size(42.dp)
                        .semantics { contentDescription = "定位到正在播放的歌曲" }
                        .clickable {
                            hostView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            val id = controller?.currentMediaItem?.mediaId?.toLongOrNull()
                                ?: lastPlayedTrackId
                            tracks.firstOrNull { it.id == id }?.let { track ->
                                query = ""
                                selectedSource = track.sourceId
                                sourceTouched = true
                                locateTrackId = track.id
                            }
                        }, shape = RoundedCornerShape(21.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shadowElevation = 4.dp) {
                    Box(contentAlignment = Alignment.Center) {
                        val iconColor = MaterialTheme.colorScheme.primary
                        Canvas(Modifier.size(17.dp)) {
                            val point = center
                            val arm = size.minDimension * 0.48f
                            val gap = size.minDimension * 0.30f
                            drawCircle(iconColor, radius = size.minDimension * 0.24f,
                                style = Stroke(width = 1.5.dp.toPx()))
                            drawLine(iconColor, point.copy(y = point.y - arm),
                                point.copy(y = point.y - gap), 1.5.dp.toPx())
                            drawLine(iconColor, point.copy(y = point.y + gap),
                                point.copy(y = point.y + arm), 1.5.dp.toPx())
                            drawLine(iconColor, point.copy(x = point.x - arm),
                                point.copy(x = point.x - gap), 1.5.dp.toPx())
                            drawLine(iconColor, point.copy(x = point.x + gap),
                                point.copy(x = point.x + arm), 1.5.dp.toPx())
                        }
                    }
                    }
                }
                navLetter?.let { letter ->
                    Surface(Modifier.align(Alignment.Center).size(72.dp),
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shadowElevation = 8.dp) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(letter.toString(), fontSize = 32.sp,
                                color = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                    }
                }
                }
            }
        }
    }
    if (showPlayer && controller != null) Box(Modifier.fillMaxSize().graphicsLayer {
        val progress = playerReveal.coerceIn(0f, 1f)
        translationY = (1f - progress) * viewportSize.height
        scaleX = 0.96f + 0.04f * progress
        alpha = (progress * 1.7f).coerceIn(0f, 1f)
        shape = RoundedCornerShape((28f * (1f - progress)).dp)
        clip = true
    }) {
        NowPlayingScreen(controller, tracks, model::playerArtwork,
            { model.originalArtwork(it) ?: model.artwork(it) }, model::lyrics, options,
            lyricsMode = lyricsMode,
            onLyricsModeChange = { lyricsMode = it },
            coverOpacity = {
                if (sharedCoverOpening && transitionArtwork != null &&
                    miniArtworkBounds != null) 0f else 1f
            },
            headerOpacity = {
                if (sharedCoverOpening && miniTextBounds != null) 0f else 1f
            },
            onMainArtworkBounds = { playerArtworkBounds = it },
            fallbackArtwork = transitionArtwork,
            onPlaybackModeChange = { preferences.update(options.copy(playbackMode = it)) },
            onQueueOpen = { showQueue = true },
            onSwipeDown = { delta -> revealPlayerByDrag(delta, false) },
            onSwipeEnd = { distance, duration ->
                val fast = distance > 80.dp.value * appContext.resources.displayMetrics.density && duration < 220
                settlePlayer(if (playerReveal < 0.68f || fast) 0f else 1f)
            }) { settlePlayer(0f) }
    }
    val startCover = miniArtworkBounds
    val image = if (showPlayer && sharedCoverOpening && transitionArtwork != null)
        transitionTrack?.let(model::memoryPlayerArtwork) ?: transitionArtwork else null
    if (showPlayer && sharedCoverOpening && image != null && startCover != null) {
        val endSize = with(density) {
            minOf((viewportSize.width - 52.dp.roundToPx()).toFloat(),
                viewportSize.height * 0.48f, 360.dp.roundToPx().toFloat())
        }.coerceAtLeast(1f)
        Image(image, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.size(with(density) { endSize.toDp() }).graphicsLayer {
                val endBounds = closingArtworkBounds ?: playerArtworkBounds?.invoke()
                val endLeft = endBounds?.left ?: (viewportSize.width - endSize) / 2f
                val endTop = endBounds?.top ?: (viewportSize.height * 0.41f - endSize / 2f)
                val endWidth = endBounds?.width ?: endSize
                val endHeight = endBounds?.height ?: endSize
                val progress = playerReveal.coerceIn(0f, 1f)
                alpha = if (progress <= 0f) 0f else 1f
                transformOrigin = TransformOrigin(0f, 0f)
                scaleX = (startCover.width + (endWidth - startCover.width) * progress) / endSize
                scaleY = (startCover.height + (endHeight - startCover.height) * progress) / endSize
                translationX = startCover.left + (endLeft - startCover.left) * progress
                translationY = startCover.top + (endTop - startCover.top) * progress
                shape = RoundedCornerShape((8f + 16f * progress).dp)
                clip = true
            })
    }
    val startText = miniTextBounds
    if (showPlayer && sharedCoverOpening && startText != null) {
        val endLeft = with(density) { 72.dp.toPx() }
        val endTop = WindowInsets.statusBars.getTop(density) + with(density) { 8.dp.toPx() }
        val title = transitionTrack?.title
            ?: controller?.mediaMetadata?.title?.toString().orEmpty()
        val artist = transitionTrack?.artist?.ifBlank { "未知艺术家" }
            ?: controller?.mediaMetadata?.artist?.toString().orEmpty()
        val finalWidth = with(density) { (viewportSize.width - endLeft - 24.dp.toPx())
            .coerceAtLeast(1f).toDp() }
        val travel = Modifier.graphicsLayer {
            val progress = playerReveal.coerceIn(0f, 1f)
            translationX = startText.left + (endLeft - startText.left) * progress
            translationY = startText.top + (endTop - startText.top) * progress
        }
        Column(Modifier.width(with(density) { startText.width.toDp() }).then(travel)
            .graphicsLayer {
                val progress = playerReveal.coerceIn(0f, 1f)
                alpha = (1f - progress / 0.22f).coerceIn(0f, 1f)
            }) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium)
            Text(artist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(Modifier.width(finalWidth).then(travel).graphicsLayer {
            val progress = playerReveal.coerceIn(0f, 1f)
            alpha = ((progress - 0.76f) / 0.24f).coerceIn(0f, 1f)
        }) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                color = if (options.playerBackground == "cover")
                    androidx.compose.ui.graphics.Color.White else MaterialTheme.colorScheme.onSurface)
            Text(artist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = if (options.playerBackground == "cover")
                    androidx.compose.ui.graphics.Color(0xFFDCD5E2)
                else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (showQueue) PlaybackQueueSheet(controller) { showQueue = false }
    }
}

private data class LocalWrite(val id: Long, val title: String, val artist: String, val album: String)

@Composable
private fun TrackEditorDialog(
    track: Track,
    options: UiOptions,
    onDismiss: () -> Unit,
    onSave: suspend (String, String, String, Long, Boolean) -> Result<Unit>,
    onPickArtwork: () -> Unit,
    onClearArtwork: () -> Unit,
    onPickLyrics: () -> Unit,
    onClearLyrics: () -> Unit,
    onFindLyrics: () -> Unit,
) {
    var title by remember(track.id) { mutableStateOf(track.title) }
    var artist by remember(track.id) { mutableStateOf(track.artist) }
    var album by remember(track.id) { mutableStateOf(track.album) }
    var offset by remember(track.id) { mutableStateOf(track.lyricsOffsetMs.toString()) }
    var syncToSource by remember(track.id) {
        mutableStateOf(track.sourceId.startsWith("webdav:") &&
            options.webdavWritePolicy == "auto")
    }
    var error by remember(track.id) { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val writeback = remember(track) { writebackCapability(track) }
    val canSync = writeback.supported &&
        (!track.sourceId.startsWith("webdav:") || options.webdavWritePolicy != "local")
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("编辑歌曲") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { title = it }, label = { Text("歌名") }, singleLine = true)
                OutlinedTextField(artist, { artist = it }, label = { Text("艺术家") }, singleLine = true)
                OutlinedTextField(album, { album = it }, label = { Text("专辑") }, singleLine = true)
                OutlinedTextField(offset, { offset = it }, label = { Text("歌词偏移（毫秒）") },
                    singleLine = true)
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(onClick = onPickArtwork) { Text("选择封面") }
                    TextButton(onClick = onClearArtwork) { Text("恢复原封面") }
                }
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(onClick = onPickLyrics) { Text("导入 LRC") }
                    TextButton(onClick = onFindLyrics) { Text("在线找歌词") }
                    TextButton(onClick = onClearLyrics) { Text("恢复自动歌词") }
                }
                if (canSync) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(syncToSource, onCheckedChange = { syncToSource = it })
                        Text("同步修改到源文件")
                    }
                    Text(writeback.explanation, style = MaterialTheme.typography.bodySmall)
                } else Text(if (writeback.supported)
                    "当前 WebDAV 写回策略为仅保存在本机；可在设置中更改。"
                    else writeback.explanation, style = MaterialTheme.typography.bodySmall)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(enabled = !saving && title.isNotBlank(), onClick = {
            val parsed = offset.toLongOrNull()
            if (parsed == null || parsed !in -30_000..30_000) {
                error = "歌词偏移须在 -30000 到 30000 毫秒之间"
                return@TextButton
            }
            saving = true
            scope.launch {
                onSave(title, artist, album, parsed, syncToSource && canSync).onSuccess { onDismiss() }
                    .onFailure { error = it.localizedMessage ?: "保存失败" }
                saving = false
            }
        }) { Text(if (saving) "保存中…" else "保存修改") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun LyricsSearchDialog(track: Track,
    search: suspend (String) -> Result<List<LyricsCandidate>>,
    onSelect: (LyricsCandidate) -> Unit, onDismiss: () -> Unit) {
    var query by remember(track.id) { mutableStateOf("${track.title} ${track.artist}".trim()) }
    var results by remember(track.id) { mutableStateOf<List<LyricsCandidate>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text("在线找歌词") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(query, { query = it }, label = { Text("歌名、艺术家") },
                    singleLine = true)
                TextButton(enabled = !searching && query.isNotBlank(), onClick = {
                    searching = true
                    error = null
                    scope.launch {
                        search(query).onSuccess { results = it }
                            .onFailure { error = it.localizedMessage ?: "搜索失败" }
                        searching = false
                    }
                }) { Text(if (searching) "搜索中…" else "搜索 LRCLIB") }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (!searching && results.isEmpty()) Text("没有候选歌词",
                    style = MaterialTheme.typography.bodySmall)
                results.forEach { candidate ->
                    TextButton(onClick = { onSelect(candidate) }) {
                        Text("${candidate.title} · ${candidate.artist} · ${candidate.durationSeconds}s",
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } })
}

@Composable
private fun SettingsHeading(title: String, divider: Boolean = false) {
    if (divider) HorizontalDivider(Modifier.padding(vertical = 6.dp),
        color = MaterialTheme.colorScheme.outlineVariant)
    Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold)
}

@Composable
private fun SettingsDialog(
    options: UiOptions,
    sources: List<SourceEntity>,
    onChange: (UiOptions) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.fillMaxWidth(0.94f).heightIn(max = 720.dp),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        title = { Text("设置", fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(options.glassesLyrics,
                        onCheckedChange = { onChange(options.copy(glassesLyrics = it)) })
                    Text("雷鸟眼镜歌词", fontWeight = FontWeight.Bold)
                }
                if (options.glassesLyrics) {
                    var code by remember { mutableStateOf(app.yinyu.playback.GlassesPairing.pin(context)) }
                    Text("音屿歌词配对码  $code", style = MaterialTheme.typography.titleMedium)
                    Text("在雷鸟 Park 打开「音屿歌词」，首次输入配对码。镜腿单击播放或暂停，顺时针下一首，逆时针上一首。", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { code = app.yinyu.playback.GlassesPairing.pin(context, true) }) {
                        Text("重置配对码")
                    }
                }
                SettingsHeading("显示模式")
                Row(Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("system" to "跟随系统", "light" to "浅色",
                        "dark" to "深色").forEach { (value, label) ->
                        FilterChip(selected = options.themeMode == value,
                            onClick = { onChange(options.copy(themeMode = value)) },
                            label = { Text(label) })
                    }
                }
                SettingsHeading("播放页背景")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = options.playerBackground == "plain",
                        onClick = { onChange(options.copy(playerBackground = "plain")) },
                        label = { Text("纯色") })
                    FilterChip(selected = options.playerBackground == "cover",
                        onClick = { onChange(options.copy(playerBackground = "cover")) },
                        label = { Text("跟随封面") })
                }
                SettingsHeading("本地音乐扫描", divider = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(options.ignoreShortAudio,
                        onCheckedChange = { onChange(options.copy(ignoreShortAudio = it)) })
                    Text("不扫描 60 秒以下的音频")
                }
                SettingsHeading("首页默认来源")
                Row(Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (listOf("first_webdav" to "第一个 WebDAV", "all" to "全部") +
                        sources.map { it.id to it.name }).forEach { (value, label) ->
                        FilterChip(selected = options.defaultSource == value,
                            onClick = { onChange(options.copy(defaultSource = value)) },
                            label = { Text(label) })
                    }
                }
                SettingsHeading("WebDAV 元数据修改后")
                Row(Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("local" to "只保存到本机", "ask" to "每次询问",
                        "auto" to "默认写回 WebDAV").forEach { (value, label) ->
                        FilterChip(selected = options.webdavWritePolicy == value,
                            onClick = { onChange(options.copy(webdavWritePolicy = value)) },
                            label = { Text(label) })
                    }
                }
                SettingsHeading("歌词对齐", divider = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = options.lyricsCentered,
                        onClick = { onChange(options.copy(lyricsCentered = true)) },
                        label = { Text("居中") })
                    FilterChip(selected = !options.lyricsCentered,
                        onClick = { onChange(options.copy(lyricsCentered = false)) },
                        label = { Text("居左") })
                }
                SettingsHeading("歌词字号")
                Row(Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(16, 18, 20, 24, 28, 32).forEach { size ->
                        FilterChip(selected = options.lyricsFontSp == size,
                            onClick = { onChange(options.copy(lyricsFontSp = size)) },
                            label = { Text("$size") })
                    }
                }
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(options.lyricsBold,
                        onCheckedChange = { onChange(options.copy(lyricsBold = it)) })
                    Text("歌词加粗")
                }
                SettingsHeading("其他位置显示歌词", divider = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(options.desktopLyrics,
                        onCheckedChange = { onChange(options.copy(desktopLyrics = it)) })
                    Text("桌面悬浮歌词")
                }
                if (options.desktopLyrics && !Settings.canDrawOverlays(context))
                    Text("需在系统设置中允许显示在其他应用上层。",
                        style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(options.notificationLyrics,
                        onCheckedChange = { onChange(options.copy(notificationLyrics = it)) })
                    Text("通知栏歌词")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(options.lockscreenLyrics,
                        onCheckedChange = { onChange(options.copy(lockscreenLyrics = it)) })
                    Text("锁屏显示歌词")
                }
                if (options.lockscreenLyrics)
                    Text("锁屏显示由系统的通知隐私设置控制。",
                        style = MaterialTheme.typography.bodySmall)
                SettingsHeading("歌词翻译")
                Row(Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("original" to "仅原文", "both" to "原文＋翻译",
                        "translation" to "仅翻译").forEach { (value, label) ->
                        FilterChip(selected = options.lyricsTranslation == value,
                            onClick = { onChange(options.copy(lyricsTranslation = value)) },
                            label = { Text(label) })
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } },
    )
}

@Composable
private fun CacheUsage(label: String, used: Long, limit: Long, color: Color) {
    val fraction = (used.toFloat() / limit.coerceAtLeast(1)).coerceIn(0f, 1f)
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.titleSmall)
            Text("${formatCacheBytes(used)} / ${formatCacheBytes(limit)}",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
            Box(Modifier.fillMaxWidth(fraction).fillMaxHeight()
                .clip(RoundedCornerShape(50)).background(color))
        }
    }
}

@Composable
private fun CacheManagerDialog(
    controller: MediaController?,
    onDismiss: () -> Unit,
    loadStats: suspend () -> Result<CacheStats>,
    clearNormal: suspend () -> Result<CacheStats>,
    setLimits: suspend (Long, Long) -> Result<CacheStats>,
    pinTasks: List<PinTask>,
    tracks: List<Track>,
    onPinTask: (Long) -> Unit,
    onClearTask: (Long) -> Unit,
) {
    var stats by remember { mutableStateOf<CacheStats?>(null) }
    var normalSelection by remember { mutableStateOf<Long?>(null) }
    var fixedSelection by remember { mutableStateOf<Long?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showFixedTracks by remember { mutableStateOf(false) }
    val fixedTracks = tracks.filter(Track::pinned)
    val hasActiveDownload = pinTasks.any(PinTask::active)
    val scope = rememberCoroutineScope()
    fun refresh() {
        busy = true
        error = null
        scope.launch {
            loadStats().onSuccess {
                stats = it
                normalSelection = it.normalLimitBytes
                fixedSelection = it.fixedLimitBytes
            }
                .onFailure { error = it.localizedMessage ?: "读取缓存失败" }
            busy = false
        }
    }
    fun saveLimits(normal: Long, fixed: Long) {
        if (busy || hasActiveDownload) return
        busy = true
        error = null
        controller?.stop()
        scope.launch {
            setLimits(normal, fixed).onSuccess { updated ->
                stats = updated
                normalSelection = updated.normalLimitBytes
                fixedSelection = updated.fixedLimitBytes
            }.onFailure {
                error = it.localizedMessage ?: "保存上限失败"
                normalSelection = stats?.normalLimitBytes
                fixedSelection = stats?.fixedLimitBytes
            }
            busy = false
        }
    }
    LaunchedEffect(fixedTracks.size) { refresh() }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.fillMaxWidth(0.94f).heightIn(max = 720.dp),
        title = { Text("缓存管理", fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (stats == null && busy) Text("正在读取缓存用量…")
                stats?.let {
                    CacheUsage("普通缓存", it.normalBytes, it.normalLimitBytes, MaterialTheme.colorScheme.primary)
                    CacheUsage("固定缓存", it.fixedBytes, it.fixedLimitBytes, MaterialTheme.colorScheme.tertiary)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("已固定 ${it.fixedTrackCount} 首歌曲", style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { showFixedTracks = !showFixedTracks }) {
                            Text(if (showFixedTracks) "收起固定缓存" else "管理固定缓存")
                        }
                    }
                    if (showFixedTracks) {
                        if (fixedTracks.isEmpty()) Text("暂无已固定歌曲",
                            style = MaterialTheme.typography.bodySmall)
                        fixedTracks.forEach { track ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(track.artist, style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                TextButton(enabled = !busy, onClick = { onPinTask(track.id) }) {
                                    Text("清理")
                                }
                            }
                        }
                    }
                    SettingsHeading("固定下载任务")
                    if (pinTasks.isEmpty()) Text("暂无等待或失败的下载", style = MaterialTheme.typography.bodySmall)
                    pinTasks.forEach { task ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Column(Modifier.weight(1f)) {
                                Text(tracks.firstOrNull { track -> track.id == task.trackId }?.title
                                    ?: "歌曲 #${task.trackId}", maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                                Text(task.status, style = MaterialTheme.typography.bodySmall)
                                task.error?.let { message ->
                                    Text(message, style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error)
                                }
                            }
                            Column {
                                TextButton(enabled = !busy, onClick = { onPinTask(task.trackId) }) {
                                    Text(if (task.active) "取消" else "重试")
                                }
                                if (!task.active) TextButton(enabled = !busy,
                                    onClick = { onClearTask(task.trackId) }) { Text("清除") }
                            }
                        }
                    }
                    SettingsHeading("普通缓存上限", divider = true)
                    Row(Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PlaybackCache.LIMIT_OPTIONS.forEach { limit ->
                            FilterChip(selected = normalSelection == limit,
                                onClick = { saveLimits(limit, fixedSelection ?: it.fixedLimitBytes) },
                                enabled = !busy && !hasActiveDownload,
                                label = { Text(formatCacheBytes(limit)) })
                        }
                    }
                    SettingsHeading("固定缓存上限")
                    Row(Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PlaybackCache.LIMIT_OPTIONS.forEach { limit ->
                            FilterChip(selected = fixedSelection == limit,
                                onClick = { saveLimits(normalSelection ?: it.normalLimitBytes, limit) },
                                enabled = !busy && !hasActiveDownload,
                                label = { Text(formatCacheBytes(limit)) })
                        }
                    }
                }
                Text("选择上限后自动保存。普通缓存优先清理最久未使用的歌曲。固定歌曲需手动清理。调整上限或清理普通缓存会停止播放。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
                if (hasActiveDownload) Text("有固定下载正在进行；完成或取消后可调整上限和清理普通缓存。",
                    style = MaterialTheme.typography.bodySmall)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && !hasActiveDownload && (stats?.normalBytes ?: 0L) > 0L, onClick = {
                busy = true
                error = null
                controller?.stop()
                scope.launch {
                    clearNormal().onSuccess { stats = it }
                        .onFailure { error = it.localizedMessage ?: "清理失败" }
                    busy = false
                }
            }) { Text(if (busy) "处理中…" else "清理普通缓存") }
        },
        dismissButton = {
            Row {
                TextButton(enabled = !busy, onClick = ::refresh) { Text("刷新") }
                TextButton(enabled = !busy, onClick = onDismiss) { Text("完成") }
            }
        },
    )
}

private fun formatCacheBytes(bytes: Long): String =
    if (bytes >= (1L shl 30)) "%.2f GiB".format(bytes.toDouble() / (1L shl 30))
    else "%.1f MiB".format(bytes.toDouble() / (1L shl 20))

@Composable
private fun AddWebDavDialog(
    initial: SourceEntity?,
    onDismiss: () -> Unit,
    onAdd: suspend (WebDavDraft, (WebDavScanProgress) -> Unit) -> Result<WebDavAddResult>,
    onUpdate: suspend (String, WebDavDraft) -> Result<WebDavAddResult>,
    onBrowse: suspend (WebDavDraft, String?) -> Result<List<WebDavDirectory>>,
) {
    var name by remember(initial?.id) { mutableStateOf(initial?.name.orEmpty()) }
    var url by remember(initial?.id) { mutableStateOf(initial?.baseUrl.orEmpty()) }
    var username by remember(initial?.id) { mutableStateOf(initial?.username.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var authType by remember(initial?.id) { mutableStateOf(initial?.authType ?: "basic") }
    var customHeaders by remember(initial?.id) { mutableStateOf("") }
    var includeSubdirectories by remember(initial?.id) {
        mutableStateOf(initial?.includeSubdirectories ?: true)
    }
    var allowInsecureHttp by remember(initial?.id) {
        mutableStateOf(initial?.allowInsecureHttp ?: false)
    }
    var saving by remember { mutableStateOf(false) }
    var addProgress by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var browserOpen by remember { mutableStateOf(false) }
    var browserLoading by remember { mutableStateOf(false) }
    var browserError by remember { mutableStateOf<String?>(null) }
    var currentFolder by remember { mutableStateOf("") }
    var folderHistory by remember { mutableStateOf<List<String>>(emptyList()) }
    var folders by remember { mutableStateOf<List<WebDavDirectory>>(emptyList()) }
    val scope = rememberCoroutineScope()
    fun loadFolder(target: String?, history: List<String>) {
        browserOpen = true
        browserLoading = true
        browserError = null
        scope.launch {
            onBrowse(
                WebDavDraft(name, url, username, password, includeSubdirectories,
                    allowInsecureHttp, authType, customHeaders),
                target,
            ).onSuccess { listed ->
                currentFolder = target ?: url
                folderHistory = history
                folders = listed
            }.onFailure { failure ->
                browserError = failure.localizedMessage ?: "无法读取目录"
            }
            browserLoading = false
        }
    }
    AlertDialog(
        onDismissRequest = {
            if (!saving && !browserLoading) {
                if (browserOpen) browserOpen = false else onDismiss()
            }
        },
        title = { Text(if (browserOpen) "选择音乐目录" else if (initial == null)
            "添加 WebDAV 音乐目录" else "编辑 WebDAV 来源") },
        text = {
            if (browserOpen) {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("当前目录：$currentFolder")
                    if (browserLoading) Text("正在读取目录…")
                    browserError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (!browserLoading && browserError == null && folders.isEmpty()) Text("没有子目录")
                    folders.forEach { folder ->
                        TextButton(onClick = {
                            loadFolder(folder.url, folderHistory + currentFolder)
                        }, enabled = !browserLoading) { Text("📁 ${folder.name}") }
                    }
                }
            } else {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("填写 WebDAV 起始目录的完整 URL，可浏览并选择音乐目录。")
                    OutlinedTextField(name, { name = it }, label = { Text("名称") }, singleLine = true)
                    OutlinedTextField(url, { url = it }, label = { Text("目录 URL") }, singleLine = true)
                    OutlinedTextField(username, { username = it }, label = { Text("用户名，可留空") }, singleLine = true)
                    SettingsHeading("登录方式")
                    Row(Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("basic" to "用户名密码", "anonymous" to "匿名",
                            "bearer" to "Bearer Token", "cookie" to "Cookie",
                            "custom" to "自定义 Header").forEach { (value, label) ->
                            FilterChip(selected = authType == value, onClick = { authType = value },
                                label = { Text(label) })
                        }
                    }
                    OutlinedTextField(
                        password, { password = it }, label = { Text(when (authType) {
                            "bearer" -> "Bearer Token${if (initial != null) "（留空保留）" else ""}"
                            "cookie" -> "Cookie${if (initial != null) "（留空保留）" else ""}"
                            else -> if (initial == null) "密码" else "新密码（留空则不修改）"
                        }) }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                    )
                    OutlinedTextField(customHeaders, { customHeaders = it },
                        label = { Text(if (initial == null) "自定义 Header（每行 名称: 值）"
                            else "新自定义 Header（留空保留）") },
                        minLines = 2)
                    TextButton(onClick = { loadFolder(null, emptyList()) }, enabled = !saving && url.isNotBlank()) {
                        Text("浏览目录")
                    }
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(includeSubdirectories, onCheckedChange = { includeSubdirectories = it })
                        Text("扫描子目录")
                    }
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(allowInsecureHttp, onCheckedChange = { allowInsecureHttp = it })
                        Text("允许未加密的 HTTP")
                    }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    addProgress?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
        },
        confirmButton = {
            if (browserOpen) TextButton(
                enabled = !browserLoading && browserError == null && currentFolder.isNotBlank(),
                onClick = { url = currentFolder; browserOpen = false },
            ) { Text("选择此目录") }
            else TextButton(
                enabled = !saving && name.isNotBlank() && url.isNotBlank(),
                onClick = {
                    saving = true
                    error = null
                    addProgress = null
                    scope.launch {
                        val draft = WebDavDraft(name, url, username, password,
                            includeSubdirectories, allowInsecureHttp, authType, customHeaders)
                        (if (initial == null) onAdd(draft) { progress ->
                            addProgress = "已扫 ${progress.completedDirectories} 个目录，待扫 ${progress.pendingDirectories} 个；发现 ${progress.foundTracks} 首"
                        } else onUpdate(initial.id, draft))
                            .onSuccess { onDismiss() }
                            .onFailure { error = it.localizedMessage ?: "添加失败" }
                        saving = false
                    }
                },
            ) { Text(if (saving) "处理中…" else if (initial == null) "连接并添加" else "保存修改") }
        },
        dismissButton = {
            if (browserOpen) TextButton(onClick = {
                if (folderHistory.isEmpty()) browserOpen = false
                else loadFolder(folderHistory.last(), folderHistory.dropLast(1))
            }, enabled = !browserLoading) { Text(if (folderHistory.isEmpty()) "返回" else "上一级") }
            else TextButton(onClick = onDismiss, enabled = !saving) { Text("取消") }
        },
    )
}

@Composable
private fun SourcePill(text: String, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(50)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center) {
        Text(text, Modifier.clip(RoundedCornerShape(50))
            .background(if (selected) colors.primary else colors.surfaceContainer)
            .padding(horizontal = 11.dp, vertical = 7.dp),
            maxLines = 1, style = MaterialTheme.typography.labelLarge,
            color = if (selected) colors.onPrimary else colors.onSurfaceVariant)
    }
}

@Composable
private fun TrackRow(
    track: Track,
    pinTask: PinTask?,
    flash: Boolean,
    current: Boolean,
    loadThumbnail: suspend (Track, Boolean) -> ImageBitmap?,
    memoryThumbnail: (Track) -> ImageBitmap?,
    deferArtwork: () -> Boolean,
    onPlay: () -> Unit,
    onFavorite: () -> Unit,
    onQueue: () -> Unit,
    onPin: () -> Unit,
    onEdit: () -> Unit,
    onDetails: () -> Unit,
) {
    var menuOpen by remember(track.id) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val cardColor by animateColorAsState(when {
        flash -> colors.primary.copy(alpha = 0.32f)
        current -> colors.primary.copy(alpha = 0.10f)
        else -> Color.Transparent
    }, animationSpec = tween(90), label = "定位歌曲高亮")
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(cardColor)
        .combinedClickable(onClick = onPlay, onLongClick = onDetails)
        .padding(start = 6.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically) {
        ArtworkThumb(track, 50.dp, loadThumbnail, memoryThumbnail, deferArtwork)
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (current) {
                    androidx.compose.material3.Icon(Glyph.Playing.image, "当前歌曲",
                        Modifier.size(17.dp), tint = colors.primary)
                    Spacer(Modifier.width(4.dp))
                }
                Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = if (current) FontWeight.Bold else FontWeight.Medium,
                    color = if (current) colors.primary else colors.onSurface)
            }
            val details = remember(track.artist, track.album) {
                listOf(track.artist.ifBlank { "未知艺术家" }, track.album)
                    .filter(String::isNotBlank).joinToString(" · ")
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (track.favorite) Text("♥  ", fontSize = 13.sp, color = colors.tertiary)
                if (track.pinned || pinTask?.active == true) {
                    Text(if (track.pinned) "已固定  " else "正在固定  ",
                        style = MaterialTheme.typography.labelSmall, color = colors.primary)
                }
                Text(details, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontSize = 13.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant)
            }
        }
        PlayerButton(Glyph.Plus, "加入播放队列", size = 42.dp, iconSize = 21.dp,
            tint = colors.onSurfaceVariant, onClick = onQueue)
        Box {
            PlayerButton(Glyph.More, "歌曲菜单", size = 42.dp, iconSize = 20.dp,
                tint = colors.onSurfaceVariant) { menuOpen = true }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(text = { Text(if (track.favorite) "取消收藏" else "收藏") },
                    onClick = { menuOpen = false; onFavorite() })
                DropdownMenuItem(text = { Text("编辑歌曲") }, onClick = {
                    menuOpen = false; onEdit()
                })
                if (track.sourceId.startsWith("webdav:"))
                    DropdownMenuItem(text = { Text(when {
                        track.pinned -> "取消固定"
                        pinTask?.active == true -> "取消下载"
                        pinTask != null -> "重试固定"
                        else -> "固定缓存"
                    }) }, onClick = { menuOpen = false; onPin() })
            }
        }
    }
}

@Composable
private fun MiniPlayer(controller: MediaController?, tracks: List<Track>,
    loadThumbnail: suspend (Track, Boolean) -> ImageBitmap?,
    memoryThumbnail: (Track) -> ImageBitmap?, preferences: UiPreferences,
    onArtworkBounds: (Rect) -> Unit,
    onThumbnail: (Long, ImageBitmap) -> Unit,
    onTextBounds: (Rect) -> Unit,
    hideSharedText: () -> Boolean,
    reveal: () -> Float,
    onQueueOpen: () -> Unit,
    onDrag: (Float) -> Unit,
    onDragEnd: (Float, Long) -> Unit,
    onOpen: () -> Unit) {
    val lastPlayedTrackId by preferences.lastPlayedTrackId.collectAsStateWithLifecycle()
    val currentDrag by rememberUpdatedState(onDrag)
    val currentDragEnd by rememberUpdatedState(onDragEnd)
    val hostView = LocalView.current
    var title by remember(controller) { mutableStateOf(controller?.mediaMetadata?.title?.toString() ?: "") }
    var artist by remember(controller) { mutableStateOf(controller?.mediaMetadata?.artist?.toString() ?: "") }
    var mediaId by remember(controller) { mutableStateOf(controller?.currentMediaItem?.mediaId) }
    var isPlaying by remember(controller) { mutableStateOf(controller?.isPlaying == true) }
    var queueRevision by remember(controller) { mutableIntStateOf(0) }
    if (controller != null) DisposableEffect(controller) {
        val listener = object : Player.Listener {
            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                title = mediaMetadata.title?.toString() ?: ""
                artist = mediaMetadata.artist?.toString() ?: ""
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                mediaId = mediaItem?.mediaId
                mediaItem?.mediaId?.toLongOrNull()?.let(preferences::rememberPlayedTrack)
            }
            override fun onIsPlayingChanged(value: Boolean) { isPlaying = value }
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                queueRevision++
            }
        }
        controller.addListener(listener)
        onDispose { controller.removeListener(listener) }
    }
    val playingTrack = remember(tracks, mediaId, lastPlayedTrackId) {
        val id = mediaId?.toLongOrNull()
        tracks.firstOrNull { it.id == id } ?: tracks.firstOrNull { it.id == lastPlayedTrackId }
    }
    val displayTitle = playingTrack?.title ?: title.ifBlank { "选择歌曲开始播放" }
    val displayArtist = playingTrack?.artist?.ifBlank { "未知艺术家" }
        ?: artist.ifBlank { "" }
    val hasNext = run { queueRevision; controller?.hasNextMediaItem() == true }
    run {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLowest,
            shadowElevation = 7.dp, modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = (1f - reveal() * 1.8f).coerceIn(0f, 1f) }
            .pointerInput(Unit) {
                var upwardDrag = 0f
                var startedAt = 0L
                detectVerticalDragGestures(
                    onDragStart = {
                        upwardDrag = 0f
                        startedAt = android.os.SystemClock.uptimeMillis()
                    },
                    onVerticalDrag = { change, delta ->
                        upwardDrag = (upwardDrag - delta).coerceAtLeast(0f)
                        currentDrag(delta)
                        change.consume()
                    },
                    onDragEnd = { currentDragEnd(upwardDrag,
                        android.os.SystemClock.uptimeMillis() - startedAt) },
                    onDragCancel = { currentDragEnd(upwardDrag, Long.MAX_VALUE) },
                )
            }
            .clickable(onClick = onOpen)) {
            Row(Modifier.fillMaxWidth().navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(46.dp).onGloballyPositioned {
                    onArtworkBounds(it.boundsInRoot())
                }.graphicsLayer { alpha = if (reveal() > 0f) 0f else 1f }) {
                    ArtworkThumb(playingTrack, 46.dp, loadThumbnail, memoryThumbnail,
                        onThumbnail = onThumbnail)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f).onGloballyPositioned {
                    onTextBounds(it.boundsInRoot())
                }.graphicsLayer { alpha = if (hideSharedText()) 0f else 1f }) {
                    Text(displayTitle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium)
                    Text(displayArtist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.width(8.dp))
                PlayerButton(if (isPlaying) Glyph.Pause else Glyph.Play,
                    if (isPlaying) "暂停" else "播放", size = 42.dp,
                    tint = MaterialTheme.colorScheme.onPrimary, fill = MaterialTheme.colorScheme.primary,
                    enabled = controller != null && playingTrack != null) {
                    hostView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    if (controller?.currentMediaItem == null) playingTrack?.let {
                        controller?.setMediaItem(it.toMediaItem())
                    }
                    if (controller?.playbackState == Player.STATE_IDLE) controller?.prepare()
                    if (isPlaying) controller?.pause() else controller?.play()
                }
                Spacer(Modifier.width(4.dp))
                PlayerButton(Glyph.Next, "下一首", enabled = hasNext) {
                    hostView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    controller?.seekToNextMediaItem()
                    controller?.let { if (it.playbackState == Player.STATE_IDLE) it.prepare(); it.play() }
                }
                PlayerButton(Glyph.Queue, "打开播放队列", onClick = onQueueOpen)
            }
        }
    }
}

@Composable
private fun ArtworkThumb(track: Track?, size: androidx.compose.ui.unit.Dp,
    loadThumbnail: suspend (Track, Boolean) -> ImageBitmap?,
    memoryThumbnail: (Track) -> ImageBitmap?, deferArtwork: () -> Boolean = { false },
    onThumbnail: ((Long, ImageBitmap) -> Unit)? = null) {
    val deferred = deferArtwork()
    var image by remember(track?.id, track?.cacheKey, track?.artworkVersion, track?.artworkUri,
        track?.dateModifiedSeconds) { mutableStateOf(track?.let(memoryThumbnail)) }
    LaunchedEffect(track?.id, track?.cacheKey, track?.artworkVersion, track?.artworkUri,
        track?.dateModifiedSeconds, deferred) {
        val selected = track ?: return@LaunchedEffect
        if (deferred || image != null) return@LaunchedEffect
        image = loadThumbnail(selected, true)
        if (image == null) {
            kotlinx.coroutines.delay(160)
            image = loadThumbnail(selected, false)
        }
    }
    if (onThumbnail != null && track != null) {
        LaunchedEffect(image, track.id, onThumbnail) { image?.let { onThumbnail(track.id, it) } }
    }
    Surface(Modifier.size(size), shape = RoundedCornerShape(11.dp),
        color = MaterialTheme.colorScheme.primaryContainer) {
        if (image != null) Image(requireNotNull(image), contentDescription = null,
            contentScale = ContentScale.Crop)
        else Box(contentAlignment = Alignment.Center) { Text("♫") }
    }
}

@OptIn(UnstableApi::class)
internal fun Track.toMediaItem(queued: Boolean = false): MediaItem {
    val builder = MediaItem.Builder()
        .setMediaId(id.toString())
        .setUri(uri)
        .setMediaMetadata(
        MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            .setAlbumTitle(album)
            .setExtras(Bundle().apply { putBoolean("yinyu.queued", queued) })
            .build()
        )
    if (sourceId.startsWith("webdav:")) builder.setCustomCacheKey(cacheKey)
    return builder.build()
}
