package com.yoyo.yycartoon

import android.content.SharedPreferences
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Calendar
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class WatchHistory(private val preferences: SharedPreferences) {
    private val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)

    data class WatchStat(
        val showName: String,
        val playCount: Int,
        val watchedMs: Long
    )

    fun getDailyCount(): Int {
        rolloverDailyState()
        return preferences.getInt(DAILY_COUNT, 0)
    }

    fun getDailyLimit(): Int = preferences.getInt(DAILY_LIMIT, DEFAULT_DAILY_LIMIT)

    fun setDailyLimit(limit: Int) {
        preferences.edit().putInt(DAILY_LIMIT, limit.coerceIn(1, MAX_DAILY_LIMIT)).apply()
    }

    fun getRestDurationSeconds(): Int {
        return preferences.getInt(REST_DURATION, DEFAULT_REST_DURATION_SECONDS)
            .let { duration -> REST_DURATION_CHOICES.firstOrNull { it == duration } ?: DEFAULT_REST_DURATION_SECONDS }
    }

    fun setRestDurationSeconds(duration: Int) {
        val selected = REST_DURATION_CHOICES.firstOrNull { it == duration } ?: DEFAULT_REST_DURATION_SECONDS
        preferences.edit().putInt(REST_DURATION, selected).apply()
    }

    fun getDailyRemaining(): Int = (getDailyLimit() - getDailyCount()).coerceAtLeast(0)

    fun registerEpisodeCompleted(video: VideoItem): Int {
        rolloverDailyState()
        val countedKey = DAILY_COUNTED_PREFIX + stableKey(video)
        if (preferences.getBoolean(countedKey, false)) return getDailyCount()
        val nextCount = getDailyCount() + 1
        preferences.edit()
            .putInt(DAILY_COUNT, nextCount)
            .putBoolean(countedKey, true)
            .apply()
        return nextCount
    }

    fun resetToday() {
        rolloverDailyState()
        val edit = preferences.edit().putInt(DAILY_COUNT, 0)
        preferences.all.keys.forEach { key ->
            if (key.startsWith(DAILY_COUNTED_PREFIX)) edit.remove(key)
        }
        edit.apply()
    }

    fun markWatched(video: VideoItem) {
        preferences.edit()
            .putLong(WATCHED_PREFIX + stableKey(video), System.currentTimeMillis())
            .apply()
    }

    fun isWatched(video: VideoItem): Boolean {
        return preferences.contains(WATCHED_PREFIX + stableKey(video))
    }

    fun getWatchedCount(): Int = preferences.all.keys.count { it.startsWith(WATCHED_PREFIX) }

    fun registerPlayCompleted(video: VideoItem): Int {
        val key = PLAY_COUNT_PREFIX + stableKey(video)
        val nextCount = preferences.getInt(key, 0) + 1
        preferences.edit().putInt(key, nextCount).apply()
        return nextCount
    }

    fun getPlayCount(video: VideoItem): Int {
        return preferences.getInt(PLAY_COUNT_PREFIX + stableKey(video), 0)
    }

    fun getTotalPlayCount(): Int {
        return preferences.all.entries.sumOf { entry ->
            if (entry.key.startsWith(PLAY_COUNT_PREFIX)) {
                (entry.value as? Int) ?: 0
            } else {
                0
            }
        }
    }

    fun registerWatchStats(video: VideoItem, watchedDurationMs: Long) {
        val today = today()
        val key = WATCH_STATS_PREFIX + today + "_" + stableShowKey(video.showName)
        val current = runCatching { JSONObject(preferences.getString(key, null) ?: "{}") }
            .getOrNull()
            ?: JSONObject()
        val next = JSONObject()
            .put(KEY_SHOW, video.showName)
            .put(KEY_STATS_COUNT, current.optInt(KEY_STATS_COUNT, 0) + 1)
            .put(KEY_STATS_DURATION, current.optLong(KEY_STATS_DURATION, 0) + watchedDurationMs.coerceAtLeast(0))
        preferences.edit().putString(key, next.toString()).apply()
    }

    fun getRecentWatchStats(days: Int): List<WatchStat> {
        val stats = mutableMapOf<String, WatchStat>()
        val calendar = Calendar.getInstance()
        repeat(days.coerceAtLeast(1)) {
            val date = dateFormat.format(calendar.time)
            preferences.all.keys.forEach { key ->
                if (!key.startsWith("$WATCH_STATS_PREFIX$date" + "_")) return@forEach
                val value = runCatching { JSONObject(preferences.getString(key, null) ?: return@forEach) }
                    .getOrNull()
                    ?: return@forEach
                val showName = value.optString(KEY_SHOW)
                if (showName.isEmpty()) return@forEach
                val playCount = value.optInt(KEY_STATS_COUNT, 0)
                val watchedMs = value.optLong(KEY_STATS_DURATION, 0)
                val existing = stats[showName]
                stats[showName] = WatchStat(
                    showName = showName,
                    playCount = existing?.playCount?.plus(playCount) ?: playCount,
                    watchedMs = existing?.watchedMs?.plus(watchedMs) ?: watchedMs
                )
            }
            calendar.add(Calendar.DAY_OF_YEAR, -1)
        }
        return stats.values
            .sortedWith(compareByDescending<WatchStat> { it.playCount }.thenBy { it.showName })
    }

    fun clearWatchedRecordsAndProgress() {
        val edit = preferences.edit()
        preferences.all.keys.forEach { key ->
            if (key.startsWith(WATCHED_PREFIX) ||
                key.startsWith(PROGRESS_PREFIX) ||
                key.startsWith(PROGRESS_DURATION_PREFIX) ||
                key.startsWith(PLAY_COUNT_PREFIX) ||
                key.startsWith(WATCH_STATS_PREFIX)
            ) {
                edit.remove(key)
            }
        }
        edit.remove(LAST_PLAYED)
        edit.apply()
    }

    fun getSavedPosition(video: VideoItem): Int {
        return preferences.getInt(PROGRESS_PREFIX + stableKey(video), 0)
    }

    fun getSavedDuration(video: VideoItem): Int {
        return preferences.getInt(PROGRESS_DURATION_PREFIX + stableKey(video), 0)
    }

    fun savePosition(video: VideoItem, position: Int, duration: Int) {
        val key = PROGRESS_PREFIX + stableKey(video)
        val canSave = position > MIN_SAVED_POSITION &&
            duration > MIN_SAVED_POSITION &&
            position < duration - MIN_SAVED_POSITION
        if (canSave) {
            preferences.edit()
                .putInt(key, position)
                .putInt(PROGRESS_DURATION_PREFIX + stableKey(video), duration)
                .apply()
        } else {
            preferences.edit()
                .remove(key)
                .remove(PROGRESS_DURATION_PREFIX + stableKey(video))
                .apply()
        }
    }

    fun clearPosition(video: VideoItem) {
        preferences.edit()
            .remove(PROGRESS_PREFIX + stableKey(video))
            .remove(PROGRESS_DURATION_PREFIX + stableKey(video))
            .apply()
    }

    fun setLastPlayed(video: VideoItem) {
        val value = JSONObject()
            .put(KEY_URI, video.uri.toString())
            .put(KEY_NAME, video.displayName)
            .put(KEY_SHOW, video.showName)
            .put(KEY_SEASON, video.season)
            .put(KEY_PATH, video.relativePath)
            .toString()
        preferences.edit().putString(LAST_PLAYED, value).apply()
    }

    fun getLastPlayedVideo(): VideoItem? {
        val value = preferences.getString(LAST_PLAYED, null) ?: return null
        return runCatching {
            val json = JSONObject(value)
            VideoItem(
                uri = android.net.Uri.parse(json.optString(KEY_URI)),
                displayName = json.optString(KEY_NAME),
                showName = json.optString(KEY_SHOW).ifEmpty { VideoItem.DEFAULT_SHOW },
                season = json.optString(KEY_SEASON).ifEmpty { VideoItem.DEFAULT_SEASON },
                relativePath = json.optString(KEY_PATH)
            )
        }.getOrNull()
    }

    private fun rolloverDailyState() {
        val today = today()
        if (preferences.getString(DAILY_DATE, null) == today) return
        val edit = preferences.edit()
            .putString(DAILY_DATE, today)
            .putInt(DAILY_COUNT, 0)
        preferences.all.keys.forEach { key ->
            if (key.startsWith(DAILY_COUNTED_PREFIX)) edit.remove(key)
        }
        edit.apply()
    }

    private fun today(): String = dateFormat.format(Date())

    private fun stableKey(video: VideoItem): String {
        val raw = video.uri.toString() + "|" + video.showName + "|" + video.season + "|" + video.displayName
        return MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }
    }

    private fun stableShowKey(showName: String): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(showName.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }
    }

    companion object {
        private const val DAILY_DATE = "watch_daily_date"
        private const val DAILY_COUNT = "watch_daily_count"
        private const val DAILY_LIMIT = "watch_daily_limit"
        private const val REST_DURATION = "watch_rest_duration"
        private const val DAILY_COUNTED_PREFIX = "watch_daily_counted_"
        private const val WATCHED_PREFIX = "watch_watched_"
        private const val PROGRESS_PREFIX = "watch_progress_"
        private const val PROGRESS_DURATION_PREFIX = "watch_progress_duration_"
        private const val PLAY_COUNT_PREFIX = "watch_play_count_"
        private const val WATCH_STATS_PREFIX = "watch_stats_"
        private const val LAST_PLAYED = "watch_last_played"
        private const val KEY_URI = "uri"
        private const val KEY_NAME = "name"
        private const val KEY_SHOW = "show"
        private const val KEY_SEASON = "season"
        private const val KEY_PATH = "path"
        private const val KEY_STATS_COUNT = "count"
        private const val KEY_STATS_DURATION = "duration_ms"
        private const val MIN_SAVED_POSITION = 5_000
        const val DEFAULT_DAILY_LIMIT = 4
        const val MAX_DAILY_LIMIT = 12
        const val DEFAULT_REST_DURATION_SECONDS = 20
        val REST_DURATION_CHOICES = intArrayOf(0, 10, 20, 30)
    }
}
