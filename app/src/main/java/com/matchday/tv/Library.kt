package com.matchday.tv

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.matchday.tv.data.Category
import com.matchday.tv.data.Episode
import com.matchday.tv.data.MovieInfo
import com.matchday.tv.data.Playable
import com.matchday.tv.data.SeriesInfo
import com.matchday.tv.data.SeriesItem
import com.matchday.tv.data.VodItem
import com.matchday.tv.data.WatchEntry
import com.matchday.tv.data.WatchHistory
import com.matchday.tv.data.XtreamClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

const val CAT_CONTINUE = "__continue"
const val CAT_RECENT = "__recent"
const val CAT_ALL_VOD = "__allvod"

/** Movies and series: catalogue, details and resume points. */
class Library(
    app: Application,
    private val scope: CoroutineScope,
    /** Client for a subscription id; null means the active subscription. */
    private val clientFor: (String?) -> XtreamClient?,
    private val agentFor: (String?) -> String?,
    subscriptionId: () -> String,
) {
    private val history = WatchHistory(app, subscriptionId)

    /** Films and series from your other subscriptions, so ones you started from Search show in Continue watching. */
    var otherMovies: () -> Sequence<VodItem> = { emptySequence() }
    var otherSeries: () -> Sequence<SeriesItem> = { emptySequence() }

    /** Look up history ids in a catalogue; the other subscriptions' lists are only walked when something there is wanted. */
    private fun <T> pick(ids: List<String>, own: List<T>, other: () -> Sequence<T>, id: (T) -> String, sub: (T) -> String?): List<T> {
        val byId = own.associateBy(id)
        val elsewhere = ids.filter { it !in byId && ':' in it }.toHashSet()
        val found = if (elsewhere.isEmpty()) emptyMap()
        else other().filter { sub(it) != null && historyId(sub(it), id(it)) in elsewhere }.associateBy { historyId(sub(it), id(it)) }
        return ids.mapNotNull { byId[it] ?: found[it] }
    }

    /** Bumped whenever resume points change, so screens re-read them. */
    var historyVersion by mutableIntStateOf(0)
        private set

    // Movies
    var movieCategories by mutableStateOf<List<Category>>(emptyList())
        private set
    var movies by mutableStateOf<List<VodItem>>(emptyList())
        private set
    var moviesStatus by mutableStateOf<String?>(null)
        private set
    var movieCategory by mutableStateOf(CAT_RECENT)
    private var moviesJob: Job? = null

    // Series
    var seriesCategories by mutableStateOf<List<Category>>(emptyList())
        private set
    var series by mutableStateOf<List<SeriesItem>>(emptyList())
        private set
    var seriesStatus by mutableStateOf<String?>(null)
        private set
    var seriesCategory by mutableStateOf(CAT_RECENT)
    private var seriesJob: Job? = null

    // Details
    var openMovie by mutableStateOf<VodItem?>(null)
        private set
    var movieInfo by mutableStateOf<MovieInfo?>(null)
        private set
    var openSeries by mutableStateOf<SeriesItem?>(null)
        private set
    var seriesInfo by mutableStateOf<SeriesInfo?>(null)
        private set
    var detailStatus by mutableStateOf<String?>(null)
        private set
    var selectedSeason by mutableIntStateOf(1)

    /** What the on-demand player is playing. */
    var playing by mutableStateOf<Playable?>(null)

    fun reset() {
        moviesJob?.cancel(); seriesJob?.cancel()
        movies = emptyList(); series = emptyList()
        movieCategories = emptyList(); seriesCategories = emptyList()
        moviesStatus = null; seriesStatus = null
    }

    fun loadMovies() {
        val c = clientFor(null) ?: return
        if (movies.isNotEmpty() || moviesJob?.isActive == true) return
        moviesJob = scope.launch {
            moviesStatus = "Loading movies…"
            try {
                movieCategories = c.vodCategories()
                movies = c.vodStreams()
                movieCategory = if (history().any { it.kind == "movie" }) CAT_CONTINUE else CAT_RECENT
                moviesStatus = if (movies.isEmpty()) "Your provider has no movies on this account." else null
            } catch (e: Exception) {
                moviesStatus = "Couldn't load movies (${e.message})."
            }
        }
    }

    fun loadSeries() {
        val c = clientFor(null) ?: return
        if (series.isNotEmpty() || seriesJob?.isActive == true) return
        seriesJob = scope.launch {
            seriesStatus = "Loading series…"
            try {
                seriesCategories = c.seriesCategories()
                series = c.series()
                seriesCategory = if (history().any { it.kind == "episode" }) CAT_CONTINUE else CAT_RECENT
                seriesStatus = if (series.isEmpty()) "Your provider has no series on this account." else null
            } catch (e: Exception) {
                seriesStatus = "Couldn't load series (${e.message})."
            }
        }
    }

    fun history(): List<WatchEntry> = history.all()

    /** Kids mode: which film and series categories may be shown (null = everything). */
    var allowMovieCategory by mutableStateOf<((String?) -> Boolean)?>(null)
    var allowSeriesCategory by mutableStateOf<((String?) -> Boolean)?>(null)
    val shownMovies: List<VodItem> get() = allowMovieCategory?.let { f -> movies.filter { f(it.categoryId) } } ?: movies
    val shownSeries: List<SeriesItem> get() = allowSeriesCategory?.let { f -> series.filter { f(it.categoryId) } } ?: series

    // ---------- Sorting ----------
    private val sortPrefs = app.getSharedPreferences("matchday", android.content.Context.MODE_PRIVATE)
    /** default, az, za, rating, year or added. */
    var movieSort by mutableStateOf(sortPrefs.getString("movieSort", "default") ?: "default")
        private set
    var seriesSort by mutableStateOf(sortPrefs.getString("seriesSort", "default") ?: "default")
        private set
    fun chooseMovieSort(s: String) { movieSort = s; sortPrefs.edit().putString("movieSort", s).apply() }
    fun chooseSeriesSort(s: String) { seriesSort = s; sortPrefs.edit().putString("seriesSort", s).apply() }

    private fun titleKey(name: String) = name.lowercase().trimStart { !it.isLetterOrDigit() }.removePrefix("the ")
    private fun ratingOf(r: String?) = r?.replace(',', '.')?.toDoubleOrNull() ?: -1.0

    fun sortMovies(list: List<VodItem>, by: String): List<VodItem> = when (by) {
        "az" -> list.sortedBy { titleKey(it.name) }
        "za" -> list.sortedByDescending { titleKey(it.name) }
        "rating" -> list.sortedByDescending { ratingOf(it.rating) }
        "year" -> list.sortedWith(compareByDescending<VodItem> { it.year.toIntOrNull() ?: 0 }.thenByDescending { it.added })
        "added" -> list.sortedByDescending { it.added }
        else -> list
    }

    fun sortSeries(list: List<SeriesItem>, by: String): List<SeriesItem> = when (by) {
        "az" -> list.sortedBy { titleKey(it.name) }
        "za" -> list.sortedByDescending { titleKey(it.name) }
        "rating" -> list.sortedByDescending { ratingOf(it.rating) }
        "year" -> list.sortedWith(compareByDescending<SeriesItem> { it.year.toIntOrNull() ?: 0 }.thenByDescending { it.updated })
        "added" -> list.sortedByDescending { it.updated }
        else -> list
    }

    fun movieCategoryList() = listOf(
        Category(CAT_CONTINUE, "Continue watching"),
        Category(CAT_RECENT, "Recently added"),
        Category(CAT_ALL_VOD, "All movies"),
    ) + (allowMovieCategory?.let { f -> movieCategories.filter { f(it.id) } } ?: movieCategories)

    fun seriesCategoryList() = listOf(
        Category(CAT_CONTINUE, "Continue watching"),
        Category(CAT_RECENT, "Recently updated"),
        Category(CAT_ALL_VOD, "All series"),
    ) + (allowSeriesCategory?.let { f -> seriesCategories.filter { f(it.id) } } ?: seriesCategories)

    fun moviesIn(categoryId: String): List<VodItem> = when (categoryId) {
        CAT_CONTINUE -> {
            pick(history().filter { it.kind == "movie" }.map { it.id }, shownMovies, otherMovies, { it.id }, { it.subId })
        }
        CAT_RECENT -> shownMovies.sortedByDescending { it.added }.take(200)
        CAT_ALL_VOD -> shownMovies
        else -> shownMovies.filter { it.categoryId == categoryId }
    }

    fun seriesIn(categoryId: String): List<SeriesItem> = when (categoryId) {
        CAT_CONTINUE -> {
            pick(history().filter { it.kind == "episode" }.mapNotNull { it.parentId }.distinct(), shownSeries, otherSeries, { it.id }, { it.subId })
        }
        CAT_RECENT -> shownSeries.sortedByDescending { it.updated }.take(200)
        CAT_ALL_VOD -> shownSeries
        else -> shownSeries.filter { it.categoryId == categoryId }
    }

    fun showMovie(item: VodItem) {
        openMovie = item
        movieInfo = null
        detailStatus = "Loading…"
        val c = clientFor(item.subId) ?: return
        scope.launch {
            try {
                movieInfo = c.vodInfo(item.id)
                detailStatus = null
            } catch (e: Exception) {
                detailStatus = null // details are optional; the film can still play
            }
        }
    }

    fun showSeries(item: SeriesItem) {
        openSeries = item
        seriesInfo = null
        detailStatus = "Loading episodes…"
        val c = clientFor(item.subId) ?: return
        scope.launch {
            try {
                val info = c.seriesInfo(item.id)
                seriesInfo = info
                // Open on the season of the last episode watched, else the first.
                val last = history().firstOrNull { it.kind == "episode" && it.parentId == historyId(item.subId, item.id) }
                val lastSeason = last?.let { h -> nextUp(item, info.seasons, h)?.first ?: info.seasons.entries.firstOrNull { (_, eps) -> eps.any { historyId(item.subId, it.id) == h.id } }?.key }
                selectedSeason = lastSeason ?: info.seasons.keys.firstOrNull() ?: 1
                detailStatus = if (info.seasons.isEmpty()) "No episodes available." else null
            } catch (e: Exception) {
                detailStatus = "Couldn't load episodes (${e.message})."
            }
        }
    }

    /**
     * Where to carry on in a series after [last]: the same episode if it was left part way, else the one after it
     * (into the next season if need be). Season number and index in that season; null when there's nothing after it.
     */
    fun nextUp(show: SeriesItem, seasons: Map<Int, List<Episode>>, last: WatchEntry): Pair<Int, Int>? {
        val keys = seasons.keys.sorted()
        for ((k, s) in keys.withIndex()) {
            val eps = seasons[s].orEmpty()
            val i = eps.indexOfFirst { historyId(show.subId, it.id) == last.id }
            if (i < 0) continue
            if (!last.finished) return s to i
            if (i + 1 < eps.size) return s to (i + 1)
            val next = keys.drop(k + 1).firstOrNull { seasons[it].orEmpty().isNotEmpty() } ?: return null
            return next to 0
        }
        return null
    }

    fun resumePoint(kind: String, id: String): WatchEntry? {
        historyVersion // read so callers recompose when it changes
        return history.get(kind, id)
    }

    /** Resume-point id: films from another subscription are kept apart from the active one's. */
    fun historyId(subId: String?, id: String) = if (subId == null) id else "$subId:$id"

    fun moviePlayable(item: VodItem, fromStart: Boolean): Playable? {
        val c = clientFor(item.subId) ?: return null
        val ext = movieInfo?.takeIf { openMovie?.id == item.id }?.ext?.ifBlank { null } ?: item.ext
        val hid = historyId(item.subId, item.id)
        return Playable(
            kind = "movie", id = hid, title = item.name,
            subtitle = movieInfo?.year.orEmpty(),
            url = c.movieUrl(item.id, ext), image = item.poster, parentId = null,
            startAt = if (fromStart) 0 else history.get("movie", hid)?.position ?: 0,
            userAgent = agentFor(item.subId),
        )
    }

    fun episodePlayable(show: SeriesItem, episodes: List<Episode>, index: Int, fromStart: Boolean): Playable? {
        val c = clientFor(show.subId) ?: return null
        fun make(ep: Episode, start: Long) = Playable(
            kind = "episode", id = historyId(show.subId, ep.id), userAgent = agentFor(show.subId),
            title = show.name,
            subtitle = "S${ep.season} E${ep.num}" + (ep.title.takeIf { it.isNotBlank() && !it.contains(show.name, true) }?.let { " · $it" } ?: ""),
            url = c.episodeUrl(ep.id, ep.ext), image = show.cover, parentId = historyId(show.subId, show.id), startAt = start,
        )
        val ep = episodes.getOrNull(index) ?: return null
        val start = if (fromStart) 0 else history.get("episode", historyId(show.subId, ep.id))?.takeIf { !it.finished }?.position ?: 0
        return make(ep, start).copy(upNext = episodes.drop(index + 1).map { make(it, 0) })
    }

    /** Take a film, or a whole series, off Continue watching. Its resume point goes too. [id] is the item's id or its history id. */
    fun forget(kind: String, id: String) {
        val all = history.all()
        val gone = if (kind == "movie") all.filter { it.kind == "movie" && (it.id == id || it.id.substringAfter(':') == id) }
        else all.filter { it.kind == "episode" && it.parentId != null && (it.parentId == id || it.parentId.substringAfter(':') == id) }
        gone.forEach { history.remove(it.kind, it.id) }
        historyVersion++
    }

    /**
     * Called by the player as it goes. A finished film drops out of Continue watching; a finished episode is
     * remembered, so its series stays there and opens on the next episode.
     */
    fun savePosition(p: Playable, position: Long, duration: Long) {
        if (duration <= 0) return
        val finished = position > duration * 0.95 || duration - position < 120_000
        if (finished && p.kind == "episode") {
            history.saveFinishedEpisode(
                WatchEntry(p.kind, p.id, p.title, p.subtitle, p.image, p.parentId, duration, duration, System.currentTimeMillis())
            )
        } else if (finished) {
            history.remove(p.kind, p.id)
        } else if (position > 30_000) {
            history.save(
                WatchEntry(p.kind, p.id, p.title, p.subtitle, p.image, p.parentId, position, duration, System.currentTimeMillis())
            )
        }
        historyVersion++
    }
}
