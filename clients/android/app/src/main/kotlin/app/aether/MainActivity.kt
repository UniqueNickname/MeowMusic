package app.aether

import android.os.Bundle
import android.provider.Settings as SystemSettings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import android.graphics.Color
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import app.aether.core.designsystem.boot.BootFilm
import app.aether.ui.AetherRoot
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        // The boot film plays on a cold start only: not when the activity is recreated. What it's drawn with
        // is made from here on, off the main thread, and Home's page asked for: the film is their time.
        val coldStart = savedInstanceState == null && !booted
        booted = true
        if (coldStart) BootFilm.prepare(this)
        super.onCreate(savedInstanceState)
        val container = (application as AetherApp).container
        if (coldStart && container.settings.onboarded.value) container.askHomeAhead()
        val systemReducesMotion = SystemSettings.Global.getFloat(contentResolver, SystemSettings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        // Debug builds only: `--es aether.preview welcome` shows the welcome again without touching
        // the listener's settings, so it can be looked at on a phone that has been through it.
        val debug = packageName.endsWith(".debug")
        val preview = intent?.getStringExtra("aether.preview")
        val previewWelcome = debug && preview == "welcome"
        if (debug && preview == "morph") previewMorph()
        if (debug) listeningCheck(intent)
        // From the home-screen widget or the player's notification: the app opens on Now Playing. Not when Android
        // makes the activity again, or it's come back to through Recents: the intent it first opened with comes too.
        val asked = intent?.takeIf { savedInstanceState == null && it.flags and android.content.Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0 }
        if (asked?.getBooleanExtra(EXTRA_NOW_PLAYING, false) == true) NowPlayingAsked.value = true
        setContent {
            val current = (application as AetherApp).container
            androidx.compose.runtime.key(current) {
                androidx.compose.runtime.LaunchedEffect(current) {
                    current.playback.connect()
                    current.settings.fullScreen.collect(::applyFullScreen)
                }
                AetherRoot(current, playBoot = coldStart && current === container,
                    systemReducesMotion = systemReducesMotion, previewWelcome = previewWelcome)
            }
        }
        // Full screen (PODIUM's D-85): Android's bars hidden while the setting is on; a swipe from the
        // edge shows them for a moment. The pages keep the room the bars take, so nothing moves under
        // the camera or jumps when they come and go.
        // Every screen paints its own black from its first frame; the window's black beneath it was
        // one more full screen of paint on every frame. It stays for the splash, then goes.
        window.decorView.post { window.setBackgroundDrawable(null) }
    }

    // Some phones bring the bars back when the window has its focus again (a dialog, the shade): hidden again.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyFullScreen((application as AetherApp).container.settings.fullScreen.value)
    }

    private fun applyFullScreen(on: Boolean) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        val bars = WindowInsetsCompat.Type.systemBars()
        if (on) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(bars)
        } else {
            controller.show(bars)
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_NOW_PLAYING, false)) NowPlayingAsked.value = true
        if (packageName.endsWith(".debug") && intent.getStringExtra("aether.preview") == "morph") {
            setIntent(intent)
            previewMorph()
        }
        // Debug builds: Now Playing's light changed to other colours, as a new song would change it, and back to the cover's own the next time, with no song changed.
        if (packageName.endsWith(".debug") && intent.getStringExtra("aether.preview") == "light") {
            app.aether.ui.player.AmbientPreview.turn.intValue++
        }
        // Debug builds: the wave the screen makes as the music goes out to a TV, with no TV.
        if (packageName.endsWith(".debug") && intent.getStringExtra("aether.preview") == "handoff") {
            app.aether.player.cast.CastController.previewHandoff()
        }
        if (packageName.endsWith(".debug")) listeningCheck(intent)
    }

    /**
     * Debug builds: playback set up for a listening check from adb, on the running app. `--es aether.repeat
     * off|all|one`, `--el aether.seek <ms>` (counted from the song's end when negative), `--es aether.play
     * on|off`, applied in that order.
     */
    private fun listeningCheck(intent: android.content.Intent?) {
        if (intent == null) return
        val playback = (application as AetherApp).container.playback
        intent.getStringExtra("aether.repeat")?.let { want ->
            playback.setRepeat(
                when (want) {
                    "one" -> app.aether.core.model.RepeatMode.ONE
                    "all" -> app.aether.core.model.RepeatMode.ALL
                    else -> app.aether.core.model.RepeatMode.OFF
                },
            )
        }
        if (intent.hasExtra("aether.seek")) {
            val at = intent.getLongExtra("aether.seek", 0L)
            val duration = playback.state.value.durationMs
            playback.seekTo(if (at < 0 && duration > 0) (duration + at).coerceAtLeast(0) else at.coerceAtLeast(0))
        }
        when (intent.getStringExtra("aether.play")) {
            "on" -> if (!playback.state.value.pausable) playback.toggle()
            "off" -> if (playback.state.value.pausable) playback.toggle()
        }
    }

    /** Debug builds: Automix's change of cover from the playing song to the next, over ten seconds. */
    private fun previewMorph() {
        val state = (application as AetherApp).container.playback.state.value
        val from = state.current ?: return
        val to = state.queue.getOrNull(state.index + 1) ?: return
        app.aether.player.AutomixState.preview(lifecycleScope, from.id.value, to.id.value, 10f)
    }

    companion object {
        /** An intent's ask to open on Now Playing (the home-screen widget's, and the player's notification's). */
        const val EXTRA_NOW_PLAYING = "aether.nowplaying"

        /** Asked to open on Now Playing, and not yet: the Shell opens it once there's a song to show. */
        val NowPlayingAsked = kotlinx.coroutines.flow.MutableStateFlow(false)

        /** Per process: coming back to a running app never replays the boot. */
        private var booted = false
    }
}
