package com.sonora.audio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sonora.audio.data.AudioTrack
import com.sonora.audio.data.DiagLog
import com.sonora.audio.data.PlaylistInfo
import com.sonora.audio.data.SonoraLogic
import com.sonora.audio.data.SourceTypes
import java.util.Calendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * v1.1.9 shipped the name badge as the fixed M2 "Rainbow Letters"
 * composable; v1.1.10 replaced it with the fully customisable
 * [NameBadge] (ui/NameBadge.kt) driven by the persisted
 * [com.sonora.audio.data.SonoraLogic.BadgeConfig] — M2 is now just
 * the default config. Settings → Name Badge tunes it; the preview
 * there renders through the same composable.
 */

/**
 * Home: greeting, Recently Played / Offline Songs / Local Favorites
 * carousels from real local history, plus remote carousels (Telugu
 * Trending Songs and Telugu Movie Playlists from Saavn-led sources,
 * Jamendo when a key is configured). Remote sections load
 * asynchronously and simply stay hidden on failure — nothing is faked.
 * v1.1.3 removed the Quick picks grid, "Trending on Audius" and
 * "Public Domain Classics" sections at the user's order (the sources
 * themselves remain available in Search and Settings).
 */
/**
 * v1.1.12 (BUG 2): Home's feed DATA, owned by MainActivity and
 * remembered once at the app root. It deliberately does NOT live
 * in HomeScreen's composition: the tab AnimatedContent destroys
 * and recreates that composition on every tab switch, which used
 * to reset every feed to null and refetch — "playlists and albums
 * disappeared and took time to load again" on every return. With
 * the data here, a return renders the loaded rails on its first
 * frame; a feed is null (loading) only before its first fetch or
 * during an explicit pull-to-refresh. [fetchStamps] records the
 * "<source signature>|<refresh token>" each feed was last served
 * for, so a plain tab return — same signature, same token — can
 * never re-trigger a fetch.
 */
class HomeFeedState {
    val teluguPlaylists = mutableStateOf<List<com.sonora.audio.data.AlbumInfo>?>(null)
    val teluguTrending = mutableStateOf<List<AudioTrack>?>(null)
    // v1.1.34: Movies feed (year timeline), same holder discipline.
    val movies = mutableStateOf<List<com.sonora.audio.data.AlbumInfo>?>(null)
    val jamendoTrending = mutableStateOf<List<AudioTrack>?>(null)
    val moodPlaylists = mutableStateOf<Map<String, List<com.sonora.audio.data.AlbumInfo>>?>(null)
    val browsePlaylists = mutableStateOf<Map<String, List<com.sonora.audio.data.AlbumInfo>>?>(null)
    val recent = mutableStateOf<List<AudioTrack>>(emptyList())
    val offlineSongs = mutableStateOf<List<AudioTrack>>(emptyList())
    val liked = mutableStateOf<List<AudioTrack>>(emptyList())
    val myPlaylists = mutableStateOf<List<PlaylistInfo>>(emptyList())
    val myCovers = mutableStateOf<Map<Long, String?>>(emptyMap())
    var refreshToken by mutableIntStateOf(0)
    var refreshing by mutableStateOf(false)
    val fetchStamps = mutableMapOf<String, String>()
    val listState = androidx.compose.foundation.lazy.LazyListState()
    val moviesGridState = androidx.compose.foundation.lazy.grid.LazyGridState()

    /**
     * v1.1.18 (Workstream D): one language's suggestion feeds,
     * cached when the user switches away so switching BACK renders
     * instantly — no empty flash, no refetch. [signature] is the
     * source signature the feeds were fetched under; a source
     * toggle change invalidates the entry. Null fields are feeds
     * that had not settled when the snapshot was taken; they
     * refetch on return while the settled ones render.
     */
    class CachedFeeds(
        val playlists: List<com.sonora.audio.data.AlbumInfo>?,
        val trending: List<AudioTrack>?,
        val moods: Map<String, List<com.sonora.audio.data.AlbumInfo>>?,
        val browse: Map<String, List<com.sonora.audio.data.AlbumInfo>>?,
        val movies: List<com.sonora.audio.data.AlbumInfo>? = null,
        val signature: String,
        // v1.1.32: cache is day-keyed; yesterday's trending
        // sequence must not serve forever.
        val epochDay: Long = 0L,
    )

