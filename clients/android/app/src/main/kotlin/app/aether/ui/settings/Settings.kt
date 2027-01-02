package app.aether.ui.settings

import app.aether.player.CrossfadeRules
import app.aether.ui.common.rememberPageListState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import app.aether.core.designsystem.component.PillToggle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aether.core.designsystem.theme.separate
import app.aether.core.designsystem.art.ArtTreatment
import app.aether.core.designsystem.component.GlassPill
import app.aether.core.designsystem.component.GlassSegments
import app.aether.core.designsystem.component.Glyph
import app.aether.core.designsystem.component.Txt
import app.aether.core.designsystem.theme.Ink
import app.aether.core.designsystem.theme.Space
import app.aether.core.designsystem.theme.Type
import app.aether.core.model.songCount
import app.aether.core.model.songsIncluded
import app.aether.ui.LocalActions
import app.aether.ui.Route
import app.aether.ui.common.LocalContainer
import app.aether.ui.detail.BackLine
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import app.aether.ui.common.Colophon
import androidx.compose.ui.platform.LocalContext
import app.aether.ui.account.SignInActivity
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import app.aether.core.designsystem.component.FingertipLight
import app.aether.core.designsystem.component.LocalHaptics
import app.aether.core.designsystem.component.quietClick
import androidx.compose.ui.unit.Dp

