package com.matchday.tv.record

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.matchday.tv.data.Channel
import com.matchday.tv.data.EpgEntry
import com.matchday.tv.data.Prefs
import com.matchday.tv.data.XtreamClient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * Starts recordings at their time, whether or not ShedTV is open: an alarm wakes the device, and the list is
 * read back after a restart. Everything here runs on the main thread.
 */
object RecordingScheduler {
    var items by mutableStateOf<List<Scheduled>>(emptyList())
        private set
    var rules by mutableStateOf<List<SeriesRule>>(emptyList())
        private set

    /** The open app, so a starting recording can work round what's being watched. */
    interface Viewer {
        /** The subscription behind each connection in use right now. Multiview uses two, maybe on the same one. */
        fun busySubs(): List<String>
        /** Live TV is showing one of these on a one-connection subscription. */
        fun sharesConnection(sources: List<ScheduledSource>): Boolean
        fun release()
        /** Close one of Multiview's channels on this subscription. False if Multiview isn't using it. */
        fun giveUpOne(subId: String): Boolean
        fun follow(recordingId: String)
        fun say(text: String)
    }
    var viewer: Viewer? = null

    /** Long enough for the provider to notice a connection has closed, so it doesn't cut off another one. */
    private const val HANDOVER_MS = 1_500L

    private lateinit var app: Context
    private lateinit var prefs: Prefs
    private var loaded = false
    private val sp get() = app.getSharedPreferences("shedtv_schedule", Context.MODE_PRIVATE)

    fun init(context: Context) {
        if (loaded) return
        loaded = true
        app = context.applicationContext
        prefs = Prefs(app)
        RecorderManager.init(app)
        RecorderManager.onFinished = ::finished
        load()
    }

    fun limit(subId: String): Int = prefs.maxConnections(subId)

    // ---------- Changing the list ----------

    fun find(id: String): Scheduled? = items.firstOrNull { it.id == id }

    /** Adds it, and returns whatever it clashes with. */
    fun add(item: Scheduled): Scheduled? {
        items = (items.filterNot { it.id == item.id } + item).sortedBy { it.start }
        changed()
        return ScheduleRules.clash(item, items, ::limit)
    }

    /** Cancel one (stopping it if it has started), or clear a missed one. */
    fun remove(item: Scheduled) {
        if (item.ruleId != null) rules = rules.map { if (it.id == item.ruleId) it.copy(skipped = it.skipped + item.start) else it }
        items = items.filterNot { it.id == item.id }
        item.recId?.let { RecorderManager.stop(it) }
        changed()
    }

    fun rule(epgId: String?, title: String): SeriesRule? {
        if (rules.isEmpty() || epgId == null) return null
        val key = ScheduleRules.showKey(title)
        return rules.firstOrNull { it.epgId == epgId && ScheduleRules.showKey(it.title) == key }
    }

    fun addRule(rule: SeriesRule, guide: Map<String, List<EpgEntry>>) {
        rules = rules + rule
        guideLoaded(guide)
    }

    /** Stops looking for new episodes. One that's recording now carries on. */
    fun removeRule(id: String) {
        rules = rules.filterNot { it.id == id }
        items = items.filterNot { it.ruleId == id && it.status == "waiting" }
        changed()
    }

    /** Listings to keep further ahead than usual when the guide is read. */
    fun wantsFromGuide(): (String, String) -> Boolean {
        val wanted = rules.groupBy({ it.epgId }, { ScheduleRules.showKey(it.title) })
        return { epgId, title -> wanted[epgId]?.let { ScheduleRules.showKey(title) in it } ?: false }
    }

    fun guideLoaded(guide: Map<String, List<EpgEntry>>) {
        items = ScheduleRules.update(items, rules, guide, System.currentTimeMillis())
        changed()
    }

    // ---------- Starting ----------

    private fun sameChannel(item: Scheduled): RecordingInfo? =
        RecorderManager.recordings.firstOrNull { it.channel == item.channel && RecorderManager.isRunning(it.id) }

    /** Two minutes early, unless the programme before it on the same channel is still recording. */
    private fun dueAt(item: Scheduled): Long = if (sameChannel(item) != null) item.start else item.from

