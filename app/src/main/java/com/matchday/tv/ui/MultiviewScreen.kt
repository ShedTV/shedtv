@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.matchday.tv.ui

import android.view.KeyEvent as AndroidKeyEvent
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.matchday.tv.AppViewModel
import com.matchday.tv.data.Channel
import com.matchday.tv.data.nowAndNext
import com.matchday.tv.player.MultiSlot
import kotlinx.coroutines.delay

private val Amber = Color(0xFFFFB648)
private const val LABELS_MS = 6_000L
private const val STRUGGLING_MS = 15_000L

/**
 * Two live channels at once, side by side or one in the corner of the other. One has the sound.
 * Opens on the channel being watched, with the channel list up to pick the second.
 */
@Composable
fun MultiviewScreen(vm: AppViewModel) {
    val first = remember { vm.currentChannel } ?: run { vm.closePlayer(); return }
    val slots = remember { vm.multi.open() }
    var channels by remember { mutableStateOf(listOf<Channel?>(first, null)) }
    /** Which channel is on the left, or big. The other is on the right, or in the corner. */
    var main by remember { mutableIntStateOf(0) }
    var sound by remember { mutableIntStateOf(0) }
    /** Which channel the list is open to choose, if it is. */
    var picking by remember { mutableStateOf<Int?>(1) }
    var browseCategory by remember { mutableStateOf<String?>(null) }
    var showCategories by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    /** Picked, but the subscription doesn't allow enough connections: waiting for a yes. */
    var asking by remember { mutableStateOf<Triple<Int, Channel, String>?>(null) }
    var listNonce by remember { mutableIntStateOf(0) }
    var labels by remember { mutableStateOf(true) }
    var labelsNonce by remember { mutableIntStateOf(0) }
    val focus = remember { FocusRequester() }
    val both = channels[1] != null

    fun poke() { labels = true; labelsNonce++ }
    fun refocus() { runCatching { focus.requestFocus() } }

    /** [added]: the channel just put on, which is the one to give way if there turn out to be too few connections. */
    fun start(list: List<Channel?>, added: Int = 1) {
        channels = list
        val a = list[0] ?: return
        val b = list[1]
        if (b == null) slots[0].play(vm.multiStreams(vm.soloSources(a)))
        else {
            val plan = vm.planMultiview(a, b)
            slots[0].play(vm.multiStreams(plan.first), persist = plan.short == null || added != 0)
            slots[1].play(vm.multiStreams(plan.second), persist = plan.short == null || added != 1)
        }
        poke()
    }

    fun leaveWith(slot: Int) = vm.leaveMultiview(channels[slot] ?: first)

    fun closeList() {
        picking = null
        browseCategory = null
        showCategories = false
        refocus()
    }

    fun put(slot: Int, ch: Channel) {
        closeList()
        start(channels.toMutableList().also { it[slot] = ch }, added = slot)
    }

    fun pick(slot: Int, ch: Channel) {
        val other = channels[1 - slot] ?: return
        if (ch.uid == other.uid) { vm.flash = "${vm.channelLabel(ch)} is already on. Pick a different channel."; return }
        val short = vm.planMultiview(other, ch).short
        if (short == null) put(slot, ch) else asking = Triple(slot, ch, short)
    }

    LaunchedEffect(Unit) { start(channels) }
    LaunchedEffect(sound, channels, vm.audioLanguage) {
        slots.forEachIndexed { i, s -> s.setSound(i == sound, vm.audioLanguage) }
        channels[sound]?.let { vm.useAudioSync(vm.syncKeyFor(it)) }
    }
    LaunchedEffect(channels) { channels.filterNotNull().forEach { vm.loadEpg(it) } }
    LaunchedEffect(labels, labelsNonce) { if (labels) { delay(LABELS_MS); labels = false } }
    LaunchedEffect(Unit) { if (picking == null) refocus() }

    // Said once each time Multiview is opened, for long enough to read.
    var strugglingShown by remember { mutableStateOf(false) }
    LaunchedEffect(vm.multi.struggling) {
        if (vm.multi.struggling) { strugglingShown = true; delay(STRUGGLING_MS); strugglingShown = false }
    }

    // Home button or the TV going to sleep: let go of both connections, and pick up again on return.
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        var stopped = false
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) { stopped = true; vm.multi.stop() }
            else if (event == Lifecycle.Event.ON_START && stopped) { stopped = false; vm.multi.resume() }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    BackHandler {
        when {
            menuOpen -> { menuOpen = false; refocus() }
            picking != null && showCategories -> showCategories = false
            picking != null && both -> closeList()
            else -> leaveWith(sound)
        }
    }

    var okDown by remember { mutableStateOf(false) }
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Color.Black)
            .onPreviewKeyEvent { e ->
                if (menuOpen || asking != null) return@onPreviewKeyEvent false
                val code = e.key.nativeKeyCode
                val down = e.type == KeyEventType.KeyDown
                // The channel list gets the remote. Right would close it in the full-screen player, so it does here too.
                if (picking != null) {
                    if (code != AndroidKeyEvent.KEYCODE_DPAD_RIGHT || showCategories) return@onPreviewKeyEvent false
                    if (down && both) closeList()
                    return@onPreviewKeyEvent true
                }
                if (code == AndroidKeyEvent.KEYCODE_DPAD_CENTER || code == AndroidKeyEvent.KEYCODE_ENTER) {
                    if (down) okDown = true else if (okDown) { okDown = false; menuOpen = true }
                    return@onPreviewKeyEvent true
                }
                if (!down) return@onPreviewKeyEvent false
                when (code) {
                    AndroidKeyEvent.KEYCODE_DPAD_LEFT -> { sound = main; poke(); true }
                    AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> { sound = 1 - main; poke(); true }
                    AndroidKeyEvent.KEYCODE_DPAD_UP, AndroidKeyEvent.KEYCODE_DPAD_DOWN, AndroidKeyEvent.KEYCODE_INFO -> { poke(); true }
                    AndroidKeyEvent.KEYCODE_MENU -> { menuOpen = true; true }
                    else -> false
                }
            }
            .focusRequester(focus).focusable(),
    ) {
        val corner = vm.multiCorner
        val gap = 14.dp
        val edge = 28.dp
        val half = (maxWidth - edge * 2 - gap) / 2
        val halfTop = (maxHeight - half * 9 / 16) / 2 - 20.dp
        val small = maxWidth * 0.32f

        fun touch(slot: Int) { if (sound == slot) menuOpen = true else { sound = slot; poke() } }

        // The big (or left) picture. It fills the screen until there's a second one.
        val mainAt = if (both && !corner) Modifier.offset(edge, halfTop).size(half, half * 9 / 16) else Modifier.size(maxWidth, maxHeight)
        Picture(slots[main], onTop = false, mainAt.touchTap({ touch(main) }, { sound = main; menuOpen = true }))
        val secondAt = if (corner) Modifier.offset(maxWidth - small - edge, maxHeight - small * 9 / 16 - edge).size(small, small * 9 / 16)
        else Modifier.offset(edge + half + gap, halfTop).size(half, half * 9 / 16)
        if (both) {
            Picture(slots[1 - main], onTop = true, secondAt.touchTap({ touch(1 - main) }, { sound = 1 - main; menuOpen = true }))
            // A ring round the one you can hear.
            if (sound != main) Box(secondAt.border(3.dp, Palette.Accent))
            else if (!corner || labels) Box(mainAt.border(3.dp, Palette.Accent))
        }

        if (both && !corner) {
            Label(vm, channels[main], sound == main, Modifier.offset(edge, halfTop + half * 9 / 16 + 10.dp).width(half))
            Label(vm, channels[1 - main], sound != main, Modifier.offset(edge + half + gap, halfTop + half * 9 / 16 + 10.dp).width(half))
        } else if (both && labels && !menuOpen) {
            val back = Modifier.background(Color(0xCC07090C), RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 8.dp)
            Label(vm, channels[main], sound == main, Modifier.offset(edge, edge + 40.dp).widthIn(max = small).then(back))
            Label(vm, channels[1 - main], sound != main,
                Modifier.align(Alignment.BottomEnd).padding(end = edge, bottom = edge + small * 9 / 16 + 8.dp).width(small).then(back))
        }

        val warnStruggling = strugglingShown && both && picking == null && !menuOpen
        if (warnStruggling) {
            Text(
                "⚠  This device is struggling with two channels. To go back to one, press Back.",
                color = Amber, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 22.dp)
                    .background(Color(0xE607090C), RoundedCornerShape(10.dp)).padding(horizontal = 16.dp, vertical = 9.dp),
            )
        }
        if (both && labels && picking == null && !menuOpen) {
            Text(
                "◀ ▶ choose which one you hear  ·  OK options  ·  Back full screen", color = Palette.TextSoft, fontSize = 13.sp,
                modifier = (if (corner) Modifier.align(Alignment.BottomStart).padding(start = edge, bottom = edge) else Modifier.align(Alignment.BottomCenter).padding(bottom = 22.dp))
                    .background(Color(0xCC07090C), RoundedCornerShape(10.dp)).padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }

        picking?.let { slot ->
            androidx.compose.runtime.key(listNonce) {
                ChannelListPanel(
                    vm,
                    categoryId = browseCategory ?: vm.playingCategoryId,
                    showCategories = showCategories,
                    onShowCategories = { showCategories = it },
                    onBrowse = { browseCategory = it; showCategories = false },
                    hasRecents = false,
                    focusedRow = remember { arrayOfNulls<FocusRequester>(1) },
                ) { _, ch -> pick(slot, ch) }
            }
            Column(
                Modifier.align(Alignment.TopEnd).padding(top = 28.dp, end = 32.dp).width(350.dp)
                    .background(Color(0xE607090C), RoundedCornerShape(12.dp)).padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text("MULTIVIEW", color = Palette.Accent, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                Text(if (both) "Pick a channel to swap in" else "Pick a second channel", color = Palette.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text("It needs its own connection to your provider.", color = Palette.TextSoft, fontSize = 13.sp)
            }
        }

        if (menuOpen) {
            Box(Modifier.align(Alignment.CenterEnd)) {
                OptionsPanel(
                    title = channels[sound]?.let { vm.channelLabel(it) }.orEmpty(),
                    subtitle = "Multiview",
                    actions = listOf(
                        MenuAction("⛶  Watch full screen") { leaveWith(sound) },
                        MenuAction("☰  Change this channel") { picking = sound },
                        MenuAction("⇄  Swap the pictures over") { main = 1 - main; poke() },
                        MenuAction(if (corner) "◫  Show side by side" else "◲  Show one in the corner") { vm.chooseMultiCorner(!corner); poke() },
                        MenuAction("✕  Close this channel") { leaveWith(1 - sound) },
                    ),
                    onClose = { menuOpen = false; refocus() },
                )
            }
        }

        asking?.let { (slot, ch, short) ->
            WarningCard(
                title = "Not enough connections",
                no = "Pick another channel", yes = "Try anyway",
                // The list is still open behind: open it afresh so it takes the remote back.
                onNo = { asking = null; showCategories = false; listNonce++ },
                onYes = { asking = null; put(slot, ch) },
            ) {
                WarningText(short)
                WarningText("If you go over the limit, one or both channels may stop, and some providers block accounts that do it.")
            }
        }
    }
}

@Composable
private fun Picture(slot: MultiSlot, onTop: Boolean, modifier: Modifier) {
    Box(modifier.background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    keepScreenOn = true
                    styleSubtitles(show = false)
                    // Without this the corner picture can end up behind the big one.
                    if (onTop) (videoSurfaceView as? SurfaceView)?.setZOrderMediaOverlay(true)
                }
            },
            update = { it.player = slot.player },
            onRelease = { it.player = null },
            modifier = Modifier.fillMaxSize(),
        )
        slot.status?.let {
            Text(
                it, color = Palette.Text, fontSize = 14.sp, textAlign = TextAlign.Center,
                modifier = Modifier.align(Alignment.Center).padding(8.dp)
                    .background(Color(0xCC07090C), RoundedCornerShape(10.dp)).padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }
    }
}

