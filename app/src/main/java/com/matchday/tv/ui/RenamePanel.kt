@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.matchday.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.matchday.tv.AppViewModel
import com.matchday.tv.data.Category
import com.matchday.tv.data.Channel
import kotlinx.coroutines.delay

/**
 * Type your own name for a channel or category. Opens on the name box (OK brings up the keyboard on a TV);
 * Down reaches Save, Reset and Cancel. Back closes without saving.
 */
@Composable
fun RenamePanel(
    what: String,
    current: String,
    original: String,
    renamed: Boolean,
    onSave: (String) -> Unit,
    onReset: () -> Unit,
    onClose: () -> Unit,
) {
    var text by remember { mutableStateOf(TextFieldValue(current, TextRange(current.length))) }
    val field = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(60); runCatching { field.requestFocus() } }
    BackHandler { onClose() }
    fun save() { onSave(text.text); onClose() }
    Column(
        Modifier.fillMaxHeight().width(400.dp)
            .background(Brush.horizontalGradient(listOf(Color(0x0007090C), Color(0xE607090C), Color(0xF507090C))))
            .padding(start = 40.dp, end = 24.dp, top = 28.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("RENAME ${what.uppercase()}", color = Palette.Accent, fontSize = 18.sp, fontWeight = FontWeight.Bold, fontFamily = DisplayFamily, letterSpacing = 1.sp)
        Text("Provider's name: $original", color = Palette.TextMuted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text("Your name stays after a refresh. Back to cancel.", color = Palette.TextMuted, fontSize = 11.sp, modifier = Modifier.padding(bottom = 6.dp))
        OutlinedTextField(
            value = text, onValueChange = { text = it }, singleLine = true,
            label = { androidx.compose.material3.Text("New name") },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, capitalization = KeyboardCapitalization.Words, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onDone = { save() }),
            modifier = Modifier.fillMaxWidth().focusRequester(field),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Palette.Text, unfocusedTextColor = Palette.Text,
                focusedBorderColor = Palette.Accent, unfocusedBorderColor = Palette.TextMuted,
                focusedLabelColor = Palette.Accent, unfocusedLabelColor = Palette.TextMuted, cursorColor = Palette.Accent,
                focusedContainerColor = Palette.Card, unfocusedContainerColor = Palette.Card,
            ),
        )
        PanelButton("✓  Save") { save() }
        if (renamed) PanelButton("↺  Reset to original name") { onReset(); onClose() }
        PanelButton("Cancel") { onClose() }
    }
}

@Composable
private fun PanelButton(label: String, onClick: () -> Unit) {
    FocusTile(onClick = onClick, corner = 10.dp, focusedScale = 1.03f, modifier = Modifier.fillMaxWidth()) {
        Text(
            label, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        )
    }
}

/** Rename panel for a channel (with "merge quality versions" on, it names every version). */
@Composable
fun RenameChannelPanel(vm: AppViewModel, channel: Channel, onClose: () -> Unit) {
    RenamePanel(
        what = "channel",
        current = vm.channelLabel(channel),
        original = vm.originalChannelName(channel),
        renamed = vm.isRenamed(channel),
        onSave = { vm.renameChannel(channel, it) },
        onReset = { vm.resetChannelName(channel) },
        onClose = onClose,
    )
}

@Composable
fun RenameCategoryPanel(vm: AppViewModel, category: Category, onClose: () -> Unit) {
    RenamePanel(
        what = "category",
        current = category.name,
        original = vm.originalCategoryName(category),
        renamed = vm.isRenamed(category),
        onSave = { vm.renameCategory(category, it) },
        onReset = { vm.resetCategoryName(category) },
        onClose = onClose,
    )
}
