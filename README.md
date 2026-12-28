# Sonora Pro

Pro edition of Sonora Audio (`com.sonora.pro`), forked from [`saitejayadav2810-cyber/sonara`](https://github.com/saitejayadav2810-cyber/sonara) so **Sonora Pro** installs cleanly side-by-side alongside **Sonora Audio** (`com.sonora.audio`).

Native Android hi-res audio player. Local-first: scans the device's
MediaStore for FLAC / WAV / ALAC / MP3 / OGG / OPUS / M4A, plays through
AndroidX Media3 (ExoPlayer) with a custom 10-band EQ + ReplayGain DSP
chain, and browses free catalogs — Internet Archive, Audius, Jamendo,
and JioSaavn — behind one unified search. Application ID `com.sonora.pro`
(Kotlin namespace `com.sonora.audio`).

**Current base version: v1.1.41-pro (versionCode 44)** — forked from v1.1.41 (versionCode 43): movie poster/year/count fix (compilation albums no longer lend their poster, year or size to movies); previous v1.1.40 (code 42) ANR fix, v1.1.39 (code 41) Home/Movies disk cache, v1.1.38 (code 40) stability/DSP/UI polish, v1.1.37 (code 39) scroll/loop/loading fixes; earlier v1.1.36 (versionCode 38) — Movies rebuilt song-first: songs fetched then classified/grouped by real movie name (From-title / album name), private songs separate section, variants merged, never 0 songs (see AUDIT_v1136.md); previous v1.1.35 (versionCode 37) — Movies & Private Songs LAST Home section, crossfade proper 6 s (see AUDIT_v1135.md); previous v1.1.34 (versionCode 36) — Movies category, Search-tap -> Trending loop fix, realtime chart trending with strict old-song drop, fingerprint duplicate elimination (see AUDIT_v1134.md); previous v1.1.33 (versionCode 35) — Phases 1–9 complete, plus the 19-point fix build, the v1.1.4 regression-fix build, the v1.1.5 playback-hardening + EQ3 Cards build, the v1.1.6 forensic bisect build, the v1.1.7 onConnect command-set fix, the v1.1.8 user-list build (Home "Your playlists", locked C3c player, redesigned Add-to-Playlist popup), the v1.1.12 stability + smoothness build, the v1.1.13 navigation hotfix, the v1.1.14 karaoke build, the v1.1.15 stable build (progressive + hardware-accelerated karaoke, mic relocated to the quality-chip row, full from-scratch audit), the v1.1.16 karaoke hotfix, the v1.1.17 stable build (tap-to-play latency, selection smoothness, karaoke removed), and the v1.1.18 stable build — Adaptive Hearing (Samsung Adapt Sound mirror: discrete-beep per-ear test, age presets, Clear/Soft, per-route profiles under the EQ) + Tone (SoundAlive's Bass–Treble and Instrument–Vocal balance dials), the Bass & Stage card removed (controls zeroed by a one-time migration), the rapid-tap playback-stuck fix (transport coalescing, generation-guarded background work, watchdog stand-down gates, settle self-check), Name Badge spacing root-cause fix + case/palette/gradient/outline/shadow/alignment/underline/opacity options + Bounce/Shimmer animations, Home suggestion-language chips (Telugu/Hindi/Tamil/English/Malayalam/Kannada/Punjabi driving every Home feed, per-language feed cache), Previous always goes to the previous song on every surface, the Search-play queue regression fixed (queue = tapped + the loaded Home trending feed), and a full cross-version regression audit — with the full sweep in AUDIT_v1118.md — plus the v1.1.22 download build: a player Download icon at the former karaoke mic spot, downloads saved to the public Music/Sonora folder so they survive uninstall, and Home's Most played rail replaced by an Offline songs rail of Sonora downloads (see Version history).
Delivered APK is debug-signed (`com.sonora.pro`, installs alongside `com.sonora.audio`).

## Build & test (manual pipeline — no Gradle in this tree)

Gradle/KSP/Hilt cannot run in the build sandbox, so this tree builds
with the established manual pipeline, same as the other apps:

```bash
VERSION_CODE=2 VERSION_NAME=1.1.0 ~/workspace/manual-build/build-sonora.sh
~/workspace/manual-build/run_tests-sonora.sh   # JUnit, pure-JVM logic
```

Pipeline: aapt2 → library R classes → kotlinc (Compose compiler
plugin) → d8 → transitive dex-closure check → apksigner (debug
keystore). Deps live in `~/workspace/manual-build/deps/` +
`deps-sonora/` (Media3 1.11.1 AARs, OkHttp 4.12.0, Guava, Palette).
A real Gradle project for GitHub Actions lives in the separate
`sonora-audio-android` tree (see "GitHub Actions build" below).

## Stack (honest)

- Kotlin + Jetpack Compose / Material 3, hand-wired DI (no Hilt).
- Media3 1.11.1: ExoPlayer + MediaSession service, `MediaController`
  in the UI process.
- Persistence: hand-written SQLite via framework `SQLiteOpenHelper`
  (no Room — KSP cannot run here). DB v2: tracks payloads, playlists,
  favorites, history, queue, EQ presets, cached-track records.
- Networking: **OkHttp + org.json** — NOT Retrofit/kotlinx-serialization
  (the serialization compiler plugin cannot run in this pipeline).
  All remote JSON is mapped by pure functions in
  `data/DtoMappers.kt`, which are unit-tested.
- Keys: `JAMENDO_CLIENT_ID` / `AUDIUS_APP_NAME` come from
  `~/workspace/sonora/local.properties` at build time and are baked
  into a generated `BuildConstants.kt`. Jamendo ships unconfigured
  (blank key) by default.

## What each phase delivered

### Phases 1–4 (v1.0.0)
MediaStore scan with format filtering, library (playlists / albums /
artists / songs / folders), Media3 playback service with queue
restore across process death, Now Playing with palette background,
seek-bar isolated in a leaf composable, sleep timer, playback speed.

### Phase 5 — Catalog sources (v1.0.0, gap-audited in v1.1.0)
- `MusicSource` interface (search / getTrending / getTrack /
  getStreamUrl / getAlbums / getArtists) implemented by LocalSource,
  ArchiveSource, AudiusSource, JamendoSource; all map to the unified
  `AudioTrack` via `DtoMappers`.
- Internet Archive: `advancedsearch.php` + `/metadata/{id}`,
  FLAC > MP3 > OGG file selection, stream URL
  `https://archive.org/download/{identifier}/{encodedFilename}`.
- Audius: host discovery from `https://api.audius.co`, hosts timed,
  fastest cached (memory + settings), failover on timeout/5xx only;
  `AUDIUS_APP_NAME` default `"SonoraAudio"`; `/v1/tracks/trending`,
  `/v1/tracks/{id}/stream`.
- Jamendo: `api.jamendo.com/v3.0/tracks/`; blank client ID = no
  network calls, no exception, empty results; Settings shows
  "API key not configured".
- JioSaavn (v1.1.2): the catalog that carries Telugu film music —
  see the v1.1.2 section below. UNOFFICIAL public API mirrors;
  may break without warning.
- `MusicRepository` merges enabled sources concurrently
  (supervisorScope + per-source runCatching + 25s timeout) — one dead
  source never blocks the others. Offline-only mode restricts the
  repository to the local source.
- UI: Home carousels "Trending on Audius", "Public Domain Classics",
  "Trending on Jamendo" (Jamendo only when a key is configured);
  Search chips All / Local / Archive / Audius / Jamendo, 400ms debounce.
- Tests: DTO mapper tests for all three sources + Audius host
  ordering / failover-status tests (see test list below).

### Phase 6 — Audiophile DSP & Equalizer (v1.1.0)
- `SonoraAudioProcessor` (Media3 `BaseAudioProcessor`) plugged into a
  custom `DefaultAudioSink` via a `DefaultRenderersFactory` override:
  10 RBJ peaking biquads (31/62/125/250/500/1k/2k/4k/8k/16k Hz,
  −12..+12 dB), PCM_16BIT + PCM_FLOAT, soft clipping, Auto-Preamp
  (pulls down by the largest positive boost). Flat settings are a
  guaranteed byte-exact pass-through.
- ReplayGain: REPLAYGAIN_TRACK_GAIN / ALBUM_GAIN / peaks parsed from
  the file itself (FLAC Vorbis comments, Ogg Vorbis, ID3v2 TXXX) by
  `TagParser`/`TagReader`; modes Off / Track / Album; peak-limited so
  gain can never push past 0 dBFS; preamp −6..+6 dB. Values also show
  in the Audio Info dialog.
- BassBoost / Virtualizer: platform effects attached ONLY in
  `onAudioSessionIdChanged` when sessionId != 0, released on session
  change and destroy. **LoudnessEnhancer is attached but deliberately
  left disabled** — gain staging lives in the PCM chain; enabling both
  would double-apply gain. Documented here rather than faked.
- `AudioRouteMonitor` (`AudioDeviceCallback`): SPEAKER /
  WIRED_HEADSET / BLUETOOTH / USB_DAC detection, per-output EQ preset
  auto-apply when the setting is on.
- EQ presets: built-ins Flat / Bass / Treble / Vocal / Rock / Jazz /
  Electronic + custom presets (name, bands, preamp, bass, virtualizer)
  persisted in SQLite.
- AutoEq import: SAF picker for standard .txt parametric profiles
  (PK/LS/HS filters + GraphicEQ lines + Preamp), converted to the
  nearest of the 10 bands. Parser is unit-tested.
- USB DAC bit-perfect (API 34+): `getDirectProfilesForAttributes`
  detection; when enabled + a direct profile exists + route is USB,
  the DSP chain bypasses and Now Playing shows a BIT-PERFECT badge.
  **Honest limit:** this is detection + full DSP bypass + badge, not a
  vendor direct-output path — ExoPlayer still renders through the
  standard audio sink.
- Crossfade 0–12s: single-player volume ramp (fade-out at track end,
  fade-in on the next); enabling it disables gapless (single-timeline
  mode), stated in the Settings copy. Skip Silence wired to
  `Player.setSkipSilenceEnabled`; Float Output wired to
  `DefaultAudioSink.setEnableFloatOutput` (applies on next app start,
  stated in the UI).
- Equalizer screen (Now Playing secondary bar + Settings): master
  switch, live route badge, bit-perfect notice, preset chips,
  save/delete custom presets, "use current preset for this output",
  10 vertical band sliders, preamp slider + Auto-Preamp switch,
  bass/virtualizer sliders, AutoEq import, Reset. All controls write
  through `DspRuntime` to the live processor and persist.

### Phase 7 — Offline caching, lyrics, details (v1.1.0)
- `CacheManager`: coroutine downloader over OkHttp (redirects
  followed — Audius), per-track progress, cancel, persisted
  `CachedTrackInfo` records. **Deviation:** WorkManager artifacts do
  not fit the manual dependency pipeline, so downloads run on a
  supervised coroutine scope instead of WorkManager; there is no
  progress notification. Only source-approved tracks cache
  (`DspLogic.cacheAllowed`: Archive always, Audius `is_downloadable`,
  Jamendo `audiodownload_allowed`, Local never — already on device).
  Wi-Fi-only setting respected. Cached tracks play from the local
  file via `PlayerController.cachedUriFor`. Library gains an
  **Offline tab** (sizes, per-track delete, clear all).
  Track options sheet gains "Save offline" / progress / remove.
- Synced lyrics: adjacent local `.lrc` file first, LRCLIB
  (`https://lrclib.net/api/get`) fallback with timeouts + runCatching;
  LRC parser unit-tested; auto-scrolling lyrics view behind the Now
  Playing lyrics toggle, current line highlighted, tap a line to seek.
- Sleep timer and playback speed verified present from v1.0.0
  (15/30/45/60 min + end-of-track; 0.5x–2.0x).
- Album / Artist detail: Palette-tinted gradient headers, Play All /
  Shuffle, tracklist, format summary (albums).
- Track Options sheet verified: Play Next, Add to Queue, Add to
  Playlist, Favorite, Save Offline (new), Go to Album, Go to Artist,
  Audio Info (now incl. ReplayGain), Share.

### Phase 8 — Settings, backup/restore, diagnostics (v1.1.0)
Every Settings section is wired to persisted state with a real effect:
- Appearance: theme (System/Dark/Light), pure-black OLED, accent
  picker (Green/Cyan/Amber/Violet/Dynamic=Material You on API 31+),
  format-badges-in-lists toggle.
- Audio Engine: float output, bit-perfect toggle, ReplayGain mode +
  preamp, gapless, crossfade chips, skip silence, default speed.
- Equalizer & Routing: open equalizer, auto-switch per output,
  auto-preamp, AutoEq import.
- Catalog Sources: per-source toggles, Jamendo "API key not
  configured" state, offline-only mode.
- Local Library: Scan Now with live progress + track count, minimum
  duration chips, ignore voice/call-folders toggle.
- Storage & Cache: Wi-Fi-only caching, stream-cache limit chips,
  live size readouts (downloads / stream cache / artwork entries),
  Clear Audio Cache + Clear Image Cache that actually clear and
  refresh the readouts. Streamed audio also goes through a Media3
  `SimpleCache` (LRU evictor) in the playback service.
- Data & Backup: Export playlists / favorites / EQ presets to JSON
  via SAF; Import via SAF (round-trip unit-tested at the logic
  layer); Clear Search History; Clear Play History.
- Diagnostics & About: in-app log viewer (`DiagLog` ring buffer)
  with Copy / Share / Clear, app version, source attributions,
  OSS licenses dialog listing the actual libraries used.

### Phase 9 — Final audit & release configuration (v1.1.0)
Spec Section 7 checklist:
- Seek-bar recomposition isolation — PASS (existing `SeekBarSection`
  leaf polls position; lyrics polling likewise isolated in
  `LyricsView`).
- audioSessionId safety — PASS (effects only constructed when
  sessionId != 0, in `onAudioSessionIdChanged`).
- MediaController future release — PASS (`PlayerController.release`
  releases the future).
- Process-death queue restore — PASS (queue + position persisted on
  track/queue change, on pause, and every 5s while playing).
- Per-source network fault isolation — PASS (repository
  supervisorScope + runCatching + timeouts per source).
- Missing-file skip + Snackbar — PASS (player error surfaces a
  message and skips).
- 48dp touch targets / TalkBack / 1.3x font — design-level PASS
  (48dp icon buttons throughout; content descriptions on icon
  actions; layouts use sp/dp and scrolling columns).
- `app/proguard-rules.pro` added (Media3 / OkHttp / org.json /
  app-package keeps). **Release configuration note: the delivered
  APK is debug-signed and R8 is not run by the manual pipeline; no
  release signing is claimed.**


## All-phases re-audit (v1.1.1, 23 Nov 2026 — verified in code, not from claims)

| Phase | Status | Notes |
| --- | --- | --- |
| 1 — Scaffold | COMPLETE | Manual-pipeline tree (aapt2/kotlinc/d8) instead of Gradle/KSP/Hilt — documented deviation; a real Gradle mirror lives in ~/workspace/sonora-audio-android. |
| 2 — Design system & navigation | COMPLETE | Spec tokens, 4 tabs, persistent mini player, shimmer/empty states. |
| 3 — Local scanner, DB & library | PARTIAL | Scanner, filters and library tabs complete; storage is hand-written SQLite instead of Room (pipeline limit). |
| 4 — Playback engine & Now Playing | COMPLETE | Float output (PlaybackService.kt:72,78), audio focus + becoming-noisy, queue persist/restore (LocalStore.saveQueue + PlayerController), seek-bar leaf isolation. Not device-tested. |
| 5 — Remote catalogs & unified search | COMPLETE (fixed in v1.1.1, extended in v1.1.2) | See the v1.1.1/v1.1.2 sections below. Five sources: Local, JioSaavn (unofficial mirrors), Archive, Audius, Jamendo. Stack is OkHttp + org.json, not Retrofit (serialization plugin cannot run in the manual pipeline). |
| 6 — DSP & equalizer | PARTIAL | Biquad EQ is in the sink chain (PlaybackService.kt:64-71) and ReplayGain gain is applied in the processor via DspRuntime; per-route presets + AutoEq complete. Bit-perfect = detection + DSP bypass + badge only; LoudnessEnhancer attached but disabled by design. |
| 7 — Caching, lyrics, details | PARTIAL | Cache files play from local path (PlayerController.cachedUriFor, PlayerController.kt:127); LRCLIB params/shape re-verified live in v1.1.1. No WorkManager: coroutine downloader, no progress notification. |
| 8 — Settings, backup, diagnostics | PARTIAL | All sections wired to real state (spot-checked: skipSilence read in PlaybackService, crossfade/gapless in PlayerController, ReplayGain mode in DspRuntime); backup JSON round-trip unit-tested. Omitted rather than faked: streaming-quality, preferred offline format, folder picker, Now Playing background style. |
| 9 — Final audit & release config | PARTIAL | Section-7 checklist walked (v1.1.0) and re-walked in v1.1.1; proguard-rules.pro present. Delivered APK is debug-signed; R8/release signing not run by the manual pipeline. |

### v1.1.2 — JioSaavn source + Telugu-first Home (23 Nov 2026)

**Why:** Archive/Audius simply do not carry commercial Telugu film
music — the user's test song ("singaari chinnadana telugu song")
exists in neither (iTunes search also returns 0). The JioSaavn
catalog does. Sonora now queries it through UNOFFICIAL public API
mirrors of the saavn.dev API. Honest status: unofficial, no
contract, mirrors die without warning — the source is
fault-isolated like every other, and streams come from JioSaavn's
own CDN (aac.saavncdn.com).

**Mirrors (live-verified 23 Nov 2026, failover in this order):**
`saavn.sumit.co` (full API), `saavn.vercel.app` (full API,
identical shapes), `saavn.dev` (returns EMPTY bodies from this
network; kept for other networks). Dead on arrival:
saavn-api.vercel.app (deployment paused), jiosaavn-api-privatecvc2
(payment required), ~8 other vercel.app guesses (404). The last
working mirror is remembered (memory + settings). A response only
counts when HTTP 2xx + non-blank + `"success":true` — a dead
mirror's empty body fails over instead of reading as "no results".
Detail routes differ per mirror family (sumit/vercel: `?id=`;
saavn.dev: `/{id}`) — both variants are tried.

**Shapes (verified live):** song objects carry `downloadUrl[]`
(12/48/96/160/320kbps) and `image[]` (50/150/500px) directly in
search results, so streams resolve at map time — the mapper always
picks the highest quality (320kbps when present) and records it in
`bitrateKbps`, which the existing format badge ("AAC • 320 kbps")
and Audio Info dialog already surface. Names arrive
HTML-entity-encoded and are decoded in the mapper. Albums via
`/api/albums?id=`, playlists via `/api/playlists?id=&limit=100`
(detail returns one page — the "Telugu 1990s" playlist yields 50
songs of its listed 100). Saavn tracks are streaming-only
(isCacheable=false — no download-permission signal exists).

**Wiring:** SaavnSource implements MusicSource; Settings toggle
"JioSaavn" (default ON, `src_saavn`); Search chip "Saavn" (second,
after All); in "All" merges Saavn leads both the track order and
the Albums/Artists sections. Telugu relevance: queries containing
"telugu" pin `language=="telugu"` results first (stable
partition, nothing dropped). Album/playlist cards route through
`albumTracksFor` (`saavn_album_*` / `saavn_playlist_*`).

**Home, Telugu-first:** new "Telugu Trending Songs" carousel
(Saavn relevance-ranked "telugu" search — the mirrors expose no
charts route; live it leads with current high-play-count hits)
right after Recently played; "Telugu Movie Playlists" now leads
with Saavn playlists (Telugu 1990s/2000s, Viral Hits, …) with
Archive/Audius as fill.

**Live proof (JVM harness, production classes, curl transport
shim as in v1.1.1):**
- `searchAll("singaari chinnadana telugu song")` = 40 tracks;
  **"Singari" is result #1**, from Saavn; per-source status
  "JioSaavn: 20 • Archive: 20".
- `searchAll("telugu songs")` = 60 tracks (Saavn 20, Archive 20,
  Audius 20).
- `searchAll("Ala Vaikunthapurramuloo")` = 35 tracks (Saavn 20),
  led by the actual film songs (Samajavaragamana, Buttabomma).
- Stream check on the mapper-produced URL: HTTP 206 Partial
  Content, `Content-Type: audio/mp4`, real MP4 bytes.
- Home: Telugu Trending = 20 tracks; Telugu Movie Playlists = 12
  cards (8 Saavn + 4 Archive); first playlist opens to 50
  playable songs.

**Other public music APIs — survey (same day, curl-verified):**

| API | Key needed | Full or preview | Top quality | Telugu catalog | Verdict |
| --- | --- | --- | --- | --- | --- |
| JioSaavn (unofficial mirrors) | No | Full | 320kbps AAC | Yes — the film catalog itself | **ADDED (v1.1.2)** |
| Deezer public API | No | **Preview only** (30s `preview` URL; `duration` is the full length but nothing else streams) | 128kbps preview | Some | Not added — previews fail the full-track gate |
| SoundCloud API | Yes (`client_id`; 401 without) | Full (for downloadable/streamable tracks) | 256kbps (Opus/AAC) | Weak | Not added — key gate |
| Spotify Web API | Yes (OAuth; 401 without) | Preview only for non-rights-holders | — | Yes | Not added — auth + previews |
| Free Music Archive | Legacy API dead (404) | — | — | — | Not added — no working public API |
| ccMixter (dig API) | No | Full (CC) | Varies | No | Not added — dig endpoint returns Not Found from this network |
| Musopen | No API exists (404) | — | — | — | Not added |

Full-stream high quality was already covered by Archive (FLAC)
and Audius; Saavn adds the missing commercial Telugu catalog.

### v1.1.1 — search & API fix round (23 Nov 2026)

**Symptom:** searching "telugu songs" on the phone returned nothing.

**Diagnosis (live, running the real source classes on the JVM):** the
public APIs are healthy — Archive advancedsearch for the app's query
returns numFound=285, Audius search returns 20 tracks, and the app's
logic returns results when calls run sequentially (Archive 10/12,
Audius 20, repository 30 tracks). The failure was structural:
`MusicRepository.searchAll` fired search + getAlbums + getArtists per
source at once, and Archive/Jamendo re-ran the FULL search inside
each of those calls (a lastQuery cache race), bursting ~39 Archive
requests (3 advancedsearch + 36 metadata) into OkHttp's 5-per-host
queue, where the 20s call timeout and the repository's 25s timeout
silently killed them; every failure was swallowed to an empty list.
On a fast desktop network this survives; on a mobile network it
returns nothing.

**Fixes:**
- Repository: ONE search per source; albums/artists derived from
  those tracks (Audius playlists/users endpoints kept — different
  content). Repository timeout raised to 40s for search.
- ArchiveSource: Mutex-guarded result cache (concurrent identical
  queries share one network pass); title-first query stages
  (title:() → full-text widening → OR keyword fallback only when both
  are empty); rows raised to 20; metadata stage bounded to 6 in
  flight with one retry per item; every drop logged to DiagLog with
  its reason (DtoMappers.archiveDropReason); lastError surfaced.
- Audius: keyword fallback for empty multi-word searches; lastError
  surfaced; playlist track listing added (/v1/playlists/{id}).
- Search UI: per-source status line ("Archive: 20 • Audius: 20 •
  Local: no results" / "connection failed") under the chips and in
  the empty state — no more silent blank results.
- Movie search: multi-song Archive items are now albums — one
  playable track per unique song (derivatives collapsed by original
  filename, best format kept). Search shows them under Albums;
  opening one lists and plays all its songs. Audius playlists from
  /v1/playlists/search appear as album cards too.
- Home: new "Telugu Movie Playlists" carousel (after Recently
  played) — Archive Telugu soundtrack/song collections (title-field
  query, downloads order, >= 3 unique songs) merged with Audius
  Telugu playlists; tap opens the full song list.
- LRCLIB re-verified live: params and the `syncedLyrics` field are
  correct as shipped.
- Live proof after fixes (JVM harness, production classes):
  archive.search("telugu songs") = 20 tracks; repository
  searchAll("telugu songs") = 40 tracks / 27 albums / 16 artists;
  archive.search("Baahubali") = 8 with the two OST albums (6 and 7
  songs) as album cards; teluguMoviePlaylists() = 12 playlists,
  first ("Telugu Old Songs-3-a") opens to 26 playable songs.
  Note: "Mayabazar" returns 0 from Archive under every query shape —
  a catalogue gap on archive.org, not an app bug.
- Harness transport note: raw JVM sockets are blocked in the build
  sandbox (other_tcp denied), so the harness ran the production
  classes over a curl-backed transport shim; query building,
  parsing, mapping, merging and concurrency under test are the
  production code paths. On-device OkHttp behaviour still needs the
  user's phone check.

## Unit tests (113, all passing)

`run_tests-sonora.sh` — JUnit 4 on the JVM. v1.1.4 additions:
context-swap planner (single-item play → album-context swap keeps
the song playing; mid-queue swap replaces only the surroundings;
identity swap; swap refused when the context misses the song or a
newer play superseded it; failed context fetch leaves the queue
untouched), swipe direction mapping (left = next, right = previous,
sub-threshold = none), force-previous index jumps (mid-queue,
first-item, repeat-all wrap, single-song, invalid inputs).
v1.1.2 additions:
Saavn song/album/playlist mappers from real live fixtures (field
mapping, HTML-entity decoding, 500px artwork pick, 320kbps stream
pick with fallback), Telugu-first partitioning, mirror ordering +
response-usability gate. v1.1.1 additions:
Archive query builder shapes, query-word sanitising, fallback
decision, derivative collapsing (unique songs), multi-file item →
album track mapping, song count + playlist threshold, drop reasons.
v1.1.0 additions:
biquad identity / centre gain / far-band, EqChain unity + boost,
soft-clip curve, auto-preamp, ReplayGain apply / peak clamp / off /
album fallback, AutoEq parametric + GraphicEQ + garbage input, LRC
parse + index, FLAC / ID3 / Ogg ReplayGain tag fixtures,
short-folder detection, cache-allowed rules, backup round-trip +
rejection, and DTO mapper tests (`mapper_audius_fullFixture`,
`mapper_audius_notDownloadable_notCacheable_andMissingIdNull`,
`mapper_jamendo_fieldsAndDownloadFlag`,
`mapper_archive_picksFlac_encodesUrl_readsDuration`,
`mapper_archive_noAudioFiles_returnsNull`). Audius failover tests
(host ordering, failover only on timeout/5xx) date from v1.0.0.

## Known limits (honest)

- Bit-perfect = detection + DSP bypass + badge, not a vendor direct
  output path (see Phase 6).
- LoudnessEnhancer attached but disabled by design (see Phase 6).
- Downloads run on coroutines, not WorkManager: no progress
  notification, and a download stops if the app process is killed.
- No folder include/exclude picker: library filtering is minimum
  duration + ignore voice/call folders + Scan Now.
- Omitted rather than faked: streaming-quality selection, preferred
  offline format (downloads are the original files), Now Playing
  background style.
- Stream-cache limit changes apply on next app start (the evictor is
  created with the player service).
- Playback, DSP audibility, route switching and downloads are NOT
  verified on a device in this environment — verified by unit tests,
  dex closure check and build only. First real check is on the
  user's phone.
- JioSaavn runs on unofficial public API mirrors: they can break
  or disappear without warning (two of five probed mirrors were
  already dead). Failover across three mirrors is built in, and a
  total Saavn outage degrades to the other sources — but there is
  no guarantee. Saavn streams are not offered for offline caching.

## Version history

### v1.1.33 (versionCode 35, 16 Dec 2026) — trending repeats and old songs fixed

Trending dedupes on normalised title alone, release
year is mapped and new songs lead while old songs are
demoted, and trending queries are re-weighted to
latest/new/chart searches with old-leaning queries in
the deep tail only. Full record in AUDIT_v1133.md.
Tests 230/230.

### v1.1.32 (versionCode 34, 16 Dec 2026) — trending rotation fix

Trending sequence now rotates daily and on every
pull-refresh (seeded shuffle, rotated queries, live year
queries, recently played demoted, day-keyed feed cache).
Full record in AUDIT_v1132.md. Tests 225/225.

### v1.1.31 (versionCode 33, 16 Dec 2026) — mega gap-fix update

Manual queue block (Play next order preserved, Add to
queue priority), shuffle bag, history Previous, buffering
stall watchdog, two stream refresh retries, queue source
labels and Playing-from context, autoplay similar at queue
end, data saver, library sort options, playback timeline.
No podcasts/audiobooks; sleep timer and speed UI excluded
by user order. Full record in AUDIT_v1131.md. Tests 222/222.

### v1.1.30 (versionCode 32, 5 Dec 2026) — Sound Tuner EQ overhaul

The first Equalizer card is replaced by Sound Tuner:
dedicated-player style profiles, Intensity, and
Bass/Mid/Treble musical controls over the 10-band engine.
EQ gates fixed so tuner, preset, and AutoEq actions are
audible; Protection headroom includes auto-preamp; Reset
all restores protection ON. Full record in
AUDIT_v1130.md. Tests 219/219.

### v1.1.29 (versionCode 31, 3 Dec 2026) — duplicate media buttons removed

The pinned Previous/Next pair on the right side of the
media card is removed; one standard Previous and one
Next remain. Full record in AUDIT_v1129.md. Tests 216/216.

### v1.1.28 (versionCode 30, 3 Dec 2026) — plain notification removed

The manual "Playback ready" foreground placeholder and the
explicit foreground-service start are removed; only the
real Media3 media notification posts, and tapping it opens
the app. Full record in AUDIT_v1128.md. Tests 216/216.

### v1.1.27 (versionCode 29, 3 Dec 2026) — stable: notch controls fix

The media notification now stays visible across track-switch
loading gaps (SHOW_NOTIFICATION_FOR_IDLE_PLAYER_ALWAYS), so
the notch/shade media controls no longer disappear when Next
is tapped. Full record in AUDIT_v1127.md. Tests 216/216.

### v1.1.26 (versionCode 28, 3 Dec 2026) — regression fix + requirements check

Restores the single-item pinned notification Previous/Next
buttons that v1.1.25 removed (background media controls
stopped appearing after that update), and adds an ENDED
recovery so a searched song continues into the next queue
song even if the timeline desynced from the queue. New
launcher logo: gold headphones with a white wave on dark
(user's pick from four options). Full requirements deviation
check in AUDIT_v1126.md — all other standing rules verified
intact. Tests 216/216.

### v1.1.25 (versionCode 27, 3 Dec 2026) — external-surface gap sweep

Five gaps of the earbud class fixed: network wake mode so
screen-off streaming cannot stall on CPU sleep; the
notification permission is now requested once on Android 13+
so the media notification and lockscreen controls can show;
play after an external stop or a finished queue prepares or
restarts instead of landing dead; the notification's pinned
custom buttons are removed (standard buttons now route
correctly in both modes, no duplicates); external controllers
get transport-only commands so nothing outside the app can
replace the queue and desync it. Full record in
AUDIT_v1125.md. Tests 215/215.

### v1.1.24 (versionCode 26, 3 Dec 2026) — earbud next/previous fix

Earbud and Bluetooth next/previous now route through the same
app logic as the on-screen buttons. Root cause: media-button
commands reached the session player directly, and in
single-item mode (gapless off or crossfade on) the one-item
timeline advertised no skip commands, so the taps were dropped
while the notification's custom buttons kept working. The
session now intercepts media-button next/previous presses,
always advertises the nav seek commands, and logs every media
button event to Diagnostics. Full record in AUDIT_v1124.md.
Tests 214/214.

### v1.1.23 (versionCode 25, 28 Nov 2026) — visible Download button + full-app customisation

The player Download icon no longer hides on Online songs: it
stays visible in a muted state, and its tap explains that Online
songs are streaming-only. Local tracks still hide the icon.
Downloads remain limited to sources with a download-permission
signal. Settings → Appearance gains nine more switches spanning
every surface: Your playlists, Trending, and Playlists by Mood
on Home; Recent searches; Artist and Duration in lists; Player
action labels; Swipe to skip; Mini-player artwork. Full record
in AUDIT_v1123.md. Tests 213/213.

### v1.1.22 (versionCode 24, 28 Nov 2026) — public downloads + player Download icon

Downloads now save to the public **Music/Sonora** folder through
MediaStore, so downloaded songs stay on the phone even if Sonora
is uninstalled; finished downloads from older versions migrate
there on first launch. The player gains a Download icon at the
former karaoke mic spot (right end of the quality-chip row): the
app's filled arrow-and-tray glyph in the player's quiet style,
with a tap-drop, a thin accent progress line while downloading,
and an accent check when done. A Wi-Fi-blocked tap now shows a
waiting state instead of failing silently. Home's Most played
rail is replaced by an **Offline songs** rail listing songs
downloaded in Sonora. Only sources that allow downloading offer
the icon; Online (Saavn) songs remain streaming-only. Settings →
Appearance gains whole-app customisation: Startup tab, Text size,
App font, Artwork shape, Bottom bar labels, Playlist grid
columns, Library opens on, and Home rail toggles (language chips,
Recently played, Offline songs, Liked Songs). Full record in
AUDIT_v1122.md. Tests 213/213.

### v1.1.21 (versionCode 23, 27 Nov 2026) — player transition and settings customization

The Now Playing screen now opens and closes with an opaque slide
instead of a cross-fade, fixing the double-exposure effect seen
when leaving the player for Home or Settings. Tab, detail, and
Settings section transitions also slide opaque panels. Settings
gains Motion style (Smooth / Reduced / Off), List density
(Comfortable / Compact), a mini-player progress toggle, and Keep
screen on while playing. Full record in AUDIT_v1121.md. Tests
205/205.

### v1.1.20 (versionCode 22, 27 Nov 2026) — stable inspection build

Stable inspection across queue handling, search lists, settings
dialogs, lazy-list identity, touch targets, and pure logic tests.
The queue now keys duplicate tracks by occurrence number, so the
same song queued twice cannot collide in the queue list. Search
chips, recent searches, genre rows, category chips, and Settings
headings use stable keys. The queue drag handle is a 48dp touch
target, the diagnostics dialog actions are less crowded, and the
recent-search clear action has a safer touch area. The locked
player design and the v1.1.7 Media3 session command fix remain
untouched. Full record in AUDIT_v1120.md. Tests 204/204.

### v1.1.19 (versionCode 21, 25 Nov 2026) — route-aware overall Equalizer gate

The Equalizer header switch is now the page-wide **overall
effects** gate for the current output route, stored per route:
**Speaker defaults OFF** (no Equalizer-page effect is heard),
while Wired, Bluetooth and USB DAC default ON. The first
Equalizer card carries its own switch for the 10-band EQ only;
the card is audible only when both switches allow it. The legacy
`eq_enabled` key remains that first-card switch, so upgrades keep
the existing card state while the new overall gate starts from
the route defaults. When overall effects are off, the 10-band
EQ/preamp, Adaptive Hearing, Tone, limiter and balance are all
bypassed in the DSP chain (settings stay saved); ReplayGain
remains separate because it lives in Settings → Playback & Audio,
not on the Equalizer page. Route changes load the new route's
overall state and log it in Diagnostics. Tests 203/203.

### v1.1.18 (versionCode 20, 24 Nov 2026) — stable build: Adaptive Hearing + Tone, stuck-bug fix, Name Badge, suggestion languages, Previous rule, Search-queue fix, full regression audit

Full record in AUDIT_v1118.md. Seven workstreams in one build,
all user-ordered the same day. **A — Adaptive Hearing + Tone**
(Samsung mirror, design approved screen-first): an Adaptive
Hearing card and a Tone card join the Equalizer page (the
**Bass & Stage card is REMOVED**; Bass boost / Virtualizer /
Crossfeed are zeroed by a one-time migration and removed from
the DSP chain; presets ignore their stored values). The hearing
test mirrors Adapt Sound: discrete ascending beeps per ear per
frequency (125–8000 Hz), "I hear it" / "Can't hear it", progress
to 100%, live per-ear curves; the profile (relative compensation,
≤ +12 dB cap, ≤ 6 dB steps) applies as a per-channel layer UNDER
the 10-band EQ, per route, with age presets (Under 30 / 30 to 60
/ Over 60), a Clear/Soft preference, and the Personalized/
Original switch as the live A/B. Tone mirrors SoundAlive: a
Bass–Treble tilt dial (pivot 900 Hz, ±8 dB) and an
Instrument–Vocal bell dial (±6 dB). Test tones play through a
dedicated MediaPlayer (never the queue, never the DSP chain the
test measures around). **B — rapid-tap stuck bug**: transport
intents coalesce through a pure BurstGate (a burst collapses to
its landing index; Diagnostics logs "transport burst: N commands
-> M dispatches (K coalesced)"), background URL refresh is
generation-guarded and per-play cancellable, the error-retry
coroutine can no longer issue ghost skips after supersession,
the watchdog stands down while commands/transitions flow, and a
1.5 s settle check re-issues prepare+play once if the player sits
IDLE with play intent after a burst. **C — Name Badge**: the
spacing defect's root cause (per-letter `letterSpacing` appended
a trailing gap after EVERY letter, the last included) is fixed
with explicit between-letter spacers; new options — text case,
five rainbow palettes + reverse, gradient direction, outline,
drop shadow, Home alignment, underline, opacity, Bounce and
Shimmer animations — all defaulting to the exact v1.1.9 M2 look.
**D — suggestion languages**: compact chips on Home (Telugu
default; Hindi, Tamil, English, Malayalam, Kannada, Punjabi)
re-aim every Home feed's queries through unit-tested templating
(Telugu output byte-identical), with a per-language feed cache
and an honest empty state. **E — Previous always goes to the
previous song** on every surface (the session player is a
ForwardingPlayer whose seekToPrevious delegates to
seekToPreviousMediaItem; the app's restart rule is deleted) — a
deliberate departure from the 3-second convention at the user's
order. **F — Search-play queue regression**: the queue tail is
now the loaded Home trending feed (language-aware), not a fresh
per-tap chunk re-fetch whose silent emptiness degraded to the
search-context fallback; one Diagnostics line per Search play
names the branch taken. **G — full cross-version regression
audit**: every locked behaviour from v1.0.0–v1.1.17 re-verified
in code (checklist in AUDIT_v1118.md); the v1.1.7 onConnect fix
is byte-untouched (git-verified). Tests 201/201.

### v1.1.17 (versionCode 19, 24 Nov 2026) — stable build: tap-to-play latency + selection smoothness + KARAOKE REMOVED

Full record in AUDIT_v1117.md. Ordered from two reports about
tapping a song in a playlist list: the song "takes time to
select", and the selection moment has "no animation effect …
looking hard, not smooth". The v1.1.7 onConnect fix is
byte-untouched. **Karaoke is REMOVED in this build** (branch
verdict folded in pre-delivery): the speed benchmark proved
30-second separation impossible on this hardware class
(fastest credible lighter model 6m44s for a 243 s song; the
shipped HQ_3 7m30s; parallel chunks zero gain + OOM), and the
user's standing rule ordered removal in that case. Deleted
end-to-end: KaraokeManager/Engine/Io/Math, the mic button +
karaoke lyrics band (chip row is chip-only, centred), the
ONNX Runtime dependency and its native libraries, the model
download machinery, Settings → Storage karaoke entries, the
Diagnostics engine self-test, and the karaokeUriFor /
source-swap hooks in PlayerController (mediaItem URI =
`SonoraLogic.playUriFor(cache, trackUri)`, regression-tested).
First launch after upgrade silently deletes the leftover
`filesDir/karaoke` directory and logs the reclaimed bytes in
Diagnostics. PlaybackSnapshot + its 250 ms poll are KEPT —
the poll now discharges the tap-to-sound instrument and the
pending-row indicator. The shuffle/repeat animations stay.

- **Latency — the tap no longer waits on the network.**
  MusicRepository now stamps every Saavn track it fetches with
  its fetch time; `refreshStreamTrack` reuses a URL inside a
  30-minute freshness window (SonoraLogic.STREAM_URL_FRESH_MS)
  with no network call. `onPlay` calls `playQueue` IMMEDIATELY
  with the list's own URLs (v1.1.9–v1.1.16 refreshed the whole
  queue first — the tap waited on the slowest mirror round
  trip); the refresh survives as a background pass applied via
  `PlayerController.applyRefreshedTracks`, and the error-time
  retry now uses a FORCED refresh so the v1.1.5 self-heal can
  never be suppressed by a young stamp. Search taps play first
  too. The next queue item's link pre-warms after every start
  and transition (`prewarmNext`).
- **Latency — fast-start buffers.** The player finally gets a
  LoadControl: 15 s / 50 s / **500 ms to first sound** /
  2 s after a rebuffer (Media3's stock 2_500 / 5_000 were
  video-sized). Values live in SonoraLogic as the tested
  BUFFER_* contract.
- **Proof instrument.** Diagnostics gains
  `tap-to-sound: Nms for <id> (tap -> first sound)` per play
  tap, discharged by the 250 ms snapshot poll.
- **Smoothness.** TrackRow answers a press with a 0.98 scale
  dip and carries a fixed 20 dp status slot (empty / pending
  spinner / playing bars, 150 ms alpha crossfade) fed by the
  new `PlayerController.pendingTrackId`; the QueueSheet row
  shows the same spinner. List rows decode artwork in a new
  ~192 px bucket instead of the 720 px hero size; detail lists
  use itemsIndexed (no per-row indexOf) and the local playlist
  detail gained animateItem parity.
- **Sweep.** AUDIT_v1117.md: C1–C6 fixed (all above), C7 moot
  after the karaoke removal, C8–C15 checked clean (restore
  path, onConnect region — zero diff, theme tokens, toggles,
  nav stacks, feed holders, cache wipe, EQ/DSP, player polls).
- Tests 170/170 (185 at the pre-verdict checkpoint − 17
  karaoke-only tests + 2 playUriFor removal-regression tests).

### v1.1.16 (versionCode 18, 24 Nov 2026) — karaoke hotfix: wrong-thread preparation crash + measured-speed rules

- **The crash (device-proven).** His v1.1.15 Diagnostics log showed
  playback fully healthy and the engine opening fine
  (`provider=XNNPACK threads=8 probe=9535ms`), then preparation
  dying a second later: `IllegalStateException: MediaController
  method is called from a wrong thread`. Root cause: v1.1.15 wired
  KaraokeManager's playhead reads straight to
  `PlayerController.currentPositionMs()` (`MediaController
  .currentPosition`) and its activation swap to
  `swapCurrentItemSource()`, and KaraokeManager runs everything on
  `Dispatchers.IO` — MediaController accepts calls only from its
  application-looper thread. The first background read (the
  progressive anchor in `separateProgressive`) threw before a
  single chunk could run; the completion swap, the auto-enable and
  the frontier watchdog were armed with the same fault.
- **The fix — no controller-shaped callbacks in karaoke code.**
  PlayerController now polls the playhead on its own
  main-dispatcher scope (250 ms) into a `StateFlow<PlaybackSnapshot>`
  (track id + position, pure data in `Models.kt`); KaraokeManager
  reads snapshots for the anchor, the progress publisher and the
  watchdog. Every activation invoke (7 sites: mic tap, activate,
  prep completion, progressive auto-enable, watchdog catch-up,
  failPrep swap-back, Settings delete) lands in the new
  `PlayerController.requestSourceSwap(trackId)`, which posts the
  currency check + swap onto the main thread — the pattern every
  other playback action in the app already uses. Preparation
  itself (download, decode, separation, file writes) holds no
  controller reference and makes no controller calls. Grep
  accounting: zero `controller` references in code anywhere in
  KaraokeManager/KaraokeEngine/KaraokeIo/KaraokeMath (comments
  only); `isTrackCurrent`/`notifyUser` were StateFlow/SharedFlow
  reads and innocent.
- **Failure logging cleaned.** The same exception was logged twice
  in v1.1.15 (once wrapped by `failPrep`, once raw by the catch).
  Now exactly one line: the user-facing message plus the real
  cause (`prepare failed for <id>: Karaoke preparation failed
  (IllegalStateException). Cause: ...`).
- **Measured speed, absorbed honestly.** His Diagnostics karaoke
  test reported `PASS — provider XNNPACK (8 threads), one silent
  chunk inferred in 9975 ms` — ~8–10 s per chunk against 4.44 s
  of new audio per chunk step ≈ **0.5x realtime, slower than
  playback**. The v1.1.15 estimate (karaoke-ready in 15–45 s,
  frontier outruns the playhead) is **superseded by this
  measurement**. New rules: mid-preparation switch-on requires a
  MEASURED rolling rate above realtime (`ChunkRateTracker` over
  `KaraokeEngine.lastRunMs`; `KaraokeMath.karaokeReady` rate
  gate) — at or below realtime the track becomes ready at
  completion; the watchdog semantics are unchanged. The mic
  button's progress now carries an **honest ETA** (chunks left ×
  rolling measured chunk time, e.g. "~6 min left", updated as
  chunks land, absent until the first chunk is measured).
  Per-chunk timing is logged (`chunk N/total: inference=Xms
  avg=Yms rate=Zx realtime` for the first 8 chunks and every
  10th), and the Diagnostics self-test log line now also carries
  the implied ×realtime rate. PlaybackService.kt byte-untouched
  (v1.1.7 onConnect intact, tripwire in dex). Tests **182/182**
  (179 + 3: rate-gate verdicts, tracker average/rate/ETA, ETA
  formatting). APK 26,736,890 B (+4,096 vs v1.1.15, code only).

### v1.1.15 (versionCode 17, 24 Nov 2026) — stable build: karaoke speed (progressive + accelerated), mic relocation, full audit

- **Karaoke starts in seconds (progressive preparation).** v1.1.14
  separated the whole song before anything could be heard. Now the
  chunks run **playhead-first**: from the chunk covering the current
  playback position to the end of the song, then wrapping to the
  head (`KaraokeMath.progressiveRuns` over the new
  `MdxDemixer.demixRange`), written at their song offsets into a
  **pre-sized partial WAV** whose header already carries the full
  duration. Once the separated frontier runs **60 s ahead of the
  playhead** (`LEAD_WINDOW_MS`), the track is karaoke-ready and
  switches on while the rest separates in the background. A
  **frontier watchdog** swaps back to the original source if the
  playhead leaves the separated region or comes within 8 s of the
  frontier (seek or a slow device), and the pending auto-enable
  **rejoins on its own** when the lead is re-established or
  preparation completes — never silence, never a stall. When all
  chunks land, the partial is finalized exactly as v1.1.14 (0.9
  peak cap at AAC encode; WAV fallback) and replaced by the
  finished file. Progress stays real: chunks done/total plus the
  frontier and ready verdict in `PrepState.Separating`.
- **Hardware acceleration.** The ONNX session is created with the
  first execution provider that survives session creation **and a
  probe inference**: **XNNPACK → NNAPI → CPU**, intra-op threads =
  available cores (2..8). Every inference is timed
  (`KaraokeEngine.lastRunMs`); Diagnostics' karaoke self-test now
  reports **which provider ran and the per-chunk milliseconds**, so
  the phone run is measurable. Host validation (desktop ORT is not
  built with XNNPACK/NNAPI, so the chain fell through to CPU
  exactly as designed, logging both refusals): shipped engine vs
  the v1.1.14 configuration on real song chunks correlated at
  **1.0**, ~7.7 s/chunk on the throttled sandbox CPU either way.
  Phone estimate (accelerated, unmeasured until his phone runs
  it): ~1–3 s/chunk → karaoke-ready in roughly 15–45 s, a full
  4-minute song in ~1–3 min; CPU fallback proportionally slower.
- **Mic moved + title fixed (his v1.1.14 screenshot).** The mic
  left the title block's right edge — long artist lines ran under
  it and clipped — and now sits at the **right end of the
  quality-chip row**, same 18 dp icon and state behaviour, visible
  even when the badge toggle hides the chip. The title's marquee
  is gone: title, artist and album all take the full row width
  with a clean end-ellipsis.
- **Full audit** (`AUDIT_v1115.md`): 14 karaoke-lifecycle findings
  + player findings, all fixed — resumable model/song downloads
  (HTTP Range; .part deleted only on hash mismatch), stale
  work/partial sweep at launch (process-death leftovers), one
  15-minute duration cap on both decode paths, delete-cancels-prep,
  `.partial.wav` never listed as a finished song, play/pause pulse
  honouring the system animator scale. Nav stacks, feed retention,
  the cache-wipe fix, Settings toggles and the EQ/DSP chain were
  spot-verified clean and untouched; PlaybackService.kt (and with
  it the v1.1.7 onConnect fix) is byte-untouched. Tests **179/179**
  (174 + 5 progressive: run partition, region start, ready
  verdicts, range identity reconstruction, two-run full-song
  reconstruction). APK 26,732,794 B (+12,288 vs v1.1.14 — code
  only, no new native libs, zero .onnx bytes inside).

### v1.1.14 (versionCode 16, 24 Nov 2026) — karaoke: real on-device AI separation

- **Karaoke engine (the headline).** Centre-cancellation was demoed
  and rejected by the user as unprofessional; the shipped engine is
  the real thing: **UVR-MDX-NET-Inst_HQ_3** (the model behind the
  approved audio-separator demo of "Apudo Ipudo") running on-device
  via **ONNX Runtime Android 1.20.0**. The separation pipeline is a
  faithful Kotlin port of the audio-separator reference
  (`data/KaraokeMath.kt`): periodic-Hann STFT/iSTFT at n_fft 6144 /
  hop 1024, spectrogram packed as [L.re, L.im, R.re, R.im] over
  bins 0..3071 × 256 frames (measured ONNX input
  `[batch, 4, 3072, 256]`), model bins 0..2 zeroed exactly as the
  reference does, chunks of 261,120 samples stepped by 195,840
  (overlap 0.25) with Hann overlap-add, peak-normalise to 0.9 before
  demix and the reference's 0.9 peak cap on the finished stem. The
  port was validated on the host against the Python reference on
  the demo song: **correlation 0.9994**. The instrumental is the
  model's direct primary-stem output (the reference's compensate
  1.022 applies only to the derived vocals stem, which karaoke
  discards).
- **Prepare-once flow.** Tapping the mic on an unprepared song
  prepares it in the background: the 64 MB model downloads first
  (once ever; size + SHA-256 verified against the known file,
  Wi-Fi-only setting respected), the song is fetched (offline
  cache reused when present; streamed songs are downloaded into
  app-private storage), decoded to 44.1 kHz stereo, separated with
  **real per-chunk progress**, and stored as an AAC (256 kbps)
  instrumental in `filesDir/karaoke/`, keyed by track id + source
  quality. The user keeps listening throughout. Mono tracks and
  unfetchable tracks fail with a plain message — nothing is faked.
  Prepared songs are listed in Settings → Storage (size, delete
  per song / all, delete model). Playback swaps to the
  instrumental at the same position; karaoke is a source swap, so
  it works with the DSP diagnostic bypass ON. The v1.1.7 onConnect
  fix is untouched.
- **Player.** A plain mic button at the title/artist block's right
  edge (the user's marked spot), 18 dp — a little smaller than
  shuffle's 20 dp — no disc, no label. Dim = not prepared,
  text-coloured = prepared, accent = ON or preparing (with a real
  progress ring), error colour = failed (tap retries). Karaoke ON
  shows a synced lyrics band (prev/current/next) under the quality
  chip; OFF removes it. No standalone Lyrics button returns.
  Shuffle performs a 300 ms twist and repeat a 300 ms full spin on
  tap (system animator scale honoured).
- **Diagnostics proof.** Settings → Diagnostics & About → "Run
  karaoke engine test" loads the packaged ONNX Runtime native
  libraries and the downloaded model and infers one silent chunk —
  the on-device proof the manual pipeline's AAR native packaging
  (arm64-v8a + armeabi-v7a `libonnxruntime.so`) actually loads.
- **APK growth is the runtime only:** 13,891,414 → 26,720,506
  bytes. The 64 MB model is NOT in the APK (reference copy kept in
  `karaoke-model/`, gitignored); it downloads on first karaoke use.
  Tests 174/174 (9 new: FFT vs first principles, STFT roundtrip,
  spec pack layout + bin zeroing, demix chunk math, identity-model
  reconstruction, resampler).

### v1.1.13 (versionCode 15, 24 Nov 2026) — navigation hotfix: ONE unified back stack per tab

- **Back from a playlist opened from All Playlists skipped the browse
  page (user's screen recording on v1.1.12).** Home → See all → All
  Playlists → "Telugu Folk Songs" → Back landed on the Home root.
  Root cause, verified in code: v1.1.12 kept TWO stacks — a root
  detail stack and a string-key `homeStack` inside HomeScreen. Opening
  the playlist pushed onto the root stack, which made the root
  AnimatedContent replace the whole tab subtree and destroy
  HomeScreen's composition; on Back, HomeScreen re-entered fresh and
  its reset `LaunchedEffect` — guarded only by `resetToken > 0`, a
  counter that stays positive forever after any earlier Home re-tap —
  wiped the restored internal stack on the return frame.
- **The fix:** internal pages (local search, trending, browse,
  category, mood) and detail pages (album, artist, playlist) are now
  entries of ONE sealed model, `SonoraLogic.NavPage`, held in a
  single ordered stack **per tab** at the app root (`tabStacks` in
  MainActivity), where neither tab switches nor the detail layer can
  destroy it. Opening anything pushes onto the owning tab's stack;
  Back (in-app arrows and system Back alike) pops exactly one entry
  and renders the new top; an empty stack renders the tab root. The
  detail layer renders only when the top entry is a detail page;
  HomeScreen receives the Home stack's top as a parameter and owns no
  stack of its own. Bottom-nav contract unchanged from v1.1.12:
  re-tap of the current tab clears that tab's stack (imperatively, at
  the root — no token effect interprets stack state anymore);
  switching tabs preserves every stack. Local-source-OFF still
  filters local detail entries out of every stack. The same
  stale-token entry flaw in Library's and Settings' reset effects is
  fixed with a last-seen-token guard. Album-track caching and the
  retained feed holders are untouched, so every Back step renders
  instantly from them.
- **Proof:** the pure stack model carries a unit test per acceptance
  chain — browse → playlist → browse → root (the video's chain),
  browse → category → playlist, mood → playlist, trending → detail,
  playlist → album/artist keeping the playlist's position, Search
  album → artist, per-tab stack independence, and the local filter
  preserving internal pages. 165/165 tests pass. Navigation only: the
  player package diff against v1.1.12 is empty and the v1.1.7
  onConnect fix is byte-for-byte untouched (tripwire string verified
  in the shipped dex).

### v1.1.12 (versionCode 14, 24 Nov 2026) — stability + smoothness: cache wipe root fix, tab-state retention, real back stack, motion layer, leftover sweep

- **Clear-cache-on-close actually clears now (user report).** Proven
  root cause, from Media3 1.11.1 bytecode: `MediaSessionService.
  onTaskRemoved` runs `if (!isPlaybackOngoing() ||
  !isAnySessionPlaying()) pauseAllPlayersAndStopSelf()`. v1.1.10's
  full-stop override stopped the player FIRST, then called super —
  super saw playback already stopped and called `stopSelf()` →
  `onDestroy` → `scope.cancel()` killed the wipe coroutine (launched
  on the service scope) before it ran. The wipe now runs on a
  dedicated `cleanupScope` that `onDestroy` never cancels; super is
  deliberately not called (documented in code); a persisted
  `cache_wipe_pending` flag makes the next launch complete an
  interrupted wipe (forcing cache-instance creation so the Cache API
  reaches the on-disk spans); and Diagnostics records the wipe with
  stream-cache bytes before → after, separately from the cacheDir
  total. Downloads are never touched. Decision logic is the pure,
  unit-tested `SonoraLogic.taskRemovedAction`.
- **Home no longer reloads on every return (user report).** Tab
  content lives in an `AnimatedContent(tab)`; Home's feed states
  were plain `remember`, so every switch destroyed and refetched
  them (blank rails, then repopulate). Feed data now lives in
  `HomeFeedState` / `SearchFeedState` holders created ONCE in
  `SonoraRoot` and passed down: teluguPlaylists, teluguTrending,
  jamendoTrending, mood/browse playlists, recent, mostPlayed, liked,
  myPlaylists + covers, refreshToken, and Home's LazyListState.
  Every Home fetch effect is stamp-guarded (source signature +
  refreshToken): a plain tab return changes neither, so no fetch
  can fire and the return frame renders the already-loaded rails
  instantly. Loading states appear only on first load after app
  open or explicit pull-to-refresh (which nulls the holder fields
  and bumps the token). Search results are holder-backed the same
  way; Library Songs/Offline keep scroll via `rememberSaveable`
  LazyListState.
- **Real per-tab back stack (user report: Back jumped flat to
  root).** The flat detail trio is replaced by a `detailStack`
  (pure model in SonoraLogic: `DetailPage` Album/Artist/Playlist,
  `stackPush` with consecutive-duplicate no-op, `stackPop`,
  `stackWithoutLocal`, `navTapResets`) owned per tab. Album,
  artist and playlist opens PUSH; in-app arrows and system Back
  pop exactly ONE level; the stack survives tab switches. Nav
  contract reconciled with the user's two orders: re-tapping the
  CURRENT tab's bottom-nav button = full reset to that tab's root
  (his v1.1.10 order); switching to a DIFFERENT tab preserves the
  chain (BUG 2/BUG 3 requirement). Home's internal pages (local
  search, trending, browse, category, mood) are a `homeStack`
  list with the same push/pop-one discipline. Album track lists
  are cached per album so a Back step renders instantly. System
  Back at a tab root (no detail open) switches to Home without
  resetting it.
- **Motion layer.** Detail layer opens/closes with fade 220 ms +
  slide (width/12) in, fade 160 ms out; Home's trending, movie-
  playlist and Jamendo items fade in once when their data lands
  (`FadeInSection`, alpha only). Tab switches (fade + horizontal
  slide 220/180) and MiniPlayer ↔ Now Playing (fade + rise
  220/160) already had transitions and are unchanged. All new
  motion honours the system animator-duration scale: at 0
  everything is instant.
- **Leftover sweep.** Removed the dead `SleepTimerSheet` UI and
  its `showSleep` state (unreachable since the v1.1.8 player
  redesign; the PlayerController sleep ENGINE stays, dormant by
  the user's own order) and the unused `Modifier.sonoraSafeArea()`
  (zero call sites since v1.1.10). Fixed two stale comments in
  NowPlayingScreen/EqualizerScreen that still credited
  sonoraSafeArea for insets (Scaffold padding since v1.1.10).
  Every Settings toggle re-verified against a live consumer
  (speed chips, wifi-only caching, bit-perfect, route EQ switch,
  short-folder ignore, cache limit, Jamendo blank-key gating,
  quality-chip toggle) — all live, none removed.
- Tests 158/158 (5 new: stack push/pop, duplicate-push no-op,
  stackWithoutLocal, navTapResets, taskRemovedAction). APK
  13,887,318 B. Drive 1Uy9CmHJb0TOMc0Zy1K_dHioTNPNAKPeK. The
  v1.1.7 onConnect fix is untouched (zero onConnect lines in the
  PlaybackService diff). Not device-tested — the phone check is
  the verdict, especially: swipe-close cache wipe, Home return
  instant rails, browse → category → playlist Back chain.

### v1.1.11 (versionCode 13, 24 Nov 2026) — grid alignment + pull-to-refresh + All Playlists browse + full-length playlists

- **Playlist grid alignment (user screenshot).** The See-all grid's
  own padding was symmetric, but each card's artwork was a FIXED
  160 dp image left-anchored inside a ~184 dp cell — the void on
  each card's right read as the whole grid shifted left (and on a
  360 dp phone the art overflowed its 158 dp cell). Now one shared
  geometry (`GridSpec` in Components.kt: 16 dp page padding both
  sides, 12 dp gutters, 2 columns) and grid artwork fills its cell
  exactly (`ArtworkImageFill`, square, fill-width). The shared
  `PlaylistGridPage` carries the fix to the movie See-all, every
  mood page and every browse-category page at once — it is the
  app's only LazyVerticalGrid (Search album/playlist results are
  full-width rows; the genre pairs are weight-based; both already
  symmetric).
- **Pull-to-refresh on Home (user order, Chrome-tab style).**
  Material3 PullToRefreshBox wraps the Home feed: a drag from the
  top bumps a refresh token keyed into EVERY Home fetch effect
  (trending carousel, movie playlists, moods, browse categories,
  Jamendo) and rescans the local library; the store-derived rails
  (recent / most-played / liked / your playlists) follow from the
  rescan. Feeds are nulled at refresh start so the accent
  indicator ends only when every feed has genuinely settled
  (30 s guard) — no spinner-only theatre.
- **All Playlists browse (user order, Spotify/Saavn-inspired).**
  The movie-playlists See all now lands on a browse page: the
  movie playlists lead, then category tiles grouped By God
  (Shiva, Vishnu, Venkateswara, Ayyappa, Ganesh, Hanuman, Krishna,
  Lakshmi, Durga, Sai Baba), By Mood (the v1.1.10 moods), By Era
  (1980s–Latest) and By Type (Viral Hits, Top 50, Item Songs,
  Romantic Hits). Each category is one live playlist search
  through the repository — concurrent, failure-isolated, deduped
  within the category; empty categories never render. A tile's
  label sits below its cover, never over it; tapping opens the
  category's grid page. Measured live at build time (sumit
  mirror, after the app's dedupe): gods 2–20 playlists each
  (Krishna 20, Ayyappa 2, the rest 7), eras 1–8, types 1–20.
- **Utmost songs per playlist (user order).** Playlist detail
  fetches used to stop at one response — and the mirrors cap one
  response at 50 songs, so longer playlists were silently
  truncated. `SaavnSource.playlistTracks` now follows the
  endpoint's 1-based `page` parameter (page 0 ≡ page 1, verified
  live on both working mirrors) in pages of 50 until a short page
  ends the list or a 500-song hard cap binds; a mid-pagination
  failure keeps the songs already loaded and notes it in
  Diagnostics. Live proof: "Retro Summer – Telugu" (search
  metadata says 60) — page 1 = 50, page 2 = 9 more, 59 loaded
  where the old code stopped at 50. The era playlists whose
  metadata claims 100 songs genuinely hold 50 (their own
  descriptions say so); they load 50/50. Play all and queue
  builds share the same fetch, so they are complete too. The
  repository timeout for this branch rose to 120 s so a long
  playlist cannot lose loaded pages to the old 40 s cap.
- **Mood cards are pure cover art (user order).** The Home mood
  card no longer paints the mood's name or a scrim over the cover
  (the printed art already says what it is, and the overlay text
  collided with it). The mood's identity lives in the tap target
  and the card's content description.

### v1.1.10 (versionCode 12, 23 Nov 2026) — navigation integrity + name badge customisation + Library restructure

- **Navigation integrity (user-reported trap, fixed centrally).**
  Detail screens are overlay state rendered above the tab content,
  and the bottom bar only ever assigned `tab = x` — tapping Home
  with a playlist open changed nothing, and no nav tap could clear
  an overlay. Now ONE handler (`onNavTap` in MainActivity) serves
  every nav item: it clears the global detail overlays (album /
  artist / playlist), collapses Now Playing / EQ, switches the
  tab, and bumps the target tab's reset token so the tab clears
  its own overlays back to its root (Home: local search, Trending,
  playlists See-all, mood page, create dialog; Library: section +
  filter; Settings: sub-screen + dialogs; Search holds no overlay
  state — its details are the global ones). The Scaffold now wraps
  EVERY root screen — Now Playing and EQ used to replace the whole
  window and swallow the bottom bar; they render inside the
  Scaffold with the bar always present, and their insets come from
  the Scaffold like every other page. Back from any detail still
  lands on the owning tab root (one level per press).
- **Recents swipe = full stop (user order).** PlaybackService
  .onTaskRemoved no longer stops only when paused: a swipe always
  stops playback, clears the session's items, removes the
  foreground notification and stops the service (the
  clear-cache-on-close wipe still runs first on its IO scope and
  stopSelf waits for it — the v1.1.9 P2-7 ordering). A swipe latch
  blocks PlayerController's disconnect auto-reconnect from
  reviving the service; the next genuine launch clears it.
  Backgrounding without a swipe (Home button, screen off) still
  keeps playing — only the swipe is the kill signal.
- **Library follows the local source + restructured.** Local
  source OFF removes the Library bottom-nav tab entirely (3 tabs
  reflow; anyone on Library lands on Home through the same
  central reset; local detail overlays clear). Local ON: Library
  is exactly two sections — Songs (every local track, fixed A→Z
  by title, in-page filter kept) and Offline (downloads, same
  A→Z order) — behind a two-chip header. The Playlists / Albums /
  Artists / Folders category pages are removed (playlists live on
  Home and in Add-to-Playlist; album/artist details remain
  reachable from Search and track options).
- **Name Badge fully customisable (Settings → Name Badge).** The
  Home header name is driven by a persisted config: editable text;
  font family (system Sans/Serif/Monospace/Cursive + bundled
  Poppins SemiBold, Pacifico, Audiowide — real TTFs in res/font,
  OFL 1.1); weight; italic; size 14–32 sp; letter spacing 0–6 sp;
  colour mode (rainbow per-letter / single / gradient / theme)
  with 12 preset swatches; glow on/off, intensity, spread, colour
  (match letters or single); animation (breathing / wave / pulse /
  none) and loop speed 1.2–5 s. A live preview of the real Home
  header is pinned at the top of the sub-screen. Defaults =
  exactly the v1.1.9 M2 look; Reset restores them.
- **Home additions.** "Telugu Movie Playlists" gains a See all
  (full fetched set as a scrollable card grid, same pattern as
  Trending's), and a "Playlists by Mood" section: Party, Chill,
  Melody, Love, Sad, Folk, Devotional, Mass / Energy — each mood
  fetched live by its own Telugu query, deduped within and across
  moods, empty moods never shown; a mood card opens that mood's
  playlist page. Both new pages are Home overlay states under the
  central nav reset.

### v1.1.9 (versionCode 11, 23 Nov 2026) — FINAL STABLE BUILD: full audit fix + UI-consistency sweep

The full-angle inspection build (AUDIT_v119.md): every P0/P1/P2
finding fixed, a whole-app UI-consistency sweep against the So
design tokens, the user's chosen I4 launcher icon, and his
screenshot-driven fixes. The v1.1.7 onConnect command-set fix is
untouched in spirit — DEFAULT_PLAYER_COMMANDS is still accepted
verbatim and the connect-time availableCommands log line remains
the regression tripwire.

- **P0-1 — zombie MediaController (the reported "background →
  reopen → nothing plays until force-stop" bug).** The service
  could be destroyed while the process lived; Media3 released the
  controller internally but the app kept the dead object and every
  tap wrote optimistic state into it. Now: a MediaController
  disconnect listener tears the zombie down (controller/future
  cleared, service-start latch cleared, _isPlaying reset), a
  central ensureConnected() keyed on the LIVE isConnected() runs
  on ON_START/ON_RESUME and inside every play path, connect()
  never early-returns on a dead non-null controller, and the
  post-tap watchdog is actionable — the pure SonoraLogic
  watchdogVerdict checks the real player 2.5 s after a tap and,
  on failure, force-reconnects and replays the tap exactly once,
  then reconciles queue/timeline state from the real player.
- **P0-2 — release() is reversible.** MainActivity.onDestroy
  (isFinishing) no longer terminally kills the process-wide
  controller; a later connect() in the same process works.
- **P0-3 — no permanent optimistic lies.** Playback state
  reconciles against the real player after commands (watchdog
  verdict + timeline reconcile on reconnect); a twice-failed tap
  rolls _isPlaying back and tells the user.
- **P1-1 — stale stream URLs.** All Saavn tracks are refreshed
  (concurrently) at play time and in restored/context queues;
  single-item starts re-resolve lazily; a playback error gets ONE
  refresh-and-retry in place before the skip.
- **P1-2 — cleared queue stays cleared.** Explicit clears (Clear
  queue, removing the last item) set a flag the persistence layer
  consumes by deleting the saved queue (LocalStore.clearQueue).
- **P1-3 — robust queue restore.** Restore is keyed on payload
  resolved AND connectedGeneration (retriggered by every
  reconnect), payload-only restores work, and the saved index is
  remapped by track ID (SonoraLogic.remapRestoredIndex) after
  unresolvable ids drop out.
- **P1-4 — search hygiene.** Results clear the moment the
  query/chip changes, assignments are generation-guarded, the
  HTTP layer is coroutine-cancellable (OkHttp Call.cancel on
  scope cancellation), and per-source status reads a search-scoped
  error snapshot instead of the shared lastError.
- **P1-5 — safe cache clear.** Settings "Clear audio cache" now
  empties the stream cache through the Cache API
  (PlaybackService.clearSharedStreamCache) — it no longer deletes
  the OPEN SimpleCache directory under the live service.
- **P1-6 — gapless/crossfade apply live.** The settings handlers
  call PlayerController.applyGaplessCrossfadeChanged(), which
  rebuilds the live timeline at the current index/position and
  re-pins the notification layout.
- **P1-7 — honest notification bridge.** The service re-applies
  the last timeline shape on recreation; unknown/unhandled custom
  commands return RESULT_ERROR_NOT_SUPPORTED (failures
  RESULT_ERROR_UNKNOWN) instead of blanket success.
- **P1-8 — main-thread relief.** Queue persistence, history
  writes, store reads and cache-size walks run on IO
  (produceState / IO launches); CacheManager keeps an in-memory
  DONE-record map; cachedTrack() is a targeted query.
- **P1-9 — artwork memory.** The artwork cache is byte-bounded
  (24 MB by byteCount, was 48 entries of any size) and decoding
  is bounds-sampled to ~720 px (SonoraLogic.artworkSampleSize).
- **P2s.** Playlist create/delete are transactional
  (createPlaylistWithTracks); the Add-to-Playlist popup has a
  submit lock (no double-tap duplicates); cheap nav/search/dialog
  state is rememberSaveable; the crossfade loop is a stored job
  cancelled on release; connect has a 10 s timeout and the
  service-start latch is set only on success; clear-on-close runs
  in the service's lifecycle scope with stopSelf deferred until
  it finishes; interrupted downloads are reconciled at startup
  (stale DOWNLOADING record + .part file). The dormant sleep
  timer was verified sound and left alone.
- **Popup input fix (user screenshot).** The Add-to-Playlist
  "New playlist name" field rendered tall with a two-line wrapped
  placeholder (Material3 does not constrain placeholders by
  singleLine). The shared PlaylistNameField is single-line with a
  non-wrapping, ellipsised "New playlist" placeholder; the same
  fix was swept across the QueueSheet save field, Home create +
  local-search fields, Library filter + create, EQ preset name
  and the Search field.
- **Shared themed CreatePlaylistDialog.** Home ＋ New, Library
  and Add-to-Playlist now share ONE create component in the
  popup's themed language (So.Surface card, 24 dp radius,
  So.Accent Create, So.Muted Cancel) — the stock AlertDialog with
  Material-default GREEN buttons is gone.
- **UI-consistency sweep.** The systemic defect: Theme.kt's
  static colour schemes hardcoded the green primary, so every
  Material-default element rendered green under any accent. The
  static schemes are now re-based on the live So tokens (primary/
  onPrimary/secondaryContainer derived from So.Accent). The Audio
  Info dialog is the reference standard: themed surface, both
  actions in So.Accent, label shortened to "Container" with a
  widened single-line label column, and all values single-line
  ellipsised (stream URL shows host + filename via shortenUrl).
  Diagnostics and Licenses dialogs themed the same way; progress
  indicators verified So.Accent.
- **App-wide insets (user screenshot: player artwork under the
  status bar).** ONE central mechanism — Modifier.sonoraSafeArea()
  (WindowInsets.systemBars) wraps the two root screens outside
  the Scaffold (Now Playing, EQ) in MainActivity; tab/detail
  screens take the Scaffold's insets; sheets/dialogs handle their
  own. The player artwork now starts BELOW the status bar, and
  the screens' old hand-added statusBarsPadding /
  navigationBarsPadding were removed (they double-padded).
  Verified page by page: Home/Search/Library/Settings tabs and
  the album/artist/playlist details + Trending + local search
  were already correct via the Scaffold; Now Playing was
  full-top (fixed); EQ had top-only hand padding and no nav-bar
  inset (normalised); Queue/Track Options/Sleep sheets and all
  dialogs were already correct.
- **Saavn brand hidden (user order).** The catalog shows as
  "Online" on every user-facing surface: player header source
  line, Search chips + per-source status lines, Home playlist
  captions + Trending subtitle and error text, album/artist card
  captions, Audio Info's Source row, and the attribution line
  (new payloads carry no brand prefix; older payloads are
  stripped at display by SonoraLogic.displayAttribution). The
  ONLY place the real name remains is Settings → Online Sources
  (the source toggle section), as the user allowed.
- **More Home content (user order).** "Telugu Movie Playlists"
  now runs a broad 12-query playlist fetch (movie/era/mood
  phrasings, concurrent, failure-isolated), content-deduped, up
  to 30 cards (was 12). "Telugu Trending Songs" merges the base
  trending search with the first two trending chunks, deduped,
  up to 50 songs (was 20); the See-all screen keeps its full
  depth. Measured live on the mirrors while building: 80 unique
  playlists across the query set and 116 unique trending songs
  in the merged feed — both caps are reached with headroom.
- **Name badge (user pick M2 "Rainbow Letters").** "Sai Teja"
  sits centred in the Home header between the greeting and the
  search icon — bare letters, no box/pill/background, at the
  greeting's headline size and weight. Each letter has its own
  colour (S red-orange → a amber → i green → T teal → e blue →
  j violet → a magenta) and its own soft glow, breathing at
  staggered phases in a continuous infinite loop (glow alpha +
  scale only). Light theme uses deeper shades + softer glow;
  with system animations disabled the letters render statically.
- **Playlists A→Z (user order).** LocalStore.playlists() — the
  single read behind Home "Your playlists", the Library Playlists
  tab and the Add-to-Playlist rows — now orders by name
  (COLLATE NOCASE), so the user's playlists are alphabetical
  everywhere at once. Playlist contents keep their own order.
- **Playlist detail: rename + restyle (user order).** The local
  playlist detail page was plain next to the online detail
  screens; it now matches AlbumDetailScreen's design language —
  blurred cover backdrop from the first track's art (dominant-
  colour gradient fallback), centred 200 dp cover, headlineSmall
  Bold name, count/formats caption, accent "▶ Play all" button +
  Shuffle — and a pencil action at the top right opens the
  shared themed RenamePlaylistDialog (single-line prefilled
  field, So.Accent Save), which updates the one store record so
  every listing shows the new name immediately. Row-level
  remove-from-playlist is unchanged.
- **Search playback continues into Trending (user order;
  supersedes v1.1.3 item 18B for the Search surface).** Tapping
  a song in Search now builds the queue as [tapped song] + the
  chunk-merged trending feed (chunks 0–3, deduped, tapped song
  removed from the trending part, cap 120) instead of the old
  search-results context queue. If trending is unavailable
  (offline / mirrors down) the old context queue remains the
  fallback. Playlist/album/Home/trending entry points keep
  their existing queues.
- **Format badges off list rows (user order).** The "M4A •
  320 kbps" badge no longer renders on any track row — the
  TrackRow call is removed, which cleans Search results, Library
  (Songs/Offline/Folders + album/artist/playlist details), Home
  search rows and Trending at once (the Queue sheet's custom rows
  never had it; Home carousels are artwork cards, badge-free).
  The format readout survives ONLY as the Now Playing quality
  chip and the Audio Info rows. The Settings toggle was
  retargeted accordingly: "Quality chip in player", default ON,
  gating the player chip. (The separate "Hi-Res FLAC" lossless-
  twin marker in Search results is a different signal and stays.)
- **Launcher icon: I4 "Waveform" (user pick).** Proper adaptive
  icon — PIL-redrawn gold-gradient waveform bars (from the
  mock's SVG geometry, inside the safe zone) as the foreground
  on the #100E0F background colour — plus legacy square/round
  mipmaps at all densities from the master art.

### v1.1.8 (versionCode 10, 23 Nov 2026) — the user's 9-point list (FIXLIST_v118 items 1–9)

Built exactly to the list the user dictated after v1.1.7 fixed
playback (confirmed working on his phone). The cinematic splash
(item 10) was dropped at his order and is NOT in this build.

- **Item 1 — "Your playlists" on Home.** A prominent section
  right under the greeting, ahead of every online section: the
  user's own locally created playlists (newest first) as cards —
  cover = first track's artwork (initial-letter tile when a
  playlist has no art yet), name + song count; tap opens the
  existing playlist detail. Empty state is one quiet hint line;
  a "＋ New" button runs the create flow from Home itself.
- **Items 2+4 — Add to Playlist in the player.** The rebuilt
  player carries the big, unmistakable full-width outlined
  "＋ Add to Playlist" button for the current track, opening the
  redesigned popup; the ⋮ overflow (Track Options sheet) keeps
  its "Add to playlist" entry, now opening the same popup.
- **Item 3 — popup redesigned.** The bare AlertDialog is a
  themed card (both modes): header naming the track, a FIXED
  create-new block at the top (styled field + Create — never
  scrolls away), playlist rows with cover thumbnails + song
  counts, and a brief "Added to …" confirmation that closes the
  popup. Back still exits one level (v1.1.4 semantics).
- **Items 5+6+7 — player removals.** The rebuilt player has NO
  Speed and NO Timer controls and NO pro features (no spectrum,
  meters, A-B, pitch, mono, route, RG). The speed/sleep engine
  code stays in PlayerController, dormant and unsurfaced (the
  MainActivity sleep-sheet wiring remains but nothing opens it).
- **Item 8 — player = locked C3c design** (mock
  `sonora-player-clean-mock/c3c-player.png`, approved by the
  user): edge-bleed artwork over the top ~49% with the header
  overlaid and a soft bottom fade (no-art placeholder shows the
  album name large, as in the mock); centred title / artist /
  album; a single pill quality chip (tap = Audio Info, as
  before; the BIT-PERFECT tag still shows when active); a thin
  seek line with elapsed/remaining on the row under it; quiet
  shuffle/repeat ends; and the play/pause as a SMALLER frosted
  glass button (62 dp, translucent, thin light border) with a
  soft pulse — two low-opacity accent halo rings + a gentle
  breathing scale while playing, perfectly still when paused.
  Accents are muted (seek fill / chip at reduced alpha) so every
  accent colour still works. Quiet action row: Like / EQ /
  Queue / Info only. ALL v1.1.4 behaviours kept: artwork swipe
  from absolute pointer positions, direction-aware artwork
  slide, scrub-on-release seek, queue/EQ/info navigation,
  status-bar insets, both themes. The PV3 layout is gone.
- **Item 9 — Like animation.** Tapping Like fires a one-shot
  ~450 ms heart pop (keyframed scale 1 → 1.45 → 0.92 → 1) with a
  six-spark burst + expanding ring; unliking gets a subtle
  shrink only. Geometry is pure (`SonoraLogic.likePopScale` /
  `likeBurstParticles`, unit-tested) and the animation fires
  only from the tap handler, never on recomposition.

Untouched, as ordered: the v1.1.7 playback/session code
(onConnect, PlayerController gates, PlaybackService), the EQ3
Cards equalizer screen and all DSP, sources, sync and Settings.
Tests 130/130 (5 new), APK 13,411,339 bytes, Drive file
1nDkcE5GCU_gRYO8G3bF4_kLDEM4A2vqZ (anyone-with-link verified,
Drive size = local size).

### v1.1.7 (versionCode 9, 23 Nov 2026) — THE playback fix: onConnect command set

The v1.1.6 bisect exonerated the DSP chain (playback stayed dead
with `[svc] sink=default-bypass`, stock sink, no effects) and
showed the session player never received a single command: no
[svc] callbacks, no heartbeat (playWhenReady never became true),
no errors. The root cause was in the session handshake, proven
from the Media3 1.11.1 bytecode:

- The deprecated synchronous `MediaSession.Callback.onConnect`
  DEFAULT (`super.onConnect`) no longer returns the real
  defaults. It returns a stub built by
  `getDeprecatedDefaultConnectionResult()`: availableSessionCommands
  = `SessionCommands.EMPTY`, availablePlayerCommands =
  **`Player.Commands.EMPTY`**, and sessionExtras carrying
  `androidx.media3.session.CALLBACK_NOT_IMPLEMENTED=true` — the
  marker that tells MediaSessionImpl to discard the stub and use
  `onConnectAsync`'s proper result (full defaults for a trusted
  controller) instead.
