package com.matchday.tv

import android.app.Application
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.matchday.tv.data.Category
import com.matchday.tv.data.Channel
import com.matchday.tv.data.Credentials
import com.matchday.tv.data.EpgEntry
import com.matchday.tv.data.EpgRepository
import com.matchday.tv.data.Prefs
import com.matchday.tv.data.Subscription
import com.matchday.tv.data.UserAgents
import com.matchday.tv.data.XtreamClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Screen {
    data object Login : Screen
    data object Loading : Screen
    data object Home : Screen
    data object Watchlist : Screen
    data object Live : Screen
    data object Guide : Screen
    data object Movies : Screen
    data object Series : Screen
    data object MovieDetails : Screen
    data object SeriesDetails : Screen
    data object VodPlayer : Screen
    data object Player : Screen
    data object Multiview : Screen
    data object Settings : Screen
    data object Search : Screen
    data object Categories : Screen
    data object Recordings : Screen
    data object RecordingPlayer : Screen
    data object Downloads : Screen
    data object Catchup : Screen
    data object ReceiveSetup : Screen
    data object SendSetup : Screen
    data object KidsSetup : Screen
    data object EditSubscription : Screen
}

data class SearchResults(
    val channels: List<Channel> = emptyList(),
    val programmes: List<Pair<Channel, EpgEntry>> = emptyList(),
    val movies: List<com.matchday.tv.data.VodItem> = emptyList(),
    val series: List<com.matchday.tv.data.SeriesItem> = emptyList(),
) {
    val isEmpty get() = channels.isEmpty() && programmes.isEmpty() && movies.isEmpty() && series.isEmpty()
}

const val CATEGORY_FAVOURITES = "__fav"
const val CATEGORY_ALL = "__all"
const val CATEGORY_CATCHUP = "__catchup"

/** Recent channels: how many the strip shows, and how many are remembered (some may be hidden or not loaded). */
private const val RECENT_SHOWN = 10
private const val RECENT_KEPT = 30

/** Sleep timer choices that aren't a number of minutes. */
const val SLEEP_PROGRAMME = -1
const val SLEEP_EPISODE = -2
private const val DAY_MS = 24 * 60 * 60 * 1000L

