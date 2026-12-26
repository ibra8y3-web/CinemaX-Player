package com.example.ui

import androidx.activity.result.IntentSenderRequest
import com.example.media.MediaScanner
import com.example.IncomingShareRequest
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import com.example.player.PlaylistItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.example.util.rememberWindowSizeInfo
import com.example.media.model.LocalVideo
import com.example.player.VideoPlayerScreen
import com.example.ui.components.RadioMiniPlayer
import com.example.ui.screens.CinemaXGatewayScreen
import com.example.ui.screens.FoldersScreen
import com.example.ui.screens.LiveStreamScreen
import com.example.ui.screens.RadioScreen
import com.example.ui.screens.ToolsScreen
import com.example.ui.screens.VaultScreen
import com.example.ui.screens.VideosScreen
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Mosque
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ArrowBack
import com.example.ui.screens.IslamicHubScreen
import com.example.ui.theme.cinemaBackground
import com.example.ui.theme.BrandGradient
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.roundToInt
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.IconButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush

enum class NavTab(val titleAr: String) {
    VIDEOS("فيديوهات"),
    MUSIC("صوتيات"),
    LIVE("تلفاز"),
    RADIO("راديو"),
    ISLAMIC("إسلاميات"),
    FOLDERS("مجلدات"),
    TOOLS("الإعدادات")
}