- The v1.1.3 item-18 augmentation overrode `onConnect`, called
  `super.onConnect`, and copied that EMPTY player-command set
  into a fresh `AcceptedResultBuilder` — which dropped the
  CALLBACK_NOT_IMPLEMENTED marker. MediaSessionImpl therefore
  treated the result as authoritative: the controller was
  ACCEPTED with zero player commands.
- MediaController gates every command method on the accepted
  `availableCommands`, and its Player methods return void — so
  `setMediaItem` / `setMediaItems` / `prepare` / `play` all
  silently no-opped. No exception, no session traffic, no player
  callbacks: every phone symptom since v1.1.3. (v1.1.2 had no
  onConnect override, took the marker path, and played fine.
  The v1.1.4/v1.1.6 "session callback re-checked, no gap" notes
  were wrong — they checked for hanging futures, not for the
  command sets.)

**Fix (PlaybackService.SessionCallback.onConnect):** the accepted
result is now built from the real defaults —
`ConnectionResult.DEFAULT_PLAYER_COMMANDS` (built by Media3 with
`addAllCommands()`: the full set) passed through untouched, and
the two notification nav commands ADDED to
`DEFAULT_SESSION_COMMANDS` (session commands only). The
try/catch fallback is a plain `ConnectionResult.accept(DEFAULT_
SESSION_COMMANDS, DEFAULT_PLAYER_COMMANDS)` — never super's stub.
onConnect also DiagLogs the accepted set (`onConnect accepted:
playerCommands=N setMediaItem=true changeItems=true prepare=true
playPause=true`).

