package com.example.music

import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.example.media.model.LocalAudio
import com.example.radio.RadioPlayerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@UnstableApi
class MusicPlayerManager private constructor(private val appContext: Context) {

    companion object {
        private const val TAG = "MusicPlayerManager"

        @Volatile
        private var instance: MusicPlayerManager? = null

        fun getInstance(context: Context): MusicPlayerManager {
            return instance ?: synchronized(this) {
                instance ?: MusicPlayerManager(context.applicationContext).also { instance = it }
            }
        }
    }

    private val scope = CoroutineScope(Dispatchers.Main)
    private val resumePrefs = appContext.getSharedPreferences("cinemax_audio_resume", Context.MODE_PRIVATE)
    private var progressJob: Job? = null

    // Separate ExoPlayer instance dedicated to music playback ONLY (never shared with video)
    private var internalPlayer: ExoPlayer? = null

    enum class AudioRepeatMode { OFF, ALL, ONE }

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _currentTrack = MutableStateFlow<LocalAudio?>(null)
    val currentTrack: StateFlow<LocalAudio?> = _currentTrack.asStateFlow()

    private val _currentPositionMs = MutableStateFlow(0L)
    val currentPositionMs: StateFlow<Long> = _currentPositionMs.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    private val _playlist = MutableStateFlow<List<LocalAudio>>(emptyList())
    val playlist: StateFlow<List<LocalAudio>> = _playlist.asStateFlow()

    private val _repeatMode = MutableStateFlow(AudioRepeatMode.ALL)
    val repeatMode: StateFlow<AudioRepeatMode> = _repeatMode.asStateFlow()

    private val _isShuffleEnabled = MutableStateFlow(false)
    val isShuffleEnabled: StateFlow<Boolean> = _isShuffleEnabled.asStateFlow()