@Composable
fun MainScreen(
    viewModel: MainViewModel,
    incomingShareRequest: IncomingShareRequest? = null,
    onConsumeIncomingShare: () -> Unit = {}
) {
    val context = LocalContext.current
    val windowSizeInfo = rememberWindowSizeInfo()
    val density = LocalDensity.current
    val maxResumeFabDragX = with(density) { 280.dp.toPx() }
    val maxResumeFabDragY = with(density) { 440.dp.toPx() }

    val videos by viewModel.videos.collectAsState()
    val folders by viewModel.folders.collectAsState()
    val favorites by viewModel.favorites.collectAsState()
    val playHistory by viewModel.playHistory.collectAsState()
    val resumePositions = remember(playHistory) {
        playHistory.associate { it.videoUri to it.lastPositionMs }
    }
    // The most recently played video, finished or not. Temporary files (vault) that
    // no longer exist are skipped.
    val lastResumableVideo = remember(playHistory) {
        playHistory
            .filter { !it.videoUri.contains("/vault_playback/") }
            .filter { !it.videoUri.startsWith("/") || java.io.File(it.videoUri).exists() }
            .maxByOrNull { it.lastPlayedTimestamp }
    }
    val audioFiles by viewModel.audioFiles.collectAsState()
    val vaultItems by viewModel.vaultItems.collectAsState()
    val nightShield by viewModel.prefsManager.nightShield.collectAsState()

    var currentTab by remember { mutableStateOf(NavTab.VIDEOS) }
    var showGateway by remember { mutableStateOf(true) }
    var showVault by remember { mutableStateOf(false) }
    var showVideoTools by remember { mutableStateOf(false) }
    var resumeFabDragX by remember { mutableFloatStateOf(0f) }
    var resumeFabDragY by remember { mutableFloatStateOf(0f) }
    val isPlayerActive by viewModel.isPlayerActive.collectAsState()
    val isInPipMode by viewModel.isInPipMode.collectAsState()
    val requestedNavTab by viewModel.requestedNavTab.collectAsState()
    val requestedPrayerTab by viewModel.requestedPrayerTab.collectAsState()

    LaunchedEffect(requestedNavTab) {
        requestedNavTab?.let { target ->
            currentTab = target
            showGateway = false
            viewModel.consumeRequestedNavTab()
        }
    }

    // On a fresh launch, go straight to the library when an unfinished video
    // is available so the draggable Resume action is immediately reachable.
    LaunchedEffect(lastResumableVideo?.videoUri) {
        if (lastResumableVideo != null) showGateway = false
    }

    LaunchedEffect(incomingShareRequest?.id) {
        if (incomingShareRequest != null) {
            currentTab = NavTab.TOOLS
            showGateway = false
            showVault = false
            showVideoTools = false
        }
    }

    // Dialog state for encrypting video to vault
    var videoToEncrypt by remember { mutableStateOf<LocalVideo?>(null) }
    var encryptPin by remember { mutableStateOf("") }

    // Android asks the user before the original of a vaulted video can be deleted.
    var pendingVaultOriginal by remember { mutableStateOf<LocalVideo?>(null) }
    val vaultDeleteLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val original = pendingVaultOriginal
        pendingVaultOriginal = null
        if (result.resultCode == android.app.Activity.RESULT_OK && original != null) {
            viewModel.finishVaultOriginalDeletion(original)
            Toast.makeText(context, "تم نقل الفيديو إلى الخزنة وحذف الأصل", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(context, "الفيديو الأصلي ما زال ظاهراً في الهاتف لأنك لم توافق على حذفه", Toast.LENGTH_LONG).show()
        }
    }

    // Android 13+ uses granular media permissions. Android 9 and older also need
    // WRITE_EXTERNAL_STORAGE for public-folder imports and media processing.
    val requiredPermissions = remember {
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO
            )
            Build.VERSION.SDK_INT <= Build.VERSION_CODES.P -> arrayOf(
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            )
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    var hasPermission by remember {
        mutableStateOf(
            requiredPermissions.all {
                ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
            }
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val granted = requiredPermissions.all { permission ->
            grants[permission] == true ||
                ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        }
        hasPermission = granted
        if (granted) {
            viewModel.loadLocalVideos()
            viewModel.loadLocalAudioFiles()
        } else {
            Toast.makeText(context, "إذن الوصول للوسائط مطلوب لعرض الفيديوهات والصوتيات", Toast.LENGTH_LONG).show()
        }
    }

    LaunchedEffect(hasPermission) {
        if (hasPermission) {
            viewModel.loadLocalVideos()
            viewModel.loadLocalAudioFiles()
        }
    }

    // Intercept back button when player is full screen
    BackHandler(enabled = isPlayerActive && !isInPipMode) {
        viewModel.setPlayerActive(false)
        viewModel.playerManager.exoPlayer?.pause()
    }

    // In Picture-in-Picture mode, render ONLY the video player frame edge-to-edge
    if (isInPipMode) {
        VideoPlayerScreen(
            playerManager = viewModel.playerManager,
            castManager = viewModel.castManager,
            isInPipMode = true,
            onEnterPiP = { (context as? com.example.MainActivity)?.enterPipMode() },
            onBack = {
                viewModel.setPlayerActive(false)
                viewModel.playerManager.exoPlayer?.pause()
            }
        )
        return
    }

    // CinemaX Entrance Gateway Screen (بوابة الدخول السينمائية)
    if (showGateway && !isPlayerActive && !isInPipMode) {
        CinemaXGatewayScreen(
            onEnterApp = { targetTab ->
                currentTab = targetTab
                showGateway = false
            }
        )
        return
    }

    Box(modifier = Modifier.fillMaxSize().cinemaBackground()) {
        Scaffold(
            containerColor = Color.Transparent,
            bottomBar = {
                if (!isPlayerActive) {
                    Column {
                        if (currentTab != NavTab.RADIO) {
                            RadioMiniPlayer(
                                radioManager = viewModel.radioManager,
                                onClick = { currentTab = NavTab.RADIO }
                            )
                        }

                        CinemaBottomBar(
                            currentTab = currentTab,
                            onSelect = { currentTab = it }
                        )
                    }
                }
            }
    ) { paddingValues ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
            ) {
                when (currentTab) {
                    NavTab.VIDEOS -> VideosScreen(
                        videos = videos,
                        favorites = favorites,
                        onVideoClick = { video ->
                            val playlist = videos.map { v ->
                                PlaylistItem(
                                    uri = v.uri,
                                    title = v.title,
                                    durationMs = v.durationMs,
                                    isLiveStream = false
                                )
                            }
                            val startIndex = videos.indexOfFirst { it.uri == video.uri }.coerceAtLeast(0)
                            viewModel.radioManager.stop()
                            viewModel.playerManager.setPlaylist(playlist, startIndex)
                            viewModel.playerManager.playMedia(
                                uriString = video.uri,
                                title = video.title,
                                isLiveStream = false
                            )
                            viewModel.setPlayerActive(true)
                        },
                        onToggleFavorite = { video -> viewModel.toggleFavorite(video) },
                        onEncryptToVault = { video ->
                            videoToEncrypt = video
                            encryptPin = ""
                        },
                        onRefresh = { viewModel.loadLocalVideos() },
                        onOpenVideoTools = { showVideoTools = true },
                        hasPermission = hasPermission,
                        onRequestPermission = { permissionLauncher.launch(requiredPermissions) },
                        castManager = viewModel.castManager,
                        resumePositions = resumePositions
                    )

                    NavTab.FOLDERS -> FoldersScreen(
                        folders = folders,
                        allVideos = videos,
                        favorites = favorites,
                        onVideoClick = { video ->
                            val folderVideos = videos.filter { it.folderName == video.folderName }.ifEmpty { videos }
                            val playlist = folderVideos.map { v ->
                                PlaylistItem(
                                    uri = v.uri,
                                    title = v.title,
                                    durationMs = v.durationMs,
                                    isLiveStream = false
                                )
                            }
                            val startIndex = folderVideos.indexOfFirst { it.uri == video.uri }.coerceAtLeast(0)
                            viewModel.radioManager.stop()
                            viewModel.playerManager.setPlaylist(playlist, startIndex)
                            viewModel.playerManager.playMedia(
                                uriString = video.uri,
                                title = video.title,
                                isLiveStream = false
                            )
                            viewModel.setPlayerActive(true)
                        },
                        onToggleFavorite = { video -> viewModel.toggleFavorite(video) },
                        onEncryptToVault = { video ->
                            videoToEncrypt = video
                            encryptPin = ""
                        },
                        onRefresh = { viewModel.loadLocalVideos() },
                        castManager = viewModel.castManager
                    )

                    NavTab.LIVE -> LiveStreamScreen(
                        onPlayChannel = { channel ->
                            viewModel.radioManager.stop()
                            viewModel.playerManager.playMedia(
                                uriString = channel.url,
                                title = channel.titleAr,
                                isLiveStream = true,
                                backupUrls = channel.backupUrls
                            )
                            viewModel.setPlayerActive(true)
                        },
                        castManager = viewModel.castManager
                    )

                    NavTab.MUSIC -> com.example.ui.screens.music.MusicPlayerScreen(
                        viewModel = viewModel
                    )

                    NavTab.RADIO -> RadioScreen(
                        radioManager = viewModel.radioManager
                    )

                    NavTab.ISLAMIC -> IslamicHubScreen(
                        radioManager = viewModel.radioManager,
                        prayerManager = viewModel.prayerManager,
                        duaManager = viewModel.duaManager,
                        requestedPrayerTab = requestedPrayerTab,
                        onConsumePrayerTab = { viewModel.consumeRequestedPrayerTab() }
                    )

                    NavTab.TOOLS -> ToolsScreen(
                        shareServer = viewModel.shareServer,
                        playerManager = viewModel.playerManager,
                        prefsManager = viewModel.prefsManager,
                        onClearHistory = { viewModel.clearAllHistory() },
                        duaManager = viewModel.duaManager,
                        videos = videos,
                        onMediaChanged = {
                            viewModel.loadLocalVideos()
                            viewModel.loadLocalAudioFiles()
                        },
                        onOpenPrayerAlarms = { viewModel.navigateToPrayerTimes(2) },
                        section = com.example.ui.screens.ToolsSection.SETTINGS,
                        onOpenVault = { showVault = true },
                        incomingShareRequest = incomingShareRequest,
                        onConsumeIncomingShare = onConsumeIncomingShare
                    )
                }
            }
        }

        // Full Screen Video Player Overlay
        AnimatedVisibility(
            visible = isPlayerActive && !isInPipMode,
            enter = slideInVertically(initialOffsetY = { it }),
            exit = slideOutVertically(targetOffsetY = { it }),
            modifier = Modifier.fillMaxSize()
        ) {
            VideoPlayerScreen(
                playerManager = viewModel.playerManager,
                castManager = viewModel.castManager,
                isInPipMode = false,
                onEnterPiP = { (context as? com.example.MainActivity)?.enterPipMode() },
                onBack = {
                    viewModel.setPlayerActive(false)
                    viewModel.playerManager.exoPlayer?.pause()
                },
                modifier = Modifier.fillMaxSize()
            )
        }

        // Vault overlay (moved here from the bottom bar - reachable from Settings)
        if (showVault && !isPlayerActive) {
            BackHandler { showVault = false }
            Column(modifier = Modifier.fillMaxSize().cinemaBackground()) {
                OverlayTopBar(title = "الخزنة المشفرة", onBack = { showVault = false })
                VaultScreen(
                    vaultItems = vaultItems,
                    prefsManager = viewModel.prefsManager,
                    cryptoManager = viewModel.cryptoManager,
                    onPlayEncryptedVideo = { file, title ->
                        viewModel.radioManager.stop()
                        viewModel.playerManager.playMedia(
                            uriString = file.absolutePath,
                            title = title,
                            isLiveStream = false
                        )
                        viewModel.setPlayerActive(true)
                    },
                    onDeleteItem = { item -> viewModel.deleteVaultItem(item) }
                )
            }
        }

        // Video tools overlay (cutter, compressor, GIF, snapshots ... now live under Videos)
        if (showVideoTools && !isPlayerActive) {
            BackHandler { showVideoTools = false }
            Column(modifier = Modifier.fillMaxSize().cinemaBackground()) {
                OverlayTopBar(title = "أدوات الفيديو", onBack = { showVideoTools = false })
                ToolsScreen(
                    shareServer = viewModel.shareServer,
                    playerManager = viewModel.playerManager,
                    prefsManager = viewModel.prefsManager,
                    onClearHistory = { viewModel.clearAllHistory() },
                    duaManager = viewModel.duaManager,
                    videos = videos,
                    onMediaChanged = {
                        viewModel.loadLocalVideos()
                        viewModel.loadLocalAudioFiles()
                    },
                    section = com.example.ui.screens.ToolsSection.VIDEO
                )
            }
        }

        // Night shield eye protection filter across the entire app if enabled
        if (nightShield && !isPlayerActive) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x20FFA000))
            )
        }

        // Draggable quick action: resume the most recently watched unfinished video.
        val lastAudioUri = viewModel.musicPlayerManager.lastPlayedUri()
        val lastAudio = audioFiles.firstOrNull { it.contentUri.toString() == lastAudioUri }
        if (lastResumableVideo != null || lastAudio != null) {
            if (!isPlayerActive && !isInPipMode && !showVault && !showVideoTools) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 18.dp, bottom = 104.dp)
                        .offset {
                            IntOffset(resumeFabDragX.roundToInt(), resumeFabDragY.roundToInt())
                        }
                        .pointerInput(maxResumeFabDragX, maxResumeFabDragY) {
                            detectDragGestures { change, dragAmount ->
                                change.consume()
                                resumeFabDragX = (resumeFabDragX + dragAmount.x)
                                    .coerceIn(-maxResumeFabDragX, 0f)
                                resumeFabDragY = (resumeFabDragY + dragAmount.y)
                                    .coerceIn(-maxResumeFabDragY, 0f)
                            }
                        }
                        .clip(RoundedCornerShape(24.dp))
                        .background(BrandGradient)
                        .clickable {
                            // Read timestamps at click time: music does not recompose this screen.
                            val music = viewModel.musicPlayerManager
                            val history = lastResumableVideo
                            if (lastAudio != null &&
                                (history == null || music.lastPlayedAt() > history.lastPlayedTimestamp)
                            ) {
                                currentTab = NavTab.MUSIC
                                if (music.currentTrack.value?.id == lastAudio.id) {
                                    music.play()
                                } else {
                                    // playTrack restores the saved position.
                                    music.setPlaylist(audioFiles, audioFiles.indexOf(lastAudio))
                                }
                            } else if (history != null) {
                                val playlist = videos.map { video ->
                                    PlaylistItem(
                                        uri = video.uri,
                                        title = video.title,
                                        durationMs = video.durationMs,
                                        isLiveStream = false
                                    )
                                }
                                val matchingIndex = playlist.indexOfFirst { it.uri == history.videoUri }
                                if (matchingIndex >= 0) {
                                    viewModel.playerManager.setPlaylist(playlist, matchingIndex)
                                } else {
                                    viewModel.playerManager.setPlaylist(
                                        listOf(
                                            PlaylistItem(
                                                uri = history.videoUri,
                                                title = history.title,
                                                durationMs = history.durationMs,
                                                isLiveStream = false
                                            )
                                        ),
                                        0
                                    )
                                }
                                val finished = history.durationMs > 0L &&
                                    history.lastPositionMs >= history.durationMs - 5_000L
                                viewModel.playerManager.playMedia(
                                    uriString = history.videoUri,
                                    title = history.title,
                                    startPositionMs = if (finished) 0L else history.lastPositionMs,
                                    isLiveStream = false,
                                    resumeIfAvailable = false
                                )
                                viewModel.setPlayerActive(true)
                            }
                        }
                        .padding(horizontal = 14.dp, vertical = 11.dp)
                        .testTag("draggable_resume_video_fab"),
                    contentAlignment = Alignment.Center
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.PlayCircle, contentDescription = null, tint = Color(0xFF0E1230))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "استكمال",
                            color = Color(0xFF0E1230),
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                    }
                }
            }
        }

        // Encrypt Video to Vault Dialog
        videoToEncrypt?.let { video ->
            AlertDialog(
                onDismissRequest = { videoToEncrypt = null },
                containerColor = Color(0xFF1A1F4A),
                title = {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Icon(Icons.Default.Lock, contentDescription = null, tint = Color(0xFFFF6B8B))
                        Spacer(modifier = Modifier.padding(horizontal = 4.dp))
                        Text(
                            "تشفير الفيديو ونقله إلى الخزنة",
                            color = Color.White,
                            fontWeight = FontWeight.Bold
                        )
                    }
                },
                text = {
                    Column {
                        Text(
                            text = "أدخل رمز PIN أو كلمة سر لتشفير هذا الفيديو (${video.title}) بواسطة تقنية AES-256 العسكرية:\n(سيكون لهذا الفيديو رمزه السري المستقل تماماً عن رمز دخول الخزنة)",
                            color = Color(0xFFA9B4D6),
                            fontSize = 13.sp,
                            modifier = Modifier.padding(bottom = 12.dp)
                        )
                        OutlinedTextField(
                            value = encryptPin,
                            onValueChange = { encryptPin = it },
                            label = { Text("رمز تشفير هذا الفيديو الخاص", color = Color(0xFFA9B4D6)) },
                            visualTransformation = PasswordVisualTransformation(),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White,
                                focusedBorderColor = Color(0xFF22E3FF),
                                unfocusedBorderColor = Color(0xFF272D66)
                            ),
                            modifier = Modifier.fillMaxWidth().testTag("encrypt_pin_input")
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            if (encryptPin.length >= 6) {
                                viewModel.encryptVideoToVault(
                                    video = video,
                                    pin = encryptPin,
                                    onSuccess = { deleteResult ->
                                        videoToEncrypt = null
                                        when (deleteResult) {
                                            is MediaScanner.MediaDeleteResult.DirectSuccess ->
                                                Toast.makeText(context, "تم نقل الفيديو إلى الخزنة وحذف الأصل", Toast.LENGTH_SHORT).show()
                                            is MediaScanner.MediaDeleteResult.RequiresConsent -> {
                                                pendingVaultOriginal = video
                                                vaultDeleteLauncher.launch(
                                                    IntentSenderRequest.Builder(deleteResult.intentSender).build()
                                                )
                                            }
                                            is MediaScanner.MediaDeleteResult.Failed ->
                                                Toast.makeText(context, "تم التشفير، لكن الأصل لم يُحذف: ${deleteResult.reason}", Toast.LENGTH_LONG).show()
                                        }
                                    },
                                    onError = { error ->
                                        Toast.makeText(context, "فشل التشفير: $error", Toast.LENGTH_LONG).show()
                                    }
                                )
                            } else {
                                Toast.makeText(context, "يرجى إدخال رمز تشفير من 6 أحرف/أرقام على الأقل", Toast.LENGTH_SHORT).show()
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFFFF6B8B),
                            contentColor = Color.White
                        ),
                        modifier = Modifier.testTag("confirm_encrypt_button")
                    ) {
                        Text("تشفير ونقل الآن", fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { videoToEncrypt = null }) {
                        Text("إلغاء", color = Color(0xFFA9B4D6))
                    }
                }
            )
        }
    }
}