class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = Prefs(app)
    private var client: XtreamClient? = null

    var screen by mutableStateOf<Screen>(Screen.Login)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var loadingMessage by mutableStateOf("")
        private set

    /** Categories and channels as the provider sends them; [categories] and [allChannels] carry your own names. */
    private var providerCategories by mutableStateOf<List<Category>>(emptyList())
    private var providerChannels by mutableStateOf<List<Channel>>(emptyList())

    /** Your own names for this subscription's channels (by stream id) and categories (see [categoryRenameKey]). */
    var channelRenames by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    var categoryRenames by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    val categories: List<Category> by derivedStateOf {
        val names = categoryRenames
        if (names.isEmpty()) providerCategories
        else providerCategories.map { c -> names[categoryRenameKey(c)]?.let { n -> c.copy(name = n, originalName = c.name) } ?: c }
    }
    private val allChannels: List<Channel> by derivedStateOf { withChannelNames(providerChannels, channelRenames) }
    var selectedCategoryId by mutableStateOf(CATEGORY_ALL)
        private set
    /** All saved provider logins, and the one in use. */
    var subscriptions by mutableStateOf(prefs.subscriptions)
        private set
    var activeSubscription by mutableStateOf(prefs.active)
        private set
    /** Subscription being edited in the form; null when adding a new one. */
    var editingSubscription by mutableStateOf<Subscription?>(null)
        private set

    var favourites by mutableStateOf(activeSubscription?.let { prefs.favourites(it.id) } ?: emptySet())
        private set
    val streamFormat: String get() = activeSubscription?.streamFormat ?: "ts"

    /** Channel that had focus in the list, so focus returns there after watching. */
    var lastFocusedChannelId by mutableStateOf<String?>(null)

    /** Short EPG per stream id. */
    val epg = mutableStateMapOf<String, List<EpgEntry>>()
    private val epgLoading = mutableSetOf<String>()

    /** Full XMLTV guide, keyed by lower-cased EPG channel id. */
    var guide by mutableStateOf<Map<String, List<EpgEntry>>>(emptyMap())
        private set
    /** Progress or problem message for the full guide; null when ready. */
    var guideStatus by mutableStateOf<String?>(null)
        private set
    private var guideJob: Job? = null
    private val epgRepository = EpgRepository(app)

    /** Followed teams and fixtures from the guide. */
    val watchlist = Watchlist(app, viewModelScope)

    /** In-app updates. */
    val updater = Updater(app, viewModelScope)

    /** Movies and series. */
    val library = Library(app, viewModelScope, { sub -> clientFor(sub) }, { sub -> agentFor(sub) }, { activeSubscription?.id ?: "none" }).also { lib ->
        lib.otherMovies = { if (!useBackups || kidsMode) emptySequence() else backups.values.toList().asSequence().flatMap { it.movies.asSequence() } }
        lib.otherSeries = { if (!useBackups || kidsMode) emptySequence() else backups.values.toList().asSequence().flatMap { it.series.asSequence() } }
    }

    // ---------- Other subscriptions, as backups ----------

    /** What we know about a non-active subscription. */
    data class BackupSub(
        val channels: List<Channel> = emptyList(),
        val movies: List<com.matchday.tv.data.VodItem> = emptyList(),
        val series: List<com.matchday.tv.data.SeriesItem> = emptyList(),
        val status: String = "Loading…",
    )

    val backups = mutableStateMapOf<String, BackupSub>()
    /** Favourites of the other subscriptions, for their channels in search results. */
    private val otherFavourites = mutableStateMapOf<String, Set<String>>()
    /** The other subscriptions' favourite channels, worked out off the main thread as each one loads. */
    private val otherFavouriteChannels = mutableStateMapOf<String, List<Channel>>()
    private val backupClients = HashMap<String, XtreamClient>()
    private var backupJob: Job? = null

    // ---------- Display ----------
    var textScale by mutableStateOf(prefs.textScale)
        private set
    var highContrast by mutableStateOf(prefs.highContrast)
        private set
    var accent by mutableStateOf(prefs.accent)
        private set
    var theme by mutableStateOf(prefs.theme)
        private set
    var guideRows by mutableStateOf(prefs.guideRows)
        private set
    var okAction by mutableStateOf(prefs.okAction)
        private set
    /** Remembered here so Settings stays on the same section when the look changes. */
    var settingsTab by mutableStateOf(0)

    /** Audio sync, remembered per channel, film or series. */
    private var audioSyncMap by mutableStateOf(prefs.audioSync)
    /** What's playing now, for audio sync ("ch:…", "movie:…", "series:…", "rec:…"). */
    var audioSyncKey: String? by mutableStateOf(null)
        private set
    val audioSyncMs: Int get() = audioSyncKey?.let { audioSyncMap[it] } ?: 0
    fun syncKeyFor(ch: Channel) = "ch:" + (ch.subId ?: activeSubscription?.id ?: "") + ":" + ch.streamId
    /** Call when playback of something starts: applies its remembered offset. */
    fun useAudioSync(key: String) {
        audioSyncKey = key
        com.matchday.tv.player.AudioSync.offsetUs = (audioSyncMap[key] ?: 0) * 1000L
    }
    fun setAudioSync(ms: Int) {
        val key = audioSyncKey ?: return
        val v = ms.coerceIn(-com.matchday.tv.player.AudioSync.MAX_MS, com.matchday.tv.player.AudioSync.MAX_MS)
        audioSyncMap = audioSyncMap + (key to v)
        prefs.audioSync = audioSyncMap
        com.matchday.tv.player.AudioSync.offsetUs = v * 1000L
    }

    /** Automatic updates (Settings → About). */
    var autoUpdate by mutableStateOf(prefs.autoUpdate)
        private set
    fun turnAutoUpdate(on: Boolean) {
        autoUpdate = on; prefs.autoUpdate = on
        if (on) updater.check(silent = true) { updater.prepare() }
    }
    /** "Later" on the update offer: don't ask again until ShedTV next opens. */
    var updateLater by mutableStateOf(false)

    /** Set at start-up when ShedTV closed by itself last time: what it was doing, for a photo. */
    var crashNote by mutableStateOf<String?>(null)

    /** Offer the downloaded update only where restarting the app won't interrupt anything. */
    fun shouldOfferUpdate(): Boolean {
        if (!autoUpdate || updateLater || kidsMode) return false
        val ready = updater.readyBuild ?: return false
        if (ready <= updater.currentBuild) return false
        val quiet = screen in setOf(Screen.Home, Screen.Live, Screen.Guide, Screen.Movies, Screen.Series, Screen.Settings, Screen.Search, Screen.Watchlist, Screen.Recordings, Screen.Downloads)
        val recording = com.matchday.tv.record.RecorderManager.recordings.any { it.active }
        val downloading = com.matchday.tv.download.DownloadManager.items.any { it.status == "downloading" }
        return quiet && !recording && !downloading
    }

    /** The setting last changed, so Settings can land back on it after a change rebuilds the screen (colour, text size...). */
    var settingsFocus: String? = null

    init {
        com.matchday.tv.ui.Palette.highContrast = prefs.highContrast
        com.matchday.tv.ui.Palette.accentArgb = prefs.accent
        com.matchday.tv.ui.Palette.shed = prefs.theme == "shed"
    }

    fun chooseTextScale(v: Float) { textScale = v; prefs.textScale = v }
    fun turnHighContrast(on: Boolean) { com.matchday.tv.ui.Palette.highContrast = on; highContrast = on; prefs.highContrast = on }
    fun chooseTheme(v: String) { com.matchday.tv.ui.Palette.shed = v == "shed"; theme = v; prefs.theme = v }
    fun chooseAccent(v: Long) { com.matchday.tv.ui.Palette.accentArgb = v; accent = v; prefs.accent = v }
    fun chooseGuideRows(v: String) { guideRows = v; prefs.guideRows = v }
    fun chooseOkAction(v: String) { okAction = v; prefs.okAction = v }

    // ---------- Parental lock ----------
    var pinSet by mutableStateOf(prefs.pin != null)
        private set
    var lockAdult by mutableStateOf(prefs.lockAdult)
        private set
    var lockedCategories by mutableStateOf(activeSubscription?.let { prefs.locked(it.id) } ?: emptySet())
        private set
    /** Unlocked with the PIN until ShedTV is closed. */
    var unlocked by mutableStateOf(false)
        private set

    /** A PIN prompt on screen: what it's for, and what to do once the right PIN is entered. */
    data class PinRequest(val title: String, val newPin: Boolean = false, val onDone: (String) -> Unit)
    var pinRequest by mutableStateOf<PinRequest?>(null)

    private val adultWords = Regex("(?i)(\\badult|xxx|\\b18\\+|\\bporn|\\bfor adults)")
    fun isAdultName(name: String) = adultWords.containsMatchIn(name)

    /** Is this category behind the PIN right now? */
    fun isLocked(categoryId: String): Boolean {
        if (!pinSet || unlocked) return false
        if (categoryId in lockedCategories) return true
        return lockAdult && categories.firstOrNull { it.id == categoryId }?.let { isAdultName(it.providerName) } == true
    }

    fun categoryLockedSetting(categoryId: String): Boolean =
        categoryId in lockedCategories || (lockAdult && categories.firstOrNull { it.id == categoryId }?.let { isAdultName(it.providerName) } == true)

    fun toggleCategoryLock(categoryId: String) {
        val sub = activeSubscription ?: return
        if (!pinSet) { flash = "Set a PIN first: Settings → Parental lock."; return }
        lockedCategories = if (categoryId in lockedCategories) lockedCategories - categoryId else lockedCategories + categoryId
        prefs.setLocked(sub.id, lockedCategories)
    }

    fun turnLockAdult(on: Boolean) { lockAdult = on; prefs.lockAdult = on }

    fun askPin(title: String, then: () -> Unit) {
        if (!pinSet || unlocked) { then(); return }
        pinRequest = PinRequest(title) { entered ->
            if (entered == prefs.pin) { unlocked = true; pinRequest = null; then() } else flash = "Wrong PIN."
        }
    }

    fun setNewPin() = setNewPinThen { }

    /** Choose a PIN (entered twice), then carry on with [then]. */
    fun setNewPinThen(then: () -> Unit) {
        pinRequest = PinRequest("Choose a 4-digit PIN", newPin = true) { first ->
            pinRequest = PinRequest("Enter it again to confirm", newPin = true) { again ->
                pinRequest = null
                if (again == first) { prefs.pin = first; pinSet = true; unlocked = true; flash = "PIN set."; then() }
                else flash = "The PINs didn't match. Try again."
            }
        }
    }

    fun removePin() {
        askPin("Enter your PIN to turn the lock off") { prefs.pin = null; pinSet = false; flash = "Parental lock is off." }
    }

    fun lockAgain() { unlocked = false; flash = "Locked again." }

    // ---------- Kids mode ----------
    /** Only approved categories are shown; Settings needs the PIN. */
    var kidsMode by mutableStateOf(prefs.kidsMode)
        private set
    var kidsLive by mutableStateOf<Set<String>>(emptySet())
        private set
    var kidsMovies by mutableStateOf<Set<String>>(emptySet())
        private set
    var kidsSeries by mutableStateOf<Set<String>>(emptySet())
        private set
    var kidsBedtime by mutableStateOf(prefs.kidsBedtime)
        private set
    var kidsLimit by mutableStateOf(prefs.kidsLimit)
        private set
    var kidsSimpleHome by mutableStateOf(prefs.kidsSimpleHome)
        private set
    /** Set when bedtime or the daily limit is reached: a full-screen "time's up" with a PIN to carry on. */
    var kidsStop by mutableStateOf<String?>(null)
        private set
    private var kidsExtendedUntil = 0L

    private val kidsWords = Regex("(?i)(\\bkids?\\b|child|cartoon|\\btoons?\\b|junior|\\bjnr\\b|cbbc|cbeebies|nick ?jr|nickelodeon|disney|pixar|\\bbaby|pre-?school|tiny ?pop|pop ?max|boomerang|\\bkix\\b)")

    /** Does this category name look like children's content? ("Family" isn't included: it often has 12s and 15s.) */
    fun looksKids(name: String) = kidsWords.containsMatchIn(name) && !isAdultName(name)

    private fun loadKids() {
        val id = activeSubscription?.id ?: return
        kidsLive = prefs.kids("Live", id) ?: emptySet()
        kidsMovies = prefs.kids("Movies", id) ?: emptySet()
        kidsSeries = prefs.kids("Series", id) ?: emptySet()
        applyKidsLibraryFilter()
    }

    private fun applyKidsLibraryFilter() {
        val on = kidsMode
        val m = kidsMovies; val s = kidsSeries
        library.allowMovieCategory = if (on) ({ c -> c != null && c in m }) else null
        library.allowSeriesCategory = if (on) ({ c -> c != null && c in s }) else null
    }

    /** Ticked suggestions for the setup screen, from the category names. */
    fun suggestKids(kind: String): Set<String> = when (kind) {
        "Live" -> categories.filter { looksKids(it.providerName) }.map { it.id }.toSet()
        "Movies" -> library.movieCategories.filter { looksKids(it.name) }.map { it.id }.toSet()
        else -> library.seriesCategories.filter { looksKids(it.name) }.map { it.id }.toSet()
    }

    /** Save what's allowed and switch Kids mode on. */
    fun startKids(live: Set<String>, movies: Set<String>, series: Set<String>) {
        val id = activeSubscription?.id ?: return
        prefs.setKids("Live", id, live); prefs.setKids("Movies", id, movies); prefs.setKids("Series", id, series)
        kidsLive = live; kidsMovies = movies; kidsSeries = series
        kidsMode = true; prefs.kidsMode = true
        unlocked = false
        applyKidsLibraryFilter()
        selectedCategoryId = CATEGORY_ALL
        screen = Screen.Home
        flash = "Kids mode is on. Settings now needs your PIN."
    }

    fun stopKids() {
        askPin("Enter your PIN to turn Kids mode off") {
            kidsMode = false; prefs.kidsMode = false; kidsStop = null
            applyKidsLibraryFilter()
            flash = "Kids mode is off."
        }
    }

    fun chooseKidsBedtime(mins: Int) { kidsBedtime = mins; prefs.kidsBedtime = mins }
    fun chooseKidsLimit(mins: Int) { kidsLimit = mins; prefs.kidsLimit = mins }
    fun turnKidsSimpleHome(on: Boolean) { kidsSimpleHome = on; prefs.kidsSimpleHome = on }

    private fun today(): String = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.UK).format(java.util.Date())

    /** Minutes watched today in Kids mode. */
    fun kidsWatchedToday(): Long {
        val (d, ms) = prefs.kidsUsed.split(':').let { (it.getOrNull(0) ?: "") to (it.getOrNull(1)?.toLongOrNull() ?: 0) }
        return if (d == today()) ms / 60_000 else 0
    }

    private fun addKidsWatching(ms: Long) {
        val (d, used) = prefs.kidsUsed.split(':').let { (it.getOrNull(0) ?: "") to (it.getOrNull(1)?.toLongOrNull() ?: 0) }
        prefs.kidsUsed = today() + ":" + ((if (d == today()) used else 0) + ms)
    }

    private fun inBedtime(): Boolean {
        val bed = kidsBedtime
        if (bed < 0) return false
        val c = java.util.Calendar.getInstance()
        val mins = c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE)
        return mins >= bed || mins < 6 * 60 // until 6am
    }

    /** Checked every 30 seconds while Kids mode is on. */
    private fun kidsTick(elapsed: Long) {
        if (!kidsMode) { kidsStop = null; return }
        val watching = screen == Screen.Player || screen == Screen.VodPlayer || screen == Screen.Catchup || screen == Screen.RecordingPlayer
        if (watching && kidsStop == null) addKidsWatching(elapsed)
        if (System.currentTimeMillis() < kidsExtendedUntil) { kidsStop = null; return }
        val reason = when {
            inBedtime() -> "It's bedtime. TV is finished for today."
            kidsLimit > 0 && kidsWatchedToday() >= kidsLimit -> "That's all the TV for today."
            else -> null
        }
        if (reason != null && kidsStop == null) {
            kidsStop = reason
            live.stop()
            if (watching) screen = Screen.Home
        } else if (reason == null) kidsStop = null
    }

    /** A grown-up can allow another hour. */
    fun kidsOneMoreHour() {
        pinRequest = PinRequest("Enter your PIN to allow another hour") { entered ->
            if (entered == prefs.pin) { pinRequest = null; kidsExtendedUntil = System.currentTimeMillis() + 60 * 60_000; kidsStop = null }
            else flash = "Wrong PIN."
        }
    }

    init {
        loadKids()
        viewModelScope.launch {
            while (true) {
                kotlinx.coroutines.delay(30_000)
                runCatching { kidsTick(30_000) }
            }
        }
    }

    // ---------- Sleep timer, and stopping when nobody's watching ----------
    // Timed with the device's uptime, which doesn't jump when the clock is corrected.
    private fun uptime() = android.os.SystemClock.elapsedRealtime()

    /** Minutes, 0 for off, or one of the SLEEP_ choices. */
    var sleepChoice by mutableIntStateOf(0)
        private set
    private var sleepAt = 0L

    /** Shown for the last minute before playback stops. */
    var sleepWarning by mutableStateOf<String?>(null)
        private set
    var inactiveHours by mutableIntStateOf(prefs.inactiveHours)
        private set
    private var lastActive = uptime()
    private var appHidden = false
    /** Playback was stopped because nobody seems to be watching, and no button has been pressed since. */
    private var asleep = false

    fun chooseInactiveHours(hours: Int) {
        inactiveHours = hours
        prefs.inactiveHours = hours
    }

    /** [programmeEnd] is the clock time to stop at, for SLEEP_PROGRAMME. */
    fun setSleepTimer(choice: Int, programmeEnd: Long = 0) {
        sleepChoice = choice
        sleepWarning = null
        sleepAt = when {
            choice == SLEEP_PROGRAMME -> uptime() + (programmeEnd - System.currentTimeMillis()).coerceAtLeast(0)
            choice > 0 -> uptime() + choice * 60_000L
            else -> 0
        }
    }

    /** The clock time the sleep timer stops playback, or null when it isn't set to a time. */
    fun sleepClock(): Long? = if (sleepAt > 0) System.currentTimeMillis() + sleepAt - uptime() else null

    /** A button was pressed or the screen touched. True if that only answered the "stopping soon" message. */
    fun userActive(): Boolean {
        val now = uptime()
        lastActive = now
        asleep = false
        if (sleepWarning == null) return false
        if (sleepAt > 0 && sleepAt - now <= 60_000) {
            setSleepTimer(0)
            flash = "Sleep timer turned off."
        }
        sleepWarning = null
        return true
    }

    fun appShown(shown: Boolean) {
        appHidden = !shown
        sleepWarning = null
        if (shown) {
            lastActive = uptime()
            asleep = false
            if (sleepAt in 1..lastActive) setSleepTimer(0) // ran out while ShedTV was closed or the TV was asleep
        }
    }

    private fun sleepTick() {
        if (appHidden) return
        val now = uptime()
        val watching = screen == Screen.Player || screen == Screen.VodPlayer || screen == Screen.Catchup ||
            screen == Screen.RecordingPlayer || screen == Screen.Multiview || live.currentUrl != null // the preview window holds a connection too
        if (!watching) {
            lastActive = now
            sleepWarning = null
            if (sleepAt in 1..now) setSleepTimer(0)
            return
        }
        val inactiveAt = if (inactiveHours > 0) lastActive + inactiveHours * 60 * 60_000L else Long.MAX_VALUE
        val timerAt = if (sleepAt > 0) sleepAt else Long.MAX_VALUE
        val due = minOf(inactiveAt, timerAt)
        when {
            now >= due -> goToSleep(if (timerAt <= inactiveAt) "Stopped by the sleep timer." else "Stopped: no buttons pressed for $inactiveHours hours.")
            due - now <= 60_000 -> sleepWarning = if (timerAt <= inactiveAt) "Sleep timer: stopping in a minute" else "Still watching? Stopping in a minute"
            else -> sleepWarning = null
        }
    }

    /** Stop playing and let go of the connection. Recordings carry on. */
    fun goToSleep(message: String = "Stopped by the sleep timer.") {
        setSleepTimer(0)
        lastActive = uptime()
        asleep = true
        live.stop()
        screen = if (offline) Screen.Downloads else Screen.Home
        flash = message
    }

    init {
        viewModelScope.launch {
            while (true) {
                kotlinx.coroutines.delay(1_000)
                runCatching { sleepTick() }
            }
        }
    }

    // ---------- On-screen clock ----------
    var clockMode by mutableStateOf(prefs.clock)
        private set

    fun chooseClock(mode: String) {
        clockMode = mode
        prefs.clock = mode
    }

    // ---------- Downloads ----------
    init {
        com.matchday.tv.download.DownloadManager.init(app)
        com.matchday.tv.download.DownloadManager.wifiOnly = prefs.downloadWifiOnly
    }

    /** True when ShedTV opened without the internet and is showing downloads only. */
    var offline by mutableStateOf(false)
        private set
    val isOnline: Boolean get() = client != null

    var downloadWifiOnly by mutableStateOf(prefs.downloadWifiOnly)
        private set

    fun turnDownloadWifiOnly(on: Boolean) {
        downloadWifiOnly = on
        prefs.downloadWifiOnly = on
        com.matchday.tv.download.DownloadManager.wifiOnly = on
        com.matchday.tv.download.DownloadManager.kick()
    }

    var downloadFolderPref by mutableStateOf(prefs.downloadFolder)
        private set

    /** Where new downloads go: a folder the user picked, a chosen storage volume, or this device. */
    fun downloadFolder(): String? {
        val vols = com.matchday.tv.download.DownloadManager.volumes()
        val p = downloadFolderPref
        if (p != null && p.startsWith("content://")) {
            val granted = getApplication<Application>().contentResolver.persistedUriPermissions.any { it.uri.toString() == p && it.isWritePermission }
            if (granted) return p
        }
        return vols.firstOrNull { it.dir.path == p }?.dir?.path ?: vols.firstOrNull()?.dir?.path
    }

    fun setDownloadFolder(value: String) {
        downloadFolderPref = value
        prefs.downloadFolder = value
    }

    fun pickedDownloadFolder(uri: android.net.Uri) {
        runCatching {
            getApplication<Application>().contentResolver.takePersistableUriPermission(uri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            setDownloadFolder(uri.toString())
        }.onFailure { flash = "Couldn't use that folder." }
    }

    fun downloadLocationLabel(): String {
        val f = downloadFolder() ?: return "No storage available"
        if (f.startsWith("content://")) return "Folder: " + com.matchday.tv.download.DownloadManager.folderName(f)
        val v = com.matchday.tv.download.DownloadManager.volumes().firstOrNull { it.dir.path == f }
        return (v?.label ?: "This device") + (v?.let { " · %.1f GB free".format(it.freeBytes / 1073741824.0) } ?: "")
    }

    private fun queueDownload(p: com.matchday.tv.data.Playable, subId: String?, season: Int, episode: Int, fileName: String): Boolean {
        val folder = downloadFolder() ?: run { flash = "No storage available for downloads."; return false }
        if (com.matchday.tv.download.DownloadManager.find(p.id) != null) return false
        com.matchday.tv.download.DownloadManager.add(
            com.matchday.tv.download.DownloadItem(
                id = System.nanoTime().toString(36), kind = p.kind, historyId = p.id, parentId = p.parentId,
                title = p.title, subtitle = p.subtitle, image = p.image, season = season, episode = episode,
                url = p.url, userAgent = p.userAgent ?: UserAgents.current, subId = subId ?: activeSubscription?.id,
                fileName = fileName + "." + p.url.substringAfterLast('.', "mkv").take(5), location = "",
                totalBytes = 0, doneBytes = 0, status = "queued", message = "", position = 0, duration = 0, added = 0,
            ),
            folder,
        )
        return true
    }

    fun downloadMovie(item: com.matchday.tv.data.VodItem) {
        val p = library.moviePlayable(item, fromStart = true) ?: return
        val year = library.movieInfo?.takeIf { library.openMovie?.id == item.id }?.year?.take(4)?.takeIf { it.length == 4 }
        if (queueDownload(p, item.subId, 0, 0, item.name + (year?.let { " ($it)" } ?: "")))
            flash = "Downloading ${item.name}" + if (downloadWifiOnly) " (on Wi-Fi)" else ""
    }

    fun downloadEpisodes(show: com.matchday.tv.data.SeriesItem, episodes: List<com.matchday.tv.data.Episode>, indices: List<Int>) {
        var n = 0
        indices.forEach { i ->
            val ep = episodes.getOrNull(i) ?: return@forEach
            val p = library.episodePlayable(show, episodes, i, fromStart = true)?.copy(upNext = emptyList()) ?: return@forEach
            val name = "%s - S%02dE%02d".format(show.name, ep.season, ep.num) + (ep.title.takeIf { it.isNotBlank() && !it.contains(show.name, true) }?.let { " - $it" } ?: "")
            if (queueDownload(p, show.subId, ep.season, ep.num, name)) n++
        }
        flash = when {
            n == 0 -> "Already in Downloads."
            n == 1 -> "Added 1 episode to Downloads"
            else -> "Added $n episodes to Downloads"
        }
    }

    /** Play a finished download, with the following downloaded episodes as up next. */
    fun playDownload(d: com.matchday.tv.download.DownloadItem) {
        fun playable(x: com.matchday.tv.download.DownloadItem, start: Long) = com.matchday.tv.data.Playable(
            kind = x.kind, id = x.historyId, title = x.title, subtitle = x.subtitle, url = x.playUri, image = x.image,
            parentId = x.parentId, startAt = start, downloadId = x.id,
        )
        val online = if (isOnline) library.resumePoint(d.kind, d.historyId)?.position else null
        val start = online ?: d.position.takeIf { d.duration > 0 && d.position < d.duration - 120_000 } ?: 0
        val next = if (d.kind == "episode") com.matchday.tv.download.DownloadManager.items
            .filter { it.status == "done" && it.parentId == d.parentId && (it.season to it.episode).let { (s, e) -> s > d.season || (s == d.season && e > d.episode) } }
            .sortedWith(compareBy({ it.season }, { it.episode })).map { playable(it, 0) } else emptyList()
        playVod(playable(d, start).copy(upNext = next))
    }

    fun goOnline() {
        offline = false
        activeSubscription?.let { connect(it, attempts = 2) } ?: run { screen = Screen.Login }
    }

    private fun holdDownloadsFor(s: Screen) {
        val watching = s == Screen.Player || s == Screen.Multiview || s == Screen.Catchup || s == Screen.VodPlayer && library.playing?.downloadId == null ||
            (previewEnabled && (s == Screen.Live || s == Screen.Guide))
        val sub = activeSubscription?.id
        val hold = if (watching && sub != null && (limitFor(null) <= 1 || s == Screen.Multiview)) sub else null
        val dm = com.matchday.tv.download.DownloadManager
        if (hold != null && dm.holdSub != hold && dm.items.any { it.status == "downloading" && it.subId == hold }) {
            flash = if (s == Screen.Multiview) "Downloads paused during Multiview. They carry on afterwards."
            else "Downloads paused while you watch (1 connection). They carry on afterwards."
        }
        dm.hold(hold)
    }

    // ---------- Recording ----------
    init { com.matchday.tv.record.RecorderManager.init(app) }

    val schedule = com.matchday.tv.record.RecordingScheduler

    init {
        schedule.init(app)
        schedule.viewer = object : com.matchday.tv.record.RecordingScheduler.Viewer {
            private fun watchingSub(): String? = live.currentStreamId?.let { subOfUid(it) ?: activeSubscription?.id }

            override fun busySubs(): List<String> = if (screen == Screen.Multiview) multi.busySubs() else listOfNotNull(
                watchingSub() ?: when {
                    screen == Screen.Catchup -> catchup?.channel?.let { it.subId ?: activeSubscription?.id }
                    screen == Screen.VodPlayer && library.playing?.downloadId == null -> activeSubscription?.id
                    else -> null
                }
            )

            override fun sharesConnection(sources: List<com.matchday.tv.record.ScheduledSource>): Boolean {
                val uid = live.currentStreamId ?: return false
                val sub = watchingSub() ?: return false
                return schedule.limit(sub) <= 1 && sources.any { it.subId == sub && it.streamId == uid.substringAfter(':') }
            }

            override fun release() = live.stop()
            override fun giveUpOne(subId: String): Boolean = screen == Screen.Multiview && multi.giveUp(subId)
            override fun follow(recordingId: String) { if (screen == Screen.Player) playRecording(recordingId, tail = true) }
            override fun say(text: String) { flash = text }
        }
        // The alarm does this too; while ShedTV is open there's no need to rely on it.
        viewModelScope.launch {
            while (true) {
                kotlinx.coroutines.delay(15_000)
                runCatching { schedule.tick() }
            }
        }
    }

    private fun scheduleId(channel: Channel, entry: EpgEntry) =
        com.matchday.tv.record.Scheduled.idOf(channel.subId ?: activeSubscription?.id ?: "", channel.streamId, entry.start)

    fun scheduledFor(channel: Channel, entry: EpgEntry): com.matchday.tv.record.Scheduled? =
        if (schedule.items.isEmpty()) null else schedule.find(scheduleId(channel, entry))?.takeIf { it.status != "missed" }

    private fun scheduleSources(channel: Channel): List<com.matchday.tv.record.ScheduledSource> = sourcesFor(channel).mapNotNull { ch ->
        val sub = ch.subId ?: activeSubscription?.id ?: return@mapNotNull null
        val q = com.matchday.tv.data.ChannelNames.quality(ch.providerName)
        com.matchday.tv.record.ScheduledSource(sub, ch.streamId, ch.directUrl, subscriptionName(sub) + if (q.isNotEmpty()) " $q" else "")
    }

    /** Record a later programme, or cancel it if it's already on the list. */
    fun toggleScheduled(channel: Channel, entry: EpgEntry) {
        scheduledFor(channel, entry)?.let {
            schedule.remove(it)
            flash = "${entry.title} won't be recorded."
            return
        }
        val item = com.matchday.tv.record.Scheduled(
            scheduleId(channel, entry), entry.title, channelLabel(channel), channel.epgId?.trim()?.lowercase(), entry.start, entry.end,
            scheduleSources(channel), episode = com.matchday.tv.record.ScheduleRules.episodeOf(entry),
        )
        val clash = schedule.add(item)
        val hours = schedule.items.filter { it.status == "waiting" }.sumOf { it.until - it.from } / 3_600_000.0
        val room = (recordingVolume()?.freeBytes ?: 0) / com.matchday.tv.record.RecorderManager.BYTES_PER_HOUR.toDouble()
        flash = when {
            clash != null -> "Will record ${entry.title}, but it overlaps ${clash.title} and there aren't enough connections for both. One may be missed."
            hours > room -> "Will record ${entry.title}, but there's only room for about ${room.toInt()} hours of HD and ${Math.ceil(hours).toInt()} are planned."
            else -> "Will record ${entry.title} at ${com.matchday.tv.ui.formatTime(item.from)}, even if ShedTV is closed. Leave the device plugged in."
        }
    }

    private fun seriesEpg(channel: Channel): String? = channel.epgId?.trim()?.lowercase()?.takeIf { !guide[it].isNullOrEmpty() }

    /** Every episode needs the full guide for the channel, to find them. */
    fun canRecordSeries(channel: Channel): Boolean = seriesEpg(channel) != null

    fun seriesRule(channel: Channel, entry: EpgEntry): com.matchday.tv.record.SeriesRule? =
        schedule.rule(channel.epgId?.trim()?.lowercase(), entry.title)

    fun toggleSeries(channel: Channel, entry: EpgEntry) {
        seriesRule(channel, entry)?.let {
            schedule.removeRule(it.id)
            flash = "No more episodes of ${it.title} will be recorded."
            return
        }
        val epgId = seriesEpg(channel) ?: return
        val rule = com.matchday.tv.record.SeriesRule(
            "r" + System.currentTimeMillis().toString(36), entry.title, channelLabel(channel), epgId, scheduleSources(channel),
        )
        schedule.addRule(rule, guide)
        val n = schedule.items.count { it.ruleId == rule.id }
        flash = "Will record every episode of ${entry.title} on ${rule.channel}" +
            (if (entry.isOn(System.currentTimeMillis())) ", from the next one. " else ". ") +
            (if (n > 0) "$n found so far." else "None in the guide yet.") + " Open ShedTV every day or two so it can find new ones."
        loadGuide() // read the saved guide again, a week ahead for this show
    }

    var recordingEnabled by mutableStateOf(prefs.recording)
        private set
    var recordingDir by mutableStateOf(prefs.recordingDir)
        private set
    var playingRecordingId by mutableStateOf<String?>(null)
        private set
    var playingRecordingTail = false
        private set

    /** Short message shown at the bottom of any screen for a few seconds. */
    var flash by mutableStateOf<String?>(null)

    fun turnRecording(on: Boolean) {
        recordingEnabled = on
        prefs.recording = on
        schedule.arm()
    }

    fun chooseRecordingVolume(v: com.matchday.tv.record.RecorderManager.Volume) {
        recordingDir = v.dir.path
        prefs.recordingDir = v.dir.path
    }

    fun recordingVolume(): com.matchday.tv.record.RecorderManager.Volume? {
        val vols = com.matchday.tv.record.RecorderManager.volumes()
        return vols.firstOrNull { it.dir.path == recordingDir } ?: vols.firstOrNull()
    }

    fun recordingStorageLine(): String {
        val v = recordingVolume() ?: return "No storage available"
        val hours = v.freeBytes / com.matchday.tv.record.RecorderManager.BYTES_PER_HOUR
        return "${v.label}: %.1f GB free (about $hours h of HD)".format(v.freeBytes / 1073741824.0)
    }

    /** Max connections for a subscription (from its login); 1 when unknown, to be safe. */
    private val connectionLimits = HashMap<String, Int>()
    private fun limitFor(subId: String?): Int = connectionLimits[subId ?: activeSubscription?.id ?: ""] ?: 1

    private fun subOfUid(uid: String): String? = uid.substringBefore(':').ifEmpty { null }

    fun recordingFor(channel: Channel): com.matchday.tv.record.RecordingInfo? =
        com.matchday.tv.record.RecorderManager.recordings.firstOrNull { it.active && it.channel == channelLabel(channel) }

    /**
     * Start recording [channel] until [endAt]. Thinks about connections first: on a one-connection
     * subscription, recording what you're watching moves you onto the recording; recording a
     * different channel uses another subscription first if there is one.
     */
    fun startRecording(channel: Channel, title: String, endAt: Long) {
        val volume = recordingVolume() ?: run { flash = "No storage available for recordings."; return }
        if (volume.freeBytes < 500L * 1024 * 1024) { flash = "Not enough free space to record (${volume.label})."; return }
        var sources = sourcesFor(channel)
        val watching = live.currentStreamId
        var watchFromRecording = false
        if (watching != null && subOfUid(watching) == channel.subId && limitFor(channel.subId) <= 1) {
            if (sources.any { it.uid == watching }) {
                watchFromRecording = true
            } else {
                val elsewhere = sources.filter { it.subId != channel.subId }
                if (elsewhere.isNotEmpty()) sources = elsewhere + sources.filter { it.subId == channel.subId }
                else flash = "${subscriptionName(channel.subId)} allows 1 connection: changing channel may interrupt this recording."
            }
        }
        val recSources = sources.mapNotNull { ch ->
            val url = clientFor(ch.subId)?.streamUrl(ch, "ts") ?: return@mapNotNull null
            val q = com.matchday.tv.data.ChannelNames.quality(ch.providerName)
            com.matchday.tv.record.RecSource(url, agentFor(ch.subId), subscriptionName(ch.subId) + if (q.isNotEmpty()) " $q" else "", ch.subId)
        }
        if (watchFromRecording) live.stop()
        val id = com.matchday.tv.record.RecorderManager.start(title, channelLabel(channel), recSources, endAt, volume)
        if (watchFromRecording) {
            playRecording(id, tail = true)
            flash = "Recording. You're now watching from the recording, so it uses just one connection."
        } else if (flash == null) {
            flash = "Recording ${title} until ${java.text.SimpleDateFormat("HH:mm", java.util.Locale.UK).format(java.util.Date(endAt))}"
        }
    }

    fun playRecording(id: String, tail: Boolean) {
        playingRecordingId = id
        playingRecordingTail = tail
        live.stop()
        screen = Screen.RecordingPlayer
    }

    /** Warning when live TV would share a one-connection subscription with a recording. */
    fun recordingConflict(channel: Channel): String? {
        if (com.matchday.tv.record.RecorderManager.activeCount() == 0 || limitFor(channel.subId) > 1) return null
        val rec = com.matchday.tv.record.RecorderManager.recordings.firstOrNull { it.active } ?: return null
        if (rec.channel == channelLabel(channel)) return null
        return "Recording ${rec.title}: ${subscriptionName(channel.subId)} allows 1 connection, so the recording may switch to a backup or pause."
    }

    // ---------- Subtitles ----------
    private var subtitlesOn by mutableStateOf(prefs.subtitles)
    val subtitlesEnabled: Boolean get() = subtitlesOn
    private var subtitleLang = prefs.subtitleLanguage

    fun setSubtitlePref(on: Boolean, language: String?) {
        subtitlesOn = on
        prefs.subtitles = on
        if (on && !language.isNullOrBlank() && language != "und") {
            subtitleLang = language
            prefs.subtitleLanguage = language
        }
    }

    var audioLanguage by mutableStateOf(prefs.audioLanguage)
        private set

    /** Remember the audio language picked while watching; null goes back to each channel's own. */
    fun setAudioLanguagePref(language: String?) {
        audioLanguage = language
        prefs.audioLanguage = language
    }

    /** Apply the remembered subtitle and audio choices to a player before something new plays. */
    fun applySubtitlePrefs(player: androidx.media3.common.Player) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(androidx.media3.common.C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, !subtitlesOn)
            .setPreferredTextLanguage(subtitleLang ?: "en")
            .setSelectUndeterminedTextLanguage(true)
            .setPreferredAudioLanguage(audioLanguage)
            .build()
    }

    var useBackups by mutableStateOf(prefs.useBackups)
        private set

    fun turnBackups(on: Boolean) {
        useBackups = on
        prefs.useBackups = on
        if (on) loadBackups()
    }

    fun subscriptionName(subId: String?): String =
        subscriptions.firstOrNull { it.id == subId }?.name ?: activeSubscription?.name.orEmpty()

    fun clientFor(subId: String?): XtreamClient? = if (subId == null) client else backupClients[subId]

    fun agentFor(subId: String?): String =
        subscriptions.firstOrNull { it.id == (subId ?: activeSubscription?.id) }?.userAgent ?: UserAgents.current

    /** Quietly load every other subscription's channels, films and series. */
    fun loadBackups() {
        if (!useBackups) return
        val activeId = activeSubscription?.id
        val others = subscriptions.filter { it.id != activeId }
        backups.keys.filter { k -> others.none { it.id == k } }.forEach { backups.remove(it); backupClients.remove(it) }
        otherFavouriteChannels.keys.filter { k -> others.none { it.id == k } }.forEach { otherFavouriteChannels.remove(it) }
        if (others.isEmpty()) return
        backupJob?.cancel()
        backupJob = viewModelScope.launch {
            for (sub in others) {
                val c = XtreamClient(sub.credentials, sub.userAgent)
                backupClients[sub.id] = c
                backups[sub.id] = (backups[sub.id] ?: BackupSub()).copy(status = "Loading…")
                try {
                    runCatching { c.login() }.getOrNull()?.let { noteAccount(sub.id, it); warnExpiry(sub) }
                    val favs = prefs.favourites(sub.id)
                    otherFavourites[sub.id] = favs
                    // Copying and indexing big lists runs off the main thread, so the remote stays responsive.
                    val chans = withContext(Dispatchers.Default) { withChannelNames(c.liveStreams().map { it.copy(subId = sub.id) }, prefs.renames("Ch", sub.id)).also { warmNames(it) } }
                    // Read again: a favourite may have been added from Search while the list was loading.
                    val favsNow = otherFavourites[sub.id] ?: favs
                    otherFavouriteChannels[sub.id] = if (favsNow.isEmpty()) emptyList() else withContext(Dispatchers.Default) { chans.filter { it.streamId in favsNow } }
                    backups[sub.id] = BackupSub(channels = chans, status = "Backup ready · ${chans.size} channels")
                    val films = runCatching { withContext(Dispatchers.Default) { c.vodStreams().map { it.copy(subId = sub.id) } } }.getOrDefault(emptyList())
                    val shows = runCatching { withContext(Dispatchers.Default) { c.series().map { it.copy(subId = sub.id) } } }.getOrDefault(emptyList())
                    backups[sub.id] = backups[sub.id]!!.copy(movies = films, series = shows)
                } catch (e: Exception) {
                    backups[sub.id] = BackupSub(status = "Couldn't load (${e.message ?: "error"})")
                }
            }
        }
    }

    /** Every backup channel, without copying them all into a new list (that can be tens of thousands). */
    private fun backupChannelSequence(): Sequence<Channel> =
        if (!useBackups) emptySequence() else backups.values.toList().asSequence().flatMap { it.channels.asSequence() }

    /** Where Back from the player returns to. */
    private var returnScreen: Screen = Screen.Live

    var playlist by mutableStateOf<List<Channel>>(emptyList())
        private set
    var playingIndex by mutableIntStateOf(0)
        private set
    private var previousIndex: Int? = null
    /** The channel watched before switching to a different list, where [previousIndex] no longer applies. */
    private var previousChannel: Channel? = null

    /** Category ids the user has hidden for this subscription. */
    var hiddenCategories by mutableStateOf<Set<String>>(emptySet())
        private set

    /** Every channel not in a hidden category. Favourites always show. */
    val shownChannels: List<Channel> by derivedStateOf {
        val hidden = hiddenCategories
        val base = if (hidden.isEmpty()) allChannels
        else allChannels.filter { it.categoryId !in hidden || it.streamId in favourites }
        if (kidsMode) return@derivedStateOf allChannels.filter { it.categoryId != null && it.categoryId in kidsLive }
        // Locked categories stay out of every list, search and Home until the PIN is entered.
        if (!pinSet || unlocked || (lockedCategories.isEmpty() && !lockAdult)) base
        else base.filter { !isLocked(it.categoryId.orEmpty()) }
    }

    /** Show one entry per channel instead of every UHD/FHD/HD/SD version. */
    var mergeQualities by mutableStateOf(prefs.mergeQualities)
        private set

    fun setMergeQualitiesEnabled(on: Boolean) {
        mergeQualities = on
        prefs.mergeQualities = on
    }

    /** Collapse quality versions into one entry: the best version, under the tidy name. */
    fun merge(list: List<Channel>): List<Channel> {
        if (!mergeQualities) return list
        val favs = favourites
        val groups = LinkedHashMap<String, MutableList<Channel>>()
        for (c in list) groups.getOrPut((c.subId ?: "") + "|" + c.nameKey.ifEmpty { c.streamId }) { ArrayList() }.add(c)
        return groups.values.map { g ->
            val best = g.maxBy { com.matchday.tv.data.SportMatcher.channelScore(it, favs) }
            // A name you gave any version names the merged entry.
            val own = g.firstOrNull { it.originalName != null }
            if (own != null) best.copy(name = own.name, originalName = best.providerName, num = g.minOf { it.num })
            else best.copy(name = best.cleanName, num = g.minOf { it.num })
        }
    }

    /** A channel's name as lists show it. */
    fun channelLabel(channel: Channel): String =
        if (mergeQualities && channel.originalName == null) channel.cleanName else channel.name

    // ---------- Your own channel and category names ----------

    private fun withChannelNames(list: List<Channel>, names: Map<String, String>): List<Channel> =
        if (names.isEmpty()) list
        else list.map { c -> names[c.streamId]?.let { n -> c.copy(name = n, originalName = c.name) } ?: c }

    /** Playlist groups are numbered in the order they appear, so key their names by the group's own name instead. */
    private fun categoryRenameKey(c: Category): String =
        if (activeSubscription?.playlist == true) "n:" + c.providerName else c.id

    /** Channels from any subscription (a backup's once it has loaded) and the provider's own categories can be renamed. */
    fun canRename(channel: Channel): Boolean = !kidsMode && (
        if (isOtherSub(channel)) channel.subId?.let { backups[it] }?.channels?.isNotEmpty() == true
        else channel.subId == null && providerChannels.any { it.streamId == channel.streamId })
    fun canRename(category: Category): Boolean = !kidsMode && providerCategories.any { it.id == category.id }

    /** The channels a rename applies to: with "merge quality versions" on, every version of it. */
    private fun renameTargets(channel: Channel): List<String> {
        val own = allChannels.firstOrNull { it.streamId == channel.streamId } ?: return emptyList()
        if (!mergeQualities) return listOf(own.streamId)
        val k = own.nameKey
        return allChannels.filter { it.nameKey == k }.map { it.streamId }.ifEmpty { listOf(own.streamId) }
    }

    /** The provider's name for a channel, as lists would show it without your rename. */
    fun originalChannelName(channel: Channel): String {
        if (isOtherSub(channel)) return if (mergeQualities) channel.cleanName else channel.providerName
        val own = allChannels.firstOrNull { it.streamId == channel.streamId } ?: channel
        return if (mergeQualities) own.cleanName else own.providerName
    }

    fun isRenamed(channel: Channel): Boolean =
        if (isOtherSub(channel)) channel.originalName != null else renameTargets(channel).any { it in channelRenames }

    /** Give a channel your own name; a blank name (or the provider's own) puts the provider's name back. */
    fun renameChannel(channel: Channel, name: String) {
        val other = channel.subId
        if (isOtherSub(channel) && other != null) { renameOtherChannel(channel, other, name); return }
        val sub = activeSubscription ?: return
        val targets = renameTargets(channel)
        if (targets.isEmpty()) return
        val n = name.trim().take(80)
        val reset = n.isEmpty() || n == originalChannelName(channel)
        val names = channelRenames - targets.toSet()
        val key = if (channel.streamId in targets) channel.streamId else targets.first()
        channelRenames = if (reset) names else names + (key to n)
        prefs.setRenames("Ch", sub.id, channelRenames)
        // The channel you're watching (or zapping through) shows the new name straight away.
        playlist = playlist.map { c ->
            if (c.subId != null || c.streamId !in targets) c
            else if (reset) c.copy(name = c.providerName, originalName = null)
            else c.copy(name = n, originalName = c.providerName)
        }
    }

    fun resetChannelName(channel: Channel) = renameChannel(channel, "")

    /**
     * Rename a channel from another subscription (from the combined Favourites, or Search): the name is saved
     * with that subscription, as if you'd renamed it there. Walking that subscription's channels runs off the main thread.
     */
    private fun renameOtherChannel(channel: Channel, subId: String, name: String) {
        val n = name.trim().take(80)
        val reset = n.isEmpty() || n == originalChannelName(channel)
        val merged = mergeQualities
        fun named(c: Channel) = if (reset) c.copy(name = c.providerName, originalName = null) else c.copy(name = n, originalName = c.providerName)
        viewModelScope.launch {
            val list = backups[subId]?.channels ?: return@launch
            val (targets, renamed) = withContext(Dispatchers.Default) {
                val k = channel.nameKey
                val t = (if (merged) list.filter { it.nameKey == k }.mapTo(HashSet()) { it.streamId } else HashSet()).apply { add(channel.streamId) }
                val names = prefs.renames("Ch", subId) - t
                prefs.setRenames("Ch", subId, if (reset) names else names + (channel.streamId to n))
                t to list.map { c -> if (c.streamId in t) named(c).also { warmNames(listOf(it)) } else c }
            }
            backups[subId]?.let { b -> if (b.channels === list) backups[subId] = b.copy(channels = renamed) }
            otherFavouriteChannels[subId]?.let { favs -> otherFavouriteChannels[subId] = favs.map { c -> if (c.streamId in targets) named(c) else c } }
            // The channel you're watching (or zapping through) shows the new name straight away.
            playlist = playlist.map { c -> if (c.subId == subId && c.streamId in targets) named(c) else c }
        }
    }

    fun isRenamed(category: Category): Boolean =
        providerCategories.firstOrNull { it.id == category.id }?.let { categoryRenameKey(it) in categoryRenames } == true

    fun originalCategoryName(category: Category): String =
        providerCategories.firstOrNull { it.id == category.id }?.name ?: category.providerName

    /** Give a category your own name; a blank name (or the provider's own) puts the provider's name back. */
    fun renameCategory(category: Category, name: String) {
        val sub = activeSubscription ?: return
        val c = providerCategories.firstOrNull { it.id == category.id } ?: return
        val key = categoryRenameKey(c)
        val n = name.trim().take(80)
        categoryRenames = if (n.isEmpty() || n == c.name) categoryRenames - key else categoryRenames + (key to n)
        prefs.setRenames("Cat", sub.id, categoryRenames)
    }

    fun resetCategoryName(category: Category) = renameCategory(category, "")

    val visibleChannels: List<Channel> by derivedStateOf { channelsInCategory(selectedCategoryId) }

    /** The channels a category shows, as the Live TV list would show them. */
    fun channelsInCategory(id: String): List<Channel> = when (id) {
        CATEGORY_FAVOURITES -> inFavouriteOrder(merge(allChannels.filter { it.streamId in favourites } + favouritesElsewhere()))
        else -> merge(
            when (id) {
                CATEGORY_ALL -> shownChannels
                CATEGORY_CATCHUP -> catchupChannels
                else -> allChannels.filter { it.categoryId == id }
            }
        )
    }

    // ---------- Favourites in your own order ----------

    /** Your order for Favourites, across every subscription. Favourites you haven't moved keep the provider's order, after the ones you have. */
    private var favouriteOrder by mutableStateOf(prefs.favouriteOrder)

    /** A favourite's place in [favouriteOrder]: its subscription and stream id. */
    private fun favouriteKey(c: Channel): String = (c.subId ?: activeSubscription?.id ?: "") + ":" + c.streamId

    /** Only ever sorts the favourites themselves, which are a short list. */
    private fun inFavouriteOrder(list: List<Channel>): List<Channel> {
        val order = favouriteOrder
        if (order.isEmpty() || list.size < 2) return list
        val pos = HashMap<String, Int>(order.size * 2).apply { order.forEachIndexed { i, k -> put(k, i) } }
        return list.withIndex().sortedBy { (i, c) -> pos[favouriteKey(c)] ?: (order.size + i) }.map { it.value }
    }

    /** Move a channel up (-1) or down (+1) in Favourites. The list wraps at the ends like the remote does. */
    fun moveFavourite(channel: Channel, delta: Int) {
        val list = channelsInCategory(CATEGORY_FAVOURITES)
        val from = list.indexOfFirst { it.uid == channel.uid }
        if (from < 0 || list.size < 2) return
        val to = (from + delta).mod(list.size)
        val keys = list.map { favouriteKey(it) }.toMutableList()
        keys.add(to, keys.removeAt(from))
        // Keep the places of favourites not showing right now (a subscription still loading, or switched off).
        val showing = keys.toHashSet()
        val rest = favouriteOrder.filter { it !in showing }
        favouriteOrder = keys + rest
        prefs.favouriteOrder = favouriteOrder
    }

    /**
     * Favourite channels from your other subscriptions, after this one's, in the order the subscriptions are listed.
     * Each plays from its own subscription. These lists are small: nothing here walks every channel.
     */
    private fun favouritesElsewhere(): List<Channel> {
        if (!useBackups || kidsMode) return emptyList()
        val activeId = activeSubscription?.id
        return subscriptions.filter { it.id != activeId }.flatMap { otherFavouriteChannels[it.id].orEmpty() }
    }

    /** The category the in-player channel list is showing (the one you're watching from). */
    var playingCategoryId by mutableStateOf(CATEGORY_ALL)
        private set

    /** Pick a channel from another category in the in-player list: zapping then follows that category. */
    fun playFromCategory(categoryId: String, channel: Channel) {
        val list = channelsInCategory(categoryId).ifEmpty { listOf(channel) }
        val idx = list.indexOfFirst { it.uid == channel.uid }.coerceAtLeast(0)
        previousChannel = currentChannel
        previousIndex = null
        playlist = list
        playingIndex = idx
        playingCategoryId = categoryId
        selectedCategoryId = categoryId
        lastFocusedChannelId = channel.uid
    }

    /** All provider categories, including hidden ones, for the manage page. */
    val allCategories: List<Category> get() = orderedCategories

    fun setCategoriesHidden(ids: Collection<String>, hidden: Boolean) {
        hiddenCategories = if (hidden) hiddenCategories + ids else hiddenCategories - ids.toSet()
        activeSubscription?.let { prefs.setHiddenCategories(it.id, hiddenCategories) }
        if (selectedCategoryId in hiddenCategories) selectedCategoryId = CATEGORY_ALL
    }

    fun categoryChannelCount(id: String): Int = allChannels.count { it.categoryId == id }

    /** Categories shown in the side list, with the two built-in ones first. */
    /** Category ids in the user's order (per subscription); empty means the provider's order. */
    var categoryOrder by mutableStateOf<List<String>>(emptyList())
        private set

    private val orderedCategories: List<Category> by derivedStateOf {
        val order = categoryOrder
        if (order.isEmpty()) categories
        else {
            val pos = order.withIndex().associate { (i, id) -> id to i }
            // Known ones in your order; new categories from the provider go at the end in its order.
            categories.withIndex().sortedBy { (i, c) -> pos[c.id] ?: (order.size + i) }.map { it.value }
        }
    }

    fun moveCategory(id: String, delta: Int) {
        val ids = orderedCategories.map { it.id }.toMutableList()
        val from = ids.indexOf(id)
        if (from < 0) return
        val to = (from + delta).coerceIn(0, ids.lastIndex)
        if (to == from) return
        ids.removeAt(from)
        ids.add(to, id)
        categoryOrder = ids
        activeSubscription?.let { prefs.setCategoryOrder(it.id, ids) }
    }

    fun resetCategoryOrder() {
        categoryOrder = emptyList()
        activeSubscription?.let { prefs.setCategoryOrder(it.id, emptyList()) }
    }

    /** Every channel your provider keeps catch-up for (from categories you haven't hidden). */
    private val catchupChannels: List<Channel> by derivedStateOf { shownChannels.filter { it.hasArchive } }

    val categoryList: List<Category> by derivedStateOf {
        listOf(
            Category(CATEGORY_FAVOURITES, "Favourites"),
            Category(CATEGORY_ALL, "All channels"),
        ) + (if (catchupChannels.isNotEmpty()) listOf(Category(CATEGORY_CATCHUP, "⟲ Catch-up")) else emptyList()) + orderedCategories.filter { it.id !in hiddenCategories }
    }

    val currentChannel: Channel? get() = playlist.getOrNull(playingIndex)

    /** Every live channel from the provider. */
    val channels: List<Channel> get() = allChannels

    init {
        val cm = app.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        if (cm.activeNetwork == null && com.matchday.tv.download.DownloadManager.items.any { it.status == "done" }) {
            // No internet at all (on a plane): go straight to downloads.
            offline = true
            screen = Screen.Downloads
        } else {
            activeSubscription?.let { connect(it, attempts = 4) }
        }
        updater.check(silent = true) { if (autoUpdate) updater.prepare() }
        // TV boxes stay open for days: look for updates every 6 hours too.
        viewModelScope.launch {
            while (true) {
                kotlinx.coroutines.delay(6 * 60 * 60 * 1000L)
                updater.check(silent = true) { if (autoUpdate) updater.prepare() }
            }
        }
        // Keep fixtures, alerts and the guide fresh while the app is open.
        viewModelScope.launch {
            while (true) {
                kotlinx.coroutines.delay(60_000)
                if (client == null) continue
                if (guideLoadedAt > 0 && System.currentTimeMillis() - guideLoadedAt > 6 * 60 * 60 * 1000L) loadGuide(force = true)
                runCatching { watchlist.refresh(shownChannels, guide, favourites) }
            }
        }
    }

    private var guideLoadedAt = 0L

    var searchQuery by mutableStateOf("")
    /** Kept so Back from a result shows the same results straight away, on the item you picked. */
    var searchResultsCache = SearchResults()
    var searchFocusKey: String? = null
    /** Where Back from a film or series page goes (Search, Home...); null means the Films or Series list. */
    var detailsFrom: Screen? = null

    /** Open a film or series page, remembering where Back should return to. */
    fun openMovie(m: com.matchday.tv.data.VodItem, from: Screen) { library.showMovie(m); navigate(Screen.MovieDetails); detailsFrom = from }
    fun openSeries(s: com.matchday.tv.data.SeriesItem, from: Screen) { library.showSeries(s); navigate(Screen.SeriesDetails); detailsFrom = from }
    fun backFromDetails(fallback: Screen) { navigate(detailsFrom ?: fallback) }

    /** Record live channels to storage so they can be paused and rewound. */
    var liveRewind by mutableStateOf(prefs.liveRewind)
        private set

    /** The single live player, shared by the previews and full screen. */
    val live = com.matchday.tv.player.LivePlayback(app)

    /** The pair of players behind Multiview. */
    val multi = com.matchday.tv.player.MultiPlayback(app)

    var previewEnabled by mutableStateOf(prefs.preview)
        private set

    fun turnPreview(on: Boolean) {
        previewEnabled = on
        prefs.preview = on
        if (!on && screen != Screen.Player) live.stop()
    }

    /** Whether the preview window plays sound. Off unless the user turns it on. */
    var previewSound by mutableStateOf(prefs.previewSound)
        private set

    fun turnPreviewSound(on: Boolean) {
        previewSound = on
        prefs.previewSound = on
        if (screen != Screen.Player) live.setMuted(!on)
    }

    var stay50Hz by mutableStateOf(prefs.stay50Hz)
        private set

    fun setStay50HzEnabled(on: Boolean) {
        stay50Hz = on
        prefs.stay50Hz = on
    }

    /** Preview of a channel (muted unless [previewSound] is on); keeps going if it's already playing this channel or one of its versions. */
    var previewMode by mutableStateOf(prefs.previewMode)
        private set
    fun choosePreviewMode(m: String) { previewMode = m; prefs.previewMode = m }

    /** The channel showing in the preview window, if any. */
    fun previewChannel(): Channel? {
        val uid = live.currentStreamId ?: return null
        return allChannels.firstOrNull { it.uid == uid } ?: backups.values.toList().asSequence().flatMap { it.channels.asSequence() }.firstOrNull { it.uid == uid }
    }

    /** Full screen on whatever is in the preview (tap the preview, or the "Back to" button). */
    fun watchPreview() {
        val ch = previewChannel() ?: currentChannel ?: return
        lastFocusedChannelId = ch.uid
        play(ch, from = if (screen == Screen.Guide) Screen.Guide else Screen.Live)
    }

    /** Pinch out on a phone to fill the screen (crops the edges), pinch in to see the whole picture. */
    var fillScreen by mutableStateOf(false)

    fun isPreviewing(channel: Channel): Boolean {
        val current = live.currentStreamId ?: return false
        return sourcesFor(channel).any { it.uid == current }
    }

    fun preview(channel: Channel) {
        if (!previewEnabled) return
        val current = live.currentStreamId
        val sources = sourcesFor(channel)
        if (current != null && sources.any { it.uid == current }) return
        val best = sources.first()
        val url = streamUrl(best) ?: return
        // Record from the start when live rewind is on, so pressing OK keeps rewind with no reconnect.
        live.start(url, best.uid, rewind = liveRewind, muted = !previewSound, userAgent = agentFor(best.subId))
        useAudioSync(syncKeyFor(channel)) // so the preview's sound lines up as it does full screen
    }

    /** Live TV only runs where it can be seen: full screen, or a preview on Live TV / the guide. */
    fun onScreenShown(s: Screen) {
        val keep = s == Screen.Player || (previewEnabled && (s == Screen.Live || s == Screen.Guide))
        if (!keep) live.stop()
        if (s != Screen.Multiview) multi.release()
        holdDownloadsFor(s)
    }

    override fun onCleared() {
        schedule.viewer = null
        live.release()
        multi.release()
        super.onCleared()
    }

    /** Fades and slides between screens. */
    var animations by mutableStateOf(prefs.animations)
        private set

    fun setAnimationsEnabled(on: Boolean) {
        animations = on
        prefs.animations = on
    }

    fun setLiveRewindEnabled(on: Boolean) {
        liveRewind = on
        prefs.liveRewind = on
    }

    /** Find channels, programmes (now and coming up), movies and series. Every word must match. */
    suspend fun search(query: String): SearchResults = withContext(Dispatchers.Default) {
        val words = query.lowercase().split(' ').filter { it.isNotBlank() }
        if (words.joinToString("").length < 2) return@withContext SearchResults()
        fun hit(text: String): Boolean { val t = text.lowercase(); return words.all { t.contains(it) } }
        val favs = favourites
        val chans = merge(shownChannels)
        // Your own name or the provider's both find a renamed channel.
        val channelHits = chans.filter { hit(it.name) || it.originalName?.let(::hit) == true }
            .sortedByDescending { com.matchday.tv.data.SportMatcher.channelScore(it, favs) }.take(40)
        val bestByEpg = HashMap<String, Channel>()
        for (c in chans) {
            val id = c.epgId?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: continue
            val cur = bestByEpg[id]
            if (cur == null || com.matchday.tv.data.SportMatcher.channelScore(c, favs) > com.matchday.tv.data.SportMatcher.channelScore(cur, favs)) bestByEpg[id] = c
        }
        val now = System.currentTimeMillis()
        val progs = ArrayList<Pair<Channel, EpgEntry>>()
        for ((id, list) in guide) {
            val ch = bestByEpg[id] ?: continue
            for (p in list) if (p.end > now && hit(p.title)) progs += ch to p
        }
        val programmeHits = progs.sortedBy { it.second.start }
            .distinctBy { it.second.title.lowercase() + "|" + it.second.start / 60_000 }.take(40)
        // Other subscriptions: tagged results after the active one's.
        val extra = if (useBackups && !kidsMode) backups.values.toList() else emptyList()
        val otherChannels = merge(extra.flatMap { it.channels }).filter { hit(it.name) || it.originalName?.let(::hit) == true }
            .sortedByDescending { com.matchday.tv.data.SportMatcher.channelScore(it, favs) }.take(20)
        SearchResults(
            channels = channelHits + otherChannels,
            programmes = programmeHits,
            movies = library.shownMovies.filter { hit(it.name) }.take(40) + extra.flatMap { it.movies }.filter { hit(it.name) }.take(20),
            series = library.shownSeries.filter { hit(it.name) }.take(40) + extra.flatMap { it.series }.filter { hit(it.name) }.take(20),
        )
    }

    /** This channel plus other streams carrying the same thing (same guide id), best first. */
    fun sourcesFor(channel: Channel): List<Channel> {
        val original = (if (channel.subId == null) allChannels.firstOrNull { it.streamId == channel.streamId } else null) ?: channel
        val versions = if (mergeQualities) {
            val k = original.nameKey
            allChannels.filter { it.nameKey == k }
        } else emptyList()
        val id = original.epgId?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val sameGuide = if (id == null) emptyList() else allChannels.filter { it.epgId?.trim()?.lowercase() == id && !it.providerName.contains("+1") }
        val own = (if (original.subId == null) versions + sameGuide else emptyList())
            .filter { it.uid != original.uid }
            .distinctBy { it.uid }
            .sortedByDescending { com.matchday.tv.data.SportMatcher.channelScore(it, favourites) }
        // Then the same channel on your other subscriptions (and the active one, for a channel found on a backup).
        val key = original.nameKey
        val pool = backupChannelSequence() + (if (original.subId != null) allChannels.asSequence() else emptySequence())
        val elsewhere = pool
            .filter { it.uid != original.uid && it.subId != original.subId || (original.subId != null && it.subId == null) }
            .filter { c ->
                c.uid != original.uid && !c.providerName.contains("+1") &&
                    (c.nameKey == key ||
                        (id != null && c.epgId?.trim()?.lowercase() == id))
            }
            .distinctBy { it.uid }
            .sortedWith(compareBy<Channel>({ if (it.subId == null) 0 else 1 }, { -com.matchday.tv.data.SportMatcher.channelScore(it, favourites) }))
            .toList()
        return (listOf(original) + own.take(5) + elsewhere.take(4)).take(10)
    }

    /** Go straight to a channel from anywhere (kick-off alerts, reminders). */
    fun jumpToChannel(channel: Channel) {
        val from = when (screen) {
            Screen.Player, Screen.Multiview, Screen.VodPlayer -> returnScreen
            // Back shouldn't restart what was interrupted.
            Screen.Catchup -> catchup?.returnTo ?: homeBase()
            Screen.RecordingPlayer -> Screen.Recordings
            else -> screen
        }
        play(channel, from)
    }

    // ---------- Reminders set from the guide ----------
    val reminders = Reminders(app)

    private fun reminderKey(channel: Channel, entry: EpgEntry) =
        Reminder.keyOf(channel.subId ?: activeSubscription?.id ?: "", channel.streamId, entry.start)

    fun hasReminder(channel: Channel, entry: EpgEntry) = reminders.items.isNotEmpty() && reminders.has(reminderKey(channel, entry))

    fun toggleReminder(channel: Channel, entry: EpgEntry) {
        val key = reminderKey(channel, entry)
        if (reminders.has(key)) {
            reminders.remove(key)
            flash = "Reminder for ${entry.title} removed."
            return
        }
        if (!entry.isUpcoming()) { flash = "${entry.title} has already started."; return }
        val sub = channel.subId ?: activeSubscription?.id ?: return
        reminders.add(Reminder(sub, channel.streamId, channel.nameKey, entry.title, entry.start, entry.end))
        flash = "Reminder set. If ShedTV is open at ${com.matchday.tv.ui.formatTime(entry.start)}, it will change to ${channelLabel(channel)}."
    }

    /** The reminder's channel, if its subscription has loaded. */
    private fun reminderChannel(r: Reminder): Channel? {
        val list = if (r.subId == activeSubscription?.id) allChannels else backups[r.subId]?.channels.orEmpty()
        return list.firstOrNull { it.streamId == r.streamId && it.nameKey == r.nameKey }
            ?: list.firstOrNull { it.nameKey == r.nameKey }
            ?: list.firstOrNull { it.streamId == r.streamId }
    }

    /** Screens a reminder shouldn't interrupt: signing in, filling in a form, a PIN pad, or Kids mode's "time's up". */
    private fun reminderMustWait(): Boolean = client == null || appHidden || pinRequest != null || multiviewWarning || kidsStop != null ||
        screen in setOf(Screen.Login, Screen.Loading, Screen.EditSubscription, Screen.ReceiveSetup, Screen.SendSetup, Screen.KidsSetup)

    private fun isWatching(channel: Channel): Boolean =
        screen == Screen.Player && currentChannel?.let { cur -> sourcesFor(channel).any { it.uid == cur.uid } } == true

    private fun reminderTick() {
        val now = System.currentTimeMillis()
        val open = reminders.popup
        if (open != null) {
            when {
                reminderMustWait() -> reminders.popup = null // comes back afterwards if the programme is still on
                open.autoSwitch && asleep -> reminders.popup = open.copy(autoSwitch = false)
                open.autoSwitch && now >= open.reminder.start -> watchReminder()
                !open.autoSwitch && now >= maxOf(open.shownAt, open.reminder.start) + Reminders.LEAD_MS -> dismissReminder()
            }
            return
        }
        if (reminders.items.isEmpty() || reminderMustWait()) return
        for (r in reminders.due(now)) {
            val ch = reminderChannel(r) ?: continue
            // Kids mode: only channels it allows.
            if (kidsMode && (ch.subId != null || ch.categoryId !in kidsLive)) continue
            if (isWatching(ch)) {
                reminders.remove(r.key)
                flash = "${r.title} is starting on this channel."
                continue
            }
            val locked = ch.subId == null && isLocked(ch.categoryId.orEmpty())
            // Late (ShedTV was closed, or another reminder came first), locked, everyone's asleep, or it could
            // spoil a recording: ask rather than switch.
            val auto = now < r.start && !locked && !asleep && recordingConflict(ch) == null
            reminders.popup = ReminderPopup(r, ch, auto, locked, now)
            return
        }
    }

    /** OK on the pop-up, or its countdown reaching zero. */
    fun watchReminder() {
        val p = reminders.popup ?: return
        dismissReminder()
        if (p.locked) askPin("Enter your PIN to watch this channel") { jumpToChannel(p.channel) }
        else jumpToChannel(p.channel)
    }

    /** Back on the pop-up: stay on what you're watching. */
    fun dismissReminder() {
        val p = reminders.popup ?: return
        reminders.popup = null
        reminders.remove(p.reminder.key)
    }

    /** The key the pop-up has taken, until it's let go: the screen underneath mustn't see half a press. */
    private var reminderHeldKey: Int? = null

    /** The pop-up gets OK and Back first, whatever screen is underneath. True when it used the key. */
    fun onReminderKey(event: android.view.KeyEvent): Boolean {
        val code = event.keyCode
        val down = event.action == android.view.KeyEvent.ACTION_DOWN
        if (code == reminderHeldKey && !(down && event.repeatCount == 0)) {
            if (!down) reminderHeldKey = null
            return true
        }
        val p = reminders.popup ?: return false
        // A press just as it appears was meant for the screen underneath.
        if (!down || event.repeatCount > 0 || System.currentTimeMillis() - p.shownAt < 800) return false
        when (code) {
            android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER -> watchReminder()
            android.view.KeyEvent.KEYCODE_BACK -> dismissReminder()
            else -> return false
        }
        reminderHeldKey = code
        return true
    }

    init {
        viewModelScope.launch {
            while (true) {
                kotlinx.coroutines.delay(1_000)
                runCatching { reminderTick() }
            }
        }
    }

    /** Save a new or edited subscription from the form, then connect to it. */
    /** What was typed in the form last time it failed, so it comes back filled in. */
    var failedSubscription by mutableStateOf<Subscription?>(null)

    fun saveSubscription(name: String, credentials: Credentials) {
        val editing = editingSubscription
        val sub = (editing ?: Subscription(id = Prefs.newId(), name = "", server = "", username = "", password = "")).copy(
            name = name.ifBlank { editing?.name ?: "Subscription ${subscriptions.size + 1}" },
            server = if (credentials.playlist) XtreamClient.normaliseUrl(credentials.server) else XtreamClient.normaliseServer(credentials.server),
            username = credentials.username,
            password = credentials.password,
            playlist = credentials.playlist,
            epgUrl = credentials.epgUrl.trim().let { if (it.isBlank()) "" else XtreamClient.normaliseUrl(it) },
        )
        connect(sub, saveOnSuccess = true)
    }

    fun startAddSubscription() {
        editingSubscription = null
        failedSubscription = null
        error = null
        screen = Screen.EditSubscription
    }

    fun startEditSubscription(sub: Subscription) {
        editingSubscription = sub
        error = null
        screen = Screen.EditSubscription
    }

    fun cancelEdit() {
        error = null
        failedSubscription = null
        editingSubscription = null
        screen = if (client != null) Screen.Settings else Screen.Login
    }

    /** [stayOn]: the screen to come back to once it's connected (Live TV, the guide); otherwise the start screen. */
    fun switchSubscription(sub: Subscription, stayOn: Screen? = null) {
        if (sub.id == activeSubscription?.id && client != null) return
        afterConnect = stayOn
        connect(sub, saveOnSuccess = false)
    }
    private var afterConnect: Screen? = null

    fun removeSubscription(sub: Subscription) {
        subscriptions = subscriptions.filterNot { it.id == sub.id }
        prefs.subscriptions = subscriptions
        backups.remove(sub.id)
        backupClients.remove(sub.id)
        if (sub.id == activeSubscription?.id) {
            clearSession()
            activeSubscription = null
            prefs.activeId = null
            val next = subscriptions.firstOrNull()
            if (next != null) connect(next) else screen = Screen.Login
        }
    }

    /** Change the user agent or stream format of the active subscription. */
    fun updateActive(userAgent: String? = null, streamFormat: String? = null) {
        val sub = activeSubscription ?: return
        val updated = sub.copy(
            userAgent = userAgent?.trim()?.ifBlank { null } ?: sub.userAgent,
            streamFormat = streamFormat ?: sub.streamFormat,
        )
        persist(updated)
        activeSubscription = updated
        UserAgents.current = updated.userAgent
    }

    private fun persist(sub: Subscription) {
        subscriptions = if (subscriptions.any { it.id == sub.id }) subscriptions.map { if (it.id == sub.id) sub else it } else subscriptions + sub
        prefs.subscriptions = subscriptions
        if (sub.id != activeSubscription?.id) loadBackups()
    }

    private fun clearSession() {
        client = null
        providerChannels = emptyList()
        providerCategories = emptyList()
        epg.clear()
        guideJob?.cancel()
        guide = emptyMap()
        guideStatus = null
        library.reset()
        live.stop()
        guideLoadedAt = 0
        playlist = emptyList()
        lastFocusedChannelId = null
    }

    private fun connect(sub: Subscription, saveOnSuccess: Boolean = false, attempts: Int = 1) {
        error = null
        val previous = activeSubscription
        val hadSession = client != null
        screen = Screen.Loading
        viewModelScope.launch {
            try {
                UserAgents.current = sub.userAgent
                val c = XtreamClient(sub.credentials)
                loadingMessage = "Signing in to ${sub.name}…"
                var attempt = 1
                while (true) {
                    try {
                        val account = c.login()
                        noteAccount(sub.id, account)
                        break
                    } catch (e: Exception) {
                        // Right after the Fire Stick wakes, the network may not be up yet.
                        val network = e is java.net.UnknownHostException || e is java.net.ConnectException || e is java.net.SocketTimeoutException
                        if (!network || attempt >= attempts) throw e
                        attempt++
                        loadingMessage = "Waiting for the network…"
                        kotlinx.coroutines.delay(4_000)
                    }
                }
                clearSession()
                if (saveOnSuccess) { persist(sub); failedSubscription = null }
                activeSubscription = sub
                prefs.activeId = sub.id
                favourites = prefs.favourites(sub.id)
                lockedCategories = prefs.locked(sub.id)
                loadKids()
                hiddenCategories = prefs.hiddenCategories(sub.id)
                categoryOrder = prefs.categoryOrder(sub.id)
                channelRenames = prefs.renames("Ch", sub.id)
                categoryRenames = prefs.renames("Cat", sub.id)
                editingSubscription = null
                loadingMessage = "Loading channels…"
                val cats = c.liveCategories()
                val chans = c.liveStreams()
                if (chans.isEmpty()) throw IllegalStateException("No live channels found on this account.")
                client = c
                providerCategories = cats
                providerChannels = chans
                viewModelScope.launch(Dispatchers.Default) { warmNames(chans) }
                // Drop favourites that no longer exist on the provider.
                val ids = chans.mapTo(HashSet()) { it.streamId }
                favourites = favourites.filterTo(HashSet()) { it in ids }
                selectedCategoryId = CATEGORY_ALL
                screen = afterConnect ?: homeBase()
                afterConnect = null
                warnExpiry(sub)
                loadGuide()
                loadBackups()
            } catch (e: Exception) {
                // "https://" typed for a server that only speaks plain http: try http:// once, quietly.
                val tlsMismatch = e is javax.net.ssl.SSLException || (e.message ?: "").contains("TLS", true)
                if (tlsMismatch && sub.server.startsWith("https://")) {
                    connect(sub.copy(server = "http://" + sub.server.removePrefix("https://")), saveOnSuccess, attempts)
                    return@launch
                }
                val badCert = generateSequence(e as Throwable) { it.cause }.any { it is java.security.cert.CertificateException || it is java.security.cert.CertPathValidatorException } ||
                    (e.message ?: "").contains("Trust anchor", true)
                error = "${sub.name}: " + when {
                    badCert -> "the server's security certificate isn't valid, so the address is probably wrong. Check it with your provider. Most addresses start with http:// and end with a port number like :8080."
                    e is java.net.UnknownHostException -> "couldn't find that server address. Check it for typos."
                    tlsMismatch ->"the server's secure connection didn't work. Check the address, including http:// or https:// and the port number."
                    else -> e.message ?: "couldn't connect to the provider."
                }
                // Keep what was typed, so the form isn't empty after a mistake.
                if (saveOnSuccess) failedSubscription = sub
                UserAgents.current = previous?.userAgent ?: UserAgents.DEFAULT
                val noNetwork = e is java.net.UnknownHostException || e is java.net.ConnectException || e is java.net.SocketTimeoutException
                if (noNetwork && !hadSession && com.matchday.tv.download.DownloadManager.items.any { it.status == "done" }) {
                    offline = true
                    screen = Screen.Downloads
                    return@launch
                }
                screen = when {
                    saveOnSuccess -> Screen.EditSubscription
                    hadSession || subscriptions.size > 1 -> Screen.Settings
                    else -> {
                        editingSubscription = sub
                        Screen.EditSubscription
                    }
                }
            }
        }
    }

    /** [fromFocus]: just moving over a category; a locked one waits for OK and the PIN. */
    fun selectCategory(id: String, fromFocus: Boolean = false) {
        if (isLocked(id)) {
            if (!fromFocus) askPin("Enter your PIN to open this category") { selectedCategoryId = id }
            return
        }
        selectedCategoryId = id
    }

    fun channelCount(categoryId: String): Int = when (categoryId) {
        CATEGORY_ALL -> shownChannels.size
        CATEGORY_FAVOURITES -> favourites.size + favouritesElsewhere().size
        CATEGORY_CATCHUP -> catchupChannels.size
        else -> allChannels.count { it.categoryId == categoryId }
    }

    /** True for a channel from another subscription (search results, backups). */
    private fun isOtherSub(channel: Channel) = channel.subId != null && channel.subId != activeSubscription?.id

    /** Checked against the channel's own subscription: two providers can use the same stream number. */
    fun isFavourite(channel: Channel): Boolean {
        val sub = channel.subId
        return if (isOtherSub(channel) && sub != null) channel.streamId in (otherFavourites[sub] ?: prefs.favourites(sub))
        else channel.streamId in favourites
    }

    fun toggleFavourite(channel: Channel) {
        val sub = channel.subId
        if (isOtherSub(channel) && sub != null) {
            // A channel found on another subscription is saved with that subscription's favourites.
            val current = otherFavourites[sub] ?: prefs.favourites(sub)
            val updated = if (channel.streamId in current) current - channel.streamId else current + channel.streamId
            otherFavourites[sub] = updated
            prefs.setFavourites(sub, updated)
            // Keep the combined Favourites list in step. One lookup in that subscription's list, only when adding.
            val listed = otherFavouriteChannels[sub].orEmpty().filter { it.streamId != channel.streamId }
            otherFavouriteChannels[sub] = if (channel.streamId !in updated) listed
            else listed + (backups[sub]?.channels?.firstOrNull { it.streamId == channel.streamId } ?: channel)
            return
        }
        favourites = if (isFavourite(channel)) favourites - channel.streamId else favourites + channel.streamId
        activeSubscription?.let { prefs.setFavourites(it.id, favourites) }
    }

    /** Works out each channel's name key and tidy name in the background, before any list asks. */
    private fun warmNames(list: List<Channel>) {
        for (c in list) { c.nameKey; c.cleanName; c.nameScore }
    }

    fun toggleStreamFormat() {
        updateActive(streamFormat = if (streamFormat == "ts") "m3u8" else "ts")
    }

    fun loadEpg(channel: Channel, force: Boolean = false) {
        if (!force && programmesFor(channel).isNotEmpty()) return
        val id = channel.uid
        if (!force && (epg.containsKey(id) || id in epgLoading)) return
        val c = clientFor(channel.subId) ?: return
        epgLoading += id
        viewModelScope.launch {
            try {
                epg[id] = c.shortEpg(channel.streamId)
            } catch (_: Exception) {
                // No guide data for this channel; leave it empty.
            } finally {
                epgLoading -= id
            }
        }
    }

    fun navigate(to: Screen) {
        if (kidsMode && !unlocked && (to == Screen.Settings || to == Screen.Categories || to == Screen.EditSubscription || to == Screen.SendSetup || to == Screen.ReceiveSetup)) {
            askPin("Kids mode is on. Enter your PIN to open Settings") { screen = to }
            return
        }
        if (kidsMode && to in mainScreens) unlocked = false // leaving Settings locks it again
        if (to != Screen.MovieDetails && to != Screen.SeriesDetails && to != Screen.VodPlayer) detailsFrom = null
        screen = to
        if (to in mainScreens) prefs.lastScreen = mainScreens.getValue(to)
    }

    // ---------- Copying a setup between devices ----------
    private var receiveFrom: Screen = Screen.Login

    fun openReceive() { receiveFrom = screen; screen = Screen.ReceiveSetup }

    fun leaveReceive() { screen = if (subscriptions.isEmpty()) Screen.Login else receiveFrom.takeIf { it != Screen.ReceiveSetup } ?: Screen.Settings }

    // ---------- Home, watchlist and the menu ----------
    fun refreshWatchlist() {
        viewModelScope.launch { runCatching { watchlist.refresh(shownChannels, guide, favourites) } }
    }

    @Suppress("unused") private val _lockDoc = "Channels in locked categories stay out of lists, search and Home until unlocked."
    fun favouriteChannels(): List<Channel> = inFavouriteOrder(shownChannels.filter { it.streamId in favourites } + favouritesElsewhere()).take(30)

    /** Films and episodes you've started on the active subscription, newest first. */
    fun continueWatching(): List<com.matchday.tv.data.WatchEntry> {
        @Suppress("UNUSED_EXPRESSION") library.historyVersion
        // A series stays here after you finish an episode, once per series, and opens on the next episode.
        val list = library.history().filter { it.kind == "episode" || !it.finished }
            .distinctBy { if (it.kind == "episode") "s:" + (it.parentId ?: it.id) else "m:" + it.id }
        if (!kidsMode) return list.take(15)
        val okMovies = library.shownMovies.map { library.historyId(it.subId, it.id) }.toSet()
        val okSeries = library.shownSeries.map { library.historyId(it.subId, it.id) }.toSet()
        return list.filter { if (it.kind == "movie") it.id in okMovies else it.parentId in okSeries }.take(15)
    }

    fun resume(e: com.matchday.tv.data.WatchEntry) {
        if (e.kind == "movie") {
            val item = library.movies.firstOrNull { library.historyId(it.subId, it.id) == e.id }
                ?: backups.values.toList().firstNotNullOfOrNull { b -> b.movies.firstOrNull { library.historyId(it.subId, it.id) == e.id } }
            if (item != null) { returnScreen = screen; openMovie(item, screen) }
            else { library.loadMovies(); flash = "Loading films… try again in a moment." }
        } else {
            // A series found on another subscription (from Search) opens from that subscription.
            val show = library.series.firstOrNull { library.historyId(it.subId, it.id) == e.parentId }
                ?: backups.values.toList().firstNotNullOfOrNull { b -> b.series.firstOrNull { library.historyId(it.subId, it.id) == e.parentId } }
            if (show != null) { returnScreen = screen; openSeries(show, screen) }
            else { library.loadSeries(); flash = "Loading series… try again in a moment." }
        }
    }

    /** The menu sections that can be shown, hidden and reordered. */
    val mainScreens: Map<Screen, String> = linkedMapOf(
        Screen.Home to "home", Screen.Live to "live", Screen.Guide to "guide", Screen.Movies to "movies",
        Screen.Series to "series", Screen.Search to "search", Screen.Downloads to "downloads", Screen.Recordings to "recordings",
    )
    var menuHidden by mutableStateOf(prefs.menuHidden)
        private set
    var menuOrder by mutableStateOf(prefs.menuOrder)
        private set
    var startScreen by mutableStateOf(prefs.startScreen)
        private set

    fun setMenuShown(id: String, shown: Boolean) {
        val next = if (shown) menuHidden - id else menuHidden + id
        // Always keep at least one section.
        if (mainScreens.values.count { it !in next && it != "recordings" } == 0) { flash = "Keep at least one section in the menu."; return }
        menuHidden = next
        prefs.menuHidden = next
    }

    fun orderedMenu(): List<String> {
        val all = mainScreens.values.toList()
        return (menuOrder.filter { it in all } + all.filter { it !in menuOrder })
    }

    fun moveMenu(id: String, by: Int) {
        val list = orderedMenu().toMutableList()
        val i = list.indexOf(id)
        if (i < 0) return
        val j = (i + by).coerceIn(0, list.lastIndex)
        list.add(j, list.removeAt(i))
        menuOrder = list
        prefs.menuOrder = list
    }

    fun resetMenu() {
        menuOrder = emptyList(); prefs.menuOrder = emptyList()
        menuHidden = emptySet(); prefs.menuHidden = emptySet()
    }

    fun chooseStart(id: String) { startScreen = id; prefs.startScreen = id }

    private fun screenFor(id: String): Screen? = mainScreens.entries.firstOrNull { it.value == id }?.key

    /** Where ShedTV opens. */
    fun homeBase(): Screen = baseFor(if (startScreen == "last") prefs.lastScreen ?: "home" else startScreen)

    /**
     * Where Back ends up. With "Wherever I was last", the last screen is always the one you're on, so Back
     * goes Home first; otherwise it would close ShedTV from every menu page.
     */
    private fun backBase(): Screen = baseFor(if (startScreen == "last") "home" else startScreen)

    private fun baseFor(id: String): Screen {
        val s = screenFor(id)
        if (s != null && id !in menuHidden && s != Screen.Recordings) return s
        return orderedMenu().firstOrNull { it !in menuHidden && it != "recordings" }?.let { screenFor(it) } ?: Screen.Home
    }

    /** Set when Back is pressed on the start screen: the activity closes. */
    var exitRequested by mutableStateOf(false)

    fun goHome() {
        val base = backBase()
        if (screen == base) exitRequested = true else screen = base
    }

    /** Step through categories (Menu button in the guide). */
    fun cycleCategory(delta: Int = 1) {
        val list = categoryList.filter { it.id == selectedCategoryId || channelCount(it.id) > 0 }
        if (list.isEmpty()) return
        val idx = list.indexOfFirst { it.id == selectedCategoryId }.coerceAtLeast(0)
        selectedCategoryId = list[(idx + delta).mod(list.size)].id
    }

    /** If the current category is empty (e.g. no favourites yet), fall back to all channels. */
    fun ensureCategoryHasChannels() {
        if (allChannels.isNotEmpty() && visibleChannels.isEmpty()) selectedCategoryId = CATEGORY_ALL
    }

    /** Programmes for a channel: the full guide if we have it, else the short EPG. */
    fun programmesFor(channel: Channel): List<EpgEntry> {
        val full = channel.epgId?.trim()?.lowercase()?.let { guide[it] }
        val base = if (!full.isNullOrEmpty()) full else epg[channel.uid].orEmpty()
        val past = archiveEpg[channel.uid]
        if (past.isNullOrEmpty()) return base
        // Older programmes (from the catch-up listing) before the guide's own data.
        val firstStart = base.firstOrNull()?.start ?: Long.MAX_VALUE
        return past.filter { it.end <= firstStart } + base
    }

    // ---------- Catch-up ----------
    private val archiveEpg = androidx.compose.runtime.mutableStateMapOf<String, List<EpgEntry>>()
    private val archiveLoading = HashSet<String>()
    private val serverClocks = HashMap<String, Pair<Long?, String?>>()

    private fun noteAccount(subId: String, account: com.matchday.tv.data.AccountInfo) {
        account.maxConnections?.toIntOrNull()?.let { connectionLimits[subId] = it; prefs.setMaxConnections(subId, it) }
        serverClocks[subId] = account.serverOffsetMs to account.timezone
        val ends = account.expiry?.trim()?.toLongOrNull()?.takeIf { it > 0 }
        if (ends != null) expiries[subId] = ends * 1000 else expiries.remove(subId)
    }

    // ---------- When subscriptions run out ----------
    /** End date per subscription, for providers that give one. Filled in at each sign-in. */
    private val expiries = mutableStateMapOf<String, Long>()

    /** "Runs out 12 Mar 2027", and whether that's within a week. Null when the provider doesn't say. */
    fun expiryLine(subId: String): Pair<String, Boolean>? {
        val at = expiries[subId] ?: return null
        val left = at - System.currentTimeMillis()
        val soon = left < 7 * DAY_MS
        val date = java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.UK).format(java.util.Date(at))
        return when {
            left <= 0 -> "Ran out $date"
            !soon -> "Runs out $date"
            else -> "Runs out ${daysLeft(at)} ($date)"
        } to soon
    }

    /** Counted in calendar days, so "tomorrow" means tomorrow. */
    private fun daysLeft(at: Long): String {
        fun midnight(t: Long) = java.util.Calendar.getInstance().apply {
            timeInMillis = t
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        return when (val d = Math.round((midnight(at) - midnight(System.currentTimeMillis())) / DAY_MS.toDouble())) {
            0L -> "today"
            1L -> "tomorrow"
            else -> "in $d days"
        }
    }

    /** In the last week, say so once a day (not in Kids mode, and never over another message). */
    private fun warnExpiry(sub: Subscription) {
        val at = expiries[sub.id] ?: return
        val left = at - System.currentTimeMillis()
        if (left <= 0 || left >= 7 * DAY_MS || kidsMode || flash != null) return
        if (prefs.expiryWarned(sub.id) == today()) return
        prefs.setExpiryWarned(sub.id, today())
        flash = "${sub.name} runs out ${daysLeft(at)}. Renew with your provider to keep watching."
    }

    /** Load past programmes for a catch-up channel (once). */
    fun loadArchiveEpg(channel: Channel) {
        if (!channel.hasArchive) return
        val id = channel.uid
        if (archiveEpg.containsKey(id) || id in archiveLoading) return
        val c = clientFor(channel.subId) ?: return
        archiveLoading += id
        viewModelScope.launch {
            try {
                archiveEpg[id] = c.archiveEpg(channel.streamId)
            } catch (_: Exception) {
                archiveEpg[id] = emptyList()
            } finally {
                archiveLoading -= id
            }
        }
    }

    /** How far back catch-up goes on this channel (0 if it has none). */
    fun archiveMs(channel: Channel): Long = if (!channel.hasArchive) 0 else (channel.archiveDays.takeIf { it > 0 } ?: 1).coerceAtMost(14) * 24 * 60 * 60 * 1000L

    /** Can this programme be watched from its start? */
    fun canCatchUp(channel: Channel, entry: EpgEntry?, now: Long = System.currentTimeMillis()): Boolean =
        entry != null && channel.hasArchive && entry.start < now - 60_000 && entry.start > now - archiveMs(channel)

    /** The provider's time zone for building catch-up addresses. */
    private fun serverZone(subId: String?): java.util.TimeZone {
        val (offset, name) = serverClocks[subId ?: activeSubscription?.id ?: ""] ?: (null to null)
        val named = name?.let { java.util.TimeZone.getTimeZone(it) }?.takeIf { it.id != "GMT" || name == "GMT" }
        return when {
            named != null && (offset == null || named.getOffset(System.currentTimeMillis()).toLong() == offset) -> named
            offset != null -> java.util.SimpleTimeZone(offset.toInt(), "server")
            named != null -> named
            else -> java.util.TimeZone.getDefault()
        }
    }

    /** Catch-up address for [channel] from [startWall] (UTC ms) for [durationMin] minutes, in one of two URL styles. */
    fun catchupUrl(channel: Channel, startWall: Long, durationMin: Int, style: Int): String? {
        val c = clientFor(channel.subId) ?: return null
        val f = java.text.SimpleDateFormat("yyyy-MM-dd:HH-mm", java.util.Locale.US).apply { timeZone = serverZone(channel.subId) }
        return c.catchupUrl(channel.streamId, f.format(java.util.Date(startWall)), durationMin.coerceIn(5, 600), style)
    }

    /** Versions of [channel] (and backup subscriptions) that keep catch-up, best first. */
    fun catchupSources(channel: Channel): List<Channel> = sourcesFor(channel).filter { it.hasArchive }

    data class CatchupRequest(val channel: Channel, val title: String, val progStart: Long, val progEnd: Long, val from: Long, val returnTo: Screen)
    var catchup by mutableStateOf<CatchupRequest?>(null)
        private set

    /** Watch [entry] on [channel] from the start (2 minutes early, as guide times are often a little off). */
    fun playCatchup(channel: Channel, entry: EpgEntry, from: Screen) {
        live.stop()
        catchup = CatchupRequest(channel, entry.title, entry.start, entry.end, entry.start - 2 * 60_000, from)
        screen = Screen.Catchup
    }

    /** "Watch from the start" while watching live: Back afterwards returns where live TV would. */
    fun catchupFromPlayer(channel: Channel, entry: EpgEntry) = playCatchup(channel, entry, returnScreen)

    /** From catch-up straight into the live channel. */
    fun joinLive(channel: Channel, from: Screen) {
        catchup = null
        play(channel, from)
    }

    fun loadGuide(force: Boolean = false) {
        val c = client ?: return
        if (guideJob?.isActive == true) return
        if (c.isPlaylist && c.xmltvUrl().isBlank()) {
            guideStatus = "This playlist has no TV guide. You can add a guide (XMLTV) address in Settings → Subscriptions → edit."
            return
        }
        guideLoadedAt = System.currentTimeMillis()
        val ids = allChannels.mapNotNullTo(HashSet()) { it.epgId?.trim()?.lowercase()?.takeIf { id -> id.isNotEmpty() } }
        guideJob = viewModelScope.launch {
            try {
                val data = epgRepository.load(c, activeSubscription?.id ?: "none", ids, force, schedule.wantsFromGuide()) { msg ->
                    withContext(Dispatchers.Main) { guideStatus = msg }
                }
                guide = data
                schedule.guideLoaded(data)
                refreshWatchlist()
                guideStatus = if (data.isEmpty()) "Your provider's guide had no listings for these channels." else null
            } catch (e: Exception) {
                guideStatus = "Couldn't load the TV guide (${e.message ?: "unknown error"})."
            }
        }
    }

    fun playVod(p: com.matchday.tv.data.Playable) {
        // Play the downloaded copy when there is one.
        val d = if (p.downloadId == null) com.matchday.tv.download.DownloadManager.find(p.id)?.takeIf { it.status == "done" } else null
        library.playing = if (d != null) p.copy(url = d.playUri, downloadId = d.id) else p
        returnScreen = screen
        screen = Screen.VodPlayer
    }

    fun play(channel: Channel, from: Screen = Screen.Live) {
        returnScreen = from
        // Switched while watching (a reminder or alert): "Last channel" goes back to what was on.
        previousChannel = if (screen == Screen.Player) currentChannel else null
        // From the Sport Hub the channel may not be in the current category: zap through everything.
        val list = visibleChannels.takeIf { l -> l.any { it.uid == channel.uid } }
            ?: shownChannels.takeIf { l -> l.any { it.uid == channel.uid } }
            ?: allChannels.takeIf { l -> l.any { it.uid == channel.uid } }
            ?: listOf(channel) // a channel from another subscription
        playlist = list
        playingIndex = list.indexOfFirst { it.uid == channel.uid }.coerceAtLeast(0)
        playingCategoryId = if (list === visibleChannels) selectedCategoryId else CATEGORY_ALL
        previousIndex = null
        lastFocusedChannelId = channel.uid
        screen = Screen.Player
    }

    /** Move up or down the channel list while watching. */
    fun zap(delta: Int) {
        if (playlist.isEmpty()) return
        previousIndex = playingIndex
        playingIndex = (playingIndex + delta).mod(playlist.size)
        lastFocusedChannelId = currentChannel?.uid
    }

    /** Play a channel from the in-player list. */
    fun playAt(index: Int) {
        if (index !in playlist.indices || index == playingIndex) return
        previousIndex = playingIndex
        playingIndex = index
        lastFocusedChannelId = currentChannel?.uid
    }

    /** Jump back to the channel watched before the last switch. */
    fun lastChannel() {
        val prev = previousIndex ?: run { previousChannel?.let { playRecent(it) }; return }
        previousIndex = playingIndex
        playingIndex = prev
        lastFocusedChannelId = currentChannel?.uid
    }

    // ---------- Recent channels ----------

    private var recentKeys = prefs.recentChannels

    /** Behind the PIN whenever the lock is on, whichever subscription it comes from. */
    private fun isLockable(channel: Channel): Boolean {
        val cat = channel.categoryId.orEmpty()
        val sub = channel.subId?.takeIf { it != activeSubscription?.id }
        return if (sub == null) categoryLockedSetting(cat)
        // Other subscriptions' category names aren't loaded, so go by the channel's own name for adult ones.
        else cat in prefs.locked(sub) || (lockAdult && isAdultName(channel.providerName))
    }

    /** Remember a channel as watched. With a PIN set, channels from locked categories are never remembered. */
    fun noteWatched(channel: Channel) {
        if (pinSet && isLockable(channel)) return
        val key = favouriteKey(channel)
        if (recentKeys.firstOrNull() == key) return
        recentKeys = (listOf(key) + (recentKeys - key)).take(RECENT_KEPT)
        prefs.recentChannels = recentKeys
    }

    /** The last channels you watched, latest first, without the one playing now. Looks them up off the main thread. */
    suspend fun recentChannels(): List<Channel> {
        val activeId = activeSubscription?.id ?: ""
        val playing = currentChannel?.let { favouriteKey(it) }
        val keys = recentKeys.filter { it != playing }
        if (keys.isEmpty()) return emptyList()
        val bySub = keys.groupBy({ it.substringBefore(':') }, { it.substringAfter(':') })
        val lists = bySub.keys.associateWith { id ->
            when {
                id == activeId -> allChannels
                useBackups && !kidsMode -> backups[id]?.channels.orEmpty()
                else -> emptyList()
            }
        }
        val found = withContext(Dispatchers.Default) {
            HashMap<String, Channel>().apply {
                bySub.forEach { (id, streams) ->
                    val wanted = streams.toHashSet()
                    lists[id].orEmpty().forEach { c -> if (c.streamId in wanted) put(id + ":" + c.streamId, c) }
                }
            }
        }
        return keys.mapNotNull { found[it] }
            .filter { c -> if (kidsMode) c.categoryId in kidsLive else !pinSet || unlocked || !isLockable(c) }
            .take(RECENT_SHOWN)
    }

    /** Switch to a recent channel. Up and down keep following the current list if the channel is in it, otherwise the channel's own. */
    fun playRecent(channel: Channel) {
        val here = playlist.indexOfFirst { it.uid == channel.uid }
        if (here >= 0) { playAt(here); return }
        val own = channel.categoryId?.takeIf { id -> !isOtherSub(channel) && categoryList.any { it.id == id } }
        val category = listOfNotNull(own, CATEGORY_FAVOURITES.takeIf { !kidsMode })
            .firstOrNull { id -> channelsInCategory(id).any { it.uid == channel.uid } }
        if (category != null) { playFromCategory(category, channel); return }
        // Not in any list on show (a hidden category, or another subscription's): play it by itself, as Search does.
        previousChannel = currentChannel
        previousIndex = null
        playlist = listOf(channel)
        playingIndex = 0
        playingCategoryId = CATEGORY_ALL
        lastFocusedChannelId = channel.uid
    }

    fun streamUrl(channel: Channel): String? {
        val fmt = subscriptions.firstOrNull { it.id == channel.subId }?.streamFormat ?: streamFormat
        return clientFor(channel.subId)?.streamUrl(channel, fmt)
    }

    /**
     * Hand a channel to another video player (VLC, MX Player...). Some streams that struggle here play fine
     * elsewhere. Android shows its own "Open with" list; nothing changes in ShedTV.
     */
    fun openExternal(channel: Channel) {
        val url = streamUrl(channel) ?: run { flash = "Couldn't get that channel's address."; return }
        val ctx = getApplication<Application>()
        val ua = subscriptions.firstOrNull { it.id == channel.subId }?.userAgent
        val view = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
            setDataAndType(android.net.Uri.parse(url), "video/*")
            putExtra("title", channelLabel(channel))
            if (!ua.isNullOrBlank()) {
                putExtra("headers", arrayOf("User-Agent", ua)) // MX Player
                putExtra("http-user-agent", ua) // VLC
            }
        }
        val chooser = android.content.Intent.createChooser(view, "Open ${channelLabel(channel)} with").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        if (ctx.packageManager.queryIntentActivities(view, 0).none { it.activityInfo.packageName != ctx.packageName }) {
            flash = "No other video player is installed. VLC (free in the app store) works well."
            return
        }
        live.stop() // free the connection: many subscriptions only allow one at a time
        runCatching { ctx.startActivity(chooser) }.onFailure { flash = "Couldn't open another player." }
    }

    fun closePlayer() {
        screen = returnScreen
    }

    // ---------- Multiview: two live channels at once ----------

    /** Off unless turned on in Settings, past a warning about connections and slow devices. */
    var multiview by mutableStateOf(prefs.multiview)
        private set
    /** Kids mode counts what's watched one channel at a time, so it stays out of there. */
    val multiviewAvailable: Boolean get() = multiview && !kidsMode
    var multiviewWarning by mutableStateOf(false)
        private set
    var multiCorner by mutableStateOf(prefs.multiCorner)
        private set

    fun turnMultiview(on: Boolean) {
        if (on) multiviewWarning = true else { multiview = false; prefs.multiview = false }
    }

    fun answerMultiviewWarning(accepted: Boolean) {
        multiviewWarning = false
        if (accepted) { multiview = true; prefs.multiview = true }
    }

    fun chooseMultiCorner(corner: Boolean) { multiCorner = corner; prefs.multiCorner = corner }

    /** This device's memory in GB, as Android reports it (a little under what's on the box). */
    fun deviceMemoryGb(): Double {
        val am = getApplication<Application>().getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        return android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.totalMem / 1073741824.0
    }

    /** How many connections a subscription's login says it allows; null when it doesn't say (playlists never do). */
    fun connectionsKnown(subId: String?): Int? = connectionLimits[subId ?: activeSubscription?.id ?: ""]?.takeIf { it > 0 }

    /** Open Multiview on [channel]. [from]: the list it was picked in; null when it's already on full screen. */
    fun openMultiview(channel: Channel, from: Screen? = null) {
        if (from != null) play(channel, from)
        screen = Screen.Multiview
    }

    /** Back to one channel, full screen. Both connections close first, so the player can have one. */
    fun leaveMultiview(channel: Channel) {
        multi.release()
        val i = playlist.indexOfFirst { it.uid == channel.uid }
        if (i >= 0) { playAt(i); screen = Screen.Player } else play(channel, returnScreen)
    }

    /** Streams for each of the two channels, and why there aren't enough connections for both ([short]), if there aren't. */
    data class MultiPlan(val first: List<Channel>, val second: List<Channel>, val short: String?)

    private fun subIdOf(c: Channel): String = c.subId ?: activeSubscription?.id ?: ""

    /** UHD last: two of those at once is too much for almost anything, and the pictures are small. */
    private fun lighterFirst(channel: Channel): List<Channel> =
        sourcesFor(channel).sortedBy { if (com.matchday.tv.data.ChannelNames.quality(it.providerName) == "UHD") 1 else 0 }

    /** Fallbacks stay on the same subscription, so switching to one never takes a connection that wasn't counted. */
    private fun startingWith(source: Channel, all: List<Channel>): List<Channel> =
        listOf(source) + all.filter { it.uid != source.uid && subIdOf(it) == subIdOf(source) }

    fun soloSources(channel: Channel): List<Channel> = lighterFirst(channel).let { startingWith(it.first(), it) }

    /**
     * Share two channels out over the connections there are: both on one subscription if it allows two,
     * otherwise one each on two subscriptions that carry them.
     */
    fun planMultiview(a: Channel, b: Channel): MultiPlan {
        val forA = lighterFirst(a)
        val forB = lighterFirst(b)
        // A recording has a connection too. Which subscription it's on can change, so allow for it on any.
        val recording = com.matchday.tv.record.RecorderManager.activeCount()
        fun room(sub: String) = limitFor(sub) - recording
        for (x in forA) for (y in forB) {
            val sx = subIdOf(x)
            val sy = subIdOf(y)
            if (if (sx == sy) room(sx) >= 2 else room(sx) >= 1 && room(sy) >= 1) return MultiPlan(startingWith(x, forA), startingWith(y, forB), null)
        }
        val x = forA.first()
        val y = forB.first()
        val names = listOf(x, y).distinctBy { subIdOf(it) }.joinToString(" ") { c ->
            val name = subscriptionName(c.subId)
            val known = connectionsKnown(c.subId)
            if (known == null) "ShedTV can't tell how many connections $name allows. Most allow one."
            else "$name allows ${com.matchday.tv.ui.connections(known)} at a time."
        }
        return MultiPlan(
            startingWith(x, forA), startingWith(y, forB),
            "Two channels need two connections. " + names + if (recording > 0) " A recording is using one as well." else "",
        )
    }

    fun multiStreams(sources: List<Channel>): List<com.matchday.tv.player.MultiStream> =
        sources.mapNotNull { c -> streamUrl(c)?.let { com.matchday.tv.player.MultiStream(it, agentFor(c.subId), subIdOf(c)) } }
}
