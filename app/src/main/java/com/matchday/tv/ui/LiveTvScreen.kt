@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.matchday.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.launch
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.matchday.tv.AppViewModel
import com.matchday.tv.data.Channel
import com.matchday.tv.data.nowAndNext
import kotlinx.coroutines.delay

@Composable
fun LiveTvScreen(vm: AppViewModel) {
    val channels = vm.visibleChannels
    var focused by remember { mutableStateOf<Channel?>(null) }
    val restoreFocus = remember { FocusRequester() }
    val firstCategory = remember { FocusRequester() }
    val channelListState = rememberLazyListState()

    // Return focus to the last channel watched, or start on the category list.
    LaunchedEffect(Unit) {
        vm.ensureCategoryHasChannels()
        val idx = channels.indexOfFirst { it.uid == vm.lastFocusedChannelId }
        if (idx >= 0) {
            channelListState.scrollToItem((idx - 3).coerceAtLeast(0))
            delay(80)
            if (runCatching { restoreFocus.requestFocus() }.isSuccess) return@LaunchedEffect
        }
        delay(80)
        runCatching { firstCategory.requestFocus() }
    }

    // Fetch now/next for the focused channel once focus settles.
    LaunchedEffect(focused?.streamId) {
        val ch = focused ?: return@LaunchedEffect
        delay(250)
        vm.loadEpg(ch)
    }

    var inChannels by remember { mutableStateOf(false) }
    val loopScope = androidx.compose.runtime.rememberCoroutineScope()
    val selectedCat = remember { FocusRequester() }
    // Hold OK on a channel: favourites and "open in another player".
    var menuFor by remember { mutableStateOf<Channel?>(null) }
    // Hold OK on a category: rename it or manage categories.
    var catMenuFor by remember { mutableStateOf<com.matchday.tv.data.Category?>(null) }
    var renamingChannel by remember { mutableStateOf<Channel?>(null) }
    // Moving a favourite: Up and Down move it, OK or Back puts it down.
    var moving by remember { mutableStateOf<Channel?>(null) }
    LaunchedEffect(vm.selectedCategoryId) { moving = null }
    var renamingCategory by remember { mutableStateOf<com.matchday.tv.data.Category?>(null) }
    androidx.activity.compose.BackHandler {
        if (moving != null) { moving = null }
        else if (menuFor != null) { menuFor = null; runCatching { restoreFocus.requestFocus() } }
        else if (catMenuFor != null) { catMenuFor = null; runCatching { selectedCat.requestFocus() } }
        else if (inChannels) { if (runCatching { selectedCat.requestFocus() }.isFailure) runCatching { firstCategory.requestFocus() } }
        else vm.goHome()
    }
    Box(Modifier.fillMaxSize()) {
    Row(Modifier.fillMaxSize().screenBackground()) {
    NavRail(vm, com.matchday.tv.Screen.Live)
    Row(
        Modifier
            .fillMaxSize()
            .padding(start = 20.dp, top = 28.dp, end = 28.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        // Categories
        Column(Modifier.width(200.dp).fillMaxHeight()) {
            Text("LIVE TV", color = Palette.Text, fontWeight = FontWeight.Bold, fontFamily = DisplayFamily, fontSize = 24.sp, letterSpacing = 1.sp,
                modifier = Modifier.padding(start = 6.dp, top = 2.dp))
            Spacer(Modifier.height(6.dp))
            SubscriptionPicker(vm, com.matchday.tv.Screen.Live, Modifier.padding(start = 4.dp, bottom = 4.dp))
            Row(Modifier.padding(start = 4.dp)) { SmallButton("⚙  Manage categories") { vm.navigate(com.matchday.tv.Screen.Categories) } }
            Spacer(Modifier.height(4.dp))
            LazyColumn(
                Modifier.weight(1f).enterAt(selectedCat),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                contentPadding = PaddingValues(vertical = 6.dp, horizontal = 4.dp),
            ) {
                itemsIndexed(vm.categoryList, key = { _, c -> c.id }) { index, cat ->
                    val selected = cat.id == vm.selectedCategoryId
                    FocusTile(
                        onClick = { vm.selectCategory(cat.id) },
                        onLongClick = {
                            if (vm.canRename(cat)) { vm.selectCategory(cat.id, fromFocus = true); catMenuFor = cat }
                            else vm.navigate(com.matchday.tv.Screen.Categories)
                        },
                        selected = selected,
                        corner = 10.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(if (index == 0) Modifier.focusRequester(firstCategory) else Modifier)
                            .then(if (selected) Modifier.focusRequester(selectedCat) else Modifier)
                            .onFocusChanged { if (it.isFocused) vm.selectCategory(cat.id, fromFocus = true) }
                            // The remote's Menu button does what holding OK does.
                            .onPreviewKeyEvent { e ->
                                if (e.type != androidx.compose.ui.input.key.KeyEventType.KeyDown || e.key.nativeKeyCode != android.view.KeyEvent.KEYCODE_MENU) return@onPreviewKeyEvent false
                                if (vm.canRename(cat)) { vm.selectCategory(cat.id, fromFocus = true); catMenuFor = cat }
                                else vm.navigate(com.matchday.tv.Screen.Categories)
                                true
                            },
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                (if (vm.categoryLockedSetting(cat.id) && vm.pinSet) "🔒 " else "") + categoryLabel(cat.name),
                                fontSize = 14.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                vm.channelCount(cat.id).toString(),
                                fontSize = 11.sp,
                                modifier = Modifier.padding(start = 6.dp),
                                color = LocalContentColor.current.copy(alpha = 0.6f),
                            )
                        }
                    }
                }
            }
        }

        // Channels
        Column(Modifier.width(360.dp).fillMaxHeight().onFocusChanged { inChannels = it.hasFocus }) {
            Text(
                categoryLabel(vm.categoryList.firstOrNull { it.id == vm.selectedCategoryId }?.name.orEmpty()),
                color = Palette.TextMuted, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 6.dp, top = 6.dp, bottom = 8.dp),
            )
            vm.previewChannel()?.let { pc ->
                Row(Modifier.padding(start = 4.dp, bottom = 6.dp)) { SmallButton("▶  Back to ${vm.channelLabel(pc)}") { vm.watchPreview() } }
            }
            if (channels.isEmpty()) {
                Text(
                    if (vm.selectedCategoryId == com.matchday.tv.CATEGORY_FAVOURITES)
                        "No favourites yet.\nHold OK on any channel to add it."
                    else "No channels in this category.",
                    color = Palette.TextMuted, fontSize = 15.sp, modifier = Modifier.padding(6.dp),
                )
            }
            LazyColumn(
                state = channelListState,
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                contentPadding = PaddingValues(vertical = 6.dp, horizontal = 8.dp),
            ) {
                itemsIndexed(channels, key = { _, c -> c.uid }) { i, ch ->
                    ChannelRow(
                        vm = vm,
                        channel = ch,
                        favourite = vm.isFavourite(ch),
                        moving = moving?.uid == ch.uid,
                        modifier = Modifier
                            .then(if (ch.uid == vm.lastFocusedChannelId) Modifier.focusRequester(restoreFocus) else Modifier)
                            // The list loops: down from the last channel goes to the first, up from the first to the last.
                            .onPreviewKeyEvent { e ->
                                val down = e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown
                                val code = e.key.nativeKeyCode
                                // The remote's Menu button opens the channel menu, like holding OK.
                                if (code == android.view.KeyEvent.KEYCODE_MENU) {
                                    if (down) { moving = null; vm.lastFocusedChannelId = ch.uid; menuFor = ch }
                                    return@onPreviewKeyEvent true
                                }
                                if (moving?.uid == ch.uid) {
                                    // Every key is ours while moving, so OK can't also start the channel.
                                    when (code) {
                                        android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN -> if (down) {
                                            vm.moveFavourite(ch, if (code == android.view.KeyEvent.KEYCODE_DPAD_UP) -1 else 1)
                                            vm.lastFocusedChannelId = ch.uid
                                            loopScope.launch {
                                                delay(30)
                                                val at = vm.visibleChannels.indexOfFirst { it.uid == ch.uid }
                                                if (at >= 0 && at !in channelListState.layoutInfo.visibleItemsInfo.map { it.index }) channelListState.scrollToItem((at - 6).coerceAtLeast(0))
                                                delay(30)
                                                runCatching { restoreFocus.requestFocus() }
                                            }
                                        }
                                        android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER, android.view.KeyEvent.KEYCODE_NUMPAD_ENTER -> if (!down) moving = null
                                        android.view.KeyEvent.KEYCODE_BACK -> return@onPreviewKeyEvent false
                                    }
                                    // Left and right stay on the channel while moving.
                                    return@onPreviewKeyEvent true
                                }
                                if (!down || channels.size < 2) return@onPreviewKeyEvent false
                                val target = when {
                                    e.key.nativeKeyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN && i == channels.lastIndex -> 0
                                    e.key.nativeKeyCode == android.view.KeyEvent.KEYCODE_DPAD_UP && i == 0 -> channels.lastIndex
                                    else -> return@onPreviewKeyEvent false
                                }
                                vm.lastFocusedChannelId = channels[target].uid
                                loopScope.launch {
                                    channelListState.scrollToItem(if (target == 0) 0 else (target - 6).coerceAtLeast(0))
                                    delay(40)
                                    runCatching { restoreFocus.requestFocus() }
                                }
                                true
                            }
                            .onFocusChanged {
                                if (it.isFocused) {
                                    focused = ch
                                    vm.lastFocusedChannelId = ch.uid
                                }
                            },
                        onClick = {
                            // "Preview first": the first OK shows it in the preview, the second goes full screen.
                            if (vm.okAction == "preview" && vm.previewEnabled && !vm.isPreviewing(ch)) vm.preview(ch) else vm.play(ch)
                        },
                        onLongClick = { vm.lastFocusedChannelId = ch.uid; menuFor = ch },
                    )
                }
            }
        }

        // Details
        PreviewFollower(vm, focused)
        ChannelDetails(
            channel = focused,
            vm = vm,
            modifier = Modifier.weight(1f).fillMaxHeight().padding(top = 6.dp, bottom = 28.dp),
        )
    }
    }
    menuFor?.let { ch ->
        Box(Modifier.align(Alignment.CenterEnd)) {
            OptionsPanel(
                title = vm.channelLabel(ch),
                subtitle = "Channel",
                actions = buildList {
                    add(MenuAction(if (vm.isFavourite(ch)) "★  Remove from favourites" else "☆  Add to favourites") { vm.toggleFavourite(ch) })
                    if (vm.selectedCategoryId == com.matchday.tv.CATEGORY_FAVOURITES && vm.isFavourite(ch) && channels.size > 1) {
                        add(MenuAction("⇅  Move") { moving = ch })
                    }
                    if (vm.canRename(ch)) {
                        add(MenuAction("✎  Rename channel") { renamingChannel = ch })
                        if (vm.isRenamed(ch)) add(MenuAction("↺  Reset to original name") { vm.resetChannelName(ch) })
                    }
                    if (vm.multiviewAvailable) add(MenuAction("◫  Multiview: watch with another channel") { vm.openMultiview(ch, com.matchday.tv.Screen.Live) })
                    add(MenuAction("↗  Open in another player") { vm.openExternal(ch) })
                    add(MenuAction("☰  Manage categories") { vm.navigate(com.matchday.tv.Screen.Categories) })
                },
                onClose = { menuFor = null; runCatching { restoreFocus.requestFocus() } },
            )
        }
    }
    catMenuFor?.let { cat ->
        Box(Modifier.align(Alignment.CenterEnd)) {
            OptionsPanel(
                title = cat.name,
                subtitle = "Category",
                actions = buildList {
                    add(MenuAction("✎  Rename category") { renamingCategory = cat })
                    if (vm.isRenamed(cat)) add(MenuAction("↺  Reset to original name") { vm.resetCategoryName(cat) })
                    add(MenuAction("☰  Manage categories") { vm.navigate(com.matchday.tv.Screen.Categories) })
                },
                onClose = { catMenuFor = null; runCatching { selectedCat.requestFocus() } },
            )
        }
    }
    renamingChannel?.let { ch ->
        Box(Modifier.align(Alignment.CenterEnd)) {
            RenameChannelPanel(vm, ch, onClose = { renamingChannel = null; runCatching { restoreFocus.requestFocus() } })
        }
    }
    renamingCategory?.let { cat ->
        Box(Modifier.align(Alignment.CenterEnd)) {
            RenameCategoryPanel(vm, cat, onClose = { renamingCategory = null; runCatching { selectedCat.requestFocus() } })
        }
    }
    }
}

