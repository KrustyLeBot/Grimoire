package app.grimoire.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.SortByAlpha
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.grimoire.Feed
import app.grimoire.LibraryFilter
import app.grimoire.Lister
import app.grimoire.MainViewModel
import app.grimoire.Screen
import app.grimoire.Tab as HomeTab
import app.grimoire.book.Books
import app.grimoire.audio.AudioBooks
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import app.grimoire.data.LibraryItem
import app.grimoire.data.seriesKey
import app.grimoire.source.ChapterRange
import app.grimoire.source.FilterOption
import app.grimoire.source.FilterSpec
import app.grimoire.source.SearchFilters
import app.grimoire.suite.SuiteBanner
import app.grimoire.suite.Tone
import app.grimoire.suite.UpdateBanner

/** Covers are at least this wide: 3 a row on a phone, 4 on a wider one (Fold 8 folded), more on a big screen. */
private val CoverMin = 92.dp
private val Gutter = 16.dp

/** The home screen's content, framed by [HomeFrame] (bottom bar or rail). */
@Composable
fun HomeScreen(vm: MainViewModel) {
    val online by vm.app.online.collectAsState()
    val storeError by vm.store.error.collectAsState()
    Column(Modifier.fillMaxSize()) {
        if (vm.tab != HomeTab.SETTINGS) Banners(vm, online, storeError)
        // Each tab keeps its own state (scroll, text typed) while another one is shown.
        val tabs = rememberSaveableStateHolder()
        Box(Modifier.weight(1f)) {
            tabs.SaveableStateProvider(vm.tab.name) {
                when (vm.tab) {
                    HomeTab.LIBRARY -> LibraryTab(vm, online)
                    HomeTab.DISCOVER -> DiscoverTab(vm, online)
                    HomeTab.SEARCH -> SearchTab(vm, online)
                    HomeTab.SETTINGS -> SettingsScreen(vm, embedded = true)
                }
            }
        }
        MiniPlayer(vm)
    }
}

@Composable
private fun Banners(vm: MainViewModel, online: Boolean, storeError: String?) {
    val context = LocalContext.current
    UpdateBanner(vm.updates)
    storeError?.let { SuiteBanner(it, tone = Tone.Error, title = "Fichier illisible", icon = Icons.Default.ErrorOutline) }
    if (!vm.storageOk) {
        SuiteBanner(
            "Autorise l'accès aux fichiers pour garder ta bibliothèque dans Documents/Grimoire et la synchroniser avec Synchrotron.",
            tone = Tone.Accent, icon = Icons.Default.Folder,
        ) {
            TextButton(onClick = {
                if (Build.VERSION.SDK_INT >= 30) {
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")))
                    }.onFailure { context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                }
            }) { Text("Autoriser") }
        }
    }
    if (!online) SuiteBanner("Seuls les chapitres téléchargés sont lisibles.", title = "Hors ligne", icon = Icons.Default.CloudOff)
    if (vm.syncing) SuiteBanner("Tes lectures se synchronisent ; ce que tu lis entre-temps est gardé.", title = "Synchronisation", icon = Icons.Default.Sync, progress = -1f)
    if (vm.importing) SuiteBanner("Import du livre…", progress = -1f)
    vm.notice?.let { SuiteBanner(it) }
}

private fun LazyGridScope.full(key: String, content: @Composable () -> Unit) =
    item(key = key, span = { GridItemSpan(maxLineSpan) }) { content() }

// ---------------- Bibliothèque ----------------

private data class Entry(val item: LibraryItem, val unread: Int, val started: Boolean, val finished: Boolean, val progress: Float?)

