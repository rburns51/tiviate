package app.tiviate.ui.player

import kotlinx.coroutines.sync.withLock
import android.os.SystemClock
import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.paging.PagingData
import androidx.paging.cachedIn
import app.tiviate.AppGraph
import app.tiviate.data.Category
import app.tiviate.data.NowNext
import app.tiviate.data.PlaylistChannel
import app.tiviate.data.db.CategoryRow
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.PlaylistEntity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest

import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import app.tiviate.ui.t
import app.tiviate.ui.tf

/** Which overlay sits on top of the video. Only one at a time keeps focus handling simple. */
sealed interface Overlay {
    data object None : Overlay
    data object Banner : Overlay
    data class Panel(val categoriesFocused: Boolean) : Overlay
    /** Fullscreen options: info plus a row of picture/sound cards (Down, Menu or long OK). */
    data object Options : Overlay
    /** A choice list opened from an options card; closing it returns to the options. */
    data class Picker(val kind: PickerKind) : Overlay
}

enum class PickerKind { AUDIO, SUBTITLES, DISPLAY, ZOOM, QUALITY, SLEEP, AUDIO_SYNC, SOURCES, SPEED, RECORD_LENGTH }

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerViewModel(private val graph: AppGraph) : ViewModel() {

    private val controller = graph.player

    private val _showStats = MutableStateFlow(false)
    /** The Stats card's overlay (stream numbers, top left). */
    val showStats: StateFlow<Boolean> = _showStats
    fun toggleStats() { _showStats.value = !_showStats.value }

    /** The options card used last; the panel reopens with it focused. */
    var lastOptionTag: String = "option_playpause"
    /** The options row's scroll when it last closed: (first visible card, offset). */
    var optionsScroll: Pair<Int, Int>? = null
    private val repo = graph.channels

    private val _playlist = MutableStateFlow<PlaylistEntity?>(null)
    val playlist: StateFlow<PlaylistEntity?> = _playlist

    val playlists: StateFlow<List<PlaylistEntity>> = graph.playlists.playlists.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _category = MutableStateFlow<Category>(Category.All)
    val category: StateFlow<Category> = _category

    private val _overlay = MutableStateFlow<Overlay>(Overlay.None)
    val overlay: StateFlow<Overlay> = _overlay

    /** Channel shown in the banner while zapping; tuning follows after a short pause. */
    private val _pending = MutableStateFlow<ChannelEntity?>(null)
    val pending: StateFlow<ChannelEntity?> = _pending

    private val _numberText = MutableStateFlow("")
    val numberText: StateFlow<String> = _numberText

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast


    val current: StateFlow<ChannelEntity?> = controller.current

    /** How many links the channel has in the list (own + repeats): the Sources card shows only when there's a choice. */
    val sourceCount = MutableStateFlow(1)

    /** The repeats of the current channel (own row excluded), in list order: filled only when a stream fails
     *  (for the fallback) or the Sources list opens — a normal channel switch does no extra query. */
    private var siblingCache: List<PlaylistChannel> = emptyList()

    /** The line number on screen now: 1 = the channel's own link, 2+ = one of its repeats. */
    fun currentLine(): Int {
        val own = controller.current.value ?: return 1
        val from = controller.playingFrom.value ?: return 1
        if (from.playlist.id != own.playlistId || from.channel.id == own.id) return 1
        val i = siblingCache.indexOfFirst { it.channel.id == from.channel.id }
        return if (i >= 0) i + 2 else 2
    }

    /** The channel's sources: its own link first, then the repeats of the same channel in the same list.
     *  Called only when the Sources list opens; it fills the cache for the line labels. */
    suspend fun sources(channel: ChannelEntity): List<PlaylistChannel> {
        val playlist = graph.playlists.get(channel.playlistId) ?: return emptyList()
        val siblings = runCatching { repo.siblingSources(channel) }.getOrDefault(emptyList())
        siblingCache = siblings
        sourceCount.value = 1 + siblings.size
        return listOf(PlaylistChannel(channel, playlist)) + siblings
    }

    /** Plays the source the viewer picked by hand; it stays until the next tune. */
    fun playSource(source: PlaylistChannel) = controller.playSource(source)

    /** Now/next per guide reference; filled lazily for the rows that are on screen. */
    val nowNext = mutableStateMapOf<String, NowNext>()

    val favoriteKeys: StateFlow<Set<String>> = _playlist.filterNotNull()
        .flatMapLatest { repo.favoriteKeys(it.id) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    val customGroups: StateFlow<List<app.tiviate.data.db.CustomGroupEntity>> = _playlist.filterNotNull()
        .flatMapLatest { repo.customGroups(it.id) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val groups: StateFlow<List<CategoryRow>> = _playlist.filterNotNull()
        .flatMapLatest { repo.groups(it.id) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val channels: Flow<PagingData<ChannelEntity>> = combine(_playlist, _category) { p, c -> p to c }
        .flatMapLatest { (p, c) -> if (p == null) emptyFlow() else repo.page(p.id, c) }
        .cachedIn(viewModelScope)

    private var bannerJob: Job? = null
    private var tuneJob: Job? = null
    private var numberJob: Job? = null
    private var toastJob: Job? = null
    private val numberEntry = NumberEntry()
    private val zapLock = kotlinx.coroutines.sync.Mutex()
    private val surf = SurfOrder() // Sedate box-fixes (P4): Recent keeps its order while surfing
    /** Counts [cancelPending] calls. */
    private var cancelled = 0

    /**
     * Resumes the last watched channel (or the first one) unless something is already playing.
     * [autoplay] = false only loads the playlist and group (the phone screen waits for a tap).
     */
    /** [autoplay] null: as "Open last channel fullscreen on start" says (the phone's Live screen). */
    fun ensurePlaying(autoplay: Boolean? = true) {
        viewModelScope.launch {
            val settings = graph.settings.settings.first()
            val pid = settings.activePlaylistId ?: return@launch
            val playlist = graph.playlists.get(pid) ?: return@launch
            _playlist.value = playlist
            // The group last chosen anywhere (guide or channel list), so CH+/CH- zap through what the viewer
            // picked, also after switching playlist in the guide.
            _category.value = if (settings.favoritesOnly) Category.Favorites else repo.restoreGroup(pid, settings.lastGroup)
            savedGroup = settings.lastGroup
            if (controller.resumeAfterHidden()) return@launch
            if (!(autoplay ?: (settings.startFullscreen || settings.resumeOnPhone)) || (controller.current.value != null && controller.engine.state.value.channelKey != null)) return@launch
            // GitHub #70: a favourite from another playlist (Global favorites) is looked up in its own playlist.
            val channel = settings.lastChannelKey?.let { key -> settings.lastChannelPlaylistId?.let { repo.byKey(it, key) } ?: repo.byKey(pid, key) }
                ?: repo.first(pid, Category.All)
                ?: return@launch
            controller.tune(channel, if (channel.playlistId == pid) playlist.userAgent else graph.playlists.get(channel.playlistId)?.userAgent, app.tiviate.player.TuneOrigin.START)
            showBanner()
        }
    }

    /** [origin] (Sedate reddit-fixes, B2): the viewer's pick or zap by default; the list's autoplay preview is [app.tiviate.player.TuneOrigin.APP]. */
    fun tune(channel: ChannelEntity, origin: app.tiviate.player.TuneOrigin = app.tiviate.player.TuneOrigin.VIEWER) {
        tuneJob?.cancel()
        _pending.value = null
        // The picture of the channel being left stays up until the next one shows (TextureView).
        ChannelSwitch.mark()
        // Sedate live-speed: the event log times the change from the key (a zap's press, marked below, comes first).
        app.tiviate.player.ChannelTiming.keyPressed(keepIfWithinMs = ZAP_KEY_MS)
        // Favourites from all playlists: a channel of another playlist plays with that playlist's user agent.
        controller.tune(channel, (if (channel.playlistId == _playlist.value?.id) _playlist.value else playlists.value.firstOrNull { it.id == channel.playlistId })?.userAgent, origin)
    }

    /** Previous channel ("last channel"): swaps back and forth between the last two. */
    /** Up to three channels watched before [except] (the one playing and the previous one), newest first (Reddit). */
    suspend fun earlierChannels(except: Set<Long>, count: Int = 3): List<ChannelEntity> {
        val pid = _playlist.value?.id ?: return emptyList()
        return repo.list(pid, Category.Recent).filter { it.id !in except }.take(count)
    }

    fun playEarlier(channel: ChannelEntity) {
        tune(channel)
        showBanner()
    }

    fun previousChannel() {
        val previous = controller.previous.value
        if (previous != null || !app.tiviate.BuildConfig.SEDATE) {
            previous?.let { tune(it) } ?: showToast(t("No previous channel yet"))
            showBanner()
            return
        }
        // Sedate TV (round 6): no change yet this session: the newest channel in the history, as the bar's Last Channel.
        viewModelScope.launch {
            val last = earlierChannels(setOfNotNull(controller.current.value?.id), count = 1).firstOrNull()
            if (last != null) tune(last) else showToast(t("No previous channel yet"))
            showBanner()
        }
    }

    private var peeking = false

    /** With the info bar up, Left/Right show the next/previous channel's info without switching; OK switches. */
    fun peek(forward: Boolean) {
        val pid = _playlist.value?.id ?: return
        val from = _pending.value ?: controller.current.value ?: return
        val generation = cancelled
        viewModelScope.launch {
            val next = repo.neighbor(pid, _category.value, from, forward) ?: return@launch
            if (generation != cancelled) return@launch // Stop or leaving the player came first: no peek for OK to tune
            tuneJob?.cancel()
            peeking = true
            _pending.value = next
            showBanner()
        }
    }

    /** OK on a peeked channel tunes it; returns false when nothing was being peeked. */
    fun commitPeek(): Boolean {
        val p = _pending.value
        if (!peeking || p == null) return false
        peeking = false
        tune(p)
        return true
    }

    /** Zaps within the current category. Rapid presses only move the banner; the stream follows 250 ms after the last press. */
    fun zap(forward: Boolean) {
        val pid = _playlist.value?.id ?: return
        val generation = cancelled
        viewModelScope.launch {
            // One press at a time: each starts from where the previous one landed (CH+ x3 = three channels on).
            val next = zapLock.withLock {
                val from = _pending.value ?: controller.current.value ?: return@launch
                val category = _category.value
                val order = surf.ids(category, from.id) { repo.order(pid, category) }
                repo.neighbor(pid, category, from, forward, order)?.takeIf { generation == cancelled }?.also { _pending.value = it; surf.landedOn(it.id) }
            } ?: return@launch
            showBanner()
            tuneJob?.cancel()
            app.tiviate.player.ChannelTiming.keyPressed() // Sedate live-speed: the latest press of a zap
            tuneJob = viewModelScope.launch {
                delay(250)
                tune(next)
            }
        }
    }

    /** [save] = false while the viewer is only moving through the groups; [rememberGroup] saves it later. */
    fun selectCategory(category: Category, save: Boolean = true) {
        _category.value = category
        if (save) rememberGroup()
    }

    private var savedGroup: String? = null

    fun rememberGroup() {
        val g = Category.remember(_category.value)
        if (g == savedGroup) return
        savedGroup = g
        viewModelScope.launch { graph.settings.update { it.copy(lastGroup = g) } }
    }

    fun switchPlaylist(id: Long) {
        viewModelScope.launch {
            savedGroup = null
            graph.settings.update { it.copy(activePlaylistId = id, lastChannelKey = null, lastGroup = null) }
            if (graph.settings.settings.first().updateOnSwitch) graph.appScope.launch { graph.playlists.sync(id).collect { } }
            _category.value = graph.settings.settings.first().let { if (it.openPlaylistOn == app.tiviate.data.OpenOn.FAVORITES || it.favoritesOnly) Category.Favorites else Category.All }
            controller.stop()
            ensurePlaying()
        }
    }

    /** Loads now/next for [refs] that aren't cached yet or whose programme has since ended. */
    /** The guide links recently on screen (newest last); only these are kept and refreshed. */
    private val recentRefs = LinkedHashSet<String>()

    fun loadNowNext(refs: Collection<String>) {
        for (r in refs) { recentRefs.remove(r); recentRefs.add(r) }
        if (recentRefs.size > RECENT_REFS) {
            val drop = recentRefs.size - RECENT_REFS
            val iter = recentRefs.iterator()
            repeat(drop) { iter.next(); iter.remove() }
            nowNext.keys.retainAll(recentRefs)
        }
        val now = System.currentTimeMillis()
        val missing = refs.filter { nowNext[it]?.isStaleAt(now) ?: true }
        if (missing.isNotEmpty()) reloadNowNext(missing)
    }

    /** Replaces cached entries in place (no blank flash while the new info loads). */
    private fun reloadNowNext(refs: Collection<String>) {
        if (refs.isEmpty()) return
        val wanted = refs.toList()
        viewModelScope.launch {
            val result = repo.nowNext(wanted)
            for (ref in wanted) nowNext[ref] = result[ref] ?: NowNext(null, null)
        }
    }

    init {
        // Programmes end while the banner or list is on screen; a guide refresh brings new data.
        viewModelScope.launch {
            while (true) {
                delay(NOW_NEXT_CHECK_MS)
                val now = System.currentTimeMillis()
                reloadNowNext(nowNext.filterValues { it.isStaleAt(now) }.keys)
            }
        }
        viewModelScope.launch { repo.guideVersion().drop(1).collect { reloadNowNext(nowNext.keys.filter { it in recentRefs }) } }
        viewModelScope.launch {
            controller.current.filterNotNull().distinctUntilChanged().collect {
                sourceCount.value = 1
                siblingCache = emptyList()
            }
        }
        viewModelScope.launch { controller.notices.collect { showToast(t(it)) } }
        // Switching to another link of the same channel (by hand or after a failure) says so; the siblings
        // are looked up here only for such a switch, never on a normal channel change.
        viewModelScope.launch {
            controller.playingFrom.collect { from ->
                val own = controller.current.value ?: return@collect
                if (from == null || from.playlist.id != own.playlistId || from.channel.id == own.id) return@collect
                if (siblingCache.isEmpty()) runCatching { repo.siblingSources(own) }.onSuccess {
                    siblingCache = it
                    sourceCount.value = 1 + it.size
                }
                showToast(tf("Switched to link %d", currentLine()))
            }
        }
    }

    fun toggleFavorite(channel: ChannelEntity) {
        viewModelScope.launch {
            val added = repo.toggleFavorite(channel.playlistId, channel.stableKey)
            showToast(if (added) t("Added to Favorites") else t("Removed from Favorites"))
        }
    }

    fun digit(d: Int) {
        numberEntry.append(d, SystemClock.elapsedRealtime())
        _numberText.value = numberEntry.text
        numberJob?.cancel()
        numberJob = viewModelScope.launch {
            delay(1_550)
            val number = numberEntry.commitIfDue(SystemClock.elapsedRealtime())
            _numberText.value = numberEntry.text
            val pid = _playlist.value?.id ?: return@launch
            // "Number favorites" / "Number every group" (r/Tiviate, discussion #56): a number picks that place in the group.
            val s = graph.settings.settings.first()
            val byPlace = app.tiviate.data.numbersFromOne(_category.value, s.numberEachGroup, s.numberFavorites)
            val channel = number?.let { if (byPlace) repo.channelAt(pid, _category.value, it) else repo.byNumber(pid, it) }
            if (channel != null) {
                tune(channel)
                showBanner()
            } else if (number != null) {
                showToast(tf("No channel %d", number))
            }
        }
    }

    /**
     * Drops a channel number being typed and a CH+/CH- that has not tuned yet. This view model outlives the
     * player screen, so without this they tuned after Stop, or behind Settings once the player had left.
     */
    fun cancelPending() {
        cancelled++ // a zap still looking up its channel drops it too
        numberJob?.cancel()
        tuneJob?.cancel()
        numberEntry.clear()
        _numberText.value = ""
        _pending.value = null
        peeking = false
    }

    /**
     * True while the viewer opened the info bar themselves (Info key) or is peeking: only then do
     * Left/Right look at other channels. The info bar that pops up after a switch leaves Left/Right
     * to open the groups and the guide.
     */
    var canPeek = false
        private set

    /** Info key: the info bar, with Left/Right peeking at the neighbouring channels. */
    fun showInfo() {
        showBanner()
        if (_overlay.value == Overlay.Banner) canPeek = true
    }

    fun showBanner() {
        if (_overlay.value != Overlay.None && _overlay.value != Overlay.Banner) return
        _overlay.value = Overlay.Banner
        bannerJob?.cancel()
        bannerJob = viewModelScope.launch {
            delay(graph.settings.settings.first().bannerTimeoutMs.toLong())
            if (_overlay.value == Overlay.Banner) _overlay.value = Overlay.None
            _pending.value = null
            peeking = false
            canPeek = false
        }
    }

    fun open(overlay: Overlay) {
        bannerJob?.cancel()
        canPeek = false
        _overlay.value = overlay
    }

    fun close() {
        if (peeking) { peeking = false; _pending.value = null }
        canPeek = false
        _overlay.value = Overlay.None
        rememberGroup() // a group browsed to in the channel list is kept
    }

    fun togglePause() = controller.engine.togglePause()

    fun showToast(text: String) {
        _toast.value = text
        toastJob?.cancel()
        toastJob = viewModelScope.launch {
            delay(2_000)
            _toast.value = null
        }
    }

    /** [channel]'s place (from 1) in [category], or null when it isn't listed there. */
    suspend fun placeOf(category: Category, channel: ChannelEntity): Int? {
        val pid = _playlist.value?.id ?: return null
        return repo.placeOf(pid, category, channel)
    }

    suspend fun positionOf(category: Category, channel: ChannelEntity): Int {
        val pid = _playlist.value?.id ?: return 0
        return repo.positionOf(pid, category, channel)
    }

    fun refreshGuide() {
        val pid = _playlist.value?.id ?: return
        graph.appScope.launch {
            runCatching { graph.playlists.refreshGuide(pid) } // cached info reloads on the guide version change
        }
        showToast(t("Updating the TV guide…"))
    }

    companion object {
        /** Channels scrolled past long ago are dropped: refreshing thousands every half hour stalled zapping. */
        private const val RECENT_REFS = 200
        private const val NOW_NEXT_CHECK_MS = 30_000L
        /** Sedate live-speed: a zap press this recent is the key a tune comes from (the zap waits 250 ms after it). */
        private const val ZAP_KEY_MS = 1_000L

        fun factory(graph: AppGraph): ViewModelProvider.Factory = viewModelFactory { initializer { PlayerViewModel(graph) } }
    }
}