@Composable
private fun OverlayTopBar(title: String, onBack: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.Default.ArrowBack, contentDescription = "رجوع", tint = Color.White)
        }
        Text(title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    }
}

private fun navIcon(tab: NavTab): ImageVector = when (tab) {
    NavTab.VIDEOS -> Icons.Default.PlayCircle
    NavTab.FOLDERS -> Icons.Default.Folder
    NavTab.MUSIC -> Icons.Default.Headphones
    NavTab.LIVE -> Icons.Default.LiveTv
    NavTab.RADIO -> Icons.Default.Radio
    NavTab.ISLAMIC -> Icons.Default.Mosque
    NavTab.TOOLS -> Icons.Default.Settings
}

/** Floating glass-style bottom bar: selected item gets a brand gradient pill + label. */
@Composable
private fun CinemaBottomBar(currentTab: NavTab, onSelect: (NavTab) -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .shadow(14.dp, RoundedCornerShape(26.dp))
                .clip(RoundedCornerShape(26.dp))
                .background(Color(0xF01A1F4A))
                .padding(horizontal = 6.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            NavTab.values().forEach { tab ->
                val selected = tab == currentTab
                Column(
                    modifier = Modifier
                        .weight(if (selected) 1.5f else 1f)
                        .clip(RoundedCornerShape(20.dp))
                        .then(if (selected) Modifier.background(BrandGradient) else Modifier)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { onSelect(tab) }
                        .padding(vertical = 7.dp)
                        .testTag("tab_${tab.name.lowercase()}"),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        navIcon(tab),
                        contentDescription = tab.titleAr,
                        tint = if (selected) Color(0xFF0E1230) else Color(0xFFA9B4D6),
                        modifier = Modifier.size(22.dp)
                    )
                    if (selected) {
                        Text(
                            tab.titleAr,
                            color = Color(0xFF0E1230),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}