@Composable
private fun LibraryTab(vm: MainViewModel, online: Boolean) {
    val data by vm.data.collectAsState()
    val done by vm.app.downloads.done.collectAsState()
    val books by vm.app.books.present.collectAsState()
    val pickBook = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::openBookFile) }
    // Reading the series map makes the counts follow refreshes.
    vm.series.size
    val located by vm.app.audio.located.collectAsState()
    val pickAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.importAudio(it) } }
    var addMenu by remember { mutableStateOf(false) }
    val entries = data.library.map { item ->
        val p = data.progress[item.key]
        if (item.source == AudioBooks.SOURCE) {
            val read = AudioBooks.READ in p?.read.orEmpty()
            Entry(item, if (read) 0 else 1, started = read || p?.last != null, finished = read, progress = if (read) 1f else p?.last?.let { audioPercent(it) / 100f })
        } else if (item.source == Books.SOURCE) {
            val read = Books.READ in p?.read.orEmpty()
            Entry(item, if (read) 0 else 1, started = read || p?.last != null, finished = read, progress = if (read) 1f else p?.last?.let { Books.percent(it) / 100f })
        } else {
            val unread = vm.unread(item)
            val total = vm.cachedChapters(item.source, item.slug).count { !it.locked }
            // Marking chapters read by hand counts as started, like reading one.
            val started = p?.let { it.last != null || it.read.isNotEmpty() } == true
            Entry(item, unread, started, started && unread == 0, if (total > 0 && started) (total - unread).toFloat() / total else null)
        }
    }
    val shown = entries.filter { e ->
        when (vm.libraryFilter) {
            LibraryFilter.READING -> !e.finished
            LibraryFilter.ALL -> true
            LibraryFilter.DONE -> e.finished
        }
    }.let { list ->
        if (vm.librarySortByTitle) list.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.item.title })
        // Last reading first (or the last chapter marked read); never started at the end, newest added first.
        else list.sortedWith(
            compareByDescending<Entry> { e -> data.progress[e.item.key]?.let { p -> maxOf(p.last?.at ?: 0L, p.read.values.maxOrNull() ?: 0L) } ?: 0L }
                .thenByDescending { it.item.added },
        )
    }
    // The last thing read, whatever it is (series or book).
    val resume = entries.filter { it.started && !it.finished }
        .mapNotNull { e -> data.progress[e.item.key]?.last?.let { e to it } }
        .maxByOrNull { it.second.at }
        ?.takeIf { vm.libraryFilter == LibraryFilter.READING || vm.libraryFilter == LibraryFilter.ALL }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(CoverMin),
        state = rememberLazyGridState(),
        contentPadding = PaddingValues(start = Gutter, end = Gutter, bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        full("title") {
            ScreenTitle("Bibliothèque") {
                if (vm.refreshing) CircularProgressIndicator(Modifier.padding(12.dp).size(22.dp), strokeWidth = 2.dp)
                else IconButton(onClick = { vm.refreshLibrary() }, enabled = online) { Icon(Icons.Default.Refresh, "Chercher les nouveaux chapitres") }
                Box {
                    IconButton(onClick = { addMenu = true }) { Icon(Icons.Default.Add, "Ajouter un livre") }
                    DropdownMenu(addMenu, { addMenu = false }) {
                        DropdownMenuItem(
                            { Text("Livre (EPUB)") }, { addMenu = false; pickBook.launch(arrayOf("application/epub+zip", "application/octet-stream")) },
                            leadingIcon = { Icon(Icons.Default.MenuBook, null) },
                        )
                        DropdownMenuItem(
                            { Text("Livre audio (fichier)") }, { addMenu = false; pickAudio.launch(AudioBooks.MIME_TYPES) },
                            leadingIcon = { Icon(Icons.Default.Headphones, null) },
                        )
                        DropdownMenuItem(
                            { Text("Depuis Audible") }, { addMenu = false; vm.open(Screen.Audible) },
                            leadingIcon = { Icon(Icons.Default.CloudDownload, null) },
                        )
                    }
                }
            }
        }
        full("filters") {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                LibraryFilter.entries.forEach { f ->
                    FilterChip(vm.libraryFilter == f, { vm.libraryFilter = f }, { Text(f.label, maxLines = 1, softWrap = false) })
                }
                Spacer(Modifier.width(6.dp))
                FilterChip(
                    vm.librarySortByTitle, { vm.toggleLibrarySort() }, { Text("A–Z", maxLines = 1, softWrap = false) },
                    leadingIcon = { Icon(Icons.Default.SortByAlpha, "Trier par titre", Modifier.size(18.dp)) },
                )
            }
        }
        if (resume != null) full("resume") { ResumeCard(vm, resume.first.item, resume.second) }
        if (shown.isEmpty()) {
            full("empty") {
                Empty(
                    when {
                        data.library.isEmpty() -> "Ta bibliothèque est vide.\nTrouve une série dans Découvrir ou Recherche : elle arrive ici dès que tu la lis.\nPour un livre ou un livre audio, touche + (EPUB, fichier audio ou Audible)."
                        else -> "Rien dans « ${vm.libraryFilter.label} »."
                    },
                )
            }
        }
        items(shown, key = { it.item.key }) { e ->
            val item = e.item
            val last = data.progress[item.key]?.last
            if (item.source == AudioBooks.SOURCE) {
                val state = when {
                    e.finished -> "Écouté"
                    last != null -> "${audioPercent(last)} %"
                    else -> item.audio?.duration?.takeIf { it > 0 }?.let(AudioBooks::duration) ?: "Pas commencé"
                }
                SeriesCell(
                    title = item.title, cover = item.cover ?: vm.app.audio.localCover(item.slug), source = item.source,
                    badge = "\uD83C\uDFA7",
                    subtitle = if (item.slug in located) state else "$state · pas sur l'appareil", progress = e.progress,
                    selected = vm.isSide(item.source, item.slug), fresh = !e.started,
                    onClick = { vm.openDetail(Screen.Audiobook(item.slug)) },
                )
            } else if (item.source == Books.SOURCE) {
                val state = when {
                    e.finished -> "Lu"
                    last != null -> "${Books.percent(last)} %"
                    else -> "Pas commencé"
                }
                SeriesCell(
                    title = item.title, cover = item.cover ?: vm.app.books.localCover(item.slug), source = item.source,
                    subtitle = if (item.slug in books) state else "$state · fichier absent", progress = e.progress,
                    selected = vm.isSide(item.source, item.slug), fresh = !e.started,
                    onClick = { vm.openDetail(Screen.Book(item.slug)) },
                )
            } else {
                val offline = done.any { it.startsWith(seriesKey(item.source, item.slug.replace('/', '_')) + ":") }
                SeriesCell(
                    title = item.title, cover = item.cover, source = item.source,
                    badge = e.unread.takeIf { it > 0 }?.toString(),
                    subtitle = when {
                        last != null -> last.chapterName + if (e.unread > 0) " · ${e.unread} non lus" else ""
                        e.finished -> "Tout lu"
                        else -> "Pas commencé"
                    },
                    progress = e.progress, enabled = online || offline,
                    selected = vm.isSide(item.source, item.slug), fresh = !e.started,
                    onClick = { vm.openDetail(Screen.Series(item.source, item.slug, item.title, item.cover)) },
                )
            }
        }
    }
}

