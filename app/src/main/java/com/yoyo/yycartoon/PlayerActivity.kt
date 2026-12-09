package com.yoyo.yycartoon

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.net.Uri
import android.provider.OpenableColumns
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

class PlayerActivity : AppCompatActivity() {
    private lateinit var playerView: PlayerView
    private lateinit var player: ExoPlayer
    private lateinit var playerTitle: TextView
    private lateinit var playerProgress: TextView
    private lateinit var subtitleStatus: TextView
    private lateinit var announcement: TextView
    private lateinit var donePanel: View
    private lateinit var doneTitle: TextView
    private lateinit var doneMessage: TextView
    private lateinit var doneExitHint: TextView
    private lateinit var restPanel: View
    private lateinit var restPig: View
    private lateinit var restGreeting: TextView
    private lateinit var restQuotaText: TextView
    private lateinit var restCountdownText: TextView
    private lateinit var restPhaseText: TextView
    private var restLights: List<TextView> = emptyList()
    private val pigVoice by lazy { PigGreetingPlayer(this) }
    private val restGreetings = PigGreetings(
        PigGreeting.REST_STRETCH,
        PigGreeting.REST_LOOK_FAR,
        PigGreeting.REST_RELAX,
        PigGreeting.REST_BLINK
    )

    private var playlist = mutableListOf<VideoItem>()
    private var currentIndex = 0
    private var currentVideo: VideoItem? = null
    private var resumePosition = 0
    private var finished = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var announcementRemoval = Runnable {}
    private var restBreakRunnable = Runnable {}
    private var restRemainingSeconds = 0
    private var restCountdownActive = false
    private var afterRestBreak: (() -> Unit)? = null
    private val saveProgressRunnable = object : Runnable {
        override fun run() {
            saveCurrentPosition()
            mainHandler.postDelayed(this, SAVE_PROGRESS_INTERVAL_MS)
        }
    }
    private val parentHoldHandler = Handler(Looper.getMainLooper())
    private var parentHoldStart = 0L
    private var parentHoldRunnable = Runnable {}
    private var lastBackPressTime = 0L
    private var subtitlesEnabled = true
    private var subtitleTrackHasLoaded = false
    private var speechCoach: SpeechCoach? = null
    private lateinit var watchHistory: WatchHistory

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)
        bindViews()
        watchHistory = WatchHistory(getSharedPreferences(PREFERENCES_NAME, MODE_PRIVATE))
        subtitlesEnabled = getSharedPreferences(PREFERENCES_NAME, MODE_PRIVATE)
            .getBoolean(SUBTITLES_ENABLED, true)
        speechCoach = SpeechCoach(this) { }
        initializePlayer()
        playlist = intent?.getParcelableArrayListExtra(MainActivity.EXTRA_PLAYLIST) ?: mutableListOf()
        if (playlist.isEmpty()) {
            finish()
            return
        }
        playCurrent()
    }

    private fun bindViews() {
        playerView = findViewById(R.id.videoView)
        playerTitle = findViewById(R.id.playerTitle)
        playerProgress = findViewById(R.id.playerProgress)
        subtitleStatus = findViewById(R.id.subtitleStatus)
        announcement = findViewById(R.id.announcement)
        donePanel = findViewById(R.id.donePanel)
        doneTitle = findViewById(R.id.doneTitle)
        doneMessage = findViewById(R.id.doneMessage)
        doneExitHint = findViewById(R.id.doneExitHint)
        restPanel = findViewById(R.id.restPanel)
        restPig = findViewById(R.id.restPig)
        restGreeting = findViewById(R.id.restGreeting)
        restQuotaText = findViewById(R.id.restQuotaText)
        restCountdownText = findViewById(R.id.restCountdown)
        restPhaseText = findViewById(R.id.restPhaseText)
        restLights = listOf(
            findViewById(R.id.restRedLightText),
            findViewById(R.id.restYellowLightText),
            findViewById(R.id.restGreenLightText)
        )
    }

    private fun initializePlayer() {
        player = ExoPlayer.Builder(this).build()
        playerView.player = player
        applySubtitleSelection()
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    playNextAfterCompletion()
                } else if (playbackState == Player.STATE_READY) {
                    subtitleTrackHasLoaded = true
                    updateSubtitleStatus()
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                if (currentVideo == null || tracks.isEmpty) return
                subtitleTrackHasLoaded = true
                selectFallbackSubtitle(tracks)
                updateSubtitleStatus(tracks)
            }

            override fun onPlayerError(error: PlaybackException) {
                Toast.makeText(
                    this@PlayerActivity,
                    getString(R.string.playback_failed, error.errorCodeName),
                    Toast.LENGTH_LONG
                ).show()
                playNextAfterError()
            }
        })
    }

    private fun playCurrent() {
        pigVoice.stop()
        if (finished || currentIndex >= playlist.size) {
            finishSession()
            return
        }
        saveCurrentPosition()
        val video = playlist[currentIndex]
        currentVideo = video
        subtitleTrackHasLoaded = false
        subtitleStatus.visibility = View.GONE
        applySubtitleSelection()
        resumePosition = watchHistory.getSavedPosition(video)
        watchHistory.setLastPlayed(video)
        playerTitle.text = video.displayName
        playerProgress.text = String.format(
            Locale.CHINA,
            "%s · %d/%d",
            video.season,
            currentIndex + 1,
            playlist.size
        )
        val announcementText = getString(
            R.string.now_playing,
            video.showName,
            video.season,
            video.displayName
        )
        announcement.text = announcementText
        announcement.visibility = View.VISIBLE
        speechCoach?.speak(announcementText)
        mainHandler.removeCallbacks(announcementRemoval)
        announcementRemoval = Runnable { announcement.visibility = View.GONE }
        mainHandler.postDelayed(announcementRemoval, ANNOUNCEMENT_DURATION)
        player.setMediaItem(buildMediaItem(video), resumePosition.toLong())
        player.prepare()
        player.playWhenReady = true
        playerView.requestFocus()
        mainHandler.removeCallbacks(saveProgressRunnable)
        mainHandler.postDelayed(saveProgressRunnable, SAVE_PROGRESS_INTERVAL_MS)
    }

    private fun buildMediaItem(video: VideoItem): MediaItem {
        val subtitleUri = video.subtitleUri ?: return MediaItem.fromUri(video.uri)
        val mimeType = subtitleMimeType(subtitleUri) ?: return MediaItem.fromUri(video.uri)
        val subtitle = MediaItem.SubtitleConfiguration.Builder(subtitleUri)
            .setMimeType(mimeType)
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .setLabel(getString(R.string.external_subtitle_label))
            .build()
        return MediaItem.Builder()
            .setUri(video.uri)
            .setSubtitleConfigurations(listOf(subtitle))
            .build()
    }

    private fun subtitleMimeType(uri: Uri): String? {
        fun forName(name: String?): String? = when (name?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)) {
            "srt" -> MimeTypes.APPLICATION_SUBRIP
            "vtt" -> MimeTypes.TEXT_VTT
            "ass", "ssa" -> MimeTypes.TEXT_SSA
            "ttml" -> MimeTypes.APPLICATION_TTML
            else -> null
        }
        return forName(uri.lastPathSegment) ?: runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor -> if (cursor.moveToFirst()) forName(cursor.getString(0)) else null }
        }.getOrNull()
    }

    private fun applySubtitleSelection() {
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !subtitlesEnabled)
            .setPreferredTextLanguages("zh", "zh-CN", "zh-TW")
            .setSelectUndeterminedTextLanguage(true)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .build()
    }

    private fun selectFallbackSubtitle(tracks: Tracks) {
        if (!subtitlesEnabled || tracks.isTypeSelected(C.TRACK_TYPE_TEXT)) return
        if (player.trackSelectionParameters.overrides.values.any { it.type == C.TRACK_TYPE_TEXT }) return
        val group = tracks.groups.firstOrNull { candidate ->
            candidate.type == C.TRACK_TYPE_TEXT && candidate.isSupported
        } ?: return
        val track = (0 until group.length).firstOrNull { group.isTrackSupported(it) } ?: return
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, track))
            .build()
    }

    private fun updateSubtitleStatus(tracks: Tracks = player.currentTracks) {
        if (!subtitleTrackHasLoaded || currentVideo == null) return
        subtitleStatus.visibility = View.VISIBLE
        subtitleStatus.setText(when {
            !tracks.isTypeSupported(C.TRACK_TYPE_TEXT) -> R.string.subtitle_unavailable
            subtitlesEnabled -> R.string.subtitle_enabled
            else -> R.string.subtitle_disabled
        })
    }

    private fun playNextAfterCompletion() {
        if (finished) return
        val video = currentVideo ?: return
        mainHandler.removeCallbacks(saveProgressRunnable)
        val watchedDuration = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L
        watchHistory.markWatched(video)
        watchHistory.clearPosition(video)
        watchHistory.registerEpisodeCompleted(video)
        watchHistory.registerPlayCompleted(video)
        watchHistory.registerWatchStats(video, watchedDuration)
        currentVideo = null
        resumePosition = 0
        currentIndex++
        val remainingEpisodes = watchHistory.getDailyRemaining()
        when {
            remainingEpisodes == 0 || currentIndex >= playlist.size -> finishSession(episodeCompleted = true)
            else -> startRestBreak(remainingEpisodes) { playCurrent() }
        }
    }

    private fun startRestBreak(remainingEpisodes: Int, onBreakFinished: () -> Unit) {
        if (finished) return
        val restDuration = watchHistory.getRestDurationSeconds()
        if (restDuration <= 0) {
            onBreakFinished()
            return
        }
        restRemainingSeconds = restDuration
        afterRestBreak = onBreakFinished
        announcement.visibility = View.GONE
        val greeting = restGreetings.next()
        restGreeting.setText(greeting.text)
        restQuotaText.text = getString(R.string.daily_remaining_episodes, remainingEpisodes)
        restPanel.visibility = View.VISIBLE
        restPig.wavePig()
        renderRestCountdown()
        speechCoach?.stop()
        pigVoice.playRemaining(remainingEpisodes, then = greeting)
        scheduleRestBreakTick()
    }

    private fun scheduleRestBreakTick() {
        mainHandler.removeCallbacks(restBreakRunnable)
        if (!restCountdownActive) return
        restBreakRunnable = Runnable {
            restRemainingSeconds--
            if (restRemainingSeconds <= 0) {
                finishRestBreak()
            } else {
                renderRestCountdown()
                scheduleRestBreakTick()
            }
        }
        mainHandler.postDelayed(restBreakRunnable, 1000L)
    }

    private fun renderRestCountdown() {
        val activeLightIndex = activeRestLightIndex()
        restLights.forEachIndexed { index, lightText ->
            val light = lightText.parent as View
            val isActive = index == activeLightIndex
            light.alpha = if (isActive) 1f else 0.18f
            lightText.text = if (isActive) restRemainingSeconds.toString() else ""
        }
        restPhaseText.text = getString(activeRestPhaseText())
        val textRes = if (restRemainingSeconds == 1) {
            R.string.rest_final_countdown
        } else {
            R.string.rest_countdown
        }
        restCountdownText.text = getString(textRes, restRemainingSeconds)
    }

    private fun activeRestLightIndex(): Int {
        return when {
            restRemainingSeconds > restYellowStartSeconds() -> 0
            restRemainingSeconds > restGreenStartSeconds() -> 1
            else -> 2
        }
    }

    private fun restGreenStartSeconds(): Int {
        return max(1, (watchHistory.getRestDurationSeconds() * 0.15f).roundToInt())
    }

    private fun restYellowStartSeconds(): Int {
        return restGreenStartSeconds() + max(1, (watchHistory.getRestDurationSeconds() * 0.25f).roundToInt())
    }

    private fun activeRestPhaseText(): Int {
        return when (activeRestLightIndex()) {
            0 -> R.string.rest_phase_red
            1 -> R.string.rest_phase_yellow
            else -> R.string.rest_phase_green
        }
    }

    private fun finishRestBreak() {
        mainHandler.removeCallbacks(restBreakRunnable)
        restRemainingSeconds = 0
        restPanel.visibility = View.GONE
        val nextAction = afterRestBreak
        afterRestBreak = null
        if (!finished) nextAction?.invoke()
    }

    private fun playNextAfterError() {
        if (finished) return
        saveCurrentPosition()
        currentVideo = null
        resumePosition = 0
        currentIndex++
        if (currentIndex >= playlist.size) {
            finishSession()
        } else {
            playCurrent()
        }
    }

    private fun finishSession(episodeCompleted: Boolean = false) {
        if (finished) return
        finished = true
        mainHandler.removeCallbacks(announcementRemoval)
        mainHandler.removeCallbacks(saveProgressRunnable)
        mainHandler.removeCallbacks(restBreakRunnable)
        afterRestBreak = null
        restRemainingSeconds = 0
        restPanel.visibility = View.GONE
        saveCurrentPosition()
        player.stop()
        announcement.visibility = View.GONE
        val remainingEpisodes = watchHistory.getDailyRemaining()
        if (remainingEpisodes == 0) {
            doneTitle.setText(R.string.session_done_title)
            doneMessage.text = getString(R.string.session_done_message, watchHistory.getDailyCount())
            doneExitHint.setText(R.string.parent_exit)
        } else {
            doneTitle.setText(
                if (episodeCompleted) R.string.session_no_more_episodes else R.string.session_playlist_done_title
            )
            doneMessage.text = getString(R.string.daily_remaining_episodes, remainingEpisodes)
            doneExitHint.setText(R.string.session_back_to_picker)
        }
        donePanel.visibility = View.VISIBLE
        speechCoach?.stop()
        if (episodeCompleted) pigVoice.playRemaining(remainingEpisodes)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && !finished && restRemainingSeconds == 0) {
            val seekAmount = when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> SEEK_STEP_MS
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> -SEEK_STEP_MS
                else -> null
            }
            if (seekAmount != null) {
                seekBy(seekAmount)
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun seekBy(amountMs: Int) {
        val duration = player.duration
        if (duration == C.TIME_UNSET || duration <= 0 || currentVideo == null) return
        val target = (player.currentPosition + amountMs)
            .coerceIn(0L, (duration - 1000L).coerceAtLeast(0L))
        player.seekTo(target)
        val direction = if (amountMs > 0) R.string.seek_forward else R.string.seek_backward
        announcement.text = getString(direction, formatTime(target.toInt()), formatTime(duration.toInt()))
        announcement.visibility = View.VISIBLE
        mainHandler.removeCallbacks(announcementRemoval)
        announcementRemoval = Runnable { announcement.visibility = View.GONE }
        mainHandler.postDelayed(announcementRemoval, SEEK_ANNOUNCEMENT_DURATION)
    }

    private fun formatTime(milliseconds: Int): String {
        val seconds = milliseconds / 1000
        return String.format(Locale.CHINA, "%02d:%02d", seconds / 60, seconds % 60)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            handleBackToPicker()
            return true
        }
        if (restRemainingSeconds > 0) return true
        if (finished) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                if (watchHistory.getDailyRemaining() > 0) {
                    setResult(RESULT_OK)
                    finish()
                    return true
                }
                parentHoldStart = System.currentTimeMillis()
                parentHoldRunnable = Runnable { finish() }
                parentHoldHandler.postDelayed(parentHoldRunnable, PARENT_HOLD_DURATION)
                return true
            }
            return true
        }
        return when (keyCode) {
            KeyEvent.KEYCODE_CAPTIONS,
            KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (event?.repeatCount == 0) toggleSubtitles()
                true
            }
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                togglePlayback()
                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    private fun handleBackToPicker() {
        val now = System.currentTimeMillis()
        if (now - lastBackPressTime < DOUBLE_BACK_INTERVAL_MS) {
            mainHandler.removeCallbacks(announcementRemoval)
            mainHandler.removeCallbacks(saveProgressRunnable)
            mainHandler.removeCallbacks(restBreakRunnable)
            afterRestBreak = null
            restRemainingSeconds = 0
            saveCurrentPosition()
            player.stop()
            setResult(RESULT_OK)
            finish()
        } else {
            lastBackPressTime = now
            if (player.isPlaying) player.pause()
            saveCurrentPosition()
            Toast.makeText(this, R.string.press_back_again_to_picker, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (finished && (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)) {
            if (isFinishing) return true
            parentHoldHandler.removeCallbacks(parentHoldRunnable)
            if (System.currentTimeMillis() - parentHoldStart < PARENT_HOLD_DURATION) {
                Toast.makeText(this, R.string.parent_exit, Toast.LENGTH_SHORT).show()
            }
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun togglePlayback() {
        if (player.isPlaying) {
            player.pause()
            Toast.makeText(this, R.string.paused, Toast.LENGTH_SHORT).show()
        } else {
            player.play()
            Toast.makeText(this, R.string.playing, Toast.LENGTH_SHORT).show()
        }
    }

    private fun toggleSubtitles() {
        if (!subtitleTrackHasLoaded || !player.currentTracks.isTypeSupported(C.TRACK_TYPE_TEXT)) {
            Toast.makeText(
                this,
                if (subtitleTrackHasLoaded) R.string.subtitle_unavailable_hint else R.string.subtitle_loading,
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        subtitlesEnabled = !subtitlesEnabled
        applySubtitleSelection()
        if (subtitlesEnabled) selectFallbackSubtitle(player.currentTracks)
        updateSubtitleStatus()
        getSharedPreferences(PREFERENCES_NAME, MODE_PRIVATE).edit()
            .putBoolean(SUBTITLES_ENABLED, subtitlesEnabled)
            .apply()
        Toast.makeText(
            this,
            if (subtitlesEnabled) R.string.subtitle_enabled else R.string.subtitle_disabled,
            Toast.LENGTH_SHORT
        ).show()
    }

    override fun onPause() {
        restCountdownActive = false
        mainHandler.removeCallbacks(restBreakRunnable)
        pigVoice.stop()
        speechCoach?.stop()
        saveCurrentPosition()
        if (!finished && player.isPlaying) player.pause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        restCountdownActive = true
        if (!finished && restRemainingSeconds > 0) scheduleRestBreakTick()
    }

    override fun onDestroy() {
        if (::player.isInitialized) {
            saveCurrentPosition()
            player.release()
        }
        mainHandler.removeCallbacks(announcementRemoval)
        mainHandler.removeCallbacks(saveProgressRunnable)
        mainHandler.removeCallbacks(restBreakRunnable)
        parentHoldHandler.removeCallbacks(parentHoldRunnable)
        speechCoach?.shutdown()
        super.onDestroy()
    }

    private fun saveCurrentPosition() {
        val video = currentVideo ?: return
        val duration = player.duration
        if (duration == C.TIME_UNSET || duration <= 0) return
        watchHistory.savePosition(video, player.currentPosition.toInt(), duration.toInt())
    }

    companion object {
        private const val ANNOUNCEMENT_DURATION = 3800L
        private const val SEEK_ANNOUNCEMENT_DURATION = 2000L
        private const val SAVE_PROGRESS_INTERVAL_MS = 5000L
        private const val SEEK_STEP_MS = 10_000
        private const val PARENT_HOLD_DURATION = 3000L
        private const val DOUBLE_BACK_INTERVAL_MS = 1800L
        private const val SUBTITLES_ENABLED = "subtitles_enabled"
        private const val PREFERENCES_NAME = "yoyo_cartoon"
    }
}
