package com.yoyo.yycartoon

import android.app.Activity
import android.app.Dialog
import android.Manifest
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.ViewGroup
import android.widget.GridLayout
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager
import java.security.MessageDigest
import java.util.Calendar
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var preferences: SharedPreferences
    private lateinit var homePig: ImageView
    private lateinit var homeGreeting: TextView
    private lateinit var dailyProgressBar: ProgressBar
    private lateinit var dailyProgressText: TextView
    private lateinit var statusText: TextView
    private lateinit var continueCard: View
    private lateinit var continueBackdrop: ImageView
    private lateinit var continueTitleText: TextView
    private lateinit var continueEpisodeText: TextView
    private lateinit var continueProgressBar: ProgressBar
    private lateinit var startButton: Button
    private lateinit var chooseEpisodeButton: Button
    private lateinit var chooseFolderButton: Button
    private lateinit var parentCenterButton: Button

    private var videos: List<VideoItem> = emptyList()
    private var shows: List<String> = emptyList()
    private var selectedShow = VideoItem.DEFAULT_SHOW
    private var selectedSeason = VideoItem.DEFAULT_SEASON
    private var lastPickedEpisode: Uri? = null
    private var loadingVideos = false
    private lateinit var watchHistory: WatchHistory
    private lateinit var posterLoader: PosterLoader
    private val pigVoice by lazy { PigGreetingPlayer(this) }
    private val homeGreetings = PigGreetings(PigGreeting.HOME_WELCOME, PigGreeting.HOME_WAVE)
    private var pendingWelcome: PigGreeting? = null
    private var welcomeActive = false
    private val dailyRefreshHandler = Handler(Looper.getMainLooper())
    private val dailyRefresh = Runnable {
        updateUi()
        scheduleNextDayRefresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        preferences = getSharedPreferences(PREFERENCES_NAME, MODE_PRIVATE)
        watchHistory = WatchHistory(preferences)
        posterLoader = PosterLoader(this)
        bindViews()
        restoreState(savedInstanceState)
        setupListeners()
        updateUi()
        maybeLoadSavedFolder()
    }

    private fun bindViews() {
        homePig = findViewById(R.id.homePig)
        homeGreeting = findViewById(R.id.homeGreeting)
        dailyProgressBar = findViewById(R.id.dailyProgressBar)
        dailyProgressText = findViewById(R.id.dailyProgressText)
        statusText = findViewById(R.id.statusText)
        continueCard = findViewById(R.id.continueCard)
        continueCard.clipToOutline = true
        continueBackdrop = findViewById(R.id.continueBackdrop)
        continueTitleText = findViewById(R.id.continueTitleText)
        continueEpisodeText = findViewById(R.id.continueEpisodeText)
        continueProgressBar = findViewById(R.id.continueProgressBar)
        startButton = findViewById(R.id.startButton)
        chooseEpisodeButton = findViewById(R.id.chooseEpisodeButton)
        chooseFolderButton = findViewById(R.id.chooseFolderButton)
        parentCenterButton = findViewById(R.id.parentCenterButton)
    }

    private fun restoreState(savedInstanceState: Bundle?) {
        selectedShow = savedInstanceState?.getString(STATE_SELECTED_SHOW)
            ?: preferences.getString(STATE_SELECTED_SHOW, VideoItem.DEFAULT_SHOW).orEmpty()
        selectedSeason = savedInstanceState?.getString(STATE_SELECTED_SEASON)
            ?: preferences.getString(STATE_SELECTED_SEASON, VideoItem.DEFAULT_SEASON).orEmpty()
    }

    private fun setupListeners() {
        continueCard.setOnClickListener { continueWatching() }
        startButton.setOnClickListener { startWatching() }
        chooseEpisodeButton.setOnClickListener { showVideoPicker() }
        chooseFolderButton.setOnClickListener { chooseFolder() }
        parentCenterButton.setOnClickListener { openParentCenter() }
    }

    private fun maybeLoadSavedFolder() {
        val savedUri = preferences.getString(STATE_SOURCE_URI, null) ?: return
        if (savedUri == DEVICE_LIBRARY_URI) {
            openDeviceLibrary()
            return
        }
        val uri = runCatching { Uri.parse(savedUri) }.getOrNull() ?: return
        if (runCatching { contentResolver.persistedUriPermissions.any { it.uri == uri } }.getOrDefault(false)) {
            loadFolder(uri)
        } else {
            preferences.edit().remove(STATE_SOURCE_URI).apply()
        }
    }

    private fun chooseFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
            putExtra(DocumentsContract.EXTRA_EXCLUDE_SELF, false)
        }
        // Some Android TV images resolve this intent to a stub that cannot select directories.
        if (intent.resolveActivity(packageManager)?.packageName == "com.android.tv.frameworkpackagestubs") {
            openDeviceLibrary()
            return
        }
        runCatching {
            startActivityForResult(intent, REQUEST_FOLDER)
        }.onFailure {
            openDeviceLibrary()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_PLAY_VIDEO) {
            if (resultCode == Activity.RESULT_OK && videos.isNotEmpty()) {
                updateUi()
                showVideoPicker(restoreEpisodeFocus = true)
            }
            return
        }
        if (requestCode != REQUEST_FOLDER) return
        if (resultCode != Activity.RESULT_OK) {
            if (preferences.getString(STATE_SOURCE_URI, null) == null) {
                openDeviceLibrary()
            }
            return
        }
        val uri = data?.data ?: return
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
        preferences.edit().putString(STATE_SOURCE_URI, uri.toString()).apply()
        loadFolder(uri)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_VIDEO_PERMISSION) return
        if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
            loadDeviceLibrary()
        } else {
            videos = emptyList()
            updateUi()
            Toast.makeText(this, R.string.video_permission_needed, Toast.LENGTH_LONG).show()
        }
    }

    private fun loadFolder(uri: Uri, forceRebuild: Boolean = false) {
        if (loadingVideos) return
        loadingVideos = true
        statusText.setText(R.string.loading_videos)
        Thread {
            val loaded = runCatching { VideoLibrary.load(this, uri, forceRebuild) }
                .onFailure { Log.e("YYCartoon", "Failed to load indexed videos", it) }
                .getOrDefault(
                    VideoLibrary.IndexResult(
                        videos = emptyList(),
                        shows = emptyList(),
                        fromCache = false,
                        savedToUsb = false
                    )
                )
            runOnUiThread {
                val focusPlayback = videos.isEmpty() && currentFocus == chooseFolderButton
                loadingVideos = false
                videos = loaded.videos
                shows = loaded.shows
                selectedShow = selectedShow.takeIf { shows.contains(it) }
                    ?: shows.firstOrNull()
                    ?: VideoItem.DEFAULT_SHOW
                val availableSeasons = VideoLibrary.seasonsFor(videos, selectedShow)
                selectedSeason = selectedSeason.takeIf { availableSeasons.contains(it) }
                    ?: availableSeasons.firstOrNull()
                    ?: VideoItem.DEFAULT_SEASON
                preferences.edit().putString(STATE_SELECTED_SEASON, selectedSeason).apply()
                if (loaded.videos.isNotEmpty() && !loaded.savedToUsb) {
                    Toast.makeText(this, R.string.index_saved_locally, Toast.LENGTH_LONG).show()
                }
                updateUi()
                if (focusPlayback) focusPlaybackAction()
            }
        }.start()
    }

    private fun openDeviceLibrary() {
        if (hasVideoPermission()) {
            loadDeviceLibrary()
        } else {
            requestPermissions(videoPermissions(), REQUEST_VIDEO_PERMISSION)
        }
    }

    private fun loadDeviceLibrary() {
        preferences.edit().putString(STATE_SOURCE_URI, DEVICE_LIBRARY_URI).apply()
        loadingVideos = true
        statusText.setText(R.string.loading_videos)
        Thread {
            val loaded = runCatching { VideoLibrary.loadFromMediaStore(this) }
                .onFailure { Log.e("YYCartoon", "Failed to load videos from MediaStore", it) }
                .getOrDefault(emptyList())
            Log.d("YYCartoon", "MediaStore returned ${loaded.size} videos")
            runOnUiThread {
                val focusPlayback = videos.isEmpty() && currentFocus == chooseFolderButton
                loadingVideos = false
                videos = loaded
                shows = loaded.map { it.showName }.distinct().sorted()
                selectedShow = selectedShow.takeIf { shows.contains(it) }
                    ?: shows.firstOrNull()
                    ?: VideoItem.DEFAULT_SHOW
                val availableSeasons = VideoLibrary.seasonsFor(videos, selectedShow)
                selectedSeason = selectedSeason.takeIf { it in availableSeasons }
                    ?: availableSeasons.firstOrNull()
                    ?: VideoItem.DEFAULT_SEASON
                updateUi()
                if (focusPlayback) focusPlaybackAction()
            }
        }.start()
    }

    private fun hasVideoPermission(): Boolean {
        return videoPermissions().all { permission ->
            ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun focusPlaybackAction() {
        when {
            startButton.isEnabled -> startButton.requestFocus()
            chooseEpisodeButton.isEnabled -> chooseEpisodeButton.requestFocus()
        }
    }

    private fun videoPermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    private fun startWatching() {
        if (loadingVideos) return
        if (watchHistory.getDailyRemaining() == 0) {
            statusText.setText(R.string.daily_quota_used)
            Toast.makeText(this, R.string.daily_quota_used, Toast.LENGTH_LONG).show()
            return
        }
        if (videos.isEmpty()) {
            statusText.setText(R.string.no_videos)
            Toast.makeText(this, R.string.no_videos, Toast.LENGTH_LONG).show()
            return
        }
        val lastVideo = watchHistory.getLastPlayedVideo()
        val startVideo = findContinueVideo()
            ?: videos.firstOrNull { it.showName == lastVideo?.showName && !watchHistory.isWatched(it) }
            ?: videos.firstOrNull { it.showName == lastVideo?.showName }
            ?: videos.firstOrNull()
        if (startVideo == null) {
            statusText.setText(R.string.no_videos)
            return
        }
        launchPlaylist(VideoLibrary.playlistFrom(videos, startVideo))
    }

    private fun launchPlaylist(playlist: List<VideoItem>) {
        if (playlist.isEmpty()) return
        preferences.edit()
            .putString(STATE_SELECTED_SHOW, selectedShow)
            .putString(STATE_SELECTED_SEASON, selectedSeason)
            .apply()
        pigVoice.stop()
        val intent = Intent(this, PlayerActivity::class.java)
            .putParcelableArrayListExtra(EXTRA_PLAYLIST, ArrayList(playlist))
        startActivityForResult(intent, REQUEST_PLAY_VIDEO)
    }

    private fun continueWatching() {
        if (loadingVideos) return
        if (watchHistory.getDailyRemaining() == 0) {
            Toast.makeText(this, R.string.daily_quota_used, Toast.LENGTH_LONG).show()
            return
        }
        val startVideo = findContinueVideo()
        if (startVideo == null) {
            Toast.makeText(this, R.string.no_videos, Toast.LENGTH_LONG).show()
            return
        }
        selectedShow = startVideo.showName
        selectedSeason = startVideo.season
        launchPlaylist(VideoLibrary.playlistFrom(videos, startVideo))
    }

    private fun findContinueVideo(): VideoItem? {
        val lastVideo = watchHistory.getLastPlayedVideo() ?: return null
        val episodes = VideoLibrary.seriesEpisodesFor(videos, lastVideo.showName)
        val exactVideo = episodes.firstOrNull { it.uri == lastVideo.uri } ?: return null
        if (watchHistory.getSavedPosition(exactVideo) > 0) return exactVideo
        if (!watchHistory.isWatched(exactVideo)) return exactVideo
        val exactIndex = episodes.indexOf(exactVideo)
        return episodes.drop(exactIndex + 1).firstOrNull { !watchHistory.isWatched(it) }
            ?: episodes.firstOrNull { !watchHistory.isWatched(it) }
    }

    private fun updateUi() {
        val dailyCount = watchHistory.getDailyCount()
        val dailyLimit = watchHistory.getDailyLimit()
        dailyProgressBar.max = dailyLimit
        dailyProgressBar.progress = dailyCount
        dailyProgressText.text = getString(
            R.string.daily_status,
            dailyCount,
            dailyLimit,
            watchHistory.getDailyRemaining()
        )
        val hasVideos = videos.isNotEmpty()
        val canPlay = watchHistory.getDailyRemaining() > 0
        startButton.isEnabled = hasVideos && canPlay && !loadingVideos
        if (!canPlay) {
            startButton.setText(R.string.daily_quota_used_short)
        } else {
            val lastVideo = watchHistory.getLastPlayedVideo()
            val hasResume = videos.any { it.uri == lastVideo?.uri && watchHistory.getSavedPosition(it) > 0 }
            startButton.setText(
                if (hasResume) R.string.resume_last_episode else R.string.start_watching
            )
        }
        chooseEpisodeButton.isEnabled = hasVideos && !loadingVideos
        val continueVideo = findContinueVideo()
        if (continueVideo == null) {
            continueTitleText.setText(if (hasVideos) R.string.hero_badge else R.string.home_library_empty)
            continueEpisodeText.setText(if (hasVideos) R.string.home_library_ready else R.string.home_library_setup)
            continueProgressBar.visibility = View.GONE
            posterLoader.load(null, continueBackdrop, R.drawable.library_backdrop_1)
        } else {
            val savedPosition = watchHistory.getSavedPosition(continueVideo)
            val savedDuration = watchHistory.getSavedDuration(continueVideo)
            val isResuming = savedPosition > 0 && savedDuration > 0
            continueTitleText.setText(
                if (isResuming) R.string.continue_watching_title else R.string.continue_next_episode_title
            )
            continueEpisodeText.text = "${continueVideo.showName} · ${continueVideo.displayName}"
            continueProgressBar.progress = if (isResuming) {
                ((savedPosition.toLong() * 100) / savedDuration).toInt().coerceIn(0, 100)
            } else {
                0
            }
            continueProgressBar.visibility = if (isResuming) View.VISIBLE else View.GONE
            val backdropIndex = shows.indexOf(continueVideo.showName).coerceAtLeast(0)
            val backdrops = listOf(
                R.drawable.library_backdrop_1,
                R.drawable.library_backdrop_2,
                R.drawable.library_backdrop_3,
                R.drawable.library_backdrop_4
            )
            posterLoader.load(
                continueVideo.posterUri,
                continueBackdrop,
                backdrops[backdropIndex % backdrops.size]
            )
        }
        val canContinue = continueVideo != null && startButton.isEnabled
        continueCard.isEnabled = canContinue
        continueCard.isFocusable = canContinue
        continueCard.isClickable = canContinue
        continueCard.nextFocusDownId = if (startButton.isEnabled) R.id.startButton else R.id.chooseEpisodeButton
        startButton.nextFocusUpId = if (canContinue) R.id.continueCard else View.NO_ID

        if (!loadingVideos) {
            val savedUri = preferences.getString(STATE_SOURCE_URI, null)
            statusText.text = when {
                savedUri == null -> getString(R.string.source_not_selected)
                videos.isEmpty() -> getString(R.string.no_videos)
                savedUri == DEVICE_LIBRARY_URI -> getString(R.string.source_media_count, videos.size)
                else -> {
                    val showLabel = if (shows.size == 1) shows.first() else "${shows.size}部动画"
                    getString(R.string.source_selected, "$showLabel · ${videos.size} 个视频")
                }
            }
        }
    }

    private fun openParentCenter() {
        if (preferences.contains(PARENT_PIN_HASH)) {
            showPinDialog(
                getString(R.string.pin_verify),
                requireNewPin = false
            ) { showParentOptions() }
        } else {
            showPinDialog(
                getString(R.string.pin_first_setup),
                requireNewPin = true
            ) { showParentOptions() }
        }
    }

    private fun showPinDialog(
        message: String,
        requireNewPin: Boolean,
        onSuccess: () -> Unit
    ) {
        val dialog = createStyledDialog(R.layout.dialog_parent_pin)
        val contentView = dialog.findViewById<android.view.View>(android.R.id.content)
        val pinDisplay = contentView.findViewById<TextView>(R.id.pinDisplay)
        val pinHint = contentView.findViewById<TextView>(R.id.pinHint)
        val digits = StringBuilder()
        var errorMessage: String? = null

        contentView.findViewById<TextView>(R.id.pinMessage).text = message

        fun renderPin() {
            pinDisplay.text = if (digits.isEmpty()) {
                "○ ○ ○ ○"
            } else {
                (0 until digits.length).joinToString(" ") { "●" }
            }
            pinHint.text = errorMessage ?: getString(R.string.pin_hint)
        }

        fun appendDigit(digit: Int) {
            errorMessage = null
            if (digits.length < 6) {
                digits.append(digit)
            }
            renderPin()
        }

        listOf(
            R.id.pin1 to 1,
            R.id.pin2 to 2,
            R.id.pin3 to 3,
            R.id.pin4 to 4,
            R.id.pin5 to 5,
            R.id.pin6 to 6,
            R.id.pin7 to 7,
            R.id.pin8 to 8,
            R.id.pin9 to 9,
            R.id.pin0 to 0
        ).forEach { (buttonId, digit) ->
            contentView.findViewById<Button>(buttonId).setOnClickListener {
                appendDigit(digit)
            }
        }

        contentView.findViewById<Button>(R.id.pinClear).setOnClickListener {
            digits.clear()
            errorMessage = null
            renderPin()
        }
        contentView.findViewById<Button>(R.id.pinDelete).setOnClickListener {
            if (digits.isNotEmpty()) {
                digits.deleteCharAt(digits.length - 1)
            }
            errorMessage = null
            renderPin()
        }
        renderPin()
        contentView.findViewById<Button>(R.id.pinCancelButton).setOnClickListener {
            dialog.dismiss()
        }
        contentView.findViewById<Button>(R.id.pinConfirmButton).setOnClickListener {
            val pin = digits.toString()
            if (!Regex("^\\d{4,6}$").matches(pin)) {
                errorMessage = getString(R.string.pin_invalid)
                renderPin()
                return@setOnClickListener
            }
            if (requireNewPin) {
                preferences.edit().putString(PARENT_PIN_HASH, hashPin(pin)).apply()
                Toast.makeText(this, R.string.pin_reset_done, Toast.LENGTH_SHORT).show()
                dialog.dismiss()
                onSuccess()
                return@setOnClickListener
            }
            if (hashPin(pin) != preferences.getString(PARENT_PIN_HASH, null)) {
                digits.clear()
                errorMessage = getString(R.string.pin_wrong)
                renderPin()
                return@setOnClickListener
            }
            dialog.dismiss()
            onSuccess()
        }
        contentView.findViewById<Button>(R.id.pin0).requestFocus()
        dialog.show()
    }

    private fun showParentOptions() {
        val dialog = createStyledDialog(R.layout.dialog_parent_center)
        val contentView = dialog.findViewById<android.view.View>(android.R.id.content)
        val limitButton = contentView.findViewById<Button>(R.id.parentLimitButton)
        val restButton = contentView.findViewById<Button>(R.id.parentRestButton)
        val summaryText = contentView.findViewById<TextView>(R.id.parentSummaryText)
        val statsText = contentView.findViewById<TextView>(R.id.parentStatsText)

        fun refreshParentPanel() {
            limitButton.text = getString(R.string.parent_option_limit, watchHistory.getDailyLimit())
            restButton.text = getString(
                R.string.parent_option_rest,
                restDurationLabel(watchHistory.getRestDurationSeconds())
            )
            summaryText.text = getString(
                R.string.parent_center_summary,
                watchHistory.getDailyCount(),
                watchHistory.getDailyLimit(),
                watchHistory.getTotalPlayCount(),
                watchHistory.getWatchedCount()
            )
            val recentStats = watchHistory.getRecentWatchStats(days = 7)
            statsText.text = if (recentStats.isEmpty()) {
                getString(R.string.parent_stats_empty)
            } else {
                getString(R.string.parent_recent_stats) + "\n" + recentStats.take(3).joinToString("\n") { stat ->
                    getString(
                        R.string.parent_stat_item,
                        stat.showName,
                        stat.playCount,
                        formatWatchDuration(stat.watchedMs)
                    )
                }
            }
        }

        refreshParentPanel()
        limitButton.setOnClickListener {
            showDailyLimitDialog {
                refreshParentPanel()
                updateUi()
            }
        }
        restButton.setOnClickListener {
            showRestDurationDialog {
                refreshParentPanel()
            }
        }
        contentView.findViewById<Button>(R.id.parentResetPinButton).setOnClickListener {
            dialog.dismiss()
            showPinDialog(
                getString(R.string.pin_first_setup),
                requireNewPin = true
            ) {
                Toast.makeText(this, R.string.pin_reset_done, Toast.LENGTH_SHORT).show()
                showParentOptions()
            }
        }
        contentView.findViewById<Button>(R.id.parentResetTodayButton).setOnClickListener {
            watchHistory.resetToday()
            refreshParentPanel()
            updateUi()
            Toast.makeText(this, R.string.pin_limit_reset_done, Toast.LENGTH_LONG).show()
        }
        contentView.findViewById<Button>(R.id.parentResetHistoryButton).setOnClickListener {
            watchHistory.clearWatchedRecordsAndProgress()
            refreshParentPanel()
            updateUi()
            Toast.makeText(this, R.string.history_reset_done, Toast.LENGTH_LONG).show()
        }
        contentView.findViewById<Button>(R.id.parentRebuildIndexButton).setOnClickListener {
            dialog.dismiss()
            rebuildVideoIndex()
        }
        contentView.findViewById<Button>(R.id.parentCloseButton).setOnClickListener {
            dialog.dismiss()
        }
        limitButton.requestFocus()
        dialog.show()
    }

    private fun showDailyLimitDialog(onChanged: () -> Unit = {}) {
        val dialog = createStyledDialog(R.layout.dialog_parent_limit)
        val contentView = dialog.findViewById<android.view.View>(android.R.id.content)
        val grid = contentView.findViewById<GridLayout>(R.id.limitGrid)
        val currentLimit = watchHistory.getDailyLimit()
        val density = resources.displayMetrics.density
        val spacing = (8 * density).toInt()

        (1..WatchHistory.MAX_DAILY_LIMIT).forEach { limit ->
            val button = Button(this)
            button.text = getString(R.string.daily_limit_choice, limit)
            button.textSize = 23f
            button.setTextColor(getColor(R.color.text_primary))
            button.isAllCaps = false
            button.stateListAnimator = null
            button.background = getDrawable(R.drawable.parent_limit_button)
            button.isSelected = limit == currentLimit
            button.layoutParams = GridLayout.LayoutParams().apply {
                width = 0
                height = (72 * density).toInt()
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                rowSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                setMargins(0, 0, spacing, spacing)
            }
            button.setOnClickListener {
                watchHistory.setDailyLimit(limit)
                onChanged()
                dialog.dismiss()
            }
            grid.addView(button)
        }
        dialog.show()
    }

    private fun showRestDurationDialog(onChanged: () -> Unit = {}) {
        val dialog = createStyledDialog(R.layout.dialog_rest_setting)
        val contentView = dialog.findViewById<android.view.View>(android.R.id.content)
        val grid = contentView.findViewById<GridLayout>(R.id.restGrid)
        val currentDuration = watchHistory.getRestDurationSeconds()
        val density = resources.displayMetrics.density
        val spacing = (8 * density).toInt()

        WatchHistory.REST_DURATION_CHOICES.forEach { duration ->
            val button = Button(this)
            button.text = restDurationLabel(duration)
            button.textSize = 20f
            button.setTextColor(getColor(R.color.text_primary))
            button.isAllCaps = false
            button.stateListAnimator = null
            button.background = getDrawable(R.drawable.parent_limit_button)
            button.isSelected = duration == currentDuration
            button.layoutParams = GridLayout.LayoutParams().apply {
                width = 0
                height = (72 * density).toInt()
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                rowSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                setMargins(0, 0, spacing, spacing)
            }
            button.setOnClickListener {
                watchHistory.setRestDurationSeconds(duration)
                onChanged()
                dialog.dismiss()
            }
            grid.addView(button)
        }
        dialog.show()
    }

    private fun restDurationLabel(duration: Int): String {
        return if (duration == 0) {
            getString(R.string.rest_duration_off)
        } else {
            getString(R.string.rest_duration_seconds, duration)
        }
    }

    private fun formatWatchDuration(durationMs: Long): String {
        val totalMinutes = (durationMs + 59_999L) / 60_000L
        return if (totalMinutes < 60L) {
            String.format(Locale.CHINA, "%d分钟", totalMinutes)
        } else {
            String.format(Locale.CHINA, "%.1f小时", totalMinutes / 60f)
        }
    }

    private fun showVideoPicker(restoreEpisodeFocus: Boolean = false) {
        if (loadingVideos || videos.isEmpty()) {
            Toast.makeText(this, R.string.no_videos, Toast.LENGTH_LONG).show()
            return
        }
        val dialog = createStyledDialog(R.layout.dialog_video_picker)
        val contentView = dialog.findViewById<android.view.View>(android.R.id.content)
        val showRow = contentView.findViewById<LinearLayout>(R.id.showRow)
        val seasonRow = contentView.findViewById<LinearLayout>(R.id.seasonRow)
        val videoGrid = contentView.findViewById<GridLayout>(R.id.videoGrid)
        val episodeScroll = contentView.findViewById<ScrollView>(R.id.episodeScroll)
        val episodeTitle = contentView.findViewById<TextView>(R.id.pickerEpisodeTitle)
        val closeButton = contentView.findViewById<Button>(R.id.videoPickerCloseButton)
        val density = resources.displayMetrics.density
        val cardSpacing = resources.getDimensionPixelSize(R.dimen.tv_item_gap)
        val episodeHeight = resources.getDimensionPixelSize(R.dimen.picker_episode_height)
        val availableShows = shows.ifEmpty { listOf(VideoItem.DEFAULT_SHOW) }
        val episodesByShow = videos.groupBy { it.showName }
        var focusEpisode: View? = null
        val backdrops = listOf(
            R.drawable.library_backdrop_1,
            R.drawable.library_backdrop_2,
            R.drawable.library_backdrop_3,
            R.drawable.library_backdrop_4
        )

        fun renderVideos() {
            videoGrid.removeAllViews()
            episodeScroll.scrollTo(0, 0)
            focusEpisode = null
            val episodes = episodesByShow[selectedShow].orEmpty().filter { it.season == selectedSeason }
            val columns = resources.getInteger(R.integer.picker_episode_columns)
            videoGrid.columnCount = columns
            episodeTitle.text = getString(R.string.picker_episode_section_count, episodes.size)
            episodes.forEachIndexed { index, video ->
                val card = layoutInflater.inflate(R.layout.item_episode_card, videoGrid, false)
                card.id = View.generateViewId()
                card.clipToOutline = true
                if (video.uri == lastPickedEpisode) focusEpisode = card
                val posterImage = card.findViewById<ImageView>(R.id.episodePoster)
                val nameText = card.findViewById<TextView>(R.id.episodeNameText)
                val stateText = card.findViewById<TextView>(R.id.episodeStateText)
                val playCountText = card.findViewById<TextView>(R.id.episodePlayCountText)
                val progress = watchHistory.getSavedPosition(video)
                posterLoader.load(
                    video.posterUri,
                    posterImage,
                    backdrops[index % backdrops.size]
                )
                nameText.text = video.displayName
                val state = when {
                    progress > 0 -> "▶"
                    watchHistory.isWatched(video) -> "✓"
                    else -> ""
                }
                stateText.text = state
                stateText.visibility = if (state.isNotEmpty()) View.VISIBLE else View.GONE
                val playCount = watchHistory.getPlayCount(video)
                playCountText.text = getString(R.string.play_count_badge, playCount)
                playCountText.visibility = if (playCount > 0) android.view.View.VISIBLE else android.view.View.GONE
                card.layoutParams = GridLayout.LayoutParams().apply {
                    width = 0
                    height = episodeHeight
                    val column = index % columns
                    columnSpec = GridLayout.spec(column, 1f)
                    rowSpec = GridLayout.spec(index / columns)
                    marginEnd = if (column < columns - 1) cardSpacing else 0
                    bottomMargin = cardSpacing
                }
                card.setOnClickListener {
                    if (watchHistory.getDailyRemaining() == 0) {
                        Toast.makeText(this, R.string.daily_quota_used, Toast.LENGTH_LONG).show()
                        return@setOnClickListener
                    }
                    dialog.dismiss()
                    selectedShow = video.showName
                    selectedSeason = video.season
                    lastPickedEpisode = video.uri
                    launchPlaylist(VideoLibrary.playlistFrom(videos, video))
                }
                videoGrid.addView(card)
            }
        }

        fun selectedShowCard(): View? = showRow.getChildAt(availableShows.indexOf(selectedShow))

        fun selectedSeasonButton(): View? = (0 until seasonRow.childCount)
            .map { seasonRow.getChildAt(it) }.firstOrNull { it.isSelected }

        fun updatePickerFocus() {
            val showCard = selectedShowCard()
            val selectedSeasonButton = selectedSeasonButton()
            val firstEpisode = videoGrid.getChildAt(0)
            closeButton.nextFocusDownId = selectedSeasonButton?.id ?: showCard?.id ?: View.NO_ID
            for (index in 0 until showRow.childCount) {
                showRow.getChildAt(index).nextFocusRightId = selectedSeasonButton?.id ?: View.NO_ID
            }
            for (index in 0 until seasonRow.childCount) {
                seasonRow.getChildAt(index).apply {
                    nextFocusUpId = closeButton.id
                    nextFocusDownId = firstEpisode?.id ?: View.NO_ID
                    if (index == 0) nextFocusLeftId = showCard?.id ?: View.NO_ID
                }
            }
            val columns = videoGrid.columnCount
            for (index in 0 until videoGrid.childCount) {
                videoGrid.getChildAt(index).apply {
                    if (index < columns) nextFocusUpId = selectedSeasonButton?.id ?: View.NO_ID
                    if (index % columns == 0) nextFocusLeftId = showCard?.id ?: View.NO_ID
                }
            }
        }

        fun renderSeasons() {
            seasonRow.removeAllViews()
            val availableSeasons = VideoLibrary.seasonsFor(videos, selectedShow)
                .ifEmpty { listOf(VideoItem.DEFAULT_SEASON) }
            availableSeasons.forEach { season ->
                val button = Button(this)
                button.id = View.generateViewId()
                button.text = season
                button.textSize = 17f
                button.isSingleLine = true
                button.ellipsize = TextUtils.TruncateAt.END
                button.isAllCaps = false
                button.stateListAnimator = null
                button.isSelected = season == selectedSeason
                button.background = ContextCompat.getDrawable(this, R.drawable.season_chip)
                button.setTextColor(getColor(R.color.text_primary))
                button.minimumWidth = (80 * density).toInt()
                button.maxWidth = (200 * density).toInt()
                button.layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    (44 * density).toInt()
                ).apply {
                    marginEnd = cardSpacing
                }
                button.setOnClickListener {
                    selectedSeason = season
                    preferences.edit().putString(STATE_SELECTED_SEASON, selectedSeason).apply()
                    for (index in 0 until seasonRow.childCount) {
                        val child = seasonRow.getChildAt(index)
                        child.isSelected = child == button
                    }
                    renderVideos()
                    updatePickerFocus()
                    updateUi()
                }
                seasonRow.addView(button)
            }
        }

        fun renderShows() {
            availableShows.forEachIndexed { index, showName ->
                val episodes = episodesByShow[showName].orEmpty()
                val card = layoutInflater.inflate(R.layout.item_show_card, showRow, false)
                card.id = View.generateViewId()
                card.clipToOutline = true
                val backdrop = card.findViewById<android.widget.ImageView>(R.id.showBackdrop)
                val showNameText = card.findViewById<TextView>(R.id.showNameText)
                val showCountText = card.findViewById<TextView>(R.id.showCountText)
                posterLoader.load(
                    episodes.firstOrNull()?.posterUri,
                    backdrop,
                    backdrops[index % backdrops.size]
                )
                showNameText.text = showName
                showCountText.text = getString(R.string.show_episode_count, episodes.size)
                card.isSelected = showName == selectedShow
                (card.layoutParams as LinearLayout.LayoutParams).apply {
                    bottomMargin = cardSpacing
                }
                card.setOnClickListener {
                    if (selectedShow == showName) {
                        selectedSeasonButton()?.requestFocus()
                        return@setOnClickListener
                    }
                    selectedShowCard()?.isSelected = false
                    selectedShow = showName
                    card.isSelected = true
                    selectedSeason = VideoLibrary.seasonsFor(videos, selectedShow).firstOrNull()
                        ?: VideoItem.DEFAULT_SEASON
                    renderSeasons()
                    renderVideos()
                    updatePickerFocus()
                    updateUi()
                }
                showRow.addView(card)
            }
        }

        renderShows()
        renderSeasons()
        renderVideos()
        updatePickerFocus()
        closeButton.setOnClickListener { dialog.dismiss() }
        dialog.show()
        val initialFocus = if (restoreEpisodeFocus) focusEpisode ?: selectedShowCard() else selectedShowCard()
        initialFocus?.requestFocus()
    }

    private fun rebuildVideoIndex() {
        val savedUri = preferences.getString(STATE_SOURCE_URI, null)
        val uri = savedUri
            ?.takeIf { it != DEVICE_LIBRARY_URI }
            ?.let { runCatching { Uri.parse(it) }.getOrNull() }
        if (uri == null) {
            Toast.makeText(this, R.string.index_rebuild_need_folder, Toast.LENGTH_LONG).show()
            return
        }
        loadFolder(uri, forceRebuild = true)
    }

    private fun createStyledDialog(layoutId: Int): Dialog {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(layoutInflater.inflate(layoutId, null))
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.CENTER)
        }
        dialog.setOnShowListener {
            val density = resources.displayMetrics.density
            val screenWidth = resources.displayMetrics.widthPixels
            val screenHeight = resources.displayMetrics.heightPixels
            val desiredWidth = when (layoutId) {
                R.layout.dialog_video_picker -> 1000
                R.layout.dialog_parent_pin -> 500
                R.layout.dialog_parent_limit -> 620
                R.layout.dialog_rest_setting -> 620
                else -> 660
            }
            val width = minOf((desiredWidth * density).toInt(), screenWidth - (48 * density).toInt())
            val height = when (layoutId) {
                R.layout.dialog_video_picker -> minOf((620 * density).toInt(), screenHeight - (32 * density).toInt())
                R.layout.dialog_parent_center -> {
                    val contentHeight = findViewById<View>(android.R.id.content).height.takeIf { it > 0 }
                        ?: screenHeight
                    minOf((500 * density).toInt(), contentHeight - (24 * density).toInt())
                }
                else -> ViewGroup.LayoutParams.WRAP_CONTENT
            }
            dialog.window?.setLayout(width, height)
        }
        return dialog
    }




    private fun hashPin(pin: String): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(pin.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }
    }

    private fun greetIfVisible() {
        if (!welcomeActive || !hasWindowFocus()) return
        val greeting = pendingWelcome ?: return
        pendingWelcome = null
        homePig.wavePig()
        pigVoice.play(greeting)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_SELECTED_SHOW, selectedShow)
        outState.putString(STATE_SELECTED_SEASON, selectedSeason)
    }

    override fun onStart() {
        super.onStart()
        val greeting = homeGreetings.next()
        pendingWelcome = greeting
        homeGreeting.setText(greeting.text)
        updateUi()
        scheduleNextDayRefresh()
    }

    override fun onResume() {
        super.onResume()
        updateUi()
    }

    override fun onPostResume() {
        super.onPostResume()
        welcomeActive = true
        greetIfVisible()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) greetIfVisible()
    }

    override fun onPause() {
        welcomeActive = false
        pigVoice.stop()
        super.onPause()
    }

    private fun scheduleNextDayRefresh() {
        dailyRefreshHandler.removeCallbacks(dailyRefresh)
        val nextDay = Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        dailyRefreshHandler.postDelayed(
            dailyRefresh,
            (nextDay.timeInMillis - System.currentTimeMillis()).coerceAtLeast(1000L)
        )
    }

    override fun onStop() {
        dailyRefreshHandler.removeCallbacks(dailyRefresh)
        super.onStop()
    }

    override fun onDestroy() {
        posterLoader.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val PREFERENCES_NAME = "yoyo_cartoon"
        private const val STATE_SOURCE_URI = "source_uri"
        private const val STATE_SELECTED_SHOW = "selected_show"
        private const val STATE_SELECTED_SEASON = "selected_season"
        private const val PARENT_PIN_HASH = "parent_pin_hash"
        private const val REQUEST_FOLDER = 1001
        private const val REQUEST_VIDEO_PERMISSION = 1002
        private const val REQUEST_PLAY_VIDEO = 1003
        private const val DEVICE_LIBRARY_URI = "device-media"
        const val EXTRA_PLAYLIST = "playlist"
    }
}