/** The last series or book being read, to go back to its page in one touch. */
@Composable
private fun ResumeCard(vm: MainViewModel, item: LibraryItem, last: app.grimoire.data.LastRead) {
    val isAudio = item.source == AudioBooks.SOURCE
    val isBook = item.source == Books.SOURCE || isAudio
    // The last chapter read to its end: « Reprendre » goes on with the next one, not back to it.
    val next = if (isBook) null else {
        val chapters = vm.cachedChapters(item.source, item.slug)
        val read = vm.progress(item.key).read
        if (last.chapter in read) chapters.filterNot { it.locked || it.id in read }.minByOrNull { it.number } else null
    }
    val resume = {
        if (isAudio) vm.playAudio(item.slug) else if (isBook) vm.open(Screen.BookReader(item.slug)) else vm.open(Screen.Reader(item.source, item.slug, next?.id ?: last.chapter))
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable(onClick = resume),
    ) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Cover(item.cover ?: if (isAudio) vm.app.audio.localCover(item.slug) else if (isBook) vm.app.books.localCover(item.slug) else null, item.source, Modifier.width(44.dp).aspectRatio(0.7f).clip(MaterialTheme.shapes.extraSmall))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(if (isAudio) "REPRENDRE L'ÉCOUTE" else "REPRENDRE", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.SemiBold)
                Text(
                    if (isBook) item.title else "${item.title} · ${next?.name ?: last.chapterName}",
                    style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                val percent = if (isAudio) audioPercent(last) else if (isBook) Books.percent(last) else 0
                val fraction = if (isBook) percent / 100f else if (next != null) 0f else if (last.pages > 0) (last.page + 1f) / last.pages else 0f
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LinearProgressIndicator(progress = { fraction }, drawStopIndicator = {}, gapSize = 0.dp, modifier = Modifier.weight(1f).height(3.dp))
                    Text(
                        if (isBook) "$percent %" else if (next != null) "chapitre suivant" else if (last.pages > 0) "page ${last.page + 1} / ${last.pages}" else "",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            FilledIconButton(onClick = resume) { Icon(Icons.Default.PlayArrow, "Reprendre la lecture") }
        }
    }
}

