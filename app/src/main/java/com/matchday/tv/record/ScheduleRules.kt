package com.matchday.tv.record

import com.matchday.tv.data.EpgEntry

/** Where a scheduled recording can come from. The address is worked out when it starts, so a changed password is fine. */
data class ScheduledSource(val subId: String, val streamId: String, val directUrl: String?, val label: String)

/** A programme that will be recorded. */
data class Scheduled(
    val id: String,
    val title: String,
    val channel: String,
    val epgId: String?,
    /** The programme's own times; [from] and [until] add the margins. */
    val start: Long,
    val end: Long,
    val sources: List<ScheduledSource>,
    val ruleId: String? = null,
    /** waiting, recording or missed */
    val status: String = "waiting",
    val recId: String? = null,
    /** Why it was missed. */
    val note: String? = null,
    /** "s2e5", when the guide says. */
    val episode: String? = null,
) {
    val from: Long get() = start - ScheduleRules.LEAD_MS
    val until: Long get() = end + ScheduleRules.TAIL_MS

    companion object {
        fun idOf(subId: String, streamId: String, start: Long) = "$subId:$streamId|$start"
    }
}

/** "Record every episode": anything with this title on this channel. */
data class SeriesRule(
    val id: String,
    val title: String,
    val channel: String,
    val epgId: String,
    val sources: List<ScheduledSource>,
    /** Start times you cancelled. */
    val skipped: Set<Long> = emptySet(),
    /** Episodes already recorded, and when, so a repeat isn't recorded again. */
    val seen: Map<String, Long> = emptyMap(),
)

/** The decisions behind scheduled recording, kept apart from Android so they can be tested. */
object ScheduleRules {
    const val LEAD_MS = 2 * 60_000L
    const val TAIL_MS = 15 * 60_000L
    private const val SEEN_FOR_MS = 30L * 24 * 60 * 60 * 1000
    private const val MOVED_BY_MS = 3 * 60 * 60 * 1000L

    // "ᴺᴱᵂ" and "ᴸᶦᵛᵉ", which many guides add after the title.
    private val tinyLetters = Regex("[\\u1D2C-\\u1D6A\\u1D78\\u1D9B-\\u1DBF\\u2C7D]+")
    private val newPrefix = Regex("^\\s*(new|live)\\s*:\\s*|\\s*[(\\[](new|live|repeat|r)[)\\]]\\s*$")
    private val episodeSuffix = Regex("\\W*\\b(s\\d{1,3}\\W{0,2}e(p|pisode)?\\W?\\d{1,4}|(season|series|episode|ep\\.?)\\s?\\d{1,3})\\b.*$")
    private val other = Regex("[^\\p{L}\\p{N}]+")

    /** The show's name, without "New:" or episode numbers, for telling whether two listings are the same show. */
    fun showKey(title: String): String {
        val t = title.lowercase().replace(tinyLetters, " ").replace(newPrefix, "").trim()
        fun plain(s: String) = s.replace(other, " ").trim()
        return plain(t.replace(episodeSuffix, "")).ifEmpty { plain(t) }.ifEmpty { title.trim().lowercase() }
    }

    private val seasonEpisode = Regex("\\bs(\\d{1,3})\\W{0,2}e(?:p|pisode)?\\W?(\\d{1,4})\\b", RegexOption.IGNORE_CASE)
    private val seasonEpisodeWords = Regex("\\b(?:season|series)\\s?(\\d{1,3})\\W{0,3}(?:episode|ep\\.?)\\s?(\\d{1,4})\\b", RegexOption.IGNORE_CASE)

    /**
     * "s2e5" when the listing gives both numbers, otherwise null. Never guessed from the description:
     * the news has the same one every day, and missing an episode is worse than recording a repeat.
     */
    fun episodeOf(e: EpgEntry): String? {
        val text = e.title + " \n " + e.description
        val m = seasonEpisode.find(text) ?: seasonEpisodeWords.find(text) ?: return null
        return "s${m.groupValues[1].toInt()}e${m.groupValues[2].toInt()}"
    }