**Rejection can no longer be silent (PlayerController):**
MediaController exposes ListenableFutures only for
sendCustomCommand/setRating, so the void Player commands are
observed equivalently: (1) at connect, a `[player]` line logs the
controller's identity hash and its live `availableCommands`
count + SET_MEDIA_ITEM / CHANGE_MEDIA_ITEMS / PREPARE /
PLAY_PAUSE booleans; (2) every play tap logs the same controller
hash plus a pre-flight check that names any missing command
(`command rejected at play tap: controller lacks …`) and shows
the user a message; (3) a log-only 2.5 s watchdog after each tap
logs `command rejected suspected: … still IDLE with 0 items` if
the issued commands never landed.

Unchanged from v1.1.6: the [svc] heartbeat, the [dsp] traps, and
the DSP bypass toggle (default OFF). **Note: the test phone
currently has the bypass ON — switch it OFF after installing
v1.1.7 to restore the EQ/DSP chain** (the chain was exonerated;
with the handshake fixed it is safe to re-enable). Tests
125/125, APK 13,386,763 bytes, Drive file
1bX5--v-Cvtzy8O9CkP8Sh2CI62w3aO3X (anyone-with-link verified).

### v1.1.6 (versionCode 8, 23 Nov 2026) — forensic bisect build (no new features)

