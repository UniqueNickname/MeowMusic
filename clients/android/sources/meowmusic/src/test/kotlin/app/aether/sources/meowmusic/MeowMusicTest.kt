package app.aether.sources.meowmusic

import app.aether.core.model.*
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request

class MeowMusicTest {
    private val artist = "00000000-0000-4000-8000-000000000001"
    private val album = "00000000-0000-4000-8000-000000000002"
    private val song = "00000000-0000-4000-8000-000000000003"
    private val api = "/music/meowmusic/v1"
    private val art = "/meowmusic/v1/albums/$album/cover"
    private val recording = """{"kind":"track","id":"$song","title":"A","durationMs":1234,"playable":true,"position":1}"""
    private val credit = """{"kind":"artist","id":"$artist","title":"B","playable":false}"""
    private val record = """{"kind":"album","id":"$album","title":"C","playable":false,"coverUrl":"$art"}"""
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val base = "http://127.0.0.1:${server.address.port}/music"
    private var saved: String? = null
    private var slot = SessionSlot(null) { saved = it }
    private var music = MeowMusic(OkHttpClient(), slot)
    private fun activate(session: Session) {
        slot = SessionSlot(session) { saved = it }
        music = MeowMusic(OkHttpClient(), slot)
    }
    private val session get() = slot.current
    @Volatile private var nextToken: String? = null
    private val client get() = OkHttpClient.Builder().addNetworkInterceptor(MediaAuthorization(slot)).build()
    private val requests = ConcurrentLinkedQueue<String>()

    @BeforeTest fun start() {
        server.createContext("/") { exchange ->
            val uri = exchange.requestURI
            val auth = exchange.requestHeaders.getFirst("X-ND-Authorization")
            val range = exchange.requestHeaders.getFirst("Range")
            requests.add("${exchange.requestMethod} $uri $auth $range")
            val body = when (uri.path) {
                "$api/health" -> null
                "/music/auth/login" -> """{"token":"session"}"""
                "$api/search" -> "[$credit,$record,$recording]"
                "$api/albums/$album" -> record.dropLast(1) + ""","related":[$credit,$recording]}"""
                "$api/artists/$artist" -> credit.dropLast(1) + ""","related":[$record,$recording]}"""
                "$api/tracks/$song" -> recording
                "$api/tracks/$album" -> recording.replace(song, album).replace("true", "false")
                else -> "data"
            }
            val code = when {
                body == null -> 204
                uri.path.startsWith(api) && auth !in setOf("Bearer session", "Bearer rotated", "Bearer image") -> 401
                range != null -> 206
                else -> 200
            }
            nextToken?.let { exchange.responseHeaders.add("X-ND-Authorization", it) }
            exchange.sendResponseHeaders(code, body?.length?.toLong() ?: -1)
            exchange.responseBody.use { it.write(body.orEmpty().toByteArray()) }
        }
        server.start()
    }

    @AfterTest fun close() = server.stop(0)

    @Test fun catalogAndMedia() = runBlocking {
        activate(music.login("$base/", "name", "password").valueOrNull()!!)
        assertFalse(session!!.encode().contains("password"))
        activate(Session.decode(session!!.encode()))
        val result = music.search("a & b").valueOrNull()!!
        assertTrue(requests.contains("GET $api/search?q=a%20%26%20b&limit=50&offset=0 Bearer session null"))
        val page = music.artist((result.items.first() as Artist).id).valueOrNull()!!
        val id = page.sections.flatMap { it.items }.filterIsInstance<Album>().single().id
        val release = music.album(id).valueOrNull()!!
        assertEquals(artist, release.album.artists.single().id?.key)
        val track = release.tracks.single()
        assertEquals(song, track.id.key)
        assertEquals(id, track.album?.id)
        assertEquals(1234L, track.durationMs)
        val stream = music.stream(track.id).valueOrNull()!!
        assertEquals("$base/meowmusic/v1/tracks/$song/stream", stream.url.substringBefore('#'))
        val cover = release.album.artwork.url(200)!!
        assertEquals(base + art, cover.substringBefore('#'))
        for (url in listOf(cover, stream.url)) {
            client.newCall(Request.Builder().url(url).header("Range", "bytes=10-").build()).execute().close()
        }
        assertTrue(requests.contains("GET /music$art Bearer session bytes=10-"))
        assertTrue(requests.contains("GET $api/tracks/$song/stream Bearer session bytes=10-"))
        assertFailsWith<java.io.IOException> {
            client.newCall(Request.Builder().url("$base/other").build()).execute().close()
        }
        assertIs<SourceError.NotPlayable>((music.stream(id) as Outcome.Err).error)
        Unit
    }

    @Test fun refusesMissingOrExpiredCredentials() = runBlocking {
        assertEquals(Outcome.Err(SourceError.AuthRequired), music.search("x"))
        assertIs<Outcome.Err>(music.login("http://example.org", "name", "password"))
        assertTrue(requests.isEmpty())
        nextToken = "untrusted"
        activate(Session(base, "user", "expired"))
        assertEquals(Outcome.Err(SourceError.AuthExpired), music.search("x"))
        assertNull(saved)
    }

    @Test fun rotatedTokensSurviveReloadAndLateResponses() = runBlocking {
        val original = Session(base, "name", "session")
        activate(original)
        nextToken = "rotated"
        val album = music.search("test").valueOrNull()!!.items.filterIsInstance<Album>().single()
        assertEquals(Session(base, "name", "rotated").encode(), saved)
        slot.refresh(original, "stale")
        activate(Session.decode(saved!!))
        nextToken = "Bearer image"
        val cover = album.artwork.url(200)!!
        client.newCall(Request.Builder().url(cover).build()).execute().close()
        assertTrue(requests.contains("GET /music$art Bearer rotated null"))
        val track = MediaId.of(music.id, song)
        nextToken = null
        val audio = music.stream(track).valueOrNull()!!
        nextToken = "audio"
        client.newCall(Request.Builder().url(audio.url).header("Range", "bytes=10-").build()).execute().close()
        assertTrue(requests.contains("GET $api/tracks/$song/stream Bearer image bytes=10-"))
        val beforeLogout = slot.current!!
        slot.refresh(beforeLogout, "malformed value")
        slot.close()
        slot.refresh(beforeLogout, "late")
        assertNull(slot.current)
        assertEquals(Session(base, "name", "audio").encode(), saved)
    }

    @Test fun profilesSeparateIdenticalIdsAndArtwork() = runBlocking {
        activate(Session(base, "alice", "session"))
        val active = session!!
        val track = MediaId.of(music.id, song)
        val cover = music.album(MediaId.of(music.id, album)).valueOrNull()!!.album.artwork.url(200)!!
        assertEquals(active.profile, Session(base, "alice", "other").profile)
        assertNotEquals(active.profile, Session("$base/other", "alice", "session").profile)
        assertNotEquals(active.profile, Session("https://other.invalid", "alice", "session").profile)
        activate(Session(base, "bob", "session"))
        assertNotEquals(track.source, music.id)
        val other = music.stream(MediaId.of(music.id, song)).valueOrNull()!!
        assertNotEquals("track:${track.value}", other.cacheKey)
        val otherCover = music.album(MediaId.of(music.id, album)).valueOrNull()!!.album.artwork.url(200)!!
        assertNotEquals(cover, otherCover)
        assertIs<Outcome.Err>(music.stream(track))
        assertFailsWith<java.io.IOException> {
            client.newCall(Request.Builder().url(cover).build()).execute().close()
        }
        Unit
    }
}
