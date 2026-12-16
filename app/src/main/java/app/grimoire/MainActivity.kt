package app.grimoire

import android.Manifest
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import app.grimoire.book.BookReaderModel
import app.grimoire.book.BookReaderScreen
import app.grimoire.ui.BookScreen
import app.grimoire.audio.AudioBooks
import app.grimoire.ui.AudibleLoginScreen
import app.grimoire.ui.AudibleScreen
import app.grimoire.ui.AudiobookScreen
import app.grimoire.ui.LocateDialog
import app.grimoire.ui.PlayerScreen
import androidx.activity.compose.rememberLauncherForActivityResult
import app.grimoire.ui.MoveBookDialog
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.padding
import app.grimoire.data.seriesKey
import app.grimoire.reader.ReaderModel
import app.grimoire.reader.ReaderScreen
import app.grimoire.suite.SuiteTopBar
import app.grimoire.ui.Empty
import app.grimoire.ui.GrimoireTheme
import app.grimoire.ui.HistoryScreen
import app.grimoire.ui.HomeScreen
import app.grimoire.ui.HomeFrame
import app.grimoire.ui.SidePaneWidth
import app.grimoire.ui.WindowWidth
import app.grimoire.ui.windowWidth
import app.grimoire.ui.LoginScreen
import app.grimoire.ui.SeriesScreen
import app.grimoire.ui.SettingsScreen
import app.grimoire.ui.SourceEditScreen
import app.grimoire.ui.SourcesScreen

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        if (savedInstanceState == null) receive(intent)
        setContent {
            GrimoireTheme {
                BackHandler(enabled = vm.stack.size > 1 || vm.tab != Tab.LIBRARY) { vm.back() }
                // Each screen of the stack keeps its saved state (scroll of a list, filters, the text
                // typed): coming back from a series finds the search or the library where it was.
                val saved = rememberSaveableStateHolder()
                val keys = vm.stack.mapIndexed { i, screen -> "$i:$screen" }
                val kept = remember { mutableSetOf<String>() }
                LaunchedEffect(keys) {
                    (kept - keys.toSet()).forEach(saved::removeState)
                    kept.retainAll(keys.toSet())
                    kept += keys
                }
                vm.listDetail = windowWidth() == WindowWidth.EXPANDED
                val side = vm.sideScreen
                // The home screen and the screen on top each stay at one place in the composition,
                // whatever the window's width: folding / unfolding or turning the phone, and opening a
                // series next to the list, keep both where they were.
                Box(Modifier.fillMaxSize()) {
                    if (vm.stack.size == 1 || side != null) {
                        saved.SaveableStateProvider(keys.first()) { HomeFrame(vm, reserveSide = side != null) { HomeScreen(vm) } }
                    }
                    if (vm.stack.size > 1) {
                        // A new screen on top (another series picked beside the list, say) is a new
                        // composition, never the previous one's reused: what it shows is its own.
                        val top = vm.screen
                        key(keys.last()) {
                            saved.SaveableStateProvider(keys.last()) {
                                // Wide window: the series in the room the home screen keeps on its right.
                                val place = if (side != null) Modifier.align(Alignment.TopEnd).width(SidePaneWidth).fillMaxHeight() else Modifier.fillMaxSize()
                                Box(place) { Current(top) }
                            }
                        }
                    }
                }
                if (vm.pendingImport != null) MoveBookDialog(vm)
                // An audiobook whose file this device does not know: asked once, then remembered.
                val locate = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> vm.located(uri) }
                vm.locateFor?.let { id -> LocateDialog(vm, id) { locate.launch(AudioBooks.MIME_TYPES) } }
            }
        }
    }

    @Composable
    private fun Current(screen: Screen) {
        when (val s = screen) {
            Screen.Home -> Unit  // drawn by setContent, under the screens above it
            is Screen.Series -> SeriesScreen(vm, s)
            is Screen.Reader -> Reader(s)
            Screen.Sources -> SourcesScreen(vm)
            is Screen.SourceEdit -> SourceEditScreen(vm, s.id)
            is Screen.Login -> LoginScreen(vm, s.source)
            Screen.Settings -> SettingsScreen(vm)
            Screen.History -> HistoryScreen(vm)
            is Screen.Book -> BookScreen(vm, s.id)
            is Screen.Audiobook -> AudiobookScreen(vm, s.id)
            Screen.Player -> PlayerScreen(vm)
            Screen.Audible -> AudibleScreen(vm)
            is Screen.AudibleLogin -> AudibleLoginScreen(vm)
            is Screen.BookReader -> {
                val model = remember(s.id) { BookReaderModel(vm.app, s.id, vm.app.scope) }
                BookReaderScreen(model, onBack = { vm.back() })
            }
        }
    }

    @Composable
    private fun Reader(s: Screen.Reader) {
        val key = seriesKey(s.source, s.slug)
        val cached = remember(key) { vm.app.cache.load(s.source, s.slug) }
        val details = vm.series[key]?.details ?: cached
        if (details == null) {
            LaunchedEffect(key) { vm.loadSeries(s.source, s.slug) }
            val error = vm.series[key]?.error
            Scaffold(topBar = { SuiteTopBar("Lecture", onBack = { vm.back() }) }) { padding ->
                Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (error != null) Empty(error) else CircularProgressIndicator()
                }
            }
            return
        }
        if (details.chapters.none { !it.locked }) {
            Scaffold(topBar = { SuiteTopBar(details.title, onBack = { vm.back() }) }) { padding ->
                Box(Modifier.padding(padding).fillMaxSize()) { Empty("Aucun chapitre lisible") }
            }
            return
        }
        val model = remember(key, s.chapter) { ReaderModel(vm.app, vm.app.scope, s.source, details, s.chapter) }
        ReaderScreen(model, onBack = { vm.back() })
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    /** An EPUB opened or shared from another app (files, browser downloads), or a link to one. */
    private fun receive(intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_VIEW -> intent.data?.let { uri ->
                when {
                    uri.scheme == "http" || uri.scheme == "https" -> vm.downloadBook(uri.toString())
                    isAudio(intent.type ?: contentResolver.getType(uri), uri) -> vm.importAudio(uri)
                    else -> vm.openBookFile(uri)
                }
            }
            Intent.ACTION_SEND -> {
                val stream = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                val link = intent.getStringExtra(Intent.EXTRA_TEXT)?.let { Regex("""https?://\S+""").find(it)?.value }
                when {
                    stream != null && isAudio(intent.type, stream) -> vm.importAudio(stream)
                    stream != null -> vm.openBookFile(stream)
                    link != null -> vm.downloadBook(link)
                    else -> vm.show("Partage un fichier EPUB, ou un lien vers un .epub")
                }
            }
        }
    }

    private fun isAudio(type: String?, uri: Uri): Boolean =
        type?.startsWith("audio/") == true || uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase() in AudioBooks.EXTENSIONS

    override fun onStart() {
        super.onStart()
        vm.refreshStorage()
        vm.onOpen()
    }

    override fun onStop() {
        super.onStop()
        vm.onLeave()
    }
}
