package app.aether.sources.meowmusic

import app.aether.core.model.*
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.ByteString.Companion.encodeUtf8
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

private const val API = "/meowmusic/v1"
private const val HEADER = "X-ND-Authorization"
private const val LIMIT = 50
private val TOKEN = Regex("[A-Za-z0-9._~-]+")
private val mediaPath = Regex("$API/(tracks|albums)/[a-fA-F0-9-]{36}/(cover|stream)")

class Session(val base: String, val username: String, private val token: String) {
    // The local namespace is stable across JWT renewals. The UUID remains the
    // MediaId key and is the only identifier sent in API paths.
    val profile = buildJsonArray { add(base); add(username) }.toString().encodeUtf8().sha256().hex()
    val source = "meowmusic.$profile"

    internal fun renewed(header: String): Session? {
        val raw = header.trim()
        val value = if (raw.startsWith("Bearer ", true)) raw.substringAfter(' ').trim() else raw
        if (value == token || value.equals("Bearer", true) || !TOKEN.matches(value)) return null
        return Session(base, username, value)
    }

    fun encode() = buildJsonObject {
        put("base", base)
        put("username", username)
        put("token", token)
    }.toString()

    internal fun authorize(request: Request) =
        request.newBuilder().header(HEADER, "Bearer $token").tag(Session::class.java, this).build()

    companion object {
        fun decode(raw: String): Session {
            val obj = Json.parseToJsonElement(raw).jsonObject
            return Session(obj.text("base"), obj.text("username"), obj.text("token"))
        }
    }
}

/** One login lifetime. Late responses cannot roll back a rotation or revive a closed session. */
class SessionSlot(initial: Session?, private val persist: (String) -> Unit) {
    @Volatile var current = initial
        private set

    @Synchronized fun refresh(sent: Session, header: String?) {
        if (current !== sent || header == null) return
        val updated = sent.renewed(header) ?: return
        persist(updated.encode())
        current = updated
    }

    @Synchronized fun close(replace: () -> Unit = {}) {
        replace()
        current = null
    }
}

// Run on each network exchange, including Media3 ranges and Coil image requests.
// URL fragments distinguish local image cache entries and never travel over HTTP.
class MediaAuthorization(private val slot: SessionSlot) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val active = slot.current ?: throw IOException("Signed out")
        val url = request.url.newBuilder().fragment(null).build().toString()
        if (!url.startsWith(active.base + API + "/") || !mediaPath.matches(url.removePrefix(active.base)) ||
            request.url.fragment != active.profile
        ) throw IOException("Media outside the active profile")
        return chain.proceed(active.authorize(request)).also { it.acceptRenewal(slot) }
    }
}

private fun Response.acceptRenewal(slot: SessionSlot) {
    val sent = request.tag(Session::class.java) ?: return
    if (isSuccessful) slot.refresh(sent, header(HEADER))
}

private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
private fun JsonObject.optional(name: String) = get(name)?.jsonPrimitive?.contentOrNull
private class Status(val code: Int) : IOException()

