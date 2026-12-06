@file:OptIn(UnstableApi::class)

package com.matchday.tv.player

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink

/**
 * Audio sync ("lip sync"). The player times the picture from the sound's clock, so shifting the clock the
 * player reads shifts the picture against the sound: a positive offset makes the sound come later, a
 * negative one earlier. It takes effect immediately, mid-programme.
 */
object AudioSync {
    /** Current offset in microseconds. Positive: sound later than the picture. */
    @Volatile var offsetUs: Long = 0L

    const val STEP_MS = 50
    const val MAX_MS = 1000
}

/** Builds players whose audio clock honours [AudioSync.offsetUs]. Use for every ShedTV player. */
class SyncRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink? =
        super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams)?.let { SyncedAudioSink(it) }
}

private class SyncedAudioSink(sink: AudioSink) : ForwardingAudioSink(sink) {
    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val pos = super.getCurrentPositionUs(sourceEnded)
        if (pos == AudioSink.CURRENT_POSITION_NOT_SET) return pos
        return (pos + AudioSync.offsetUs).coerceAtLeast(0L)
    }
}