    private val _playbackError = MutableStateFlow<String?>(null)
    val playbackError: StateFlow<String?> = _playbackError.asStateFlow()

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(playing: Boolean) {
            _isPlaying.value = playing
            Log.d(TAG, "MusicPlayer isPlaying changed: $playing, volume=${getPlayer().volume}")
            if (playing) {
                startProgressTracker()
            } else {
                persistCurrentPosition(force = true)
                stopProgressTracker()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val stateName = when (playbackState) {
                Player.STATE_IDLE -> "STATE_IDLE"
                Player.STATE_BUFFERING -> "STATE_BUFFERING"
                Player.STATE_READY -> "STATE_READY"
                Player.STATE_ENDED -> "STATE_ENDED"
                else -> "UNKNOWN"
            }
            Log.d(TAG, "MusicPlayer playbackState: $stateName, isPlaying=${getPlayer().isPlaying}, volume=${getPlayer().volume}")

            if (playbackState == Player.STATE_READY) {
                val dur = getPlayer().duration
                _durationMs.value = if (dur == C.TIME_UNSET) 0L else dur
                _playbackError.value = null
            } else if (playbackState == Player.STATE_ENDED) {
                clearSavedPosition(_currentTrack.value)
                handleTrackEnded()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            _isPlaying.value = false
            Log.e(TAG, "MusicPlayer ERROR [code=${error.errorCode}]: ${error.message}", error)
            _playbackError.value = "خطأ في تشغيل المقطع الصوتي: ${error.localizedMessage ?: error.errorCodeName}"
        }
    }

    init {
        ensurePlayer()
    }

    private fun ensurePlayer(): ExoPlayer {
        if (internalPlayer == null) {
            val audioAttributes = AudioAttributes.Builder()
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .setUsage(C.USAGE_MEDIA)
                .build()

            internalPlayer = ExoPlayer.Builder(appContext)
                .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
                .build().apply {
                    volume = 1.0f // Explicitly ensure 1f volume and unmuted
                    addListener(playerListener)
                }
            Log.d(TAG, "Created dedicated music ExoPlayer instance with volume=1.0f and handleAudioFocus=true")
        }
        return internalPlayer!!
    }

    fun getPlayer(): ExoPlayer = ensurePlayer()

    fun attachPlayer(servicePlayer: ExoPlayer) {
        if (internalPlayer != servicePlayer) {
            persistCurrentPosition(force = true)
            internalPlayer?.removeListener(playerListener)
            internalPlayer?.release()
            internalPlayer = servicePlayer
            internalPlayer?.volume = 1.0f
            internalPlayer?.addListener(playerListener)
            Log.d(TAG, "Attached servicePlayer to MusicPlayerManager")
        }
    }

    fun detachPlayer() {
        persistCurrentPosition(force = true)
        internalPlayer?.removeListener(playerListener)
        internalPlayer = null
    }

    fun setPlaylist(list: List<LocalAudio>, startIndex: Int = 0) {
        _playlist.value = list
        if (startIndex in list.indices) {
            playTrack(list[startIndex])
        }
    }

    fun cycleRepeatMode() {
        _repeatMode.value = when (_repeatMode.value) {
            AudioRepeatMode.OFF -> AudioRepeatMode.ALL
            AudioRepeatMode.ALL -> AudioRepeatMode.ONE
            AudioRepeatMode.ONE -> AudioRepeatMode.OFF
        }
    }

    fun toggleShuffle() {
        _isShuffleEnabled.value = !_isShuffleEnabled.value
    }

    fun removeTrackFromPlaylist(audioId: Long) {
        val updated = _playlist.value.filterNot { it.id == audioId }
        _playlist.value = updated
        if (_currentTrack.value?.id == audioId) {
            stop()
        }
    }

    fun playTrack(audio: LocalAudio) {
        persistCurrentPosition(force = true)
        RadioPlayerManager.getInstance(appContext).stopForExternalAudio()
        _currentTrack.value = audio
        markLastPlayed()
        _playbackError.value = null

        val player = ensurePlayer()
        player.volume = 1.0f

        val mediaMetadata = MediaMetadata.Builder()
            .setTitle(audio.title)
            .setArtist(audio.artist)
            .setAlbumTitle(audio.album)
            .build()

        // Use content:// URI as requested
        val mediaItem = MediaItem.Builder()
            .setUri(audio.contentUri)
            .setMediaMetadata(mediaMetadata)
            .build()

        val savedPosition = resumePrefs.getLong(resumeKey(audio), 0L).coerceAtLeast(0L)
        val canResume = savedPosition > 3_000L &&
            (audio.durationMs <= 0L || savedPosition < audio.durationMs - 3_000L)
        val startPosition = if (canResume) savedPosition else 0L
        if (!canResume) clearSavedPosition(audio)

        _currentPositionMs.value = startPosition
        _durationMs.value = audio.durationMs.coerceAtLeast(0L)

        Log.d(TAG, "Playing audio with content URI: ${audio.contentUri}, title=${audio.title}, resumeAt=$startPosition")
        player.setMediaItem(mediaItem, startPosition)
        player.prepare()
        player.play()

        // Start MediaSessionService in foreground so playback plays with screen off
        startMusicService()
    }

    fun togglePlayPause() {
        val player = ensurePlayer()
        if (player.isPlaying) {
            player.pause()
        } else {
            RadioPlayerManager.getInstance(appContext).stopForExternalAudio()
            player.volume = 1.0f
            player.play()
            startMusicService()
        }
    }

    fun play() {
        RadioPlayerManager.getInstance(appContext).stopForExternalAudio()
        val player = ensurePlayer()
        player.volume = 1.0f
        player.play()
        startMusicService()
    }

    /** Radio or video is taking over: close the music player and its notification. */
    fun stopForExternalAudio() {
        if (_currentTrack.value != null) stop()
    }

    /** Last track the user played, used by the Resume button. */
    fun lastPlayedUri(): String? = resumePrefs.getString("last_uri", null)

    fun lastPlayedAt(): Long = resumePrefs.getLong("last_at", 0L)

    private fun markLastPlayed() {
        val audio = _currentTrack.value ?: return
        resumePrefs.edit()
            .putString("last_uri", audio.contentUri.toString())
            .putLong("last_at", System.currentTimeMillis())
            .apply()
    }

    fun pause() {
        val player = ensurePlayer()
        player.pause()
        persistCurrentPosition(force = true)
    }

    fun stop(stopService: Boolean = true) {
        // Save the last position before ExoPlayer.stop() resets its current position.
        persistCurrentPosition(force = true)
        // Clear the track first so player callbacks cannot re-post the notification.
        _currentTrack.value = null
        try {
            internalPlayer?.playWhenReady = false
            internalPlayer?.stop()
        } catch (_: Exception) {}
        _isPlaying.value = false
        _currentPositionMs.value = 0L
        stopProgressTracker()

        if (stopService) {
            try {
                appContext.stopService(Intent(appContext, MusicPlaybackService::class.java))
            } catch (e: Exception) {
                Log.w(TAG, "Failed to stop music service: ${e.message}")
            }
        }
    }

    fun seekTo(positionMs: Long) {
        val player = ensurePlayer()
        player.seekTo(positionMs)
        _currentPositionMs.value = positionMs
        persistCurrentPosition(force = true)
    }

    private fun handleTrackEnded() {
        val list = _playlist.value
        val cur = _currentTrack.value
        when (_repeatMode.value) {
            AudioRepeatMode.ONE -> {
                if (cur != null) {
                    seekTo(0L)
                    play()
                }
            }
            AudioRepeatMode.ALL -> {
                if (list.isNotEmpty()) playNext()
            }
            AudioRepeatMode.OFF -> {
                if (list.isEmpty()) return
                if (_isShuffleEnabled.value && list.size > 1) {
                    playNext()
                } else {
                    val curIdx = list.indexOfFirst { it.id == cur?.id }
                    if (curIdx != -1 && curIdx < list.size - 1) {
                        playTrack(list[curIdx + 1])
                    } else {
                        internalPlayer?.pause()
                        seekTo(0L)
                        _isPlaying.value = false
                    }
                }
            }
        }
    }

    fun playNext() {
        val list = _playlist.value
        val cur = _currentTrack.value
        if (list.isEmpty()) return

        if (_isShuffleEnabled.value && list.size > 1) {
            val candidates = list.filter { it.id != cur?.id }
            val randomTrack = candidates.randomOrNull() ?: list.first()
            playTrack(randomTrack)
            return
        }

        val curIdx = list.indexOfFirst { it.id == cur?.id }
        val nextIdx = if (curIdx != -1 && curIdx < list.size - 1) curIdx + 1 else 0
        playTrack(list[nextIdx])
    }

    fun playPrevious() {
        val list = _playlist.value
        val cur = _currentTrack.value
        if (list.isEmpty()) return

        val player = ensurePlayer()
        if (player.currentPosition > 3000) {
            player.seekTo(0)
            return
        }

        val curIdx = list.indexOfFirst { it.id == cur?.id }
        val prevIdx = if (curIdx > 0) curIdx - 1 else list.size - 1
        playTrack(list[prevIdx])
    }

    private fun startMusicService() {
        // The service only posts its foreground notification when there is a track.
        if (_currentTrack.value == null) return
        try {
            val serviceIntent = Intent(appContext, MusicPlaybackService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ContextCompat.startForegroundService(appContext, serviceIntent)
            } else {
                appContext.startService(serviceIntent)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start MusicPlaybackService: ${e.message}")
        }
    }

    fun getSavedPositionMs(audio: LocalAudio): Long =
        resumePrefs.getLong(resumeKey(audio), 0L).coerceAtLeast(0L)

    private fun resumeKey(audio: LocalAudio): String = "position:${audio.contentUri}"

    private fun clearSavedPosition(audio: LocalAudio?) {
        if (audio != null) {
            resumePrefs.edit().remove(resumeKey(audio)).apply()
        }
    }

    private fun persistCurrentPosition(force: Boolean = false) {
        val audio = _currentTrack.value ?: return
        val player = internalPlayer ?: return
        val position = player.currentPosition.coerceAtLeast(0L)
        val actualDuration = player.duration.takeIf { it > 0L && it != C.TIME_UNSET }
            ?: audio.durationMs
        val key = resumeKey(audio)

        _currentPositionMs.value = position
        if (position <= 3_000L || (actualDuration > 0L && position >= actualDuration - 3_000L)) {
            resumePrefs.edit().remove(key).apply()
            return
        }

        val previous = resumePrefs.getLong(key, 0L)
        if (force || kotlin.math.abs(position - previous) >= 1_500L) {
            resumePrefs.edit().putLong(key, position).apply()
        }
    }

    private fun startProgressTracker() {
        stopProgressTracker()
        progressJob = scope.launch {
            while (isActive) {
                val player = internalPlayer
                if (player != null && player.isPlaying) {
                    _currentPositionMs.value = player.currentPosition
                    val dur = player.duration
                    if (dur > 0 && dur != C.TIME_UNSET) {
                        _durationMs.value = dur
                    }
                    persistCurrentPosition()
                    markLastPlayed()
                }
                delay(500)
            }
        }
    }

    private fun stopProgressTracker() {
        progressJob?.cancel()
        progressJob = null
    }
}
