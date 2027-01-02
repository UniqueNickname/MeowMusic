package app.aether

import app.aether.core.model.CanvasProvider
import app.aether.ui.player.isVideo
import android.app.Application
import androidx.compose.runtime.mutableStateOf
import app.aether.player.PlaybackService
import app.aether.player.WidgetState
import kotlinx.coroutines.cancel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import android.app.PendingIntent
import android.content.Intent
import app.aether.core.data.DatabaseQueueStore
import app.aether.core.data.Library
import app.aether.core.data.Settings
import app.aether.core.data.SourceManager
import app.aether.core.data.db.AetherDatabase
import app.aether.core.model.MediaId
import app.aether.core.model.Outcome
import app.aether.core.model.PlayRecorder
import app.aether.core.model.QueueStore
import app.aether.core.model.Stream
import app.aether.core.model.StreamPurpose
import app.aether.core.model.Track
import app.aether.player.PlaybackConnection
import app.aether.core.data.EqualiserStore
import app.aether.core.model.EqProfile
import app.aether.core.data.PlaylistSnapshots
import app.aether.player.PlaybackEnvironment
import app.aether.player.PlaybackHost
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.drop
import app.aether.ui.common.Catalog
import app.aether.ui.common.HomeKey
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath
import java.util.concurrent.TimeUnit
import app.aether.core.lyrics.FileLyricsCache
import app.aether.core.lyrics.LyricsRepository
import app.aether.core.lyrics.LyricsChain
import app.aether.core.lyrics.LyricsRequest
import app.aether.core.lyrics.LyricsResult
import app.aether.core.lyrics.LrcWriter
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import app.aether.player.Downloads
import app.aether.sources.local.LocalSource
import app.aether.core.data.Account
import app.aether.sources.meowmusic.*
import app.aether.core.model.AlbumArtProvider
import app.aether.core.model.ArtistArtProvider
import kotlinx.coroutines.launch
import app.aether.update.UpdateCenter
import app.aether.transfer.Transfer

/** Everything the app is made of, built once. Screens reach it through `LocalContainer`. */
class Container(private val app: AetherApp, val online: Online) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val account = Account(app)
    private val slot = SessionSlot(account.session.value?.let(Session::decode), account::signIn)
    fun session() = slot.current
    val meow = MeowMusic(OkHttpClient(), slot)
    private val profile = ProfileContext(app, meow.id)

    suspend fun changeAccount(next: Session?) = app.changeAccount(this, next)

    fun replaceCredentials(next: Session?) {
        slot.close {
            if (next == null) account.signOut() else account.signIn(next.encode())
        }
        http.dispatcher.cancelAll()
    }
    val http: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .addNetworkInterceptor(MediaAuthorization(slot))
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
    val settings = Settings(profile)
    val equaliser = EqualiserStore(app, scope)
    val database = AetherDatabase.open(profile)
    val library = Library(database)
    val queueStore = DatabaseQueueStore(database)
    val environment: PlaybackEnvironment = ProfilePlayback(app, this)

    // Kept songs written out to the Music folder are AETHER's own: listed under Kept, not twice.
    val local = LocalSource(profile) { uri -> downloads.files.isKept(uri) }
    val sources = SourceManager(listOf(meow, local), primaryId = meow.id)
    val catalog = Catalog()

    /** Home's page, asked for while the opening film plays: Home finds the answer waiting. */
    fun askHomeAhead() = catalog.askAhead(HomeKey, scope) { sources.primary.home() }

    /** What each catalogue playlist holds, as last seen, for its kept songs to be found offline. */
    val snapshots = PlaylistSnapshots(profile, scope)

    val accountPlaylists by lazy { AccountPlaylists(profile, scope, account, sources, library, online, linked = { playlistSync.linkedRemotes() }) }

    /** Playlists and Liked songs kept in step with the listener's YouTube Music account, each while its sync key is on. */
    val playlistSync by lazy { PlaylistSync(profile, scope, account, sources, library, online) }
    val playback = PlaybackConnection(app, scope)

    /** Server downloads stay in the app-private Media3 store under the profile's source ID. */
    val downloads = Downloads(
        profile,
        scope,
        source = meow.id,
        lyricsOf = { t ->
            // A video is kept without words, as it plays without them.
            if (t.isVideo) null else {
                val answer = lyrics.lyrics(LyricsRequest(t.id.toString(), t.title, t.artistLine, t.album?.title, t.durationMs))
                (answer as? LyricsResult.Found)?.lyrics?.let(LrcWriter::write)
            }
        },
        coverOf = { t ->
            // Asked once, a moment's blip would leave the file without its cover for good: the full size
            // twice more after a pause, then a smaller one.
            val tries = listOfNotNull(t.artwork.url(1200), t.artwork.url(1200), t.artwork.url(1200), t.artwork.url(600))
            withContext(Dispatchers.IO) {
                var cover: ByteArray? = null
                for ((i, url) in tries.withIndex()) {
                    if (i > 0) kotlinx.coroutines.delay(1_500L * i)
                    cover = runCatching { http.newCall(Request.Builder().url(url).header("User-Agent", UserAgent).build()).await().use { r -> if (r.isSuccessful) r.body?.bytes()?.takeIf { it.isNotEmpty() && it.size < 4 * 1024 * 1024 } else null } }.getOrNull()
                    if (cover != null) break
                }
                cover
            }
        },
    ).also { it.start() }

    /** Lyrics already on the phone: a song's .lrc, the words in its file, a kept song's own. */
    val localLyrics = LocalLyrics(app, local, settings) { id -> downloads.keptFile(id) }

    /** Kept playlists and albums go on being kept: what's added to them later comes down on Wi-Fi. */
    val keepSync = KeepSync(profile, scope, sources, library, downloads, settings).also { it.start() }

    /** AETHER's own updates, from its GitHub releases (PODIUM's update check), off the main thread. */
    val updates: UpdateCenter = UpdateCenter.of(app, CoroutineScope(SupervisorJob() + Dispatchers.IO))

    /** Playlists in and out: files, public playlists' links, AETHER's own file (core:transfer). */
    val transfer by lazy { Transfer(profile, scope, library, sources, local, http, online) { updates.version } }

    // API v1 supplies static cover URLs only. Keep the existing UI fallback to the
    // cover and local lyrics without sending the listener's catalogue to other services.
    val artistArt: ArtistArtProvider = object : ArtistArtProvider {
        override fun cached(id: String) = null
        override suspend fun find(id: String, name: String, titles: Collection<String>) = null
    }
    val albumArt: AlbumArtProvider = object : AlbumArtProvider {
        override fun cachedAlbum(id: String) = null
        override suspend fun findAlbum(id: String, title: String, artist: String, artistId: String?) = null
    }
    val canvases: CanvasProvider = object : CanvasProvider {
        override fun cached(id: String, apple: Boolean) = null
        override suspend fun find(id: String, title: String, artist: String, album: String?, apple: Boolean) = null
    }
    val lyrics = LyricsRepository(
        provider = LyricsChain({ emptyList() }),
        cache = FileLyricsCache(File(profile.cacheDir, "lyrics")),
        consent = { false },
    )
}