@Composable
fun SettingsScreen() {
    val container = LocalContainer.current
    val settings = container.settings
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }
    // Every playlist and the liked songs in one AETHER file, wherever the listener puts it.
    val notes = LocalActions.current.keep
    val exportAll = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            val n = container.transfer.exportAll(uri)
            notes.note(
                when (n) {
                    null -> "The file couldn't be written"
                    1 -> "Your playlist and liked songs written out"
                    else -> "$n playlists and your liked songs written out"
                },
            )
        }
    }
    val haptics by settings.haptics.collectAsStateWithLifecycle()
    val reduce by settings.reduceMotion.collectAsStateWithLifecycle()
    val artwork by settings.artwork.collectAsStateWithLifecycle()
    val simpleGlass by settings.simpleGlass.collectAsStateWithLifecycle()
    val lyricsStyle by settings.lyricsStyle.collectAsStateWithLifecycle()
    val fullScreen by settings.fullScreen.collectAsStateWithLifecycle()
    val coverWords by settings.coverWords.collectAsStateWithLifecycle()
    val castLyrics by settings.castLyrics.collectAsStateWithLifecycle()
    val romanise by settings.romanise.collectAsStateWithLifecycle()
    val latinFirst by settings.latinFirst.collectAsStateWithLifecycle()
    val coverLight by settings.coverLight.collectAsStateWithLifecycle()
    val phoneFolders by container.local.folders.collectAsStateWithLifecycle()
    val phoneChoice by container.local.selection.collectAsStateWithLifecycle()
    val actions = LocalActions.current
    LaunchedEffect(Unit) { if (container.local.hasPermission() && phoneFolders == null) container.local.refresh() }
    val session by container.account.session.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lyricsFolders by settings.lyricsFolders.collectAsStateWithLifecycle()
    // Android's own folder picker: the folder chosen is read, nothing else, until it's removed here.
    val pickFolder = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(tree, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            settings.addLyricsFolder(tree.toString())
            scope.launch { container.localLyrics.forget() }
        }
    }

    val settingsList = rememberPageListState()


    LazyColumn(Modifier.fillMaxSize(), state = settingsList, contentPadding = PaddingValues(bottom = 0.dp)) {
        item { BackLine() }
        item {
            SettingsTitle("Settings")
            SettingsRows {
                Way("Sound", "Data saver, crossfade, Automix, ReplayGain and the equaliser.", "Open") { actions.nav.open(Route.Sound) }
            }
        }
        item {
            Section("Account") {
                Row(Modifier.fillMaxWidth().padding(vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Words(
                        "MeowMusic",
                        if (session != null) "Signed in as ${container.session()?.username} at ${container.session()?.base}"
                        else "Sign in to search and play your server catalogue.",
                        Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(WordsToKey))
                    if (session != null) {
                        GlassPill("Sign out", small = true, onClick = {
                            if (container.playback.state.value.pausable) container.playback.toggle()
                            container.account.signOut()
                            container.catalog.clear()
                        })
                    } else {
                        GlassPill("Sign in", small = true, lit = true, onClick = { context.startActivity(SignInActivity.intent(context)) })
                    }
                }
                Paragraph("Use Discover to search. Recommendations, radio, lyrics, videos, Connect and playlist sync are unavailable on this server. Likes, playlists, downloads and history stay on this phone after sign-out.")
                Rule()
            }
        }
        item {
            Section("Music on this phone") {
                Way(
                    "Music folders",
                    phoneFolders?.let { f -> songsIncluded(f, phoneChoice).let { n -> "${songCount(n)} from the folders you've chosen. Voice notes and other apps' audio are left out unless you add them." } }
                        ?: "Choose which of the phone's folders AETHER reads. They show on Listen, under On this phone.",
                    "Choose",
                ) { actions.nav.open(Route.MusicFolders()) }
                Row(Modifier.fillMaxWidth().padding(vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Words(
                        "Lyrics files",
                        if (lyricsFolders.isEmpty()) "A song's words are read from its own file. To read .lrc files beside your songs (Song.lrc for Song.flac), let AETHER read the folder they're in."
                        else "The .lrc files in ${lyricsFolders.joinToString { folderName(it) }}, for the songs beside them, and the words inside every song's own file.",
                        Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(WordsToKey))
                    GlassPill(if (lyricsFolders.isEmpty()) "Choose" else "Add", small = true, onClick = { pickFolder.launch(null) })
                }
                lyricsFolders.forEach { tree ->
                    Row(Modifier.fillMaxWidth().padding(bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Txt(folderName(tree), Type.Meta, color = Ink.Grey, modifier = Modifier.weight(1f))
                        GlassPill("Remove", small = true, onClick = {
                            runCatching { context.contentResolver.releasePersistableUriPermission(android.net.Uri.parse(tree), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                            settings.removeLyricsFolder(tree)
                            scope.launch { container.localLyrics.forget() }
                        })
                    }
                }
                Rule()
            }
        }
        item {
            Section("Feel") {
                Toggle("Haptics", "A light touch you can feel on the actions that matter.", haptics) { settings.setHaptics(!haptics) }
                Toggle("Reduce motion", "No stretch, ripples or drifting. Also follows your phone's setting.", reduce) { settings.setReduceMotion(!reduce) }
                Toggle("Full screen", "Android's bars hidden, the clock above and the keys below, so the page has the whole screen. A swipe from the edge brings them for a moment.", fullScreen) { settings.setFullScreen(!fullScreen) }
                Choice(
                    title = "Glass",
                    detail = "Simple is PODIUM's glass: frosted, lit at the rim, the screen's edges fading to black. Liquid bends light at every edge and frosts the screen's edges live; it asks much more of the phone.",
                    options = listOf("Simple", "Liquid"),
                    selected = if (simpleGlass) 0 else 1,
                    onSelect = { settings.setSimpleGlass(it == 0) },
                )
            }
        }
        item {
            Section("Now Playing") {
                Choice(
                    title = "How lyrics are drawn",
                    detail = "Verse sets the song as a page that's sung, each word lighting as it's sung; touch a line to go to it. Constellations sets each word as a star in a night sky. Line writes the song by hand, as one unbroken line.",
                    options = listOf("Verse", "Constellations", "Line"),
                    selected = when (lyricsStyle) { 2 -> 0; 1 -> 2; else -> 1 },
                    onSelect = { settings.setLyricsStyle(when (it) { 0 -> 2; 2 -> 1; else -> 0 }) },
                )
                Toggle(
                    "Words in Latin letters",
                    "Lyrics in another script are given in Latin letters too: Korean as it's said, Chinese in pinyin, Japanese where it's in kana, and the rest. Worked out on the phone; nothing is sent. The Latin key on the lyrics turns it off and on.",
                    romanise,
                ) { settings.setRomanise(!romanise) }
                // How the Latin letters stand in Verse: under the words, or sung as the line.
                if (romanise) Toggle(
                    "Latin letters first",
                    "In Verse, the Latin letters are sung as the line, large, each word lighting as it's sung, and the words in their own script go beneath them, smaller. Off, the words are sung in their own script and the Latin letters go beneath.",
                    latinFirst,
                ) { settings.setLatinFirst(!latinFirst) }
                // Only for a TV that shows AETHER's own screen: Google's standard player shows no words.
                if (app.aether.cast.CastOptions.ownReceiver(context)) Toggle(
                    "Lyrics on the TV",
                    "Casting to a TV that shows AETHER's own screen, the words come up full screen there with the song, as they're sung, the song's name above them and where the words are from below. Off, the TV opens on the song. Either way, the OK key on the TV's remote turns them on and off.",
                    castLyrics,
                ) { settings.setCastLyrics(!castLyrics) }
                Toggle(
                    "Words on the cover",
                    "Now Playing's cover carries its song in small capitals across it: AETHER's mark and its place in the queue, lines of its words, its name. Off, the cover is only the cover.",
                    coverWords,
                ) { settings.setCoverWords(!coverWords) }
                Toggle(
                    "Light from the cover",
                    "Behind Now Playing, the cover's own colours as soft light across the top of the screen, moving slowly while the song plays and changing with each song. Off, Now Playing is black, with only a faint glow of the cover, as it was.",
                    coverLight,
                ) { settings.setCoverLight(!coverLight) }
                Choice(
                    title = "The cover",
                    detail = "How the print is shown on Now Playing.",
                    options = listOf("Original", "Mono", "Halftone", "ASCII", "Dither"),
                    selected = artwork.mod(ArtTreatment.Cycle.size),
                    onSelect = { settings.setArtwork(it) },
                )
            }
        }
        item {
            Section("Your data") {
                Row(Modifier.fillMaxWidth().padding(vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Words(
                        "Your playlists",
                        "Import a file or export your local playlists and liked songs. Public links are unavailable.",
                        Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(WordsToKey))
                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        GlassPill("Import", small = true, onClick = { importing = true })
                        GlassPill("Export", small = true, onClick = { exportAll.launch(container.transfer.allFileName()) })
                    }
                }
                Rule()
                Erase("Listening history", "Everything you've played, gone from this phone.") { scope.launch { container.library.clearHistory() } }
                Erase("Recent searches", "What you've looked for on Discover.") { scope.launch { container.library.clearSearches() } }
            }
        }
        item {
            Section("About") {
                Words(
                    "AETHER ${container.updates.version}",
                    "Free software under the GNU GPL v3. Built on PODIUM's, LastWave's, BitChord's and NewPipe's work, Media3, Coil and Kyant's Backdrop; set in Pinyon Script, EB Garamond, Montserrat and JetBrains Mono (SIL Open Font License).",
                    Modifier.padding(vertical = 18.dp),
                )
                // What went wrong last time AETHER closed by itself: kept on the phone, sent only if you send it.
                var crash by remember { mutableStateOf(app.aether.CrashNote.read(context)) }
                crash?.let { note ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                        Words("AETHER closed by itself", "What went wrong is kept on this phone. Share it with whoever makes AETHER, if you like; nothing is sent otherwise.", Modifier.weight(1f))
                        Spacer(Modifier.width(WordsToKey))
                        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            GlassPill("Share", small = true, onClick = {
                                val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, note)
                                context.startActivity(android.content.Intent.createChooser(send, "Share what went wrong"))
                            })
                            GlassPill("Clear", small = true, onClick = { app.aether.CrashNote.clear(context); crash = null })
                        }
                    }
                }
            }
        }
        item(key = "colophon") { Colophon() }
    }
    if (importing) app.aether.ui.library.ImportPane(onClose = { importing = false })
}

/** A folder the listener chose, by its path below the storage's root ("Music/Lyrics"). */
private fun folderName(tree: String): String = runCatching {
    val id = android.provider.DocumentsContract.getTreeDocumentId(android.net.Uri.parse(tree))
    id.substringAfter(':').ifBlank { "the phone's storage" }
}.getOrDefault("a folder")

@Composable
private fun SettingsTitle(title: String, subtitle: String? = null) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Space.edge).padding(top = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Txt(title, Type.Monument, align = TextAlign.Center)
        subtitle?.let { Txt(it, Type.Body, color = Ink.Grey, align = TextAlign.Center) }
    }
}