class MeowMusic(client: OkHttpClient, private val slot: SessionSlot) : MusicSource {
    override val id = slot.current?.source ?: "meowmusic.guest"
    override val name = "MeowMusic"
    override val capabilities = setOf(Capability.SEARCH, Capability.ALBUMS, Capability.ARTISTS, Capability.STREAM)
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false).build()

    private suspend fun <T> call(block: () -> T): Outcome<T> = withContext(Dispatchers.IO) {
        try {
            Outcome.Ok(block())
        } catch (e: Status) {
            Outcome.Err(when (e.code) {
                401 -> SourceError.AuthExpired
                404 -> SourceError.NotFound("MeowMusic")
                else -> SourceError.Server(e.code)
            })
        } catch (_: IOException) {
            Outcome.Err(SourceError.Network)
        } catch (_: IllegalArgumentException) {
            Outcome.Err(SourceError.Server(null))
        } catch (_: NoSuchElementException) {
            Outcome.Err(SourceError.Server(null))
        }
    }

    private fun request(request: Request, expected: Int = 200): String =
        http.newCall(request).execute().use {
            it.acceptRenewal(slot)
            if (it.code != expected) throw Status(it.code)
            it.body?.string().orEmpty()
        }

    suspend fun login(address: String, username: String, password: String) = call {
        val url = address.trim().toHttpUrl()
        require(url.isHttps || url.host in setOf("localhost", "127.0.0.1"))
        require(url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null)
        val base = url.toString().trimEnd('/')
        request(Request.Builder().url("$base$API/health").build(), 204)
        val credentials = buildJsonObject {
            put("username", username)
            put("password", password)
        }.toString().toRequestBody("application/json".toMediaType())
        val response = request(Request.Builder().url("$base/auth/login").post(credentials).build())
        val token = Json.parseToJsonElement(response).jsonObject.optional("token").orEmpty()
        require(token.isNotBlank() && token.all { it.code in 33..126 })
        Session(base, username, token)
    }

    private suspend fun <T> authenticated(block: Session.() -> T): Outcome<T> {
        val active = slot.current ?: return Outcome.Err(SourceError.AuthRequired)
        return call { active.block() }
    }

    private fun Session.get(path: String): JsonElement {
        val req = Request.Builder().url("$base$API/$path").build()
        return Json.parseToJsonElement(request(authorize(req)))
    }

    private fun canonical(key: String): MediaId {
        require(UUID.fromString(key).toString().equals(key, ignoreCase = true))
        return MediaId.of(id, key)
    }

    private fun Session.entity(item: JsonObject, album: AlbumRef? = null): MediaEntity? {
        val key = canonical(item.text("id"))
        val title = item.text("title")
        val art = item.optional("coverUrl")?.takeIf { mediaPath.matches(it) && it.endsWith("/cover") }
            ?.let { Artwork.single("$base$it#$profile") } ?: Artwork.None
        val artists = listOfNotNull(item.optional("artist")?.let { ArtistRef(it) })
        return when (item.text("kind")) {
            "artist" -> Artist(key, title, art)
            "album" -> Album(key, title, artists, artwork = art, type = item.optional("type"),
                year = item.optional("date")?.take(4)?.toIntOrNull(), subtitle = item.optional("artist"))
            "track" -> Track(key, title, artists, album ?: item.optional("album")?.let { AlbumRef(it) },
                durationMs = item.optional("durationMs")?.toLong(), artwork = art,
                available = item.getValue("playable").jsonPrimitive.boolean,
                trackNumber = item.optional("position")?.toInt())
            else -> null // AETHER has no group destination.
        }
    }

    private suspend fun results(query: String, offset: Int) = authenticated {
        require(query.isNotBlank() && query.length <= 256 && offset >= 0)
        val url = "$base$API/search".toHttpUrl().newBuilder()
            .addQueryParameter("q", query).addQueryParameter("limit", LIMIT.toString())
            .addQueryParameter("offset", offset.toString()).build()
        val rows = Json.parseToJsonElement(request(authorize(Request.Builder().url(url).build()))).jsonArray
        Page(rows.mapNotNull { entity(it.jsonObject) },
            if (rows.size == LIMIT) PageToken((offset + LIMIT).toString()) else null)
    }

    override suspend fun search(query: String, filter: SearchFilter?) =
        results(query, 0).map { SearchResults(it.items, emptyList(), it.next) }

    override suspend fun searchMore(query: String, token: PageToken) = results(query, token.value.toIntOrNull() ?: -1)

    override suspend fun suggestions(input: String) =
        results(input, 0).map { Suggestions(emptyList(), it.items.take(6)) }

    private fun Session.page(kind: String, key: MediaId): JsonObject {
        require(canonical(key.key) == key)
        return get("${kind}s/${key.key}").jsonObject.also {
            require(it.text("kind") == kind && it.text("id") == key.key)
        }
    }

    override suspend fun album(id: MediaId) = authenticated {
        val page = page("album", id)
        val record = entity(page) as Album
        val related = page.getValue("related").jsonArray.mapNotNull { entity(it.jsonObject, AlbumRef(record.title, id)) }
        val credits = related.filterIsInstance<Artist>().map { ArtistRef(it.name, it.id) }
        val facts = listOfNotNull(record.type, record.year?.toString()).joinToString(" · ")
        AlbumPage(
            record.copy(artists = credits.ifEmpty { record.artists }, subtitle = facts.ifBlank { null }),
            related.filterIsInstance<Track>(),
        )
    }

    override suspend fun artist(id: MediaId) = authenticated {
        val page = page("artist", id)
        val related = page.getValue("related").jsonArray.mapNotNull { entity(it.jsonObject) }
        val tracks = related.filterIsInstance<Track>()
        val albums = related.filterIsInstance<Album>()
        ArtistPage(entity(page) as Artist, topTracks = tracks, sections = buildList {
            if (tracks.isNotEmpty()) add(FeedSection("Songs", tracks, style = SectionStyle.LIST))
            if (albums.isNotEmpty()) add(FeedSection("Albums", albums))
        })
    }

    override suspend fun stream(id: MediaId, efficient: Boolean): Outcome<Stream> {
        val active = slot.current ?: return Outcome.Err(SourceError.AuthRequired)
        return call { active.page("track", id).getValue("playable").jsonPrimitive.boolean }.let {
            when (it) {
                is Outcome.Err -> it
                is Outcome.Ok -> if (it.value) Outcome.Ok(Stream("${active.base}$API/tracks/${id.key}/stream#${active.profile}", cacheKey = "track:${id.value}"))
                    else Outcome.Err(SourceError.NotPlayable("No accessible file on MeowMusic"))
            }
        }
    }
}
