@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.matchday.tv.ui

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import android.app.Activity
import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn as AndroidXOptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.matchday.tv.AppViewModel
import com.matchday.tv.data.Playable
import com.matchday.tv.player.FrameRateMatcher
import kotlinx.coroutines.delay

private const val SEEK_SMALL = 10_000L
private const val SEEK_BIG = 60_000L

@AndroidXOptIn(UnstableApi::class)
@Composable
fun VodPlayerScreen(vm: AppViewModel) {
    val lib = vm.library
    val context = LocalContext.current
    val activity = context as Activity
    var item by remember { mutableStateOf(lib.playing) }
    val current = item ?: run { vm.closePlayer(); return }
    LaunchedEffect(current.id) { vm.useAudioSync(if (current.kind == "episode" && current.parentId != null) "series:" + current.parentId else "movie:" + current.id) }

    var showOverlay by remember { mutableStateOf(true) }
    var overlayNonce by remember { mutableIntStateOf(0) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(true) }
    var status by remember { mutableStateOf<String?>("Loading…") }
    var upNextIn by remember { mutableIntStateOf(-1) }
    val focus = remember { FocusRequester() }
    var menuOpen by remember { mutableStateOf(false) }
    var scrubbing by remember { mutableStateOf(false) }
    val touch = hasTouchScreen()

    val player = remember {
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(lib.playing?.userAgent ?: com.matchday.tv.data.UserAgents.current)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(30_000)
        ExoPlayer.Builder(context, com.matchday.tv.player.SyncRenderersFactory(context))
            .setMediaSourceFactory(DefaultMediaSourceFactory(androidx.media3.datasource.DefaultDataSource.Factory(context, http)))
            .build()
            .apply {
                playWhenReady = true
                videoChangeFrameRateStrategy = C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
            }
    }

    fun poke() { showOverlay = true; overlayNonce++ }
    fun save() {
        val p = item ?: return
        val d = player.duration
        if (d > 0 && d != C.TIME_UNSET) {
            com.matchday.tv.download.DownloadManager.savePosition(p.id, player.currentPosition, d)
            if (vm.isOnline) lib.savePosition(p, player.currentPosition, d)
        }
    }
    fun playNext(): Boolean {
        val p = item ?: return false
        val next = p.upNext.firstOrNull() ?: return false
        item = next.copy(upNext = p.upNext.drop(1))
        return true
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_BUFFERING -> if (status == null) status = "Buffering…"
                    Player.STATE_READY -> status = null
                    Player.STATE_ENDED -> {
                        save()
                        if (vm.sleepChoice == com.matchday.tv.SLEEP_EPISODE) vm.goToSleep()
                        else if (item?.upNext?.isNotEmpty() == true) upNextIn = 5 else vm.closePlayer()
                    }
                    else -> Unit
                }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                FrameRateMatcher.match(activity, player.videoFormat?.frameRate ?: -1f, fallback = null)
            }
            override fun onPlayerError(error: PlaybackException) {
                status = "Couldn't play this (${error.errorCodeName}). Try again or pick another."
            }
        }
        player.addListener(listener)
        onDispose {
            save()
            player.removeListener(listener)
            player.release()
            if (vm.sleepChoice == com.matchday.tv.SLEEP_EPISODE) vm.setSleepTimer(0) // it was for this episode only
            if (vm.stay50Hz) FrameRateMatcher.match(activity, 50f) else FrameRateMatcher.reset(activity)
        }
    }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                save()
                player.pause()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Load whatever is current; resumes from its saved point.
    LaunchedEffect(current.id) {
        status = "Loading…"
        upNextIn = -1
        vm.applySubtitlePrefs(player)
        player.setMediaItem(MediaItem.fromUri(current.url), current.startAt)
        player.prepare()
        player.play()
        poke()
    }

    // Tick: progress for the overlay, and a resume point every 15 seconds.
    LaunchedEffect(Unit) {
        var n = 0
        while (true) {
            delay(1_000)
            position = player.currentPosition
            duration = player.duration.takeIf { it > 0 && it != C.TIME_UNSET } ?: 0
            if (++n % 15 == 0 && player.isPlaying) save()
        }
    }

    // "Next episode in 5…" countdown.
    LaunchedEffect(upNextIn) {
        if (upNextIn > 0) { delay(1_000); upNextIn-- }
        else if (upNextIn == 0) { if (!playNext()) vm.closePlayer() }
    }

    LaunchedEffect(showOverlay, overlayNonce, playing, scrubbing) {
        if (showOverlay && playing && !scrubbing) { delay(4_000); showOverlay = false }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    BackHandler {
        when {
            menuOpen -> { menuOpen = false; runCatching { focus.requestFocus() } }
            upNextIn >= 0 -> { upNextIn = -1; vm.closePlayer() }
            showOverlay && playing -> showOverlay = false
            else -> vm.closePlayer()
        }
    }

    fun seekBy(ms: Long) {
        val d = player.duration.takeIf { it > 0 && it != C.TIME_UNSET } ?: Long.MAX_VALUE
        player.seekTo((player.currentPosition + ms).coerceIn(0, d - 1_000))
        position = player.currentPosition
        poke()
    }
    fun seekTo(ms: Long) {
        val d = player.duration.takeIf { it > 0 && it != C.TIME_UNSET } ?: return
        player.seekTo(ms.coerceIn(0, d - 1_000))
        position = player.currentPosition
        poke()
    }
    fun playPause() {
        if (upNextIn >= 0) { upNextIn = 0 } else if (player.isPlaying) player.pause() else player.play()
        poke()
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                if (menuOpen) return@onPreviewKeyEvent false
                when (e.key.nativeKeyCode) {
                    AndroidKeyEvent.KEYCODE_MENU, AndroidKeyEvent.KEYCODE_DPAD_DOWN -> { showOverlay = false; menuOpen = true; true }
                    AndroidKeyEvent.KEYCODE_DPAD_CENTER, AndroidKeyEvent.KEYCODE_ENTER,
                    AndroidKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, AndroidKeyEvent.KEYCODE_SPACE -> {
                        if (upNextIn >= 0) { upNextIn = 0 } else if (player.isPlaying) player.pause() else player.play()
                        poke(); true
                    }
                    AndroidKeyEvent.KEYCODE_MEDIA_PLAY -> { player.play(); poke(); true }
                    AndroidKeyEvent.KEYCODE_MEDIA_PAUSE -> { player.pause(); poke(); true }
                    AndroidKeyEvent.KEYCODE_DPAD_LEFT -> { seekBy(-SEEK_SMALL); true }
                    AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> { seekBy(SEEK_SMALL * 3); true }
                    AndroidKeyEvent.KEYCODE_MEDIA_REWIND -> { seekBy(-SEEK_BIG); true }
                    AndroidKeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { seekBy(SEEK_BIG); true }
                    AndroidKeyEvent.KEYCODE_DPAD_UP, AndroidKeyEvent.KEYCODE_INFO -> { poke(); true }
                    AndroidKeyEvent.KEYCODE_MEDIA_NEXT -> { save(); playNext(); true }
                    else -> false
                }
            }
            .pinchToFill { vm.fillScreen = it }
            .pointerInput(Unit) {
                detectTapGestures(
                    // On a phone a tap shows or hides the controls, like other players; pausing is the middle button.
                    onTap = { if (showOverlay) showOverlay = false else poke() },
                    onDoubleTap = { o -> if (o.x < size.width / 2) seekBy(-10_000) else seekBy(30_000); poke() },
                    onLongPress = { showOverlay = false; menuOpen = true },
                )
            }
            .focusRequester(focus)
            .focusable(),
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    keepScreenOn = true
                    styleSubtitles()
                    this.player = player
                }
            },
            update = { it.resizeMode = if (vm.fillScreen) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT },
            modifier = Modifier.fillMaxSize(),
        )

        status?.let {
            Text(
                it, color = Palette.Text, fontSize = 18.sp,
                modifier = Modifier.align(Alignment.Center)
                    .background(Color(0xCC07090C), RoundedCornerShape(12.dp))
                    .padding(horizontal = 22.dp, vertical = 12.dp),
            )
        }

        if (upNextIn >= 0) {
            val next = current.upNext.firstOrNull()
            Column(
                Modifier.align(Alignment.BottomEnd).padding(36.dp)
                    .background(Color(0xE607090C), RoundedCornerShape(14.dp)).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text("UP NEXT IN $upNextIn", color = Palette.Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                Text(next?.subtitle.orEmpty(), color = Palette.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text("OK to play now  ·  Back to stop", color = Palette.TextMuted, fontSize = 12.sp)
            }
        }

        AnimatedVisibility(
            visible = menuOpen,
            enter = androidx.compose.animation.slideInHorizontally { it } + fadeIn(),
            exit = androidx.compose.animation.slideOutHorizontally { it } + fadeOut(),
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            TrackMenu(vm, player, onLastChannel = null, episode = current.kind == "episode") {
                menuOpen = false
                runCatching { focus.requestFocus() }
            }
        }

        AnimatedVisibility(visible = (showOverlay || !playing) && !menuOpen, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
            VodOverlay(
                current, position, duration, playing, touch,
                onSkip = { seekBy(it) }, onSeekTo = { seekTo(it) }, onPlayPause = { playPause() },
                onScrubbing = { scrubbing = it; poke() },
            )
        }
    }
}