@Composable
private fun SettingsRows(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.edge).padding(top = 20.dp), content = content)
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.separate().fillMaxWidth().padding(horizontal = Space.edge).padding(top = 36.dp)) {
        Txt(title, Type.TitleSmall)
        Spacer(Modifier.height(12.dp))
        Rule()
        content()
    }
}

@Composable
private fun Rule() {
    Box(Modifier.fillMaxWidth().height(0.5.dp).background(Ink.Hairline))
}

@Composable
private fun Words(title: String, detail: String?, modifier: Modifier = Modifier) {
    Column(modifier) {
        Txt(title, Type.LabelLarge, upper = true)
        if (detail != null) {
            Spacer(Modifier.height(4.dp))
            Txt(detail, Type.Body, color = Ink.Grey)
        }
    }
}

/** The space between a line's words and its key, in every line. */
private val WordsToKey = 16.dp

/** A way to another page. The whole line is the key: the words lead there as well as the capsule at their end. */
@Composable
private fun Way(title: String, detail: String, key: String, onOpen: () -> Unit) {
    Row(Modifier.fillMaxWidth().quietClick(onOpen).padding(vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
        Words(title, detail, Modifier.weight(1f))
        Spacer(Modifier.width(WordsToKey))
        GlassPill(key, small = true, trailingIcon = Glyph.Forward, onClick = onOpen)
    }
    Rule()
}

/** On or off, with a rule under it. */
@Composable
private fun Toggle(title: String, detail: String, on: Boolean, onToggle: () -> Unit) {
    Switched(title, detail, on, 18.dp, onToggle)
    Rule()
}

/** A line that's a switch, all of it, as Android has them: touched on its words, it's thrown the same. [air] is above and below it. */
@Composable
private fun Switched(title: String, detail: String?, on: Boolean, air: Dp, onToggle: () -> Unit) {
    val haptics = LocalHaptics.current
    val touch = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = on, role = Role.Switch, interactionSource = touch, indication = FingertipLight) {
                haptics.select()
                onToggle()
            }
            .padding(vertical = air),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Words(title, detail, Modifier.weight(1f))
        Spacer(Modifier.width(WordsToKey))
        PillToggle(on, null, title, touch = touch)
    }
}

