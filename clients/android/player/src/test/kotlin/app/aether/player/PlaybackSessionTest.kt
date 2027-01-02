package app.aether.player

import app.aether.core.model.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlaybackSessionTest {
    private val track = Track(MediaId("local:1"), "Song", emptyList())
    private val queue = SavedQueue(listOf(track), 0, 100, false, RepeatMode.OFF)

    private class Profile(override val profileKey: String) : PlaybackEnvironment, QueueStore {
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val writes = mutableListOf<SavedQueue>()
        val history = mutableListOf<Track>()
        val invalidated = mutableListOf<MediaId>()
        override val queueStore = this
        override val recorder = PlayRecorder { history.add(it) }
        override suspend fun load() = writes.lastOrNull()
        override suspend fun save(queue: SavedQueue) {
            started.complete(Unit)
            resume.await()
            writes.add(queue)
        }

        override fun invalidate(id: MediaId) { invalidated.add(id) }
        override suspend fun stream(id: MediaId, purpose: StreamPurpose, track: Track?) = error("Unexpected stream")
        override val http: okhttp3.OkHttpClient get() = error("Unexpected request")
        override val equaliser = MutableStateFlow<EqProfile?>(null)
        override val crossfadeSeconds = MutableStateFlow(0)
        override fun sessionActivity() = null
    }

    private class Host(override var playbackEnvironment: Profile) : PlaybackHost

    @Test fun delayedWorkAndFinalSaveStayWithOriginalLogin() = runBlocking {
        withTimeout(5_000) {
            val first = Profile("alpha")
            val second = Profile("beta")
            val host = Host(first)
            val session = PlaybackSession(host, this)
            val final = queue.copy(positionMs = 900)
            session.save(queue, restored = true)
            first.started.await()
            try {
                session.played(track)
                host.playbackEnvironment = second
                session.environment.invalidate(track.id)
                session.save(final, restored = true)
            } finally {
                first.resume.complete(Unit)
                second.resume.complete(Unit)
            }
            session.flush()
            assertEquals(listOf(queue, final), first.writes)
            assertEquals(listOf(track), first.history)
            assertEquals(listOf(track.id), first.invalidated)
            assertEquals(final, session.load())
            assertNull(PlaybackSession(host, this).load())
            assertEquals(emptyList(), second.history)
            assertEquals(emptyList(), second.invalidated)
        }
    }

    @Test fun emptyPlayerCannotEraseQueueDuringRestore() = runBlocking {
        val profile = Profile("alpha")
        profile.resume.complete(Unit)
        profile.save(queue)
        val session = PlaybackSession(Host(profile), this)
        val empty = queue.copy(tracks = emptyList())
        session.save(empty, restored = false)
        session.flush()
        assertEquals(queue, session.load())
        session.save(empty, restored = true)
        session.flush()
        assertEquals(empty, session.load())
    }
}