    /** Start whatever is due and tidy up. Cheap when there's nothing to do. */
    fun tick() {
        if (!loaded || items.isEmpty() || !prefs.recording) return
        val now = System.currentTimeMillis()
        val before = items
        for (item in before) {
            when (item.status) {
                "waiting" -> when {
                    now >= item.end -> replace(item, item.copy(status = "missed", note = "The device was off, or ShedTV couldn't start"))
                    now >= dueAt(item) -> start(item)
                }
                // finished() takes it off the list, so one that's still here but not running was cut off.
                "recording" -> if (item.recId?.let(RecorderManager::isRunning) != true) {
                    if (now < item.end) start(item) else items = items - item
                }
                "missed" -> if (now - item.end > 7 * 24 * 60 * 60_000L) items = items - item
            }
        }
        if (items != before) changed() else arm()
    }

    private fun replace(old: Scheduled, new: Scheduled) { items = items.map { if (it.id == old.id) new else it } }

    private fun missed(item: Scheduled, why: String) {
        replace(item, item.copy(status = "missed", note = why))
        viewer?.say("Couldn't record ${item.title}: $why.")
    }

    private fun start(item: Scheduled) {
        val volumes = RecorderManager.volumes()
        // Just after a restart the storage may not be ready: try again in a minute.
        val volume = volumes.firstOrNull { it.dir.path == prefs.recordingDir } ?: volumes.firstOrNull() ?: return
        sameChannel(item)?.let { running ->
            if (running.endAt > item.start + ScheduleRules.TAIL_MS + 60_000) {
                // A longer recording already covers this channel: make sure it lasts long enough.
                RecorderManager.extend(running.id, item.until)
                items = items.filterNot { it.id == item.id }
                return
            }
            RecorderManager.endNow(running.id) // only its spare minutes at the end were left
        }
        if (volume.freeBytes < 500L * 1024 * 1024) { missed(item, "not enough free space"); return }

        val subs = prefs.subscriptions.associateBy { it.id }
        val open = viewer
        val sharing = open?.sharesConnection(item.sources) == true
        val watching = open?.busySubs().orEmpty()
        val busy = RecorderManager.activeSubs() + (if (sharing) emptyList() else watching)
        val ordered = ScheduleRules.freeFirst(item.sources, busy, ::limit)
        val sources = ordered.mapNotNull { s ->
            val sub = subs[s.subId] ?: return@mapNotNull null
            val channel = Channel(s.streamId, 0, item.channel, null, null, null, false, directUrl = s.directUrl)
            RecSource(XtreamClient(sub.credentials, sub.userAgent).streamUrl(channel, "ts"), sub.userAgent, s.label, sub.id)
        }
        if (sources.isEmpty()) { missed(item, "its subscription was removed"); return }

        if (sharing) open?.release()
        val first = sources.first().subId
        val full = first != null && first in watching && busy.count { it == first } >= limit(first)
        // Otherwise Multiview's two channels and the recording would keep cutting each other off.
        val gaveUp = full && !sharing && first != null && open?.giveUpOne(first) == true
        val id = RecorderManager.start(item.title, item.channel, sources, item.until, volume, waitMs = if (sharing || gaveUp) HANDOVER_MS else 0)
        replace(item, item.copy(status = "recording", recId = id))
        when {
            open == null -> Unit
            sharing -> { open.follow(id); open.say("Recording ${item.title}.") }
            gaveUp -> open.say("Recording ${item.title}. ${subs[first]?.name.orEmpty()} doesn't have a spare connection, so one of your channels was stopped.")
            full ->
                open.say("Recording ${item.title}. ${subs[first]?.name.orEmpty()} doesn't have a spare connection, so what you're watching may stop.")
            else -> open.say("Recording ${item.title}.")
        }
    }

    private fun finished(info: RecordingInfo) {
        val item = items.firstOrNull { it.recId == info.id } ?: return
        if (info.status == "failed") {
            missed(item, "the channel didn't play")
        } else {
            items = items - item
            val ep = item.episode
            if (ep != null && info.status == "complete") {
                rules = rules.map { if (it.id == item.ruleId) it.copy(seen = it.seen + (ep to System.currentTimeMillis())) else it }
            }
        }
        changed()
    }

    // ---------- Alarm ----------

    private fun changed() { save(); arm() }