/** One of a few: the words, then the choices on one bar of glass, the chosen one under the lit drop. */
@Composable
private fun Choice(title: String, detail: String, options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 18.dp)) {
        Words(title, detail)
        Spacer(Modifier.height(16.dp))
        GlassSegments(options, selected, onSelect)
    }
    Rule()
}

/**
 * Something you can wipe. Nothing goes on the first touch: the line asks you to touch again, for a
 * few seconds, and only that second touch clears it.
 */
@Composable
private fun Erase(title: String, detail: String, onErase: () -> Unit) {
    var armed by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    LaunchedEffect(armed) { if (armed) { delay(3500); armed = false } }
    LaunchedEffect(done) { if (done) { delay(2200); done = false } }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Words(title, detail, Modifier.weight(1f))
        Spacer(Modifier.width(WordsToKey))
        GlassPill(
            when { done -> "Cleared"; armed -> "Touch again"; else -> "Clear" },
            small = true,
            lit = armed,
            icon = if (done) Glyph.Check else null,
            onClick = { if (armed) { onErase(); armed = false; done = true } else if (!done) armed = true },
        )
    }
    Rule()
}

@Composable
private fun Paragraph(text: String, top: androidx.compose.ui.unit.Dp = 16.dp) {
    Txt(text, Type.Body.copy(lineHeight = 21.sp), color = Ink.Grey, modifier = Modifier.padding(top = top, bottom = 4.dp))
}