    /** Bring the list up to date with a freshly loaded guide: new episodes, and programmes that have moved. */
    fun update(items: List<Scheduled>, rules: List<SeriesRule>, guide: Map<String, List<EpgEntry>>, now: Long): List<Scheduled> {
        val out = items.map { if (it.ruleId == null) moved(it, guide, now) else it }.toMutableList()
        for (rule in rules) {
            val list = guide[rule.epgId].orEmpty()
            if (list.isEmpty()) continue
            val known = list.maxOf { it.end }
            // What the guide covers is worked out afresh, so a changed time or a cancelled episode is followed.
            out.removeAll { it.ruleId == rule.id && it.status == "waiting" && it.from > now && it.start < known }
            val key = showKey(rule.title)
            val main = rule.sources.firstOrNull() ?: continue
            val taken = out.filter { it.ruleId == rule.id && it.status != "missed" }.mapNotNullTo(HashSet()) { it.episode }
            for (p in list.sortedBy { it.start }) {
                if (p.start <= now || p.start in rule.skipped || showKey(p.title) != key) continue
                val id = Scheduled.idOf(main.subId, main.streamId, p.start)
                if (out.any { it.id == id }) continue
                val ep = episodeOf(p)
                if (ep != null && (!taken.add(ep) || rule.seen[ep]?.let { now - it < SEEN_FOR_MS } == true)) continue
                out += Scheduled(id, p.title, rule.channel, rule.epgId, p.start, p.end, rule.sources, rule.id, episode = ep)
            }
        }
        return out.sortedBy { it.start }
    }

    /** A one-off whose programme now has another time in the guide. */
    private fun moved(item: Scheduled, guide: Map<String, List<EpgEntry>>, now: Long): Scheduled {
        if (item.status != "waiting" || item.from <= now) return item
        val key = showKey(item.title)
        val same = guide[item.epgId ?: return item].orEmpty().filter { showKey(it.title) == key && it.start > now }
        val hit = same.firstOrNull { it.start == item.start }
            ?: same.filter { Math.abs(it.start - item.start) <= MOVED_BY_MS }.minByOrNull { Math.abs(it.start - item.start) }
            ?: return item
        if (hit.start == item.start && hit.end == item.end) return item
        val main = item.sources.firstOrNull() ?: return item
        return item.copy(id = Scheduled.idOf(main.subId, main.streamId, hit.start), start = hit.start, end = hit.end)
    }

    /** Something else recording at the same time that this can't run alongside, given each subscription's connections. */
    fun clash(item: Scheduled, items: List<Scheduled>, limit: (String) -> Int): Scheduled? {
        val others = items.filter { it.id != item.id && it.status != "missed" && it.channel != item.channel && it.start < item.end && it.end > item.start }
        val room = item.sources.map { it.subId }.distinct().sumOf { limit(it) }
        return if (others.size + 1 > room) others.firstOrNull() else null
    }

    /** Sources on subscriptions with a free connection first, otherwise in the order given. */
    fun freeFirst(sources: List<ScheduledSource>, busy: List<String>, limit: (String) -> Int): List<ScheduledSource> =
        sources.sortedBy { s -> if (busy.count { it == s.subId } < limit(s.subId)) 0 else 1 }

    /**
     * When to wake up next, or null with nothing to do. [due] is when an item should start. Something already
     * due is tried again in a minute, and a running recording is checked on, in case the app gets closed.
     */
    fun nextWake(items: List<Scheduled>, now: Long, due: (Scheduled) -> Long): Long? =
        items.mapNotNull {
            when (it.status) {
                "waiting" -> due(it).let { d -> if (d > now) d else now + 60_000 }
                "recording" -> now + 10 * 60_000
                else -> null
            }
        }.minOrNull()
}
