package app.aether.player

import app.aether.core.model.SavedQueue
import app.aether.core.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Only the host follows account changes. A service binds once, even on a later login to the same account. */
interface PlaybackHost : WidgetProfile {
    val playbackEnvironment: PlaybackEnvironment
    override val profileKey: String get() = playbackEnvironment.profileKey
}

internal class PlaybackSession(host: PlaybackHost, private val scope: CoroutineScope) {
    val environment = host.playbackEnvironment
    private val store = environment.queueStore
    private val recorder = environment.recorder
    private var pending: Job? = null

    suspend fun load(): SavedQueue? = withContext(Dispatchers.IO) { runCatching { store.load() }.getOrNull() }

    // Submitted on the player thread. An older snapshot must never overwrite the final one.
    private fun enqueue(write: suspend () -> Unit) {
        val previous = pending
        pending = scope.launch(Dispatchers.IO) {
            previous?.join()
            runCatching { write() }
        }
    }

    fun save(queue: SavedQueue, restored: Boolean) {
        // Stopping during cold restore must not replace the stored queue with an empty player.
        if (restored || queue.tracks.isNotEmpty()) enqueue { store.save(queue) }
    }

    fun played(track: Track) = enqueue { recorder.played(track) }

    /** Drain accepted history and queue writes before the service cancels its scope and Room closes. */
    suspend fun flush() {
        pending?.join()
    }
}