The user's v1.1.5 Diagnostics trail was decisive: service start,
session connect, queue restore, play tap and setMediaItems+prepare+
play() ALL logged correctly — then total silence: no state change
and no error ever reached the controller-side listener, for a Saavn
stream AND for the local self-test tone alike. The break therefore
sits AFTER play(), inside the player/sink/session layer. This build
ships four instruments and nothing else:

- **[svc] in-service heartbeat.** A Player.Listener attached
  directly to the raw ExoPlayer in PlaybackService logs every
  callback (state, playWhenReady+reason, error with cause chain,
  audio session id, position discontinuities), plus a heartbeat
  every 2 s for 20 s after each play() (state, playWhenReady,
  isPlaying, position, buffered position, audio session id).
  Comparing [svc] lines against the controller trail separates
  "service player stuck" from "session not forwarding state".
- **DSP bypass toggle (the bisect).** Settings → Diagnostics &
  About → "Bypass DSP chain (diagnostic)" (default OFF, restart
  the app after changing). ON = PlaybackService builds its player
  with the default Media3 audio sink — SonoraAudioProcessor is
  never installed and the BassBoost/Virtualizer/LoudnessEnhancer
  attach is skipped. onCreate logs `[svc] sink=custom-dsp` or
  `[svc] sink=default-bypass`. Plays with bypass ON → the custom
  chain is the culprit; still silent → the chain is exonerated.