// ---------------- Découvrir ----------------

@Composable
private fun DiscoverTab(vm: MainViewModel, online: Boolean) {
    val data by vm.data.collectAsState()
    val enabled = data.readable
    LaunchedEffect(online, enabled.map { it.id }) {
        val l = vm.discover.listing
        if (online && enabled.isNotEmpty() && (l.items.isEmpty() || vm.discover.sources.isEmpty()) && !l.loading) vm.discover()
    }
    // "Genres" is picked before its genre is.
    var genresOpen by rememberSaveable { mutableStateOf(false) }
    val tabs = Feed.entries.map { it.label } + "Genres"
    val selected = if (vm.genre != null || genresOpen) Feed.entries.size else vm.feed.ordinal
    Column(Modifier.fillMaxSize()) {
        ScreenTitle("Découvrir", Modifier.padding(start = Gutter, end = 8.dp)) { SourcePicker(vm, vm.discoverSource, online) { vm.discover(source = it) } }
        ScrollableTabRow(selectedTabIndex = selected, edgePadding = Gutter, divider = {}) {
            tabs.forEachIndexed { i, label ->
                Tab(
                    selected = i == selected, enabled = online,
                    onClick = {
                        if (i < Feed.entries.size) {
                            genresOpen = false
                            vm.discover(feed = Feed.entries[i], genre = null)
                        } else {
                            genresOpen = true
                            vm.loadGenres()
                        }
                    },
                    text = { Text(label, maxLines = 1) },
                )
            }
        }
        when {
            enabled.isEmpty() -> NoSource(vm)
            !online -> Empty("Hors ligne : Découvrir a besoin d'internet.\nTa bibliothèque montre ce qui est téléchargé.")
            genresOpen && vm.genre == null -> GenrePicker(vm)
            else -> {
                if (vm.genre != null) {
                    Row(Modifier.padding(horizontal = Gutter, vertical = 8.dp)) {
                        FilterChip(true, { vm.discover(genre = null); genresOpen = true }, { Text(vm.genre?.name.orEmpty()) }, trailingIcon = { Icon(Icons.Default.Close, "Autre genre", Modifier.size(18.dp)) })
                    }
                }
                ListingGrid(
                    vm, vm.discover, showSource = vm.discoverSource == null && enabled.size > 1,
                    ranked = vm.genre == null && vm.feed == Feed.POPULAR,
                    emptyText = if (vm.feed == Feed.ADDED && vm.genre == null) "Les sources actives ne disent pas leurs ajouts récents." else "Rien pour l'instant.",
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GenrePicker(vm: MainViewModel) {
    val all = vm.genresInScope()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Gutter)) {
        when {
            all.isEmpty() && vm.loadingGenres -> CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
            all.isEmpty() -> Empty("Aucun genre pour ces sources.")
            else -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                all.forEach { g -> FilterChip(false, { vm.discover(genre = g) }, { Text(g.name) }) }
            }
        }
    }
}

/** "Toutes les sources" or one of them, in a menu; hidden with a single source. */
@Composable
private fun SourcePicker(vm: MainViewModel, selected: String?, online: Boolean, onPick: (String?) -> Unit) {
    val data by vm.data.collectAsState()
    val enabled = data.readable
    if (enabled.size < 2) return
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected != null, { open = true },
            { Text(enabled.firstOrNull { it.id == selected }?.name ?: "Toutes les sources", maxLines = 1) },
            trailingIcon = { Icon(Icons.Default.ArrowDropDown, null, Modifier.size(18.dp)) }, enabled = online,
        )
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text("Toutes les sources") }, { open = false; onPick(null) })
            enabled.forEach { s -> DropdownMenuItem({ Text(s.name) }, { open = false; onPick(s.id) }) }
        }
    }
}