    @SuppressLint("MissingPermission")
    fun arm(atLeast: Long = 0) {
        if (!loaded) return
        val alarms = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = PendingIntent.getBroadcast(
            app, 1, Intent(app, ScheduleReceiver::class.java).setAction(ScheduleReceiver.ACTION),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val now = System.currentTimeMillis()
        var at = if (prefs.recording) ScheduleRules.nextWake(items, now, ::dueAt) else null
        if (at == null) { alarms.cancel(intent); return }
        if (atLeast > 0 && items.any { it.status == "recording" || it.status == "waiting" && dueAt(it) <= now }) at = now + atLeast
        // Exact alarms wake a sleeping device and are allowed to start a recording from the background. Before
        // Android 12, anything but an "alarm clock" can be put off for a day if ShedTV hasn't been opened lately
        // (it was, after a restart, when tested on Android 11), and Fire OS 7 and 8 are built on those versions.
        runCatching {
            when {
                Build.VERSION.SDK_INT < 31 -> alarms.setAlarmClock(AlarmManager.AlarmClockInfo(at, null), intent)
                alarms.canScheduleExactAlarms() -> alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
                else -> alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
            }
        }
    }

    // ---------- Persistence ----------

    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun sourcesJson(list: List<ScheduledSource>) = buildJsonArray {
        list.forEach { s -> add(buildJsonObject { put("sub", s.subId); put("stream", s.streamId); s.directUrl?.let { put("url", it) }; put("label", s.label) }) }
    }
    private fun readSources(o: JsonObject) = (o["sources"] as? JsonArray).orEmpty().mapNotNull { e ->
        val s = e as? JsonObject ?: return@mapNotNull null
        ScheduledSource(s.s("sub") ?: return@mapNotNull null, s.s("stream") ?: return@mapNotNull null, s.s("url"), s.s("label").orEmpty())
    }

    private fun save() {
        val a = buildJsonArray {
            items.forEach { i ->
                add(buildJsonObject {
                    put("id", i.id); put("title", i.title); put("channel", i.channel); i.epgId?.let { put("epg", it) }
                    put("start", i.start); put("end", i.end); put("sources", sourcesJson(i.sources)); put("status", i.status)
                    i.ruleId?.let { put("rule", it) }; i.recId?.let { put("rec", it) }; i.note?.let { put("note", it) }; i.episode?.let { put("episode", it) }
                })
            }
        }
        val now = System.currentTimeMillis()
        val b = buildJsonArray {
            rules.forEach { r ->
                add(buildJsonObject {
                    put("id", r.id); put("title", r.title); put("channel", r.channel); put("epg", r.epgId); put("sources", sourcesJson(r.sources))
                    put("skipped", buildJsonArray { r.skipped.filter { it > now }.forEach { add(JsonPrimitive(it)) } })
                    put("seen", buildJsonObject { r.seen.forEach { (k, v) -> put(k, v) } })
                })
            }
        }
        sp.edit().putString("items", a.toString()).putString("rules", b.toString()).apply()
    }

    private fun load() {
        fun read(key: String) = runCatching { Json.parseToJsonElement(sp.getString(key, null) ?: "[]") as JsonArray }.getOrNull().orEmpty()
        items = read("items").mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            Scheduled(
                id = o.s("id") ?: return@mapNotNull null, title = o.s("title").orEmpty(), channel = o.s("channel").orEmpty(), epgId = o.s("epg"),
                start = o.s("start")?.toLongOrNull() ?: return@mapNotNull null, end = o.s("end")?.toLongOrNull() ?: return@mapNotNull null,
                sources = readSources(o), ruleId = o.s("rule"), status = o.s("status") ?: "waiting", recId = o.s("rec"), note = o.s("note"), episode = o.s("episode"),
            )
        }
        rules = read("rules").mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            SeriesRule(
                id = o.s("id") ?: return@mapNotNull null, title = o.s("title").orEmpty(), channel = o.s("channel").orEmpty(), epgId = o.s("epg") ?: return@mapNotNull null,
                sources = readSources(o),
                skipped = (o["skipped"] as? JsonArray).orEmpty().mapNotNullTo(HashSet()) { (it as? JsonPrimitive)?.contentOrNull?.toLongOrNull() },
                seen = (o["seen"] as? JsonObject).orEmpty().mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.toLongOrNull()?.let { k to it } }.toMap(),
            )
        }
    }
}

/** The alarm, and the moments Android forgets alarms: a restart, an update, a changed clock. */
class ScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Stay awake until the recording service has its own hold on the device.
        runCatching {
            (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ShedTV:schedule").acquire(60_000)
        }
        RecordingScheduler.init(context)
        // Newer Android won't let a restart start a recording directly, but an alarm moments later may.
        if (intent.action == ACTION) RecordingScheduler.tick() else RecordingScheduler.arm(atLeast = 15_000)
    }

    companion object {
        const val ACTION = "com.matchday.tv.SCHEDULE"
    }
}
