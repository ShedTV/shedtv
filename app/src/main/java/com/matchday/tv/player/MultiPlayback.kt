package com.matchday.tv.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory

/** One way of playing a channel: its address, the user agent that goes with it, and whose connection it uses. */
data class MultiStream(val url: String, val userAgent: String, val subId: String)

/**
 * The two players behind Multiview. They are separate from [LivePlayback], which stays stopped meanwhile,
 * and only exist while Multiview is on screen, so nobody else pays for them.
 */
class MultiPlayback(private val context: Context) {
    private var slots: List<MultiSlot> = emptyList()

    /** Set when pictures are being dropped because the device can't keep up. */
    var struggling by mutableStateOf(false)
        private set

    fun open(): List<MultiSlot> {
        release()
        struggling = false
        slots = List(2) { MultiSlot(context) { struggling = true } }
        return slots
    }

    /** The subscription behind each connection in use; the same one twice if both are on it. */
    fun busySubs(): List<String> = slots.mapNotNull { it.busySub }

    /** Give up one connection on [subId] to a recording: the silent channel's, if either will do. False if there's none. */
    fun giveUp(subId: String): Boolean {
        val slot = slots.filter { it.busySub == subId }.minByOrNull { if (it.hasSound) 1 else 0 } ?: return false
        slot.giveUp("Stopped, because a recording\nneeded this connection.")
        return true
    }

    /** Close both connections, keeping the players (the app went to the background). */
    fun stop() = slots.forEach { it.stop() }

    fun resume() = slots.forEach { it.resume() }

    fun release() {
        slots.forEach { it.release() }
        slots = emptyList()
    }
}

/** One of the two pictures: plays a channel, and reconnects or moves to its next stream when it fails. */
@OptIn(UnstableApi::class)
class MultiSlot(context: Context, private val onStruggling: () -> Unit) {
    /** What to show over the picture, or null when it's playing. */
    var status by mutableStateOf<String?>(null)
        private set

    /** The subscription this picture is using, or null when it has stopped or given up. */
    val busySub: String?
        get() = streams.getOrNull(index)?.subId.takeIf { !released && (reconnecting || player.playbackState != Player.STATE_IDLE) }

    var hasSound = false
        private set

    private val handler = Handler(Looper.getMainLooper())
    private var streams: List<MultiStream> = emptyList()
    private var index = 0
    private var failures = 0
    private var maxFailures = MAX_FAILURES
    private var released = false
    private var reconnecting = false
    @Volatile private var agent = ""