class AetherApp : Application(), PlaybackHost, SingletonImageLoader.Factory {
    private val active = mutableStateOf<Container?>(null)
    val container: Container get() = checkNotNull(active.value)
    override val playbackEnvironment: PlaybackEnvironment get() = container.environment
    private val online by lazy { Online(this) }
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val switching = Mutex()

    // Keep the old environment installed until the service has saved its queue.
    internal suspend fun changeAccount(previous: Container, next: Session?) =
        withContext(applicationScope.coroutineContext) {
            switching.withLock {
                if (container !== previous) return@withLock
                withContext(Dispatchers.IO) { previous.replaceCredentials(next) }
                previous.playback.release()
                previous.scope.cancel()
                PlaybackService.endSession()
                WidgetState.save(this@AetherApp, WidgetState.EMPTY)
                installProfile()
                playbackEnvironment.widgetsChanged()
                applicationScope.launch(Dispatchers.IO) { AetherDatabase.closeProfile(previous.database) }
            }
        }

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    override fun onCreate() {
        super.onCreate()
        CrashNote.keep(this)
        // What's written on AETHER's pages stays on them: Android has a service that reads apps' screens
        // (content capture), and to feed it Compose walked the whole page, on the main thread, some thirty
        // times in every slide between rooms. Neither TalkBack nor autofill is part of it.
        androidx.compose.ui.contentcapture.ContentCaptureManager.isEnabled = false
        installProfile()
    }

    private fun installProfile() {
        active.value = Container(this, online)
        keepCoversOffline()
        // A widget whose cover couldn't be had is drawn again when the connection comes back (one that's whole isn't sent again).
        container.scope.launch { container.online.now.drop(1).collect { up -> if (up) app.aether.widget.MediaWidget.refresh(this@AetherApp) } }
        // Casting: the TVs on this Wi-Fi can be listed from the first screen, and AETHER's own receiver is
        // kept told what's playing.
        app.aether.player.cast.CastController.ensureStarted(this)
        app.aether.cast.CastStage(this, container).start(container.scope)
    }

