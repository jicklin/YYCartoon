package com.yoyo.yycartoon

import android.animation.ObjectAnimator
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.util.Log
import android.view.View
import androidx.annotation.RawRes
import androidx.annotation.StringRes

internal enum class PigGreeting(@StringRes val text: Int, @RawRes val audio: Int) {
    HOME_WELCOME(R.string.pig_home_welcome, R.raw.pig_home_welcome),
    HOME_WAVE(R.string.pig_home_wave, R.raw.pig_home_wave),
    REST_STRETCH(R.string.pig_rest_stretch, R.raw.pig_rest_stretch),
    REST_LOOK_FAR(R.string.pig_rest_look_far, R.raw.pig_rest_look_far),
    REST_RELAX(R.string.pig_rest_relax, R.raw.pig_rest_relax),
    REST_BLINK(R.string.pig_rest_blink, R.raw.pig_rest_blink)
}

internal class PigGreetings(private vararg val lines: PigGreeting) {
    private var nextIndex = lines.indices.random()

    fun next(): PigGreeting {
        val line = lines[nextIndex]
        nextIndex = (nextIndex + 1) % lines.size
        return line
    }
}

private val remainingEpisodeClips = intArrayOf(
    R.raw.pig_quota_done,
    R.raw.pig_quota_01,
    R.raw.pig_quota_02,
    R.raw.pig_quota_03,
    R.raw.pig_quota_04,
    R.raw.pig_quota_05,
    R.raw.pig_quota_06,
    R.raw.pig_quota_07,
    R.raw.pig_quota_08,
    R.raw.pig_quota_09,
    R.raw.pig_quota_10,
    R.raw.pig_quota_11,
    R.raw.pig_quota_12
)

internal class PigGreetingPlayer(context: Context) {
    private val appContext = context.applicationContext
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private var player: MediaPlayer? = null

    fun play(greeting: PigGreeting) {
        playClips(greeting.audio)
    }

    fun playRemaining(episodes: Int, then: PigGreeting? = null) {
        val quotaClip = remainingEpisodeClips.getOrNull(episodes)
        when {
            quotaClip == null && then != null -> play(then)
            quotaClip == null -> stop()
            then == null -> playClips(quotaClip)
            else -> playClips(quotaClip, then.audio)
        }
    }

    private fun playClips(@RawRes vararg clips: Int) {
        stop()
        playClip(clips, 0)
    }

    private fun playClip(clips: IntArray, index: Int) {
        val audio = clips.getOrNull(index) ?: return
        try {
            val clip = MediaPlayer.create(appContext, audio, attributes, AudioManager.AUDIO_SESSION_ID_GENERATE)
            if (clip == null) {
                Log.w("PigGreetingPlayer", "Could not load clip $audio")
                return
            }
            player = clip
            clip.setOnCompletionListener {
                if (player === it) {
                    stop()
                    playClip(clips, index + 1)
                }
            }
            clip.setOnErrorListener { source, what, extra ->
                Log.w("PigGreetingPlayer", "Playback error for clip $audio: $what/$extra")
                if (player === source) stop()
                true
            }
            clip.start()
        } catch (error: RuntimeException) {
            Log.w("PigGreetingPlayer", "Could not play clip $audio", error)
            stop()
        }
    }

    fun stop() {
        val clip = player
        player = null
        clip?.release()
    }
}

internal fun View.wavePig() {
    ObjectAnimator.ofFloat(this, View.ROTATION, 0f, -10f, 9f, -6f, 0f).apply {
        duration = 720L
        start()
    }
}