- **[dsp] processor exception traps.** Every overridable
  AudioProcessor surface of SonoraAudioProcessor (configure via
  onConfigure, queueInput, queueEndOfStream via onQueueEndOfStream,
  getOutput, isEnded, flush via onFlush, reset via onReset) logs
  the FIRST exception per method with stack lines, then rethrows —
  nothing is swallowed. configure() also logs its input/output
  formats once per track. (BaseAudioProcessor's configure/
  queueEndOfStream/flush/reset are final in Media3 1.11.1, so the
  protected hooks are the trap points.)
- **Session-callback re-check.** The v1.1.3 onConnect override
  returns super's result (augmented inside try/catch, fully
  synchronous — no future that can hang) and onCustomCommand
  always returns an immediate future, including on exceptions.
  Verdict: no gap found; left unchanged on purpose.

Behaviour with the toggle OFF and no exception occurring is
identical to v1.1.5. Tests 125/125.

### v1.1.5 (versionCode 7, 23 Nov 2026) — playback hardening, EQ3 Cards, wider Home search

The user reported v1.1.4 STILL not starting songs on his phone. An
emulator reproduction was attempted first: the sandbox AVD was in a
netd crash loop (zygote restarted 129 times — logcat in
~/workspace/sonora-repro/boot-logcat.txt); after a wipe-data relaunch
it booted healthily but too slowly to be useful, and the user
ordered the route abandoned ("go for alternatives, don't waste
time"). This build is therefore evidence-by-instrumentation instead
of evidence-by-reproduction:

- **Full-chain playback instrumentation.** Every play tap now
  leaves a step trail in the Diagnostics log: play tap (track id,
  source, queue size, connected?) → explicit service start →
  service onCreate → onGetSession → controller connected →
  setMediaItems/prepare/play() issued → every playback-state change
  (state + position) → any player error with its code name. If
  playback fails on the phone again, Settings → Diagnostics names
  the exact step that died.
- **Explicit service start.** PlayerController.connect() now starts
  PlaybackService with startForegroundService (API 26+) before
  binding; the service promotes itself immediately on that start
  (minimal notification, Media3's notification id 1001, replaced by
  the real playback notification) so the FGS deadline can never
  fire. Manifest re-verified: foregroundServiceType="mediaPlayback",
  exported service with both MediaSessionService intent actions,
  FOREGROUND_SERVICE + FOREGROUND_SERVICE_MEDIA_PLAYBACK present —
  no gaps found.
- **Saavn play-time URL refresh.** Persisted queue payloads carry
  the search-time signed CDN URL, which goes stale; the start track
  of every play (and the resume track of a restored queue) is now
  re-resolved through /api/songs/{id} before playback, with the
  stored URL kept on any failure (4 s cap). Other sources' URLs are
  stable and untouched.
- **Single-item mode advance extracted** to the pure, unit-tested
  SonoraLogic.singleModeNextIndex; a simulated tap → next → next
  session over a 3-song queue is test-proven to walk 0 → 1 → 2 →
  finished (never an empty timeline), with repeat-all wrap and
  shuffle rules covered.
- **Audio focus** verified in code: the service builds the player
  with setAudioAttributes(USAGE_MEDIA / MUSIC, handleAudioFocus =
  true); a focus denial now shows up in the new state trail instead
  of silence.
- **Playback self-test** (Settings → Diagnostics & About): plays a
  generated 3 s tone through the real chain and reports PASS/FAIL
  with the failing step in plain text. Local chain only — labelled
  as such; streaming is not faked into it. Side effect: the test
  tone appears once in play history.
- **EQ3 "Cards" equalizer** (user-picked mock): four stacked cards.
  Card 1: live frequency-response curve computed from the real
  biquad coefficients (DspLogic.responseCurveDb, unit-tested: flat
  → flat line, +10 dB @ 62 Hz peaks ≈ +10 at 62 Hz), dashed 0 dB
  reference, pill band sliders, presets, preamp. Card 2: Bass
  boost / Virtualizer (existing) + NEW Crossfeed (Meier-style,
  low-passed opposite-channel mix in the PCM stereo stage;
  separation reduction test-proven, 0% = exact identity). Card 3:
  NEW Limiter toggle (default OFF — preserves the prior sound;
  feed-forward −1 dBFS peak limiter, instant attack, release capped
  at the frame target; over-ceiling and quiet-signal tests prove
  the ceiling and the transparency) + Auto-preamp + a computed
  Headroom readout (−(preamp + max band boost + bass estimate at
  0.1 dB/%), labelled an estimate). Card 4: NEW L/R Balance (linear
  taper, centre exact, full-right silences left — tested), AutoEq
  profile state + import, per-output preset re-housed. All new
  stages bypass exactly at neutral; bit-perfect neutralises the
  whole stereo stage. NOT built from the mock: its "Output level —
  live peak meter" (no real peak feed reaches the UI; headroom is
  the honest replacement).