@Composable
private fun VodOverlay(
    p: Playable, position: Long, duration: Long, playing: Boolean, touch: Boolean,
    onSkip: (Long) -> Unit, onSeekTo: (Long) -> Unit, onPlayPause: () -> Unit, onScrubbing: (Boolean) -> Unit,
) {
    // Where your finger is on the bar while you drag it; the film jumps there when you let go.
    var scrub by remember { mutableStateOf<Long?>(null) }
    val shownAt = scrub ?: position
    Box(Modifier.fillMaxSize()) {
        if (touch) {
            Row(
                Modifier.align(Alignment.Center),
                horizontalArrangement = Arrangement.spacedBy(36.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RoundButton("−10s", 60.dp) { onSkip(-SEEK_SMALL) }
                RoundButton(if (playing) "❚❚" else "▶", 76.dp) { onPlayPause() }
                RoundButton("+30s", 60.dp) { onSkip(SEEK_SMALL * 3) }
            }
        }
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xD9000000), Color(0xF0000000))))
                .padding(start = 40.dp, end = 40.dp, top = 80.dp, bottom = 30.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(p.title, color = Palette.Text, fontSize = 34.sp, fontWeight = FontWeight.Bold, fontFamily = DisplayFamily, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (p.subtitle.isNotBlank()) Text(p.subtitle, color = Palette.TextSoft, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (touch) {
                TouchSeekBar(
                    shownAt, duration,
                    onScrub = { scrub = it; onScrubbing(it != null) },
                    onSeekTo = onSeekTo,
                )
            } else {
                ProgressBar(if (duration > 0) position.toFloat() / duration else 0f, Modifier.fillMaxWidth(), height = 6.dp, track = Color(0x33FFFFFF))
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (playing) "▶" else "❚❚", color = Palette.Accent, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.padding(start = 10.dp))
                Text(clock(shownAt), color = Palette.TextSoft, fontSize = 14.sp)
                Spacer(Modifier.weight(1f))
                Text(
                    if (touch) "Drag the bar to move   ·   double-tap a side to skip   ·   hold for subtitles & audio"
                    else "◀ −10s   ▶ +30s   ◀◀ ▶▶ 1 min   OK pause   ▼ subtitles & audio",
                    color = Palette.TextMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.weight(1f))
                Text(if (duration > 0) "-" + clock(duration - shownAt) else "", color = Palette.TextSoft, fontSize = 14.sp)
            }
        }
    }
}

