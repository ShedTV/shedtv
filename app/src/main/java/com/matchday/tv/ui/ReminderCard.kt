package com.matchday.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.matchday.tv.AppViewModel
import com.matchday.tv.ReminderPopup
import kotlinx.coroutines.delay

/** The pop-up for a guide reminder. OK and Back come through the activity, so it never takes focus from the screen underneath. */
@Composable
fun ReminderCard(vm: AppViewModel, popup: ReminderPopup, modifier: Modifier = Modifier) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(popup) {
        while (true) {
            now = System.currentTimeMillis()
            delay(250)
        }
    }
    val r = popup.reminder
    val seconds = ((r.start - now + 999) / 1000).coerceAtLeast(0)
    val channel = vm.channelLabel(popup.channel)
    Column(
        modifier.widthIn(max = 560.dp)
            .background(Color(0xF207090C), RoundedCornerShape(14.dp))
            .border(2.dp, Palette.Accent, RoundedCornerShape(14.dp))
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            "⏰  REMINDER  ·  ${if (r.start > now) "STARTS" else "STARTED"} ${formatTime(r.start)}",
            color = Palette.Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
        )
        Text(
            if (popup.locked) "A programme on a locked channel" else r.title,
            color = Palette.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        Text(
            when {
                popup.locked -> "You'll need your PIN to watch it"
                popup.autoSwitch -> "Changing to $channel in $seconds seconds"
                else -> "On $channel"
            },
            color = Palette.TextSoft, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "OK  Watch now", color = Palette.Background, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.touchTap({ vm.watchReminder() }).background(Palette.Accent, RoundedCornerShape(10.dp)).padding(horizontal = 14.dp, vertical = 8.dp),
            )
            Text(
                "Back  Stay here", color = Palette.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.touchTap({ vm.dismissReminder() }).background(Color(0x26FFFFFF), RoundedCornerShape(10.dp)).padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }
    }
}