- **Home search widened** (user order): the greeting-line search
  now returns SONGS from every enabled source — local first
  (instant), then Saavn/Archive/Audius/Jamendo appended per source
  via the repository's existing per-source search, with item-19
  content dedupe inside the online group only (a local file and its
  online twin both stay). Songs only, as before; the visible list
  is the play queue, as before. Main Search tab untouched.

Tests: 125/125 (113 + 8 DSP/curve/stereo-stage + 4 single-mode).
APK 13,382,667 bytes, Drive file — see delivery note in the chat
(anyone-with-link verified, size matches). NOT device-verified: the
phone + the new Diagnostics trail and self-test are the check.

### v1.1.4 (versionCode 6, 23 Nov 2026) — regression fixes + PV3 player

User phone reports on v1.1.3 (23 Nov evening): songs not playing,
missing animations on some options, Back closing the app or jumping
too far, artwork swipes inverted — plus the user-picked PV3
"Immersive Tall" player mockup. All fixed in this one build.
Tests: 113/113. APK 13,353,995 bytes, Drive file
1AJcbrunXCvpedH6LiEIJ4UzKngCjxS5- (anyone-with-link verified, size
matches). Not emulator/phone tested — the user's phone is the real
check for playback handshake, UI, gestures and theme.

**(A) Playback.** Diff-audit of the whole v1.1.3 playback path
found the tap-to-play code itself intact; the structural defect
was in `PlayerController.connect()`: after a failed controller
handshake the dead `controllerFuture` was kept forever, every
later `playQueue` stashed a `pendingPlay` that could never flush,
`connect()` early-returned, and the single failure message went to
a replay-0 flow that is easily lost — app alive, nothing plays, no
visible error, exactly the reported symptom. Fixes: connect()
failure clears the future, DiagLogs the exception, shows
"Playback service unavailable — retrying" and retries with
backoff (max 5); playQueue's player calls are try/catch wrapped
(DiagLog + visible message, queue state stays truthful); the
session callback's onConnect/onCustomCommand fall back to the
Media3 defaults on any exception; onTaskRemoved no longer wipes
the stream cache while playback is live; onPlayerError DiagLogs
the error code + track id. The search context swap is now planned
by the pure `SonoraLogic.planContextSwap` (timeline edit around
the playing item, applied in a fixed op order) and refused when
the timeline no longer shows the tapped song or the context
misses it — a failed/slow fetch leaves the tapped song playing
alone, and MainActivity plays the tapped song via the simple path
FIRST, so no enhancement step can stop or clear playback. Six
state-level regression tests pin the swap machine.