/** Touch screens only: a round button that doesn't take focus, so it never gets in the way of a remote. */
@Composable
private fun RoundButton(label: String, size: androidx.compose.ui.unit.Dp, onTap: () -> Unit) {
    Box(
        Modifier.size(size).background(Color(0x99000000), CircleShape).touchTap(onTap),
        contentAlignment = Alignment.Center,
    ) { Text(label, color = Palette.Text, fontSize = if (size > 70.dp) 24.sp else 15.sp, fontWeight = FontWeight.Bold) }
}

/**
 * Touch screens only: a progress bar you can tap or drag. While you drag, the times follow your finger, and the
 * film seeks once when you let go, so a slow stream isn't asked to jump on every pixel.
 */
@Composable
private fun TouchSeekBar(position: Long, duration: Long, onScrub: (Long?) -> Unit, onSeekTo: (Long) -> Unit) {
    val scrubNow by rememberUpdatedState(onScrub)
    val seekNow by rememberUpdatedState(onSeekTo)
    var dragging by remember { mutableStateOf(false) }
    var dragAt by remember { mutableLongStateOf(0L) }
    val progress = (if (duration > 0) position.toFloat() / duration else 0f).coerceIn(0f, 1f)
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .height(36.dp) // a finger-sized strip around the thin bar
            .pointerInput(duration) {
                if (duration <= 0) return@pointerInput
                fun at(x: Float) = ((x / size.width).coerceIn(0f, 1f) * duration).toLong()
                detectHorizontalDragGestures(
                    onDragStart = { o -> dragging = true; dragAt = at(o.x); scrubNow(dragAt) },
                    onHorizontalDrag = { change, _ -> change.consume(); dragAt = at(change.position.x); scrubNow(dragAt) },
                    onDragEnd = { dragging = false; seekNow(dragAt); scrubNow(null) },
                    onDragCancel = { dragging = false; scrubNow(null) },
                )
            }
            .pointerInput(duration) {
                if (duration <= 0) return@pointerInput
                detectTapGestures(onTap = { o -> seekNow(((o.x / size.width).coerceIn(0f, 1f) * duration).toLong()) })
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        ProgressBar(progress, Modifier.fillMaxWidth(), height = if (dragging) 10.dp else 6.dp, track = Color(0x33FFFFFF))
        val thumb = if (dragging) 24.dp else 16.dp
        Box(
            Modifier
                .offset(x = maxWidth * progress - thumb / 2)
                .size(thumb)
                .background(Palette.Accent, CircleShape)
        )
    }
}

private fun clock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}