// ---------------- Recherche ----------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchTab(vm: MainViewModel, online: Boolean) {
    val data by vm.data.collectAsState()
    val enabled = data.readable
    var text by rememberSaveable { mutableStateOf(vm.query) }
    var sheet by rememberSaveable { mutableStateOf(false) }
    val field = remember { FocusRequester() }
    LaunchedEffect(online, enabled.map { it.id }) {
        // The source picked was disabled or removed: back to all of them.
        if (vm.searchSource != null && enabled.none { it.id == vm.searchSource }) vm.search(source = null)
        vm.loadFilters()
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Wide enough: the filters stay on the left; otherwise they open from the bottom.
        val panel = maxWidth >= 720.dp
        // Unfolded with the sheet open: the panel replaces it, and folding again does not reopen it.
        LaunchedEffect(panel) { if (panel) sheet = false }
        Row(Modifier.fillMaxSize()) {
            if (panel) {
                Column(Modifier.width(300.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(Gutter)) {
                    Filters(vm, text, online)
                }
                VerticalDivider()
            }
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Row(Modifier.padding(start = Gutter, end = Gutter, top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val scopeName = vm.searchSource?.let { id -> enabled.firstOrNull { it.id == id }?.name }
                    OutlinedTextField(
                        text, { text = it },
                        placeholder = { Text(if (scopeName != null) "Rechercher dans $scopeName" else "Titre, auteur…", maxLines = 1) },
                        leadingIcon = { Icon(Icons.Default.Search, null) },
                        trailingIcon = {
                            if (text.isNotEmpty()) IconButton(onClick = { text = ""; vm.search("") }) { Icon(Icons.Default.Close, "Effacer") }
                        },
                        singleLine = true, enabled = online,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { vm.search(text) }),
                        modifier = Modifier.weight(1f).focusRequester(field),
                    )
                    if (!panel) {
                        val n = vm.filters.count
                        FilledTonalButton(onClick = { sheet = true }, enabled = online, contentPadding = PaddingValues(horizontal = 12.dp)) {
                            Icon(Icons.Default.FilterList, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (n > 0) "Filtres · $n" else "Filtres", maxLines = 1)
                        }
                    }
                }
                SearchScope(vm, text, online, onMissingText = { field.requestFocus() })
                when {
                    enabled.isEmpty() && data.webSearches.isNotEmpty() -> Empty("Tape un titre, puis choisis le site où chercher.")
                    enabled.isEmpty() -> NoSource(vm)
                    !online -> Empty("Hors ligne : la recherche a besoin d'internet.")
                    !vm.searching -> Empty("Tape un titre puis lance la recherche, ou choisis des filtres.")
                    else -> ListingGrid(vm, vm.search, showSource = vm.searchSource == null && enabled.size > 1, emptyText = "Aucun résultat.")
                }
            }
        }
        if (sheet && !panel) {
            ModalBottomSheet(onDismissRequest = { sheet = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = Gutter).navigationBarsPadding()) {
                    Filters(vm, text, online)
                    Button(onClick = { sheet = false }, modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp).height(48.dp)) { Text("Voir les résultats") }
                }
            }
        }
    }
}