**(B) Animations.** The playing-row indicator existed in v1.1.3
but no caller ever passed `isCurrent`, so list indication was
dead code: `PlayingIndicator` (3-bar equalizer, dances while
playing, rests when paused) is now wired at every TrackRow call
site (Search, Library ×5, Home ×2) and in the Queue sheet.
Root player/EQ/main transitions are an AnimatedContent
(fade + slight rise, 220/160 ms); Search results crossfade on
category switch; detail screens and Home's local search/Trending
rise-fade in on entry; the dragged queue row now lifts (shadow +
1.02 scale). Already present and kept: bottom-nav tab
AnimatedContent, mini-player play/pause Crossfade, Settings
sub-screen AnimatedContent, sheet slide-ups, dialog platform
animation, ripple on all Material/clickable controls, list
`animateItem()` placements.

**(C) Back navigation.** Two proven double-pop defects fixed:
(1) the detail BackHandler cleared album+artist+playlist states
at once — "Go to album" from an artist page stacked album over
artist, so one Back jumped past the artist page to the tab
screen; it now clears only the topmost in render order.
(2) AddToPlaylistDialog used one callback for completion and
dismissal, so Back/Cancel closed the dialog AND the options
sheet; split into onDone (add/create) vs onBack (dismiss/Cancel →
sheet only). Defence in depth: the four screen BackHandlers are
gated on sheet visibility and sheet-level handlers (options >
queue > sleep) dismiss only their sheet. Verified by code trace:
EQ/Now Playing collapse one level, Settings sub-screens return
to the Settings root, local search/Trending return to Home,
non-Home tab → Home tab, Home → exit (existing convention).

**(D) Player PV3 "Immersive Tall"** (user-picked mockup).
Artwork zone ≈51% of screen height, edge-bleed, bottom fade into
the themed background + top scrim; NOW PLAYING header (chevron,
source • album, overflow) overlaid on the art with status-bar
inset. Title/artist/quality chip under the fade; custom timeline
— slim 4 dp track, subtle buffered layer, glowing accent thumb
(halo, grows 1.3× while scrubbing), elapsed left / remaining
right inline; seek-on-release semantics identical to the old
slider, 30 dp touch target. Transport: 86 dp accent play FAB
(pulse + play/pause Crossfade), 64 dp prev/next, shuffle/repeat
at the ends. Action row pinned to the bottom edge behind a
hairline, six cells with vertical dividers: Like (heart pop) /
EQ / Queue / Speed / Timer / Info — no Lyrics, same handlers and
state as v1.1.3. Empty-queue state unchanged.

**(E) Artwork swipe directions.** v1.1.3 accumulated the
framework's drag deltas and assumed their sign; on the user's
phone the accumulated sign ran opposite, so swipe-right fired
Next and swipe-left fired Previous — and Previous carried the
">3 s in → restart first" rule, so the first left swipe only
restarted the song. Fixed: displacement is measured from
absolute pointer positions (framework-sign independent) and
mapped by the pure, unit-tested `SonoraLogic.swipeAction`
(left = NEXT, right = PREVIOUS); the swipe's previous goes
through the new `PlayerController.forcePreviousItem()`, which
jumps straight to the previous queue index
(`SonoraLogic.previousItemIndex`; wraps only under repeat-all)
and never restarts the current song. The on-screen Previous
button keeps the standard restart-first behaviour. The
direction-aware artwork slide follows the same mapping. Applied
to the full player artwork and the mini player.

### v1.1.3 (versionCode 5, 23 Nov 2026) — the 19-point fix build

Built from FIXLIST_v113.md (all points user-confirmed, items 9–19 added
from phone reports during the build). Tests: 105/105.

1. **Search Sticky Tabs** — category row (Songs/Albums/Artists/Playlists
   with counts) pinned under the source chips; the results area shows
   only the selected category; playlists split from albums by key
   prefix (`saavn_playlist_*`, `audius_playlist_*`, `archive_playlist_*`);
   per-category empty states; per-source status line kept.
2. **Home cleanup** — Quick picks, Public Domain Classics and Trending
   on Audius sections and their dead fetches removed (sources remain in
   Search/Settings).