/** Channel and what's on it. */
@Composable
private fun Label(vm: AppViewModel, channel: Channel?, hasSound: Boolean, modifier: Modifier) {
    if (channel == null) return
    val now = rememberNow()
    val (current, _) = vm.programmesFor(channel).nowAndNext(now)
    Column(modifier) {
        Text(
            (if (hasSound) "🔊  " else "") + vm.channelLabel(channel), color = if (hasSound) Palette.Accent else Palette.Text,
            fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        current?.title?.takeIf { it.isNotBlank() }?.let {
            Text(it, color = Palette.TextSoft, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

// ---------- Warnings ----------

/** Shown before Multiview can be turned on: what it needs, checked against this person's subscriptions and device. */
@Composable
fun MultiviewWarning(vm: AppViewModel) {
    val known = remember { vm.subscriptions.map { it.name to vm.connectionsKnown(it.id) } }
    val all = known.sumOf { it.second ?: 1 }
    // Other subscriptions only help while they're loaded as backups.
    val total = if (vm.useBackups) all else vm.connectionsKnown(null) ?: 1
    val memory = remember { vm.deviceMemoryGb() }
    WarningCard(
        title = "Before you turn on Multiview",
        no = "Not now", yes = "I understand, turn it on",
        onNo = { vm.answerMultiviewWarning(false) }, onYes = { vm.answerMultiviewWarning(true) },
    ) {
        WarningHeading("Every channel on screen needs its own connection")
        WarningText(
            "Most subscriptions only allow one. For two channels you need a subscription that allows two connections, or two subscriptions. " +
                "If you go over the limit, your channels may stop, and some providers block accounts that do it."
        )
        Column(
            Modifier.fillMaxWidth().background(Color(0x14FFFFFF), RoundedCornerShape(10.dp)).padding(horizontal = 14.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            known.take(4).forEach { (name, n) ->
                Text("$name:  " + if (n == null) "ShedTV can't tell, so it assumes 1" else connections(n), color = Palette.TextSoft, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (total >= 2) Text("✓  That should be enough for two channels.", color = Palette.Accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            else Text("✕  That isn't enough for two channels.", color = Palette.Live, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            if (total < 2 && all >= 2) Text("Turn on \"Use other subscriptions as backup\" to use yours together.", color = Palette.TextSoft, fontSize = 13.sp)
        }
        WarningHeading("Slow devices may not cope")
        WarningText(
            "Playing two channels is twice the work and about twice the data. On a Fire Stick or a small TV box, expect stuttering, and ShedTV may freeze or close. " +
                when {
                    memory < 1.6 -> "This device has only about %.1f GB of memory, so Multiview probably won't work well here.".format(memory)
                    memory < 2.6 -> "This device has about %.1f GB of memory, so it may struggle.".format(memory)
                    else -> "This device has about %.1f GB of memory, so it should cope.".format(memory)
                }
        )
    }
}

fun connections(n: Int) = if (n == 1) "1 connection" else "$n connections"

@Composable
private fun WarningHeading(text: String) =
    Text(text, color = Amber, fontSize = 16.sp, fontWeight = FontWeight.Bold)

@Composable
private fun WarningText(text: String) =
    Text(text, color = Palette.TextSoft, fontSize = 14.sp, lineHeight = 19.sp)

/** A warning over everything, with the safe answer highlighted first. Back means no. */
@kotlin.OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun WarningCard(title: String, no: String, yes: String, onNo: () -> Unit, onYes: () -> Unit, content: @Composable () -> Unit) {
    val safe = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(80); runCatching { safe.requestFocus() } }
    BackHandler { onNo() }
    Box(Modifier.fillMaxSize().background(Color(0xE6000000)).touchTap({}), contentAlignment = Alignment.Center) {
        Column(
            Modifier.width(600.dp).background(Palette.Card, RoundedCornerShape(16.dp)).border(2.dp, Amber, RoundedCornerShape(16.dp))
                .padding(horizontal = 28.dp, vertical = 20.dp)
                // The highlight can't wander off to the screen behind.
                .focusProperties { exit = { FocusRequester.Cancel } }.focusGroup(),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Text("⚠  $title", color = Palette.Text, fontSize = 25.sp, fontWeight = FontWeight.Bold, fontFamily = DisplayFamily)
            content()
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 6.dp)) {
                WarningButton(no, Modifier.focusRequester(safe), onNo)
                WarningButton(yes, Modifier, onYes)
            }
        }
    }
}

@Composable
private fun WarningButton(label: String, modifier: Modifier, onClick: () -> Unit) {
    FocusTile(onClick = onClick, corner = 10.dp, modifier = modifier.background(Color(0x1FFFFFFF), RoundedCornerShape(10.dp))) {
        Text(label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp))
    }
}