/**
 * Where the search goes, always in sight under the field: the sources, whose results are shown
 * together in the grid, then the web searches, which each open the text in the browser.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchScope(vm: MainViewModel, text: String, online: Boolean, onMissingText: () -> Unit) {
    val data by vm.data.collectAsState()
    val enabled = data.readable
    val focus = LocalFocusManager.current
    fun pick(source: String?) {
        focus.clearFocus()
        vm.search(text, source)
    }
    // Side by side when both fit, one under the other on a phone.
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = Gutter), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        if (enabled.isNotEmpty()) ScopeRow("Mangas") {
            if (enabled.size > 1) ScopeChip("Toutes", vm.searchSource == null, online) { pick(null) }
            enabled.forEach { s ->
                ScopeChip(s.name, enabled.size == 1 || vm.searchSource == s.id, online) { pick(if (enabled.size == 1) null else s.id) }
            }
        }
        if (data.webSearches.isNotEmpty()) ScopeRow("Sur le web") {
            data.webSearches.forEach { s ->
                AssistChip(
                    onClick = {
                        if (text.isBlank()) {
                            vm.show("Tape d'abord ce que tu cherches")
                            onMissingText()
                        } else vm.searchWeb(s, text)
                    },
                    enabled = online,
                    label = { Text(s.name, maxLines = 1) },
                    leadingIcon = { Icon(Icons.Default.Public, null, Modifier.size(18.dp)) },
                    trailingIcon = { Icon(Icons.AutoMirrored.Filled.OpenInNew, "Ouvre le navigateur", Modifier.size(16.dp)) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScopeRow(title: String, chips: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            title, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, maxLines = 1,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 10.dp),
        )
        // Wraps rather than scrolls: a site out of sight would not be found.
        FlowRow(Modifier.weight(1f, fill = false), horizontalArrangement = Arrangement.spacedBy(6.dp)) { chips() }
    }
}

@Composable
private fun ScopeChip(name: String, on: Boolean, online: Boolean, onClick: () -> Unit) =
    FilterChip(
        on, onClick, { Text(name, maxLines = 1) }, enabled = online,
        leadingIcon = if (on) ({ Icon(Icons.Default.Check, null, Modifier.size(18.dp)) }) else null,
    )

/** Recherche › Filtres: what the sites' search can filter on. Each change runs the search again. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Filters(vm: MainViewModel, text: String, online: Boolean) {
    val f = vm.filters
    fun apply(next: SearchFilters) = vm.search(text, filters = next)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Filtres", style = MaterialTheme.typography.titleLarge, fontFamily = TitleFont, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        if (f.active) TextButton(onClick = { apply(SearchFilters()) }) { Text("Réinitialiser") }
    }
    val spec: FilterSpec = vm.filtersInScope()
    if (spec.types.isEmpty() && spec.sorts.isEmpty() && spec.genres.isEmpty() && spec.statuses.isEmpty() && !spec.chapters) {
        Text(
            if (vm.loadingFilters) "Chargement des filtres…" else "Ces sources n'ont pas de filtres.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 12.dp),
        )
        return
    }
    if (spec.types.isNotEmpty()) FilterSection("Type") {
        FilterChip(f.types.isEmpty(), { apply(f.copy(types = emptySet())) }, { Text("Tout") }, enabled = online)
        spec.types.forEach { o -> MultiChip(o, o.id in f.types, online) { apply(f.copy(types = f.types.toggle(o.id))) } }
    }
    if (spec.sorts.isNotEmpty()) FilterSection("Trier par") {
        spec.sorts.forEach { o -> MultiChip(o, f.sort == o.id, online) { apply(f.copy(sort = if (f.sort == o.id) null else o.id)) } }
    }
    if (spec.genres.isNotEmpty()) FilterSection("Genres · au moins un") {
        spec.genres.forEach { g -> MultiChip(FilterOption(g, g), g in f.genres, online) { apply(f.copy(genres = f.genres.toggle(g))) } }
    }
    if (spec.statuses.isNotEmpty()) FilterSection("Statut") {
        FilterChip(f.status == null, { apply(f.copy(status = null)) }, { Text("Tous") }, enabled = online)
        spec.statuses.forEach { o -> MultiChip(o, f.status == o.id, online) { apply(f.copy(status = if (f.status == o.id) null else o.id)) } }
    }
    if (spec.chapters) FilterSection("Chapitres") {
        FilterChip(f.chapters == null, { apply(f.copy(chapters = null)) }, { Text("Tous") }, enabled = online)
        ChapterRange.entries.forEach { r ->
            FilterChip(f.chapters == r, { apply(f.copy(chapters = if (f.chapters == r) null else r)) }, { Text(r.label) }, enabled = online)
        }
    }
}

private fun Set<String>.toggle(v: String) = if (v in this) this - v else this + v

@Composable
private fun MultiChip(o: FilterOption, on: Boolean, online: Boolean, onClick: () -> Unit) =
    FilterChip(on, onClick, { Text(o.label, maxLines = 1) }, enabled = online)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilterSection(title: String, chips: @Composable () -> Unit) {
    Text(
        title.uppercase(), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 14.dp, bottom = 2.dp),
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { chips() }
}

@Composable
private fun NoSource(vm: MainViewModel) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Empty("Aucune source active.")
        TextButton(onClick = { vm.open(Screen.Sources) }) { Text("Gérer les sources") }
    }
}

/** Infinite grid of a [Lister]; a failing source shows its error under the rest, with a retry. */
@Composable
private fun ListingGrid(vm: MainViewModel, lister: Lister, showSource: Boolean, emptyText: String, ranked: Boolean = false) {
    val data by vm.data.collectAsState()
    val listing = lister.listing
    val grid = rememberLazyGridState()
    val nearEnd by remember {
        derivedStateOf { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= grid.layoutInfo.totalItemsCount - 6 } ?: false }
    }
    LaunchedEffect(nearEnd, listing.items.size) { if (nearEnd) lister.more() }
    LazyVerticalGrid(
        state = grid,
        columns = GridCells.Adaptive(CoverMin),
        contentPadding = PaddingValues(Gutter),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        itemsIndexed(listing.items, key = { _, it -> it.key }) { i, f ->
            SeriesCell(
                f.series.title, f.series.cover, f.source,
                badge = if (ranked) "${i + 1}" else null,
                subtitle = if (showSource) data.sources.firstOrNull { it.id == f.source }?.name else null,
                selected = vm.isSide(f.source, f.series.slug),
                onClick = { vm.openDetail(Screen.Series(f.source, f.series.slug, f.series.title, f.series.cover)) },
            )
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                listing.errors.forEach { (id, e) ->
                    val name = data.sources.firstOrNull { it.id == id }?.name ?: id
                    Text("$name : $e", color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                }
                when {
                    listing.loading -> CircularProgressIndicator()
                    listing.errors.isNotEmpty() -> TextButton(onClick = { lister.retry() }) { Text("Réessayer") }
                    listing.items.isEmpty() && !lister.hasNext -> Text(emptyText, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
fun Empty(text: String) {
    Box(Modifier.fillMaxWidth().padding(32.dp), Alignment.Center) {
        Text(text, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

fun Modifier.tappable(onClick: () -> Unit): Modifier = clickable(onClick = onClick)
