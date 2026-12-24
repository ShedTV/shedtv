package com.matchday.tv

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.matchday.tv.data.Channel
import com.matchday.tv.data.EpgEntry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** One programme picked in the guide, to switch to when it starts. */
data class Reminder(
    /** The subscription the channel belongs to (always set, unlike [Channel.subId]). */
    val subId: String,
    val streamId: String,
    /** The channel's name key: finds it again if the provider renumbers its streams. */
    val nameKey: String,
    val title: String,
    val start: Long,
    val end: Long,
) {
    val key: String get() = keyOf(subId, streamId, start)

    companion object {
        fun keyOf(subId: String, streamId: String, start: Long) = "$subId:$streamId|$start"
    }
}

/** A reminder that's due, on screen as a pop-up. */
data class ReminderPopup(
    val reminder: Reminder,
    val channel: Channel,
    /** It changes channel by itself at the start time; otherwise it waits for OK. */
    val autoSwitch: Boolean,
    /** The channel is behind the PIN: the pop-up doesn't say what it is. */
    val locked: Boolean,
    val shownAt: Long,
)

/** Programme reminders set from the guide. Kept until the programme ends, or you've answered the pop-up. */
class Reminders(app: Application) {
    private val sp = app.getSharedPreferences("shedtv_reminders", Context.MODE_PRIVATE)

    var items by mutableStateOf(load())
        private set
    var popup by mutableStateOf<ReminderPopup?>(null)

    fun has(key: String) = items.any { it.key == key }

    fun add(r: Reminder) {
        if (has(r.key)) return
        items = (items + r).sortedBy { it.start }
        save()
    }

    fun remove(key: String) {
        if (!has(key)) return
        items = items.filterNot { it.key == key }
        save()
    }

    /** Forget anything that has finished, then list what's starting within [LEAD_MS] (or already on). */
    fun due(now: Long): List<Reminder> {
        if (items.any { it.end <= now }) {
            items = items.filter { it.end > now }
            save()
        }
        return items.filter { it.start - now <= LEAD_MS }
    }

    private fun save() {
        val arr = buildJsonArray {
            items.forEach { r ->
                add(buildJsonObject {
                    put("sub", r.subId); put("stream", r.streamId); put("name", r.nameKey)
                    put("title", r.title); put("start", r.start); put("end", r.end)
                })
            }
        }
        sp.edit().putString("items", arr.toString()).apply()
    }

    private fun load(): List<Reminder> = runCatching {
        (Json.parseToJsonElement(sp.getString("items", null) ?: "[]") as JsonArray).mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
            Reminder(
                subId = s("sub") ?: return@mapNotNull null, streamId = s("stream") ?: return@mapNotNull null,
                nameKey = s("name").orEmpty(), title = s("title").orEmpty(),
                start = s("start")?.toLongOrNull() ?: return@mapNotNull null, end = s("end")?.toLongOrNull() ?: return@mapNotNull null,
            )
        }
    }.getOrDefault(emptyList())

    companion object {
        /** How long before the start the pop-up appears, and how long it waits if it can't switch by itself. */
        const val LEAD_MS = 30_000L
    }
}

/** Is this programme still to come, so it can have a reminder? */
fun EpgEntry.isUpcoming(now: Long = System.currentTimeMillis()) = start > now