3. **Settings chips** — chip rows are now FlowRows with single-line
   labels ("Dynamic" no longer wraps mid-word), roomier spacing.
   (Layout superseded by item 14; chip fixes remain in force.)
4. **Archive FLAC hi-res route** — FLAC STREAMINFO parsing for local
   files (sample rate + bits-per-sample) at scan time, persisted;
   Archive FLAC tracks carry real sample-rate/bit-depth when the
   metadata states them, else the fields stay unset (never invented).
   Badges and Audio Info read codec • bitrate • sample rate • bit
   depth from track fields merged with the live Media3 Format of the
   playing stream. Search marks an Archive FLAC twin "Hi-Res FLAC"
   and sorts it above lossy duplicates. **No-downsample verification
   (read in code):** the sink is `DefaultAudioSink.Builder` with
   `setEnableFloatOutput(settings.floatOutput)`, the renderers factory
   calls `setEnableAudioFloatOutput(settings.floatOutput)`, the DSP
   processor resamples only when the device requires it, and nothing
   anywhere forces 48 kHz — the sink negotiates the track's native
   sample rate.
5. **Player "Clean Pro"** — flat background (colour wash removed),
   NOW PLAYING header, 320 dp artwork, quality chip (+ BIT-PERFECT
   badge), one labelled action row: Like / EQ / Queue / Speed /
   Timer / Info. **No Lyrics button** (user order; the lyrics engine
   and data code are untouched).
6. **Queue drag-reorder** — long-press the ≡ handle on a queue row
   and drag; on release a single `moveMediaItem` applies the move so
   playback never interrupts; order persists through the existing
   queue-persistence path. Pure index math unit-tested.
7. **Animations** — AnimatedContent tab transitions (fade+slide),
   direction-aware artwork slide on track change (swipe left = next,
   right = previous on the artwork too), play/pause pulse + icon
   crossfade, mini-player crossfade, `animateItem()` placement on
   Home/Search/Library/Queue lists. 180–220 ms, no overshoot.
8. **Audio Info dialog** — unknown values are OMITTED (no "—" rows);
   URL shown as host + filename with a Copy full-URL action; sample
   rate/bit depth/channels filled from the live Format for streams;
   single-line ellipsised attribution.
9. **Saavn playlists opened empty (root cause, two layers).**
   (a) UI layer: the detail screen's remote-fetch gate covered only
   `archive_`/`audius_` keys — Saavn cards never made a network call
   and fell through to the local album filter, guaranteeing
   "0 track(s)" for EVERY Saavn playlist/album from both Home and
   Search. (b) Network layer: detail fetch accepted the first
   `success:true` mirror response even with an empty songs array,
   while mirrors provably differ (live matrix, 23 Nov 2026:
   "Telugu 1990s" 50 songs on sumit and vercel via `?id=`; path
   variant 404s; "Janapadam DJ" 36 songs on sumit vs 49 on vercel).
   Fixes: the gate covers `saavn_`; a strict detail fetch
   (`getJsonWithSongs`) tries every mirror × route variant until a
   NON-EMPTY songs array answers; response-shape-tolerant mapper
   (`saavnDetailSongs`: data.songs / data.list / bare array /
   top-level songs); a failed/empty fetch shows "Couldn't load
   songs — Retry" (never a silent 0) and logs to DiagLog; the detail
   header falls back to the card's metadata song count.
   Post-fix harness (production code): Telugu 1990s → 50 tracks,
   Janapadam DJ → 36 tracks, Ala Vaikunthapurramuloo album → 7.
10. **Library category swipe** — HorizontalPager synced both ways
    with the tab row (tap animates the pager; swipe moves the tab
    highlight). Search tabs stay tap-only per the locked mock.
11. **EQ direction + overlap** — audit verdict: slider math, RBJ
    coefficients, DF2T chain, processor wiring and BassBoost/
    Virtualizer scaling were all CORRECT (proven by new time-domain
    RMS tests through EqChain: 31 Hz +10 dB → RMS ×2.4–4.0;
    −10 dB → ×0.24–0.40). The real defects: (a) the preamp/bass/
    virtualizer sliders never marked the preset "Custom", so the
    screen could show "Flat" while a leftover −0.8 dB preamp was
    live — all three now mark Custom, and preset-apply state is a
    pure function (`DspLogic.presetState`) with Flat ≡ all zeros;
    (b) perceived inversion: auto-preamp defaults ON, so boosting a
    band cuts overall gain by the boost (anti-clipping, by design) —
    correctly gated by its toggle (tested). Equalizer and Now
    Playing (the two screens composed outside the Scaffold) got
    `statusBarsPadding()`; the EQ screen also had NO background
    painted (see item 16).
12. **Home "Liked Songs"** — fills the slot Trending on Audius
    vacated: favourites resolved local-first, most-recently-liked
    first (favourites query order preserved via LinkedHashSet),
    tap plays with the liked list as queue; empty state is one hint
    line. No network fetch.
13. **Clear cache on full close** — Settings toggle (default OFF).
    Trigger: PlaybackService.onTaskRemoved (task swiped away).
    Clears: the Media3 stream SimpleCache contents, every other
    cacheDir entry, and the in-memory artwork cache. NEVER touched:
    offline downloads (filesDir/offline_cache — a different tree),
    favourites, playlists, settings, queue persistence. Settings
    shows the live measured cache size next to the toggle. (No Coil
    in this app — artwork is a hand-rolled in-memory LruCache.)
14. **Settings restructure** — root is now 8 heading rows (Appearance,
    Playback & Audio, Equalizer, Online Sources, Library, Downloads
    & Storage, Backup & Restore, Diagnostics & About); each opens a
    sub-screen (back arrow + title, animated transition) holding
    exactly its former controls. Pure re-housing: every key, default
    and wiring verified unchanged.
15. **Home greeting search** — search icon at the right end of the
    greeting row opens a local-songs-only search over the scanned
    library (title/artist/album match); results are song rows only —
    no albums, artists or online sources regardless of toggles; tap
    plays with the filtered list as queue.
16. **Theme switching** — root cause (same class as the ReportBuddy
    fix of 22 Nov): the Equalizer screen painted NO background and
    replaces the Scaffold, so in Light mode it rendered dark text on
    the dark window background; and the window background was
    hard-coded dark with no night variant. Fixes: EQ paints
    `So.Background`; base window background is now light (#F8F9FA)
    with a `values-night` dark variant (#0B0B0F); theme/accent
    resolution extracted to pure, tested functions
    (`resolveDarkTheme`, `resolveAccentArgb` — Dynamic falls back to
    brand green when no Material You colour exists). Every screen
    audited: all paint the themed background or inherit the
    Scaffold's.
17. **Playlists, JioSaavn-style + deep Trending** — playlist/album
    detail restyled in the Saavn app's presentation language (layout
    inspiration only): blurred artwork backdrop, 200 dp cover,
    title, meta line (count • source • formats), filled Play +
    Shuffle buttons. "Telugu Trending Songs" gains See all → a
    Trending screen with load-more. The mirrors IGNORE `page`
    (verified live), so the feed paginates by query chunks: 16
    query phrasings × ~40 songs, merged and deduped. **Measured
    ceiling: 601 unique songs** (live sweep, 23 Nov 2026); the list
    ends honestly when the queries are exhausted — never fake-looped.
    Playback queues only the loaded songs.
18. **Notification Next + Search context queue** — (a) Root cause:
    with gapless OFF or crossfade ON, playback runs in single-item
    mode (timeline = ONE item, app advances manually), so ExoPlayer
    never advertises seek-to-next and Media3's default notification
    shows play/pause only. Fix: in single-item mode the session pins
    Previous/Next as session-command buttons in its custom layout
    (rendered as real notification actions by the default provider)
    and routes them to PlayerController.next()/previous() via
    NotificationNavBridge; in multi-item mode the standard buttons
    apply. (b) Search taps now play the song immediately, then swap
    in a CONTEXT queue — same album first (via the item-9-fixed
    albumTracksFor), else the artist's songs from the same source,
    else the same source's songs for the query — never the mixed
    search list. The swap edits the timeline around the playing item
    (no restart); failure falls back to same-source Songs, logged.
19. **Duplicate songs** — the same recording re-released on multiple
    Saavn entities (different ids, different covers) is now deduped
    by content: normalised title + normalised primary artist +
    duration within ±2 s (missing duration → title+artist decides).
    Normalisation drops bracketed source tags ("(From …)") and
    " - Telugu"-style suffixes but KEEPS version markers — Reprise /
    Remix / Unplugged / Acoustic / Live stay separate songs. On a
    collision the better copy wins: album id first, then bitrate,
    then first occurrence; the survivor keeps its own artwork.
    Applied to: Search All merge, Search Songs tab (searchSourceFull),
    Trending chunks + pagination merge, and the Home Trending row.


- **v1.1.2 (code 4)** — JioSaavn source (unofficial mirrors,
  320kbps full streams), Telugu-first Home (Trending Songs +
  Saavn-led Movie Playlists), Saavn search chip + Settings toggle.
  65 unit tests.
- **v1.1.1 (code 3)** — Search/API fix round: repository
  single-search-per-source, Archive title-first queries + bounded
  metadata stage + DiagLog reasons, per-source status line,
  multi-song Archive items as playable albums, Home "Telugu Movie
  Playlists" section, all-phases re-audit table. 60 unit tests.
- **v1.1.0 (code 2)** — Phases 6–9: DSP/EQ/ReplayGain/routing,
  offline caching, lyrics, detail polish, complete Settings,
  backup/restore, diagnostics, Phase 5 gap-audit (DTO mappers
  extracted + tested). 53 unit tests.
- **v1.0.0 (code 1)** — Phases 1–5: local library + playback,
  Archive/Audius/Jamendo catalogs, unified search. 24 unit tests.

## Downloads (all versions)

Every Sonora APK version that was built and delivered is attached as a
release asset on this repo's **Releases** page, one release per version
(v1.0.0 through v1.1.41). The newest release is the current build;
older releases stay available for rollback (for example v1.1.33, the
last stable build before the Movies list was added in v1.1.34).
APKs are debug-signed with the same signer across versions, so a newer
APK installs over an older one; installing an older version over a
newer one may need an uninstall first, which clears app data.

## Latest build — v1.1.41 (versionCode 43) fix points

- **Movie poster matches the movie:** compilation albums (e.g. "Prema
  Kavithalu 2026 Valentines Day Special") carry songs titled
  `(From "Peddi")`, so Peddi / Devara Part 1 / Andhra King Taluka all
  showed the compilation poster, year 2026 and 20 songs. Poster, seed
  album and year now come only from tracks whose album belongs to that
  movie; compilation artwork is never used (neutral placeholder
  instead), and a poster shared by 3+ movies is stripped.
- **Card count equals songs inside:** the seed album's tracks are
  merged into the group up front and the card count is that merged
  list's size — no more "1 song" cards opening to many songs.
- **Correct year and count:** year is the most common year among the
  movie's own tracks (never a compilation re-release year); counts are
  no longer raised from a compilation album's size.
- **v1.1.40 (code 42):** all repository/source work moved off the Main
  thread to eliminate ANR. **v1.1.39 (code 41):** persistent Home/Movies
  disk cache, faster cold start, always-visible Movies section.
  **v1.1.38 (code 40):** stability fixes, DSP optimization, UI polish.

### Previous build — v1.1.37 (versionCode 39) fix points

- **Movie-list scroll position preserved:** Hoisted `moviesGridState` in `HomeFeedState` so opening a movie and returning keeps your scroll position.
- **Playlist single-song loop fixed:** `SonoraLogic.effectivePlayerRepeatMode` keeps ExoPlayer in `REPEAT_MODE_OFF` during single-item mode (crossfade ON / gapless OFF) so `STATE_ENDED` fires and advances to the next track.
- **Faster response & ANR/Wait fix:**
  - `PlayerController.setSingleItemAndPlay` starts playback immediately when a stream URL is present and refreshes stale links in the background.
  - Enabled SQLite WAL mode, added DB v3 indexes (`history(played_at DESC)`, `playlist_tracks(playlist_id, position)`), bounded `history` to 500 rows, and batched queue payload writes in one transaction (`saveTrackPayloads`).
  - Moved synchronous `favoriteIds()` and `playlists()` / `playlistTrackIds()` reads off the main thread onto `Dispatchers.IO`.
  - Shared `Http.client` connection pool in `CacheManager`.
- **Gradle sync:** Updated `app/build.gradle.kts` to `compileSdk = 36`, `versionCode = 39`, `versionName = "1.1.37"` and `kotlin = "2.2.10"`.
- **261/261 unit tests passing** (`./gradlew testDebugUnitTest`).

### Previous build — v1.1.36 (versionCode 38) fix points

- Movies rebuilt song-first: songs are fetched first, then classified
  and grouped by real movie name (From-title / album name).
- Private songs shown in their own separate section.
- Song variants merged; movie folders never show 0 songs.
- Movies & Private Songs is the last section on Home.
- Crossfade is a proper volume slow-down at a song's ending and
  slow-up at the next song's start, default 6 seconds.
- Search tap plays the selected song first, then jumps to Trending.
- Trending is realtime chart-based, very old songs excluded, and
  duplicate songs eliminated even when picture/title/details differ.
- 260/260 unit tests passing at delivery (24 Dec 2026).

## GitHub Actions build

Public repo: `github.com/saitejayadav2810-cyber/sonora-pro`
(forked from `github.com/saitejayadav2810-cyber/sonara`).
Pushing to `main`, opening a pull request against `main`, or running the
workflow manually builds a debug APK on GitHub's runners: open the repo's
**Actions** tab → latest **Build debug APK** run → download the
**app-debug** artifact.

Secrets (optional — the build passes without them): repo
**Settings → Secrets and variables → Actions** → add
`JAMENDO_CLIENT_ID` and `AUDIUS_APP_NAME`. Locally, the same values
can go in `local.properties` (git-ignored) or environment variables;
`app/build.gradle.kts` reads them into `BuildConfig`.