    /** Per-language feed cache, keyed by suggestion-language key. */
    val feedCache = mutableMapOf<String, CachedFeeds>()
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    ui: SonoraUi,
    feeds: HomeFeedState,
    permissionGranted: Boolean,
    onGrantPermission: () -> Unit,
    resetToken: Int = 0,
    page: SonoraLogic.NavPage? = null,
    onOpenPage: (SonoraLogic.NavPage) -> Unit = {},
    onClosePage: () -> Unit = {},
) {
    // v1.1.13: Home's internal pages (local search, trending,
    // browse, category, mood) are entries of the Home tab's ONE
    // unified back stack, owned by MainActivity — HomeScreen owns
    // NO stack anymore. [page] is that stack's top entry, rendered
    // by the early-returns below; opening a page goes through
    // [onOpenPage] (a push) and every page's close through
    // [onClosePage] (a pop of exactly one level), so a chain like
    // browse → category → playlist unwinds step by step no matter
    // which layer renders which entry. v1.1.12 kept the internal
    // pages in a rememberSaveable string stack in THIS composition:
    // the root detail layer destroyed the composition when a
    // playlist opened, and the reset effect (below, now reduced to
    // the create dialog) then wiped the restored stack on the
    // return frame — browse → playlist → Back landed on the Home
    // root. The stack now lives where nothing can destroy it.
    var createPlaylistOpen by rememberSaveable { mutableStateOf(false) }
    // v1.1.11 (ITEM 2): pull-to-refresh — bumping the holder's
    // refresh token re-runs the REAL repository fetches (the stamp
    // guard below lets them through); [refreshing] drives the
    // indicator until every feed settles (30 s guard alongside).
    // ([refreshing] itself is feeds.refreshing, read/written directly.)
    // Central nav reset: MainActivity bumps [resetToken] on a
    // RE-TAP of the Home tab and clears the unified stack itself,
    // imperatively. The token's only job here is closing the create
    // dialog — and it is guarded by the last token this composition
    // has SEEN (initialised to the current token), so a fresh entry
    // after the detail layer covered Home can never re-fire a stale
    // token the way the v1.1.12 `resetToken > 0` guard did.
    var lastResetSeen by rememberSaveable { mutableIntStateOf(resetToken) }
    LaunchedEffect(resetToken) {
        if (resetToken > lastResetSeen) {
            lastResetSeen = resetToken
            createPlaylistOpen = false
        }
    }
    // v1.1.8 (item 1): the user's OWN playlists for the Home
    // section below — A→Z by name (v1.1.9: sorted at the store
    // read), cover = first track's artwork. ui.version bumps on
    // every store change.
    // v1.1.12 (BUG 2): the values live in the retained holder —
    // this effect only REFRESHES them (on IO, per AUDIT P1-8) when
    // the store version moves; a tab return with an unchanged
    // version renders the holder's lists on the first frame.
    val myPlaylists by feeds.myPlaylists
    val myCovers by feeds.myCovers
    LaunchedEffect(ui.version) {
        val loaded = withContext(Dispatchers.IO) {
            val playlists = ui.store.playlists()
            playlists to playlists.associate { playlist ->
                playlist.id to ui.resolve(ui.store.playlistTrackIds(playlist.id))
                    .firstOrNull()?.artworkUri
            }
        }
        feeds.myPlaylists.value = loaded.first
        feeds.myCovers.value = loaded.second
    }
    val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    val greeting = when (hour) {
        in 5..11 -> "Good morning"
        in 12..16 -> "Good afternoon"
        in 17..21 -> "Good evening"
        else -> "Good night"
    }
    // v1.1.12 (BUG 2): history rails live in the holder too — the
    // reads still run on IO (AUDIT P1-8) and still refresh when
    // the store version / local scan moves, but a plain tab return
    // re-renders the retained lists instantly.
    val recent by feeds.recent
    val offlineSongs by feeds.offlineSongs
    // All liked tracks (local + remote payloads), most recent first.
    val liked by feeds.liked
    LaunchedEffect(ui.version, ui.localTracks) {
        val loaded = withContext(Dispatchers.IO) {
            Triple(
                // v1.1.34: Recently played rail fingerprint-deduped.
                com.sonora.audio.data.SonoraLogic.dedupeSongs(
                    ui.resolve(ui.store.recentTrackIds(20)),
                ),
                // v1.1.22 (user order): Home's old Most played rail
                // now lists songs downloaded in Sonora (DONE
                // download records only), A→Z like Library Offline.
                SonoraLogic.sortForLibrary(
                    ui.resolve(
                        ui.store.cachedTracks()
                            .filter { it.status == com.sonora.audio.data.CachedTrackInfo.STATUS_DONE }
                            .map { it.trackId },
                    ),
                ),
                ui.resolve(ui.favorites.toList()),
            )
        }
        feeds.recent.value = loaded.first
        feeds.offlineSongs.value = loaded.second
        feeds.liked.value = loaded.third
    }
    val favorites = remember(ui.version, ui.localTracks) {
        ui.localTracks.filter { it.id in ui.favorites }
    }
    // v1.1.12 (BUG 2): the remote feeds are holder state, and each
    // fetch is STAMP-GUARDED: it runs only when the feed's stamp
    // differs from "<source signature>|<refresh token>" — i.e. on
    // first load, on a source-toggle change, or on pull-to-refresh.
    // A tab switch recreates this composition but changes neither
    // the signature nor the token, so NO fetch can fire on a plain
    // return, and the rails below render the retained data on the
    // first frame (never an empty section, never a shimmer).
    var teluguPlaylists by feeds.teluguPlaylists
    var teluguTrending by feeds.teluguTrending
    var jamendoTrending by feeds.jamendoTrending
    var moodPlaylists by feeds.moodPlaylists
    var browsePlaylists by feeds.browsePlaylists
    var movies by feeds.movies
    val fetchSignature = "${ui.settings.sourceSaavn}|${ui.settings.sourceArchive}|" +
        "${ui.settings.sourceAudius}|${ui.settings.offlineOnly}|${ui.settings.sourceJamendo}"
    // v1.1.18 (Workstream D): the Home suggestion language. The
    // persisted key is the source of truth across restarts; this
    // state mirrors it for the composition. Every suggestion feed
    // below follows it; Your Playlists / history / Search do not.
    var languageKey by remember { mutableStateOf(ui.settings.suggestionLanguageKey) }
    val language = SonoraLogic.suggestionLanguage(languageKey)
    // Language swap (declared BEFORE the fetch effects so it runs
    // first on a switch): stash the outgoing language's feeds into
    // the holder cache, restore the incoming language's cached
    // feeds (instant render, stamps pre-marked so nothing
    // refetches), or null the feeds so the fetch effects load the
    // new language fresh.
    var prevLanguageKey by remember { mutableStateOf(languageKey) }
    LaunchedEffect(languageKey) {
        if (languageKey != prevLanguageKey) {
            feeds.feedCache[prevLanguageKey] = HomeFeedState.CachedFeeds(
                playlists = teluguPlaylists, trending = teluguTrending,
                moods = moodPlaylists, browse = browsePlaylists,
                movies = movies,
                signature = fetchSignature,
                epochDay = System.currentTimeMillis() / 86_400_000L,
            )
            val cached = feeds.feedCache[languageKey]
            if (cached != null && cached.signature == fetchSignature &&
                cached.epochDay == System.currentTimeMillis() / 86_400_000L
            ) {
                teluguPlaylists = cached.playlists
                teluguTrending = cached.trending
                moodPlaylists = cached.moods
                browsePlaylists = cached.browse
                movies = cached.movies
                val stamp = SonoraLogic.homeFeedStamp(
                    fetchSignature, languageKey, feeds.refreshToken,
                    epochDay = System.currentTimeMillis() / 86_400_000L,
                )
                if (cached.playlists != null) feeds.fetchStamps["playlists"] = stamp
                if (cached.trending != null) feeds.fetchStamps["trending"] = stamp
                if (cached.moods != null) feeds.fetchStamps["moods"] = stamp
                if (cached.browse != null) feeds.fetchStamps["browse"] = stamp
                if (cached.movies != null) feeds.fetchStamps["movies"] = stamp
            } else {
                teluguPlaylists = null
                teluguTrending = null
                moodPlaylists = null
                browsePlaylists = null
                movies = null
                // No valid cache: clear the stamps so the fetch
                // effects load this language fresh (a superseded
                // in-flight fetch may have left its stamp behind).
                feeds.fetchStamps.remove("playlists")
                feeds.fetchStamps.remove("trending")
                feeds.fetchStamps.remove("moods")
                feeds.fetchStamps.remove("browse")
                feeds.fetchStamps.remove("movies")
            }
            prevLanguageKey = languageKey
        }
    }
    // Write-through: the active language's settled feeds are kept
    // current in the cache as they land.
    LaunchedEffect(languageKey, teluguPlaylists, teluguTrending, moodPlaylists, browsePlaylists, movies) {
        if (teluguPlaylists != null || teluguTrending != null ||
            moodPlaylists != null || browsePlaylists != null || movies != null
        ) {
            feeds.feedCache[languageKey] = HomeFeedState.CachedFeeds(
                playlists = teluguPlaylists, trending = teluguTrending,
                moods = moodPlaylists, browse = browsePlaylists,
                movies = movies,
                signature = fetchSignature,
                epochDay = System.currentTimeMillis() / 86_400_000L,
            )
        }
    }
    // Persistent disk cache loader: restores today's/recent feeds from
    // SQLite in ~5ms on cold start so Home and Movies render instantly
    // without firing 100+ simultaneous HTTP requests on every app open.
    var diskCacheReady by remember { mutableStateOf("") }
    LaunchedEffect(languageKey, fetchSignature) {
        val key = "$languageKey|$fetchSignature"
        val now = System.currentTimeMillis()
        val today = now / 86_400_000L
        val ttlMs = 6L * 3_600_000L
        val stamp = SonoraLogic.homeFeedStamp(
            fetchSignature, languageKey, feeds.refreshToken, epochDay = today,
        )
        val loaded = withContext(Dispatchers.IO) {
            fun fresh(updatedAt: Long) =
                (updatedAt / 86_400_000L) == today && (now - updatedAt) < ttlMs
            val p = ui.store.getFeedCache("feed:$key:playlists")?.let { (j, ts) ->
                ui.store.decodeAlbums(j)?.let { it to fresh(ts) }
            }
            val t = ui.store.getFeedCache("feed:$key:trending")?.let { (j, ts) ->
                ui.store.decodeTracks(j)?.let { it to fresh(ts) }
            }
            val m = ui.store.getFeedCache("feed:$key:movies")?.let { (j, ts) ->
                ui.store.decodeAlbums(j)?.let { it to fresh(ts) }
            }
            val md = ui.store.getFeedCache("feed:$key:moods")?.let { (j, ts) ->
                ui.store.decodeAlbumMap(j)?.let { it to fresh(ts) }
            }
            val br = ui.store.getFeedCache("feed:$key:browse")?.let { (j, ts) ->
                ui.store.decodeAlbumMap(j)?.let { it to fresh(ts) }
            }
            listOf(p, t, m, md, br)
        }
        if (teluguPlaylists == null) {
            @Suppress("UNCHECKED_CAST")
            (loaded[0] as? Pair<List<com.sonora.audio.data.AlbumInfo>, Boolean>)?.let { (list, isFresh) ->
                if (list.isNotEmpty()) {
                    teluguPlaylists = list
                    if (isFresh) feeds.fetchStamps["playlists"] = stamp
                }
            }
        }
        if (teluguTrending == null) {
            @Suppress("UNCHECKED_CAST")
            (loaded[1] as? Pair<List<AudioTrack>, Boolean>)?.let { (list, isFresh) ->
                if (list.isNotEmpty()) {
                    teluguTrending = list
                    if (isFresh) feeds.fetchStamps["trending"] = stamp
                }
            }
        }
        if (movies == null) {
            @Suppress("UNCHECKED_CAST")
            (loaded[2] as? Pair<List<com.sonora.audio.data.AlbumInfo>, Boolean>)?.let { (list, isFresh) ->
                if (list.isNotEmpty()) {
                    movies = list
                    if (isFresh) feeds.fetchStamps["movies"] = stamp
                }
            }
        }
        if (moodPlaylists == null) {
            @Suppress("UNCHECKED_CAST")
            (loaded[3] as? Pair<Map<String, List<com.sonora.audio.data.AlbumInfo>>, Boolean>)?.let { (map, isFresh) ->
                if (map.isNotEmpty()) {
                    moodPlaylists = map
                    if (isFresh) feeds.fetchStamps["moods"] = stamp
                }
            }
        }
        if (browsePlaylists == null) {
            @Suppress("UNCHECKED_CAST")
            (loaded[4] as? Pair<Map<String, List<com.sonora.audio.data.AlbumInfo>>, Boolean>)?.let { (map, isFresh) ->
                if (map.isNotEmpty()) {
                    browsePlaylists = map
                    if (isFresh) feeds.fetchStamps["browse"] = stamp
                }
            }
        }
        diskCacheReady = key
    }

    LaunchedEffect(fetchSignature, feeds.refreshToken, languageKey, diskCacheReady) {
        val key = "$languageKey|$fetchSignature"
        if (diskCacheReady != key) return@LaunchedEffect
        val stamp = SonoraLogic.homeFeedStamp(
            fetchSignature, languageKey, feeds.refreshToken,
            epochDay = System.currentTimeMillis() / 86_400_000L,
        )
        if (feeds.fetchStamps["playlists"] != stamp) {
            feeds.fetchStamps["playlists"] = stamp
            if (ui.settings.sourceSaavn && !ui.settings.offlineOnly) {
                val result = ui.repository.teluguMoviePlaylists()
                if (feeds.fetchStamps["playlists"] == stamp) {
                    if (result.isNotEmpty() || teluguPlaylists == null) {
                        teluguPlaylists = result
                    }
                    if (result.isNotEmpty()) {
                        withContext(Dispatchers.IO) {
                            ui.store.saveFeedCache("feed:$key:playlists", ui.store.encodeAlbums(result))
                        }
                    }
                }
            } else if (teluguPlaylists == null) {
                teluguPlaylists = emptyList()
            }
        }
    }
    LaunchedEffect(fetchSignature, feeds.refreshToken, languageKey, diskCacheReady) {
        val key = "$languageKey|$fetchSignature"
        if (diskCacheReady != key) return@LaunchedEffect
        val stamp = SonoraLogic.homeFeedStamp(
            fetchSignature, languageKey, feeds.refreshToken,
            epochDay = System.currentTimeMillis() / 86_400_000L,
        )
        if (feeds.fetchStamps["trending"] != stamp) {
            feeds.fetchStamps["trending"] = stamp
            if (ui.settings.sourceSaavn && !ui.settings.offlineOnly) {
                val result = ui.repository.trendingCarousel(
                    SourceTypes.SAAVN,
                    recentIds = withContext(Dispatchers.IO) { ui.store.recentTrackIds(30).toSet() },
                )
                if (feeds.fetchStamps["trending"] == stamp) {
                    if (result.isNotEmpty() || teluguTrending == null) {
                        teluguTrending = result
                    }
                    if (result.isNotEmpty()) {
                        withContext(Dispatchers.IO) {
                            ui.store.saveFeedCache("feed:$key:trending", ui.store.encodeTracks(result))
                        }
                    }
                }
            } else if (teluguTrending == null) {
                teluguTrending = emptyList()
            }
        }
    }
    // v1.1.34: Movies feed — stamp-guarded, day+TTL disk cached,
    // staggered slightly so trending & playlists land first on cold start.
    LaunchedEffect(fetchSignature, feeds.refreshToken, languageKey, diskCacheReady) {
        val key = "$languageKey|$fetchSignature"
        if (diskCacheReady != key) return@LaunchedEffect
        val stamp = SonoraLogic.homeFeedStamp(
            fetchSignature, languageKey, feeds.refreshToken,
            epochDay = System.currentTimeMillis() / 86_400_000L,
        )
        if (feeds.fetchStamps["movies"] != stamp) {
            feeds.fetchStamps["movies"] = stamp
            if (ui.settings.sourceSaavn && !ui.settings.offlineOnly) {
                kotlinx.coroutines.delay(180)
                val result = ui.repository.movies()
                if (feeds.fetchStamps["movies"] == stamp) {
                    if (result.isNotEmpty() || movies == null) {
                        movies = result
                    }
                    if (result.isNotEmpty()) {
                        withContext(Dispatchers.IO) {
                            ui.store.saveFeedCache("feed:$key:movies", ui.store.encodeAlbums(result))
                        }
                    }
                }
            } else if (movies == null) {
                movies = emptyList()
            }
        }
    }
    LaunchedEffect(fetchSignature, feeds.refreshToken) {
        val stamp = "$fetchSignature|${feeds.refreshToken}"
        if (feeds.fetchStamps["jamendo"] != stamp) {
            feeds.fetchStamps["jamendo"] = stamp
            if (ui.settings.sourceJamendo && !ui.settings.offlineOnly && ui.repository.jamendo.isConfigured()) {
                jamendoTrending = ui.repository.trending(SourceTypes.JAMENDO)
            } else {
                jamendoTrending = emptyList()
            }
        }
    }
    LaunchedEffect(fetchSignature, feeds.refreshToken, languageKey, diskCacheReady) {
        val key = "$languageKey|$fetchSignature"
        if (diskCacheReady != key) return@LaunchedEffect
        val stamp = SonoraLogic.homeFeedStamp(
            fetchSignature, languageKey, feeds.refreshToken,
            epochDay = System.currentTimeMillis() / 86_400_000L,
        )
        if (feeds.fetchStamps["moods"] != stamp) {
            feeds.fetchStamps["moods"] = stamp
            if (ui.settings.sourceSaavn && !ui.settings.offlineOnly) {
                kotlinx.coroutines.delay(300)
                val result = ui.repository.moodPlaylists()
                if (feeds.fetchStamps["moods"] == stamp) {
                    if (result.isNotEmpty() || moodPlaylists == null) {
                        moodPlaylists = result
                    }
                    if (result.isNotEmpty()) {
                        withContext(Dispatchers.IO) {
                            ui.store.saveFeedCache("feed:$key:moods", ui.store.encodeAlbumMap(result))
                        }
                    }
                }
            } else if (moodPlaylists == null) {
                moodPlaylists = emptyMap()
            }
        }
    }
    LaunchedEffect(fetchSignature, feeds.refreshToken, languageKey, diskCacheReady) {
        val key = "$languageKey|$fetchSignature"
        if (diskCacheReady != key) return@LaunchedEffect
        val stamp = SonoraLogic.homeFeedStamp(
            fetchSignature, languageKey, feeds.refreshToken,
            epochDay = System.currentTimeMillis() / 86_400_000L,
        )
        if (feeds.fetchStamps["browse"] != stamp) {
            feeds.fetchStamps["browse"] = stamp
            if (ui.settings.sourceSaavn && !ui.settings.offlineOnly) {
                kotlinx.coroutines.delay(400)
                val result = ui.repository.categoryPlaylists()
                if (feeds.fetchStamps["browse"] == stamp) {
                    if (result.isNotEmpty() || browsePlaylists == null) {
                        browsePlaylists = result
                    }
                    if (result.isNotEmpty()) {
                        withContext(Dispatchers.IO) {
                            ui.store.saveFeedCache("feed:$key:browse", ui.store.encodeAlbumMap(result))
                        }
                    }
                }
            } else if (browsePlaylists == null) {
                browsePlaylists = emptyMap()
            }
        }
    }
    LaunchedEffect(
        feeds.refreshing, teluguPlaylists, teluguTrending, moodPlaylists, browsePlaylists,
        movies,
    ) {
        val onlineEnabled = ui.settings.sourceSaavn && !ui.settings.offlineOnly
        val settled = !onlineEnabled || (
            teluguPlaylists != null && teluguTrending != null &&
                moodPlaylists != null && browsePlaylists != null && movies != null
            )
        if (feeds.refreshing && settled) {
            feeds.refreshing = false
        }
    }
    LaunchedEffect(feeds.refreshing) {
        if (feeds.refreshing) {
            kotlinx.coroutines.delay(30_000)
            feeds.refreshing = false
        }
    }

    // Page early-returns come AFTER every state/effect declaration
    // above (hook order must not depend on which page is open).
    // Only the unified stack's TOP entry renders; every page's
    // onClose pops exactly one level (v1.1.13) — a category page's
    // Back returns to the browse page beneath it, a mood page's
    // Back returns to the feed, and a nav re-tap clears the whole
    // stack at the root. A DETAIL entry on top never reaches here:
    // the root detail layer renders it instead of this subtree, and
    // when it pops, this composition returns with [page] already
    // naming the entry underneath — rendered instantly from the
    // retained feed holder.
    if (page == SonoraLogic.NavPage.LocalSearch) {
        LocalSongSearch(ui = ui, onClose = onClosePage)
        return
    }
    if (page == SonoraLogic.NavPage.Trending) {
        TrendingScreen(ui = ui, onClose = onClosePage)
        return
    }
    if (page == SonoraLogic.NavPage.Movies) {
        val homeScope = androidx.compose.runtime.rememberCoroutineScope()
        MoviesScreen(
            ui = ui,
            initial = movies,
            languageLabel = language.label,
            gridState = feeds.moviesGridState,
            onLoaded = { loaded ->
                movies = loaded
                val key = "$languageKey|$fetchSignature"
                val stamp = SonoraLogic.homeFeedStamp(
                    fetchSignature, languageKey, feeds.refreshToken,
                    epochDay = System.currentTimeMillis() / 86_400_000L,
                )
                feeds.fetchStamps["movies"] = stamp
                if (loaded.isNotEmpty()) {
                    homeScope.launch(Dispatchers.IO) {
                        ui.store.saveFeedCache("feed:$key:movies", ui.store.encodeAlbums(loaded))
                    }
                }
            },
            onClose = onClosePage,
        )
        return
    }
    (page as? SonoraLogic.NavPage.Category)?.let { categoryPage ->
        val categoryKey = categoryPage.key
        val mood = SonoraLogic.MOODS.firstOrNull { it.key == categoryKey }
        val category = SonoraLogic.PLAYLIST_CATEGORIES
            .firstOrNull { it.key == categoryKey }
        val title = when {
            mood != null -> "${mood.label} Playlists"
            category != null -> "${category.label} Playlists"
            else -> null
        }
        val lists = if (mood != null) moodPlaylists else browsePlaylists
        if (title != null) {
            PlaylistGridPage(
                title = title,
                caption = "${lists?.get(categoryKey).orEmpty().size} playlists • Online",
                playlists = lists?.get(categoryKey).orEmpty(),
                emptyMessage = if (lists == null) "Loading playlists…" else "No playlists in this category right now.",
                onOpenPlaylist = { ui.onAlbum(it) },
                onClose = onClosePage,
            )
            return
        }
    }
    if (page == SonoraLogic.NavPage.Browse) {
        AllPlaylistsScreen(
            moviePlaylists = teluguPlaylists.orEmpty(),
            moodLists = moodPlaylists.orEmpty(),
            categoryLists = browsePlaylists.orEmpty(),
            onOpenPlaylist = { ui.onAlbum(it) },
            onOpenCategory = { onOpenPage(SonoraLogic.NavPage.Category(it)) },
            onClose = onClosePage,
        )
        return
    }
    (page as? SonoraLogic.NavPage.Mood)?.let { moodPage ->
        val moodKey = moodPage.key
        val mood = SonoraLogic.MOODS.firstOrNull { it.key == moodKey }
        val lists = moodPlaylists
        if (mood != null) {
            MoodPlaylistsScreen(
                moodLabel = mood.label,
                playlists = lists?.get(moodKey).orEmpty(),
                onOpenPlaylist = { ui.onAlbum(it) },
                onClose = onClosePage,
            )
            return
        }
    }

    // v1.1.11 (ITEM 2): pull-to-refresh, Chrome-tab style. The box
    // wraps the whole Home feed; a drag from the top re-runs every
    // Home fetch (refreshToken keys) plus a local rescan (onScan),
    // and the accent indicator stays until the settle effect above
    // sees every feed land (30 s guard). The feeds are nulled
    // first so the settle check cannot pass on stale values.
    val pullState = androidx.compose.material3.pulltorefresh.rememberPullToRefreshState()
    androidx.compose.material3.pulltorefresh.PullToRefreshBox(
        isRefreshing = feeds.refreshing,
        onRefresh = {
            feeds.refreshing = true
            teluguPlaylists = null
            teluguTrending = null
            jamendoTrending = null
            moodPlaylists = null
            browsePlaylists = null
            movies = null
            feeds.refreshToken++
            // v1.1.32: pull-refresh advances the trending
            // rotation seed, so the sequence actually changes.
            ui.settings.trendingRefreshCount =
                ui.settings.trendingRefreshCount + 1
            ui.onScan()
        },
        state = pullState,
        modifier = Modifier.fillMaxSize(),
        indicator = {
            androidx.compose.material3.pulltorefresh.PullToRefreshDefaults.Indicator(
                state = pullState,
                isRefreshing = feeds.refreshing,
                containerColor = So.SurfaceGlassStrong,
                color = So.Accent,
                modifier = Modifier.align(androidx.compose.ui.Alignment.TopCenter),
            )
        },
    ) {
    val haptic = rememberProHaptic()
    LazyColumn(Modifier.fillMaxSize(), state = feeds.listState) {
        item {
            Row(
                Modifier.fillMaxWidth().padding(end = 12.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        greeting,
                        style = androidx.compose.material3.MaterialTheme.typography.headlineSmall,
                        color = So.Text, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
                    )
                    Text(
                        "Sonora Pro",
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        color = So.Muted,
                        modifier = Modifier.padding(start = 16.dp, bottom = 4.dp),
                    )
                }
                val badgeConfig = remember(ui.version) { ui.settings.badgeConfig() }
                Box(
                    Modifier.weight(1f),
                    contentAlignment = when (badgeConfig.homeAlign) {
                        SonoraLogic.BADGE_ALIGN_LEFT ->
                            androidx.compose.ui.Alignment.CenterStart
                        SonoraLogic.BADGE_ALIGN_RIGHT ->
                            androidx.compose.ui.Alignment.CenterEnd
                        else -> androidx.compose.ui.Alignment.Center
                    },
                ) {
                    NameBadge(config = badgeConfig)
                }
                GlassSurface(
                    shape = androidx.compose.foundation.shape.CircleShape,
                    strong = true,
                ) {
                    IconButton(
                        onClick = {
                            haptic(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                            onOpenPage(SonoraLogic.NavPage.LocalSearch)
                        },
                        modifier = Modifier.size(42.dp),
                    ) {
                        Icon(
                            Icons.Filled.Search,
                            contentDescription = "Search songs",
                            tint = So.Text,
                        )
                    }
                }
            }
        }
        if (So.showLanguageChips) item {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(top = 4.dp, bottom = 4.dp),
            ) {
                items(SonoraLogic.SUGGESTION_LANGUAGES, key = { it.key }) { lang ->
                    LanguageChip(
                        label = lang.label,
                        selected = lang.key == languageKey,
                        onClick = {
                            haptic(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                            if (lang.key != languageKey) {
                                ui.settings.suggestionLanguageKey = lang.key
                                languageKey = lang.key
                                DiagLog.log(
                                    "home", "suggestions language -> ${lang.label}",
                                )
                            }
                        },
                    )
                }
            }
        }
        if (So.showYourPlaylistsOnHome) item {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                SectionHeader("Your playlists", modifier = Modifier.weight(1f))
                TextButton(onClick = { createPlaylistOpen = true }) {
                    Icon(
                        Icons.Filled.Add, contentDescription = null,
                        tint = So.Accent, modifier = Modifier.size(18.dp),
                    )
                    Text("New", color = So.Accent)
                }
            }
        }
        if (So.showYourPlaylistsOnHome && myPlaylists.isEmpty()) {
            item {
                Text(
                    "Playlists you create appear here",
                    color = So.Muted,
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
        } else if (So.showYourPlaylistsOnHome) {
            item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(myPlaylists, key = { it.id }) { playlist ->
                        GlassSurface(
                            modifier = Modifier
                                .animateItem()
                                .width(148.dp)
                                .clickable { ui.onPlaylist(playlist.id) },
                            shape = RoundedCornerShape(So.CardCorner),
                        ) {
                            Column(Modifier.padding(8.dp)) {
                                val cover = myCovers[playlist.id]
                                if (cover != null) {
                                    ArtworkImage(cover, 132.dp, 10.dp)
                                } else {
                                    Box(
                                        Modifier.size(132.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(So.Accent.copy(alpha = 0.14f)),
                                        contentAlignment = androidx.compose.ui.Alignment.Center,
                                    ) {
                                        Text(
                                            playlist.name.trim().firstOrNull()?.uppercase() ?: "♪",
                                            color = So.Accent, fontWeight = FontWeight.Bold,
                                            style = androidx.compose.material3.MaterialTheme.typography.headlineMedium,
                                        )
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    playlist.name, color = So.Text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    if (playlist.trackCount == 1) "1 song" else "${playlist.trackCount} songs",
                                    color = So.Muted, maxLines = 1,
                                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
            }
        }
        if (!permissionGranted) {
            item {
                EmptyErrorState(
                    title = "Music permission needed",
                    message = "Sonora Pro needs access to the audio files on this device to build your library. Nothing leaves the phone.",
                    actionLabel = "Allow access",
                    onAction = onGrantPermission,
                )
            }
        } else if (ui.scanning) {
            item { ShimmerList(4) }
        } else if (ui.localTracks.isEmpty() && recent.isEmpty()) {
            item {
                EmptyErrorState(
                    title = "No music found yet",
                    message = "No supported audio files (FLAC, WAV, MP3, OGG, OPUS, M4A) were found on this device. Add some music and scan again.",
                    actionLabel = "Scan now",
                    onAction = ui.onScan,
                )
            }
        }

        if (So.showRecentOnHome && recent.isNotEmpty()) {
            item { SectionHeader("Recently played") }
            item { TrackCarousel(ui, recent, "Recently played") }
        }
        teluguTrending?.takeIf { So.showTrendingOnHome && it.isNotEmpty() }?.let { list ->
            item {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    SectionHeader(
                        "${language.label} Trending Songs",
                        modifier = Modifier.weight(1f),
                    )
                    androidx.compose.material3.TextButton(onClick = { onOpenPage(SonoraLogic.NavPage.Trending) }) {
                        Text("See all", color = So.Accent)
                    }
                }
            }
            item {
                FadeInSection {
                    TrackCarousel(ui, list, "${language.label} Trending Songs")
                }
            }
        }
        teluguPlaylists?.takeIf { it.isNotEmpty() }?.let { list ->
            item {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    SectionHeader(
                        "${language.label} Movie Playlists",
                        modifier = Modifier.weight(1f),
                    )
                    // v1.1.10 (user order): See all, matching the
                    // Trending section's — opens the full fetched
                    // set as a scrollable page.
                    androidx.compose.material3.TextButton(onClick = { onOpenPage(SonoraLogic.NavPage.Browse) }) {
                        Text("See all", color = So.Accent)
                    }
                }
            }
            item { FadeInSection { PlaylistCarousel(list, onOpen = { ui.onAlbum(it) }) } }
        }
        // v1.1.10 (user order): "Playlists by Mood" — Spotify-style
        // mood cards. A mood renders only when its live fetch
        // returned at least one playlist (never an empty mood).
        // Card cover = the mood's first playlist's art.
        // v1.1.11 (user order): the card is the PURE cover image —
        // no mood label and no scrim painted over it (the v1.1.10
        // overlay text collided with text already printed in the
        // cover art). The mood's identity lives in the tap target
        // (it opens that mood's page, whose header names the mood)
        // and in the card's content description — never on the art.
        moodPlaylists?.takeIf { So.showMoodsOnHome && it.isNotEmpty() }?.let { lists ->
            item { SectionHeader("Playlists by Mood") }
            item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(
                        SonoraLogic.MOODS.filter { lists[it.key]?.isNotEmpty() == true },
                        key = { it.key },
                    ) { mood ->
                        val cover = lists[mood.key]?.firstOrNull()?.artworkUri
                        Box(
                            Modifier.animateItem().width(140.dp).height(140.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onOpenPage(SonoraLogic.NavPage.Mood(mood.key)) }
                                .semantics { contentDescription = mood.label },
                        ) {
                            if (cover != null) {
                                ArtworkImage(cover, 140.dp, 12.dp)
                            } else {
                                Box(
                                    Modifier.fillMaxSize().background(So.Elevated),
                                ) {}
                            }
                        }
                    }
                }
            }
        }
        // v1.1.18 (D): empty honesty — when the selected language
        // settled with NO suggestion content at all (trending,
        // movie playlists, moods and browse all empty), one quiet
        // line stands where the sections would be. Never an empty
        // section header.
        val trendingNow = teluguTrending
        val playlistsNow = teluguPlaylists
        val moodsNow = moodPlaylists
        val browseNow = browsePlaylists
        if (ui.settings.sourceSaavn && !ui.settings.offlineOnly &&
            trendingNow != null && playlistsNow != null &&
            moodsNow != null && browseNow != null &&
            trendingNow.isEmpty() && playlistsNow.isEmpty() &&
            moodsNow.isEmpty() && browseNow.isEmpty()
        ) {
            item {
                Text(
                    "No suggestions found for ${language.label} yet",
                    color = So.Muted,
                    style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        if (So.showOfflineOnHome && offlineSongs.isNotEmpty()) {
            item { SectionHeader("Offline songs") }
            item { TrackCarousel(ui, offlineSongs, "Offline songs") }
        }
        if (favorites.isNotEmpty()) {
            item { SectionHeader("Local favorites") }
            item { TrackCarousel(ui, favorites, "Local favorites") }
        }
        // v1.1.3 (item 12): "Liked Songs" fills the slot where
        // "Trending on Audius" sat. Data = the favourites store
        // (same likes as the player Like button / Library), resolved
        // local-first then saved remote payloads, most-recently-liked
        // first (favoriteIds is added_at DESC). No network fetch.
        // The header always shows; with no likes yet, one hint line.
        if (So.showLikedOnHome) {
            item { SectionHeader("Liked Songs") }
            if (liked.isNotEmpty()) {
                item { TrackCarousel(ui, liked, "Liked Songs") }
            } else {
                item {
                    Text(
                        "Songs you like will appear here",
                        color = So.Muted,
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }
        }
        jamendoTrending?.takeIf { it.isNotEmpty() }?.let { list ->
            item { SectionHeader("Trending on Jamendo") }
            item { FadeInSection { TrackCarousel(ui, list, "Trending on Jamendo") } }
        }
        // v1.1.35 (user correction): "<Language> Movies & Private
        // Songs" is the LAST Home section — all movie + private
        // albums/singles, even 1-song folders, real counts,
        // release-timeline order. See all opens the year-grouped
        // page; poster tap opens its playlist (album detail).
        if (ui.settings.sourceSaavn && !ui.settings.offlineOnly) {
            item {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    SectionHeader(
                        "${language.label} Movies & Private Songs",
                        modifier = Modifier.weight(1f),
                    )
                    androidx.compose.material3.TextButton(
                        onClick = { onOpenPage(SonoraLogic.NavPage.Movies) },
                    ) {
                        Text("See all", color = So.Accent)
                    }
                }
            }
            val movieList = movies
            when {
                movieList == null -> item {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        repeat(3) {
                            ShimmerBox(
                                modifier = Modifier.weight(1f),
                                height = 160.dp,
                            )
                        }
                    }
                }
                movieList.isEmpty() -> item {
                    Text(
                        "Tap See all or pull to refresh to load movies",
                        color = So.Muted,
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
                else -> item {
                    FadeInSection {
                        MovieCarousel(movieList.filter { !it.isPrivate }, onOpen = { ui.onAlbum(it) })
                    }
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
    }

    // v1.1.9: create flow for the Home section's New button — the
    // SHARED themed CreatePlaylistDialog (Sheets.kt), the same
    // component Library and Add-to-Playlist use. The stock
    // AlertDialog it replaces rendered its buttons in Material-
    // default green under the user's amber accent.
    if (createPlaylistOpen) {
        CreatePlaylistDialog(
            ui = ui,
            onDismiss = { createPlaylistOpen = false },
            onCreated = { _, _ -> createPlaylistOpen = false },
        )
    }
}

/**
 * v1.1.18 (Workstream D): one suggestion-language chip — the app's
 * FilterChip language at the user's locked compact size: 30dp
 * tall, 13sp label, 8dp corner radius. Selected = So.Accent fill +
 * So.OnAccent label; unselected = So.Elevated fill + So.Border
 * outline + So.Text label. Hand-rolled (rather than Material3
 * FilterChip) because the locked size sits below FilterChip's
 * minimum height/padding envelope.
 */
@Composable
private fun LanguageChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.height(30.dp)
            .clip(RoundedCornerShape(50))
            .background(if (selected) So.Accent else So.SurfaceGlass)
            .then(
                if (selected) Modifier
                else Modifier.border(1.dp, So.GlassBorder, RoundedCornerShape(50)),
            )
            .clickable { onClick() }
            .padding(horizontal = 12.dp),
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
        Text(
            label,
            color = if (selected) So.OnAccent else So.Text,
            style = TextStyle(
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun PlaylistCarousel(
    playlists: List<com.sonora.audio.data.AlbumInfo>,
    onOpen: (com.sonora.audio.data.AlbumInfo) -> Unit,
) {
    val haptic = rememberProHaptic()
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(playlists, key = { it.key }) { album ->
            GlassSurface(
                modifier = Modifier
                    .animateItem()
                    .width(148.dp)
                    .clickable {
                        haptic(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                        onOpen(album)
                    },
                shape = RoundedCornerShape(So.CardCorner),
            ) {
                Column(Modifier.padding(8.dp)) {
                    ArtworkImage(album.artworkUri, 132.dp, 10.dp)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        album.name, color = So.Text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        album.artist, color = So.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        "${album.trackCount} songs • " +
                            SonoraLogic.sourceDisplayName(album.sourceType),
                        color = So.Muted, maxLines = 1,
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun TrackCarousel(
    ui: SonoraUi,
    tracks: List<AudioTrack>,
    label: String = "",
) {
    val haptic = rememberProHaptic()
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(tracks, key = { it.id }) { track ->
            GlassSurface(
                modifier = Modifier
                    .animateItem()
                    .width(128.dp)
                    .clickable {
                        haptic(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                        ui.onPlayContext(tracks, tracks.indexOf(track), label)
                    },
                shape = RoundedCornerShape(So.CardCorner),
            ) {
                Column(Modifier.padding(8.dp)) {
                    ArtworkImage(track.artworkUri, 112.dp, 10.dp)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        track.title, color = So.Text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        track.artist, color = So.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun LocalSongSearch(ui: SonoraUi, onClose: () -> Unit) {
    val (currentId, playingNow) = ui.playingState()
    val pendingId = ui.pendingState()
    var query by rememberSaveable { mutableStateOf("") }
    androidx.activity.compose.BackHandler(enabled = true) { onClose() }
    val localResults = remember(query, ui.localTracks) {
        if (query.isBlank()) ui.localTracks
        else ui.localTracks.filter {
            com.sonora.audio.data.SonoraLogic.matches(query, it.title, it.artist, it.album)
        }
    }
    var onlineResults by remember { mutableStateOf<List<AudioTrack>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var failedSources by remember { mutableStateOf<List<String>>(emptyList()) }
    val settings = ui.settings
    LaunchedEffect(query, settings.sourceSaavn, settings.sourceArchive,
        settings.sourceAudius, settings.sourceJamendo, settings.offlineOnly) {
        onlineResults = emptyList()
        failedSources = emptyList()
        if (query.isBlank() || settings.offlineOnly) {
            searching = false
            return@LaunchedEffect
        }
        searching = true
        val order = buildList {
            if (settings.sourceSaavn) add(com.sonora.audio.data.SourceTypes.SAAVN)
            if (settings.sourceArchive) add(com.sonora.audio.data.SourceTypes.ARCHIVE)
            if (settings.sourceAudius) add(com.sonora.audio.data.SourceTypes.AUDIUS)
            if (settings.sourceJamendo && ui.repository.jamendo.isConfigured()) {
                add(com.sonora.audio.data.SourceTypes.JAMENDO)
            }
        }
        for (type in order) {
            val found = try {
                ui.repository.searchSource(type, query)
            } catch (_: Throwable) {
                emptyList()
            }
            if (found.isNotEmpty()) {
                onlineResults = com.sonora.audio.data.SonoraLogic
                    .appendUniqueSongs(onlineResults, found)
            } else {
                val status = ui.repository.statusOf(type, 0)
                if (status.contains("connection failed")) {
                    failedSources = failedSources + status
                }
            }
        }
        searching = false
    }
    val results = localResults + onlineResults
    Column(Modifier.fillMaxSize().screenEnter()) {
        GlassSurface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            shape = RoundedCornerShape(So.CardCorner),
            strong = true,
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = {
                    Text(
                        "Search songs",
                        color = So.Muted,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = {
                    IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back to home", tint = So.Text)
                    }
                },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Filled.Clear, contentDescription = "Clear search", tint = So.Muted)
                        }
                    }
                },
                singleLine = true,
                colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = androidx.compose.ui.graphics.Color.Transparent,
                    unfocusedBorderColor = androidx.compose.ui.graphics.Color.Transparent,
                    focusedTextColor = So.Text,
                    unfocusedTextColor = So.Text,
                    cursorColor = So.Accent,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (searching) {
            Text(
                "Searching online…",
                color = So.Muted,
                style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            )
        }
        failedSources.forEach { status ->
            Text(
                status,
                color = So.Muted,
                style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            )
        }
        if (results.isEmpty()) {
            Text(
                "No songs match",
                color = So.Muted,
                style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(results, key = { it.id }) { track ->
                TrackRow(
                    track = track,
                    isFavorite = track.id in ui.favorites,
                    isCurrent = track.id == currentId,
                    isPlaying = playingNow && track.id == currentId,
                    isPending = track.id == pendingId,
                    onClick = { ui.onPlay(results, results.indexOf(track)) },
                    onOptions = { ui.onOptions(track) },
                    modifier = Modifier.animateItem(),
                )
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun TrendingScreen(ui: SonoraUi, onClose: () -> Unit) {
    val (currentId, playingNow) = ui.playingState()
    val pendingId = ui.pendingState()
    var tracks by remember { mutableStateOf<List<AudioTrack>>(emptyList()) }
    var chunk by remember { mutableStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var exhausted by remember { mutableStateOf(false) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()

    suspend fun loadNext() {
        if (loading || exhausted) return
        if (ui.settings.offlineOnly || !ui.settings.sourceSaavn) {
            exhausted = true
            return
        }
        loading = true
        val recentIds = withContext(Dispatchers.IO) { ui.store.recentTrackIds(30).toSet() }
        val fresh = ui.repository.trendingChunk(chunk, recentIds = recentIds)
        tracks = com.sonora.audio.data.SonoraLogic.appendUniqueSongs(tracks, fresh)
        chunk++
        if (chunk >= ui.repository.trendingChunks()) exhausted = true
        loading = false
    }
    LaunchedEffect(Unit) { loadNext() }
    LaunchedEffect(listState, tracks.size) {
        androidx.compose.runtime.snapshotFlow {
            listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        }.collect { last ->
            if (tracks.isNotEmpty() && last >= tracks.size - 5) loadNext()
        }
    }

    androidx.activity.compose.BackHandler(enabled = true) { onClose() }
    Column(Modifier.fillMaxSize().screenEnter()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Filled.ArrowBack, contentDescription = "Back to home", tint = So.Text)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    "${SonoraLogic.suggestionLanguage(ui.settings.suggestionLanguageKey).label} Trending Songs",
                    color = So.Text, fontWeight = FontWeight.Bold,
                    style = androidx.compose.material3.MaterialTheme.typography.titleLarge,
                )
                Text(
                    "${tracks.size} songs • Online",
                    color = So.Muted,
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                )
            }
        }
        if (tracks.isEmpty() && !loading) {
            Text(
                "Trending is unavailable right now. Check your connection or the Online source toggle in Settings.",
                color = So.Muted,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            return@Column
        }
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            items(tracks, key = { it.id }) { track ->
                TrackRow(
                    track = track,
                    isFavorite = track.id in ui.favorites,
                    isCurrent = track.id == currentId,
                    isPlaying = playingNow && track.id == currentId,
                    isPending = track.id == pendingId,
                    onClick = {
                        ui.onPlayContext(
                            tracks, tracks.indexOf(track),
                            "${SonoraLogic.suggestionLanguage(ui.settings.suggestionLanguageKey).label} Trending Songs",
                        )
                    },
                    onOptions = { ui.onOptions(track) },
                    modifier = Modifier.animateItem(),
                )
            }
            item {
                Text(
                    when {
                        loading -> "Loading more…"
                        exhausted -> "End of list • ${tracks.size} songs"
                        else -> ""
                    },
                    color = So.Muted,
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                )
            }
        }
    }
}

/**
 * v1.1.11 (user order): the "All Playlists" browse page — where
 * Home's "Telugu Movie Playlists" See all now lands. Spotify /
 * Saavn-browse shape: the movie playlists lead as a card row,
 * then category tiles grouped By God / By Mood / By Era / By Type.
 * A tile's cover is its category's first playlist art and its
 * label sits BELOW the art (never painted over it — the user's
 * mood-card rule); tapping a tile opens that category's playlist
 * grid (the shared [PlaylistGridPage], via the caller's
 * onOpenCategory). Groups and categories render only when their
 * live fetch returned playlists — nothing empty is ever shown.
 * Same page discipline as every pushed screen: So tokens,
 * BackHandler, screenEnter, Scaffold insets from the caller.
 */
@Composable
private fun AllPlaylistsScreen(
    moviePlaylists: List<com.sonora.audio.data.AlbumInfo>,
    moodLists: Map<String, List<com.sonora.audio.data.AlbumInfo>>,
    categoryLists: Map<String, List<com.sonora.audio.data.AlbumInfo>>,
    onOpenPlaylist: (com.sonora.audio.data.AlbumInfo) -> Unit,
    onOpenCategory: (String) -> Unit,
    onClose: () -> Unit,
) {
    androidx.activity.compose.BackHandler(enabled = true) { onClose() }
    // (key, label, playlists) per group, in BROWSE_GROUPS order.
    val groups: List<Pair<String, List<Triple<String, String, List<com.sonora.audio.data.AlbumInfo>>>>> =
        SonoraLogic.BROWSE_GROUPS.mapNotNull { group ->
            val entries = when (group) {
                SonoraLogic.BROWSE_GROUP_MOODS -> SonoraLogic.MOODS.mapNotNull { mood ->
                    moodLists[mood.key]?.takeIf { it.isNotEmpty() }
                        ?.let { Triple(mood.key, mood.label, it) }
                }
                else -> SonoraLogic.PLAYLIST_CATEGORIES
                    .filter { it.group == group }
                    .mapNotNull { category ->
                        categoryLists[category.key]?.takeIf { it.isNotEmpty() }
                            ?.let { Triple(category.key, category.label, it) }
                    }
            }
            if (entries.isEmpty()) null else group to entries
        }
    Column(Modifier.fillMaxSize().screenEnter()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Filled.ArrowBack, contentDescription = "Back to home", tint = So.Text)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    "All Playlists",
                    color = So.Text, fontWeight = FontWeight.Bold,
                    style = androidx.compose.material3.MaterialTheme.typography.titleLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "Browse by god, mood, era and type • Online",
                    color = So.Muted,
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (moviePlaylists.isEmpty() && groups.isEmpty()) {
            Text(
                "No playlists loaded yet. Check your connection and try again.",
                color = So.Muted,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize()) {
            if (moviePlaylists.isNotEmpty()) {
                item { SectionHeader("Movie Playlists") }
                item { PlaylistCarousel(moviePlaylists, onOpen = onOpenPlaylist) }
            }
            for ((group, entries) in groups) {
                item { SectionHeader(group) }
                item {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(entries, key = { it.first }) { (key, label, lists) ->
                            GlassSurface(
                                modifier = Modifier
                                    .animateItem()
                                    .width(120.dp)
                                    .clickable { onOpenCategory(key) },
                                shape = RoundedCornerShape(So.CardCorner),
                            ) {
                                Column(Modifier.padding(8.dp)) {
                                    ArtworkImage(lists.firstOrNull()?.artworkUri, 104.dp, 10.dp)
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        label, color = So.Text, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
                                    )
                                    Text(
                                        if (lists.size == 1) "1 playlist"
                                        else "${lists.size} playlists",
                                        color = So.Muted, maxLines = 1,
                                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun MoodPlaylistsScreen(
    moodLabel: String,
    playlists: List<com.sonora.audio.data.AlbumInfo>,
    onOpenPlaylist: (com.sonora.audio.data.AlbumInfo) -> Unit,
    onClose: () -> Unit,
) {
    PlaylistGridPage(
        title = "$moodLabel Playlists",
        caption = "${playlists.size} playlists • Online",
        playlists = playlists,
        emptyMessage = "No playlists for this mood right now.",
        onOpenPlaylist = onOpenPlaylist,
        onClose = onClose,
    )
}

@Composable
private fun PlaylistGridPage(
    title: String,
    caption: String,
    playlists: List<com.sonora.audio.data.AlbumInfo>,
    emptyMessage: String,
    onOpenPlaylist: (com.sonora.audio.data.AlbumInfo) -> Unit,
    onClose: () -> Unit,
) {
    androidx.activity.compose.BackHandler(enabled = true) { onClose() }
    Column(Modifier.fillMaxSize().screenEnter()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Filled.ArrowBack, contentDescription = "Back to home", tint = So.Text)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    color = So.Text, fontWeight = FontWeight.Bold,
                    style = androidx.compose.material3.MaterialTheme.typography.titleLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    caption,
                    color = So.Muted,
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (playlists.isEmpty()) {
            Text(
                emptyMessage,
                color = So.Muted,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            return@Column
        }
        androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
            columns = androidx.compose.foundation.lazy.grid.GridCells.Fixed(So.gridColumns),
            contentPadding = PaddingValues(GridSpec.PagePadding),
            horizontalArrangement = Arrangement.spacedBy(GridSpec.ColumnSpacing),
            verticalArrangement = Arrangement.spacedBy(GridSpec.RowSpacing),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(playlists, key = { it.key }) { album ->
                GlassSurface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenPlaylist(album) },
                    shape = RoundedCornerShape(So.CardCorner),
                ) {
                    Column(Modifier.padding(8.dp)) {
                        ArtworkImageFill(album.artworkUri, 10.dp)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            album.name, color = So.Text, maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            album.artist, color = So.Muted, maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            "${album.trackCount} songs • " +
                                SonoraLogic.sourceDisplayName(album.sourceType),
                            color = So.Muted, maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MovieCarousel(
    movies: List<com.sonora.audio.data.AlbumInfo>,
    onOpen: (com.sonora.audio.data.AlbumInfo) -> Unit,
) {
    val haptic = rememberProHaptic()
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(movies, key = { it.key }) { movie ->
            GlassSurface(
                modifier = Modifier
                    .animateItem()
                    .width(148.dp)
                    .clickable {
                        haptic(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                        onOpen(movie)
                    },
                shape = RoundedCornerShape(So.CardCorner),
            ) {
                Column(Modifier.padding(8.dp)) {
                    ArtworkImage(movie.artworkUri, 132.dp, 10.dp)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        movie.name, color = So.Text, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        movieMetaLine(movie),
                        color = So.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

/** "2026 · 6 songs" — year part only when the source states it. */
private fun movieMetaLine(movie: com.sonora.audio.data.AlbumInfo): String {
    val songs = if (movie.trackCount == 1) "1 song" else "${movie.trackCount} songs"
    val base = if (movie.year > 0) "${movie.year} · $songs" else songs
    return if (movie.isPrivate) "Private · $base" else base
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun MoviesScreen(
    ui: SonoraUi,
    initial: List<com.sonora.audio.data.AlbumInfo>?,
    languageLabel: String,
    gridState: androidx.compose.foundation.lazy.grid.LazyGridState,
    onLoaded: (List<com.sonora.audio.data.AlbumInfo>) -> Unit,
    onClose: () -> Unit,
) {
    androidx.activity.compose.BackHandler(enabled = true) { onClose() }
    var movies by remember { mutableStateOf(initial) }
    var loading by remember { mutableStateOf(initial == null) }
    var refreshing by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var reloadToken by remember { mutableIntStateOf(0) }
    LaunchedEffect(reloadToken) {
        if (ui.settings.offlineOnly || !ui.settings.sourceSaavn) {
            if (movies == null) movies = emptyList()
            loading = false
            refreshing = false
            return@LaunchedEffect
        }
        if (reloadToken == 0 && initial != null) return@LaunchedEffect
        if (reloadToken == 0) loading = true
        val result = ui.repository.movies()
        movies = result
        onLoaded(result)
        loading = false
        refreshing = false
    }
    val currentYear = Calendar.getInstance().get(Calendar.YEAR)
    val shown = SonoraLogic.filterMovies(movies.orEmpty(), query)
    val groups = SonoraLogic.groupMoviesByYear(shown)
    val private = SonoraLogic.privateSongs(shown)
    Column(Modifier.fillMaxSize().screenEnter()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Filled.ArrowBack, contentDescription = "Back to home", tint = So.Text)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    "$languageLabel Movies & Private Songs",
                    color = So.Text, fontWeight = FontWeight.Bold,
                    style = androidx.compose.material3.MaterialTheme.typography.titleLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${shown.count { !it.isPrivate }} movies • ${shown.count { it.isPrivate }} private • New first • Online",
                    color = So.Muted,
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        GlassSurface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            shape = RoundedCornerShape(So.CardCorner),
            strong = true,
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = {
                    Text(
                        "Search movie name",
                        color = So.Muted,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = "Search movies", tint = So.Accent) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Filled.Clear, contentDescription = "Clear search", tint = So.Muted)
                        }
                    }
                },
                singleLine = true,
                colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = androidx.compose.ui.graphics.Color.Transparent,
                    unfocusedBorderColor = androidx.compose.ui.graphics.Color.Transparent,
                    focusedTextColor = So.Text,
                    unfocusedTextColor = So.Text,
                    cursorColor = So.Accent,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        when {
            loading && movies == null -> ShimmerList(5)
            movies.isNullOrEmpty() -> Text(
                if (!ui.settings.sourceSaavn || ui.settings.offlineOnly) {
                    "This list needs the Online source. Turn it on in Settings and check your connection."
                } else {
                    "Nothing loaded right now. Check your connection and pull to refresh."
                },
                color = So.Muted,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            shown.isEmpty() -> Text(
                "No movie matches \"$query\"",
                color = So.Muted,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            else -> {
                val pullState =
                    androidx.compose.material3.pulltorefresh.rememberPullToRefreshState()
                androidx.compose.material3.pulltorefresh.PullToRefreshBox(
                    isRefreshing = refreshing,
                    onRefresh = {
                        refreshing = true
                        reloadToken++
                    },
                    state = pullState,
                    modifier = Modifier.fillMaxSize(),
                    indicator = {
                        androidx.compose.material3.pulltorefresh.PullToRefreshDefaults.Indicator(
                            state = pullState,
                            isRefreshing = refreshing,
                            containerColor = So.SurfaceGlassStrong,
                            color = So.Accent,
                            modifier = Modifier.align(
                                androidx.compose.ui.Alignment.TopCenter,
                            ),
                        )
                    },
                ) {
                    androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                        columns = androidx.compose.foundation.lazy.grid.GridCells.Fixed(3),
                        state = gridState,
                        contentPadding = PaddingValues(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        for ((year, yearMovies) in groups) {
                            item(
                                key = "year-$year",
                                span = {
                                    androidx.compose.foundation.lazy.grid.GridItemSpan(3)
                                },
                            ) {
                                Text(
                                    when {
                                        year == currentYear -> "$year · New Releases"
                                        year > 0 -> "$year"
                                        else -> "More movies"
                                    },
                                    color = So.Text, fontWeight = FontWeight.Bold,
                                    style = androidx.compose.material3.MaterialTheme
                                        .typography.titleMedium,
                                )
                            }
                            items(yearMovies, key = { it.key }) { movie ->
                                Column(
                                    Modifier.fillMaxWidth()
                                        .clickable { ui.onAlbum(movie) },
                                ) {
                                    ArtworkImageFill(movie.artworkUri, 12.dp)
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        movie.name, color = So.Text, maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        style = androidx.compose.material3
                                            .MaterialTheme.typography.titleSmall,
                                    )
                                    Text(
                                        movieMetaLine(movie),
                                        color = So.Muted, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = androidx.compose.material3
                                            .MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                        }
                        if (private.isNotEmpty()) {
                            item(
                                key = "private-header",
                                span = {
                                    androidx.compose.foundation.lazy.grid.GridItemSpan(3)
                                },
                            ) {
                                Text(
                                    "Private Songs",
                                    color = So.Text, fontWeight = FontWeight.Bold,
                                    style = androidx.compose.material3
                                        .MaterialTheme.typography.titleMedium,
                                )
                            }
                            items(private, key = { it.key }) { movie ->
                                Column(
                                    Modifier.fillMaxWidth()
                                        .clickable { ui.onAlbum(movie) },
                                ) {
                                    ArtworkImageFill(movie.artworkUri, 12.dp)
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        movie.name, color = So.Text, maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        style = androidx.compose.material3
                                            .MaterialTheme.typography.titleSmall,
                                    )
                                    Text(
                                        movieMetaLine(movie),
                                        color = So.Muted, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = androidx.compose.material3
                                            .MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