    val player: ExoPlayer = run {
        val factory = DataSource.Factory {
            DefaultHttpDataSource.Factory()
                .setUserAgent(agent)
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(10_000)
                .setReadTimeoutMs(15_000)
                .createDataSource()
        }
        // Much smaller buffers than the main player: two full-size ones could run a 1 GB Fire Stick out of memory.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(8_000, 15_000, 1_500, 3_000)
            .setTargetBufferBytes(24 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        ExoPlayer.Builder(context, SyncRenderersFactory(context))
            .setMediaSourceFactory(DefaultMediaSourceFactory(factory))
            .setLoadControl(loadControl)
            .build()
            .apply {
                playWhenReady = true
                videoChangeFrameRateStrategy = C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .setMaxVideoSize(1280, 720) // only matters for channels that offer a choice of sizes
                    .build()
            }
    }

    private val stuck = Runnable { failed("Buffering") }
    private val reconnect = Runnable { open() }
    /** Only a good spell clears the count. Otherwise two channels sharing one connection would knock each other off for ever. */
    private val settled = Runnable { failures = 0 }

    init {
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state != Player.STATE_IDLE) handler.removeCallbacks(stuck)
                when (state) {
                    Player.STATE_BUFFERING -> {
                        if (status == null) status = "Buffering…"
                        handler.removeCallbacks(settled)
                        handler.postDelayed(stuck, STUCK_MS)
                    }
                    Player.STATE_READY -> {
                        status = null
                        handler.removeCallbacks(settled)
                        handler.postDelayed(settled, SETTLED_MS)
                    }
                    Player.STATE_ENDED -> failed("Stopped") // live channels don't end: the connection was closed
                    else -> Unit
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (error.errorCode in DECODER_ERRORS) decoderFailed() else failed("Reconnecting")
            }
        })
        player.addAnalyticsListener(object : AnalyticsListener {
            private var bursts = 0
            override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
                // Reported every 50 frames or so. Twice in a row at over 3 a second is a device that can't keep up.
                if (elapsedMs in 1..(droppedFrames * 333L)) { if (++bursts >= 2) onStruggling() } else bursts = 0
            }
        })
    }

    /**
     * Play a channel from the first of [list], with the rest as fallbacks. Carries on if it's already playing it.
     * [persist] off gives up the first time it's cut off: for a channel that may be one connection too many,
     * where trying again would only knock the other one off, over and over.
     */
    fun play(list: List<MultiStream>, persist: Boolean = true) {
        maxFailures = if (persist) MAX_FAILURES else 0
        val same = list.isNotEmpty() && streams.getOrNull(index) == list.first() &&
            (player.playbackState != Player.STATE_IDLE || reconnecting)
        streams = list
        index = 0
        if (same) return
        failures = 0
        // Let the old connection close before opening the new one, or the provider may count one too many and cut off the other picture.
        stop()
        if (list.isEmpty()) { status = "Couldn't get this channel's address."; return }
        status = "Connecting…"
        reconnectIn(HANDOVER_MS)
    }

    /** The silent picture doesn't decode sound at all: less work, and Dolby sound can only go to the TV once. */
    fun setSound(on: Boolean, language: String?) {
        hasSound = on
        if (released) return
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, !on)
            .setPreferredAudioLanguage(language)
            .build()
    }

    fun stop() {
        handler.removeCallbacksAndMessages(null)
        reconnecting = false
        if (released) return
        player.stop()
        player.clearMediaItems()
    }

    /** Close the connection for good, until a channel is chosen again. */
    fun giveUp(why: String) {
        stop()
        streams = emptyList()
        status = why
    }

    fun resume() {
        if (released || streams.isEmpty()) return
        failures = 0
        status = "Connecting…"
        open()
    }

    fun release() {
        if (released) return
        stop()
        released = true
        player.release()
    }

    private fun reconnectIn(ms: Long) {
        reconnecting = true
        handler.postDelayed(reconnect, ms)
    }

    private fun open() {
        handler.removeCallbacksAndMessages(null)
        reconnecting = false
        val s = streams.getOrNull(index) ?: return
        if (released) return
        agent = s.userAgent
        player.setMediaItem(
            MediaItem.Builder().setUri(s.url)
                .apply { if (s.url.endsWith(".m3u8")) setMimeType(MimeTypes.APPLICATION_M3U8) }
                .build()
        )
        player.prepare()
        player.play()
    }

    private fun failed(what: String) {
        failures++
        // Let go of the connection while waiting, so the other picture can have it.
        stop()
        when {
            failures > maxFailures -> status = (if (maxFailures == 0) "This channel was cut off." else "This channel keeps stopping.") + "\nYour subscription may not allow another connection."
            else -> {
                if (failures >= 2 && index < streams.lastIndex) index++
                status = "$what. Trying again… ($failures/$maxFailures)"
                reconnectIn(1_500L * failures)
            }
        }
    }

    /** The device has no video decoder to spare for this one. Another version may be smaller; trying the same again won't help. */
    private fun decoderFailed() {
        stop()
        if (index < streams.lastIndex) {
            index++
            status = "Trying another version…"
            reconnectIn(HANDOVER_MS)
        } else {
            status = "This device can't show this channel\nat the same time as the other one."
        }
    }

    private companion object {
        const val STUCK_MS = 15_000L
        const val SETTLED_MS = 20_000L
        const val HANDOVER_MS = 500L
        const val MAX_FAILURES = 4
        val DECODER_ERRORS = PlaybackException.ERROR_CODE_DECODER_INIT_FAILED..PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED
    }
}