@Composable
private fun SmallButton(label: String, onClick: () -> Unit) {
    FocusTile(onClick = onClick, corner = 8.dp, focusedScale = 1.05f) {
        Text(
            label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .background(Color(0x14FFFFFF), RoundedCornerShape(8.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun ChannelRow(
    vm: AppViewModel,
    channel: Channel,
    favourite: Boolean,
    moving: Boolean = false,
    modifier: Modifier,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    FocusTile(onClick = onClick, onLongClick = onLongClick, modifier = modifier.fillMaxWidth(), corner = 10.dp) {
        // Fetch now-playing for rows the full guide doesn't cover, once scrolling settles.
        LaunchedEffect(channel.streamId) {
            kotlinx.coroutines.delay(500)
            vm.loadEpg(channel)
        }
        val now = rememberNow()
        val onNow = vm.programmesFor(channel).nowAndNext(now).first
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                channel.num.toString(),
                fontSize = 12.sp,
                color = LocalContentColor.current.copy(alpha = 0.6f),
                modifier = Modifier.width(30.dp),
            )
            ChannelLogo(channel, 32)
            Column(Modifier.weight(1f)) {
                Text(
                    channel.name,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // A favourite from another subscription says which one it plays from.
                val via = if (channel.subId != null && channel.subId != vm.activeSubscription?.id) vm.subscriptionName(channel.subId) else null
                Text(
                    if (moving) "▲▼ to move  ·  OK when done"
                    else listOfNotNull(via, onNow?.title?.takeIf { it.isNotBlank() }).joinToString("  ·  "),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = LocalContentColor.current.copy(alpha = 0.65f),
                )
            }
            if (moving) Text("⇅", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Palette.Accent)
            else if (favourite) Text("★", fontSize = 15.sp, color = Palette.Accent)
        }
    }
}

@Composable
fun ChannelLogo(channel: Channel, sizeDp: Int) {
    Box(
        Modifier
            .size(sizeDp.dp)
            .clip(RoundedCornerShape((sizeDp / 4).dp))
            .background(Palette.CardRaised),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            channel.name.filter { it.isLetterOrDigit() }.take(2).uppercase(),
            fontSize = (sizeDp / 3).sp, fontWeight = FontWeight.Bold, color = Palette.TextMuted,
        )
        if (channel.logo != null) {
            AsyncImage(
                model = channel.logo,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().background(Palette.CardRaised).padding(3.dp),
            )
        }
    }
}

@Composable
private fun ChannelDetails(channel: Channel?, vm: AppViewModel, modifier: Modifier) {
    val now = rememberNow()
    Column(
        modifier
            .clip(RoundedCornerShape(18.dp))
            .background(Palette.Card)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (channel == null) {
            Text("Pick a channel", color = Palette.TextMuted, fontSize = 18.sp)
            return@Column
        }
        val (current, next) = vm.programmesFor(channel).nowAndNext(now)
        if (vm.previewEnabled) {
            LivePreview(vm, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ChannelLogo(channel, 40)
            Column(Modifier.weight(1f)) {
                Text(channel.num.toString() + if (channel.hasArchive) "  ·  catch-up" else "", color = Palette.TextMuted, fontSize = 12.sp)
                Text(channel.name, color = Palette.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (current != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "NOW", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                    modifier = Modifier.background(Palette.Live, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
                )
                Text("${formatTime(current.start)} – ${formatTime(current.end)}", color = Palette.TextMuted, fontSize = 14.sp)
            }
            Text(current.title, color = Palette.Text, fontSize = 24.sp, fontWeight = FontWeight.Bold, fontFamily = DisplayFamily, lineHeight = 26.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            ProgressBar(current.progress(now), Modifier.fillMaxWidth(), height = 4.dp)
            if (current.description.isNotBlank()) {
                Text(current.description, color = Palette.TextSoft, fontSize = 14.sp, lineHeight = 18.sp, maxLines = if (vm.previewEnabled) 2 else 5, overflow = TextOverflow.Ellipsis)
            }
        } else {
            Text("No guide information", color = Palette.TextMuted, fontSize = 18.sp)
        }
        if (next != null) {
            Text("NEXT  ${formatTime(next.start)}", color = Palette.TextMuted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
            Text(next.title, color = Palette.TextSoft, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.weight(1f))
        Text("OK watch  ·  hold OK or Menu for options", color = Palette.TextMuted, fontSize = 11.sp)
    }
}