    /**
     * A kept song plays without a connection, so its cover must show without one too: each kept song's
     * cover, at every size the catalogue gives, is on the phone in the image cache. Those there already are
     * left alone (every one was read and decoded again each time the app started); the rest are fetched one
     * after another while there's a connection, as files, with nothing decoded.
     */
    @OptIn(coil3.annotation.ExperimentalCoilApi::class)
    private fun keepCoversOffline() {
        container.scope.launch(Dispatchers.IO) {
            val loader = coil3.SingletonImageLoader.get(this@AetherApp)
            // On the phone, or asked for with a connection and not to be had.
            val settled = HashSet<String>()
            combine(container.downloads.entries, container.online.now) { entries, up -> entries to up }.conflate().collect { (entries, up) ->
                for (entry in entries.values) {
                    if (entry.status != Downloads.Status.Kept) continue
                    for (size in entry.track.artwork.sizes) {
                        val url = size.url
                        if (!url.startsWith("http") || url in settled) continue
                        val here = runCatching { loader.diskCache?.openSnapshot(url)?.use { true } }.getOrNull() == true
                        if (!here && !up) continue
                        if (!here) loader.execute(
                            coil3.request.ImageRequest.Builder(this@AetherApp).data(url)
                                .memoryCachePolicy(coil3.request.CachePolicy.DISABLED)
                                .decoderFactory(coil3.decode.BlackholeDecoder.Factory())
                                .build(),
                        )
                        // Lost to the connection going, it's asked for again when it's back.
                        if (here || container.online.now.value) settled += url
                    }
                }
            }
        }
    }

    // --- Artwork ---

    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
        .components {
            add(OkHttpNetworkFetcherFactory(callFactory = { okhttp3.Call.Factory { request -> container.http.newCall(request) } }))
            add(AudioArtFetcher.Factory(context))
        }
        .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.33).build() }
        .diskCache { DiskCache.Builder().directory(cacheDir.resolve("artwork").toOkioPath()).maxSizeBytes(256L * 1024 * 1024).build() }
        .crossfade(320)
        .build()
}

/** All callbacks, including delayed ones, keep the same login lifetime. */
private class ProfilePlayback(private val application: AetherApp, private val container: Container) : PlaybackEnvironment {
    // --- The engine's needs ---

    override suspend fun stream(id: MediaId, purpose: StreamPurpose, track: Track?): Outcome<Stream> =
        container.sources.stream(id, container.settings.efficient.value, purpose, track)
    override fun invalidate(id: MediaId) = container.sources.invalidate(id)
    override fun keptFile(id: MediaId): android.net.Uri? = container.downloads.keptFile(id)
    override fun knownTrack(id: MediaId): Track? = container.downloads.entries.value[id]?.track?.takeIf { it.title.isNotBlank() }
    override val profileKey: String get() = container.meow.id
    override val queueStore: QueueStore get() = container.queueStore
    override val recorder: PlayRecorder get() = container.library
    override val http: OkHttpClient get() = container.http
    override val equaliser: StateFlow<EqProfile?> get() = container.equaliser.shaping
    override val crossfadeSeconds: StateFlow<Int> get() = container.settings.crossfade
    override val automix: StateFlow<Boolean> get() = container.settings.automix
    override val replayGain: StateFlow<Int> get() = container.settings.replayGain
    override val bitPerfect: StateFlow<Boolean> get() = container.settings.bitPerfect
    override suspend fun suggestionsAfter(track: Track): List<Track> {
        val source = container.sources.of(track.id) ?: return emptyList()
        // Its radio, whatever it was chosen from: what follows a song, not the rest of its list.
        val next = source.upNext(track.copy(context = null)) as? Outcome.Ok ?: return emptyList()
        return next.value.tracks.filter { it.id != track.id }
    }
    override val lateCopies: kotlinx.coroutines.flow.Flow<MediaId> get() = container.sources.lateCopies
    override fun lateCopy(id: MediaId): Stream? = container.sources.lateCopy(id)
    override fun hearingCopy(id: MediaId, hearing: Boolean) = if (hearing) container.sources.hearing(id) else container.sources.notHearing(id)
    override fun adoptCopy(id: MediaId): Boolean = container.sources.adopt(id)
    override fun dropLateCopy(id: MediaId) = container.sources.dropLate(id)

    override fun widgetsChanged() = app.aether.widget.MediaWidget.refresh(application)

    override fun sessionActivity(): PendingIntent? = PendingIntent.getActivity(
        application,
        0,
        // On Now Playing, as a tap on the widget opens it.
        Intent(application, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(MainActivity.EXTRA_NOW_PLAYING, true),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}