@Composable
fun SoundScreen() {
    val container = LocalContainer.current
    val settings = container.settings
    val actions = LocalActions.current
    val efficient by settings.efficient.collectAsStateWithLifecycle()
    val crossfade by settings.crossfade.collectAsStateWithLifecycle()
    val automix by settings.automix.collectAsStateWithLifecycle()
    val replayGain by settings.replayGain.collectAsStateWithLifecycle()
    val bitPerfect by settings.bitPerfect.collectAsStateWithLifecycle()
    val eqShaping by container.equaliser.shaping.collectAsStateWithLifecycle()
    LazyColumn(
        Modifier.fillMaxSize(),
        state = rememberPageListState(),
        contentPadding = PaddingValues(bottom = 0.dp),
    ) {
        item {
            BackLine()
            SettingsTitle("Sound", "Playback preferences")
        }
        item {
            SettingsRows {
                Toggle("Data saver", "Reduce background loading. MeowMusic streams original files only.", efficient) { settings.setEfficient(!efficient) }
                Choice(
                    title = "Crossfade",
                    detail = "Fade one song into the next. Gapless albums and bit-perfect DAC playback stay uninterrupted.",
                    options = CrossfadeRules.Choices.map { if (it == 0) "Off" else "${it}s" },
                    selected = CrossfadeRules.Choices.indexOf(crossfade).coerceAtLeast(0),
                    onSelect = { settings.setCrossfade(CrossfadeRules.Choices[it]) },
                )
                Toggle(
                    "Automix",
                    "Matches tempo and chooses transitions on your phone. Automix fetches whole songs for analysis. If a pair cannot be mixed, it crossfades for the selected duration, or six seconds when Crossfade is off. Gapless album tracks and bit-perfect DAC playback are exempt.",
                    automix,
                ) { settings.setAutomix(!automix) }
                Choice(
                    title = "ReplayGain",
                    detail = "Balance volume using levels saved in each file. By album keeps quiet passages quiet. Songs without level data play unchanged.",
                    options = listOf("Off", "By song", "By album"),
                    selected = replayGain.coerceIn(0, 2),
                    onSelect = { settings.setReplayGain(it) },
                )
                // Android 14's bit-perfect mixer: on older phones there's nothing for the switch to do.
                if (android.os.Build.VERSION.SDK_INT >= 34) Toggle(
                    "Bit-perfect to a USB DAC",
                    "With a USB DAC plugged in, lossless songs go to it untouched, at their own sample rate and bit depth, without Android's mixer. The DAC then sets the volume, so the phone's volume keys may do nothing, and the equaliser, ReplayGain, crossfade and Automix leave those songs alone. Streams, and anything the DAC can't take as it is, play as usual.",
                    bitPerfect,
                ) { settings.setBitPerfect(!bitPerfect) }
                Way(
                    "Equaliser",
                    eqShaping?.let { listOfNotNull(it.group, it.name).joinToString(" ") } ?: "Off. Tunings, corrections measured for your headphones, or a profile of your own.",
                    "Open",
                ) { actions.nav.open(Route.Equaliser) }
            }
        }
        item(key = "colophon") { Colophon() }
    }
}
