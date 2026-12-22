package app.grimoire.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.RemoveDone
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.launch
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.VerticalDivider
import androidx.compose.ui.graphics.Color
import app.grimoire.MainViewModel
import app.grimoire.Screen
import app.grimoire.data.seriesKey
import app.grimoire.download.Downloads
import app.grimoire.source.ChapterInfo
import app.grimoire.suite.ConfirmDialog
import app.grimoire.suite.SuiteBanner
import app.grimoire.suite.SuiteTopBar
import app.grimoire.suite.Tone
import app.grimoire.suite.topBarInsets
import androidx.compose.foundation.layout.windowInsetsPadding

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SeriesScreen(vm: MainViewModel, s: Screen.Series) {
    val context = LocalContext.current
    val key = seriesKey(s.source, s.slug)
    LaunchedEffect(key) { vm.loadSeries(s.source, s.slug) }
    val view = vm.series[key]
    val details = view?.details
    val data by vm.data.collectAsState()
    val done by vm.app.downloads.done.collectAsState()
    val running by vm.app.downloads.running.collectAsState()
    val online by vm.app.online.collectAsState()
    val progress = data.progress[key]
    val read = progress?.read.orEmpty()
    var selected by remember(key) { mutableStateOf(setOf<String>()) }
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    fun downloaded(c: ChapterInfo) = Downloads.key(s.source, s.slug, c.id) in done
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // Items above the chapters: header (with the loading state) and the read button on a narrow
    // screen, where they scroll with the list; then the count. Set by the layout.
    val layout = remember { object { var before = 3 } }
    val started = read.isNotEmpty() || progress?.last != null
    var chapterFilter by rememberSaveable(key) { mutableStateOf(ChapterFilter.ALL) }
    fun shown(d: app.grimoire.source.SeriesDetails) = d.chapters.filter { c ->
        when (chapterFilter) {
            ChapterFilter.ALL -> true
            ChapterFilter.UNREAD -> c.id !in read
            ChapterFilter.OFFLINE -> downloaded(c)
        }
    }
    /** Brings the chapter to read in the middle of the screen. */
    suspend fun toCurrent(d: app.grimoire.source.SeriesDetails) {
        val before = layout.before
        val next = vm.nextToRead(s.source, d) ?: return
        val index = shown(d).indexOfFirst { it.id == next.id }.takeIf { it >= 0 } ?: return
        list.scrollToItem(before + index)
        // From where the item really is: at the end of the list (chapter 1, newest first) it cannot
        // go to the top, and moving it by half a screen used to push it out of sight.
        val info = list.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.index == before + index } ?: return
        val middle = (info.viewportStartOffset + info.viewportEndOffset) / 2f
        list.scrollBy(item.offset + item.size / 2f - middle)
    }
    // A series being read opens on its current chapter rather than on the newest; once only, so
    // coming back from the reader keeps the list where it was.
    var centered by rememberSaveable(key) { mutableStateOf(false) }
    LaunchedEffect(details != null) {
        if (details != null && !centered && details.chapters.isNotEmpty()) {
            centered = true
            if (started) toCurrent(details)
        }
    }

    Scaffold(
        topBar = {
            if (selected.isEmpty()) {
                SuiteTopBar(details?.title ?: s.title, onBack = { vm.back() }) {
                    if (details != null) {
                        IconButton(onClick = { vm.toggleLibrary(s.source, details) }) {
                            val inLib = data.library.any { it.key == key }
                            Icon(if (inLib) Icons.Default.Bookmark else Icons.Default.BookmarkBorder, if (inLib) "Retirer de la bibliothèque" else "Ajouter à la bibliothèque")
                        }
                        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Plus") }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text("Tout marquer comme lu") }, { menu = false; vm.markRead(s.source, s.slug, details.chapters.map { it.id }) }, leadingIcon = { Icon(Icons.Default.DoneAll, null) })
                            DropdownMenuItem({ Text("Réinitialiser la lecture") }, { menu = false; confirmReset = true }, leadingIcon = { Icon(Icons.Default.RemoveDone, null) })
                            DropdownMenuItem({ Text("Télécharger les non lus") }, { menu = false; vm.download(s.source, s.slug, details.chapters.filter { it.id !in read }.sortedBy { it.number }) }, enabled = online, leadingIcon = { Icon(Icons.Default.Download, null) })
                            DropdownMenuItem({ Text("Supprimer les téléchargements") }, { menu = false; confirmDelete = true }, leadingIcon = { Icon(Icons.Default.DeleteOutline, null) })
                            DropdownMenuItem({ Text("Ouvrir sur le site") }, {
                                menu = false
                                vm.app.sources.get(s.source)?.let { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it.seriesUrl(s.slug)))) }
                            }, leadingIcon = { Icon(Icons.Default.OpenInBrowser, null) })
                        }
                    }
                }
            } else {
                SelectionBar(
                    count = selected.size,
                    onClose = { selected = emptySet() },
                    onAll = { selected = details?.chapters.orEmpty().filterNot { it.locked }.map { it.id }.toSet() },
                )
            }
        },
        bottomBar = {
            if (selected.isNotEmpty()) {
                SelectionActions(
                    onRead = { vm.markRead(s.source, s.slug, selected); selected = emptySet() },
                    onReadBelow = {
                        // "Lus jusqu'ici": every chapter up to the newest one selected.
                        details?.let { d ->
                            val top = d.chapters.filter { it.id in selected }.maxOf { it.number }
                            vm.markRead(s.source, s.slug, d.chapters.filter { it.number <= top }.map { it.id })
                        }
                        selected = emptySet()
                    },
                    onUnread = { vm.markUnread(s.source, s.slug, selected); selected = emptySet() },
                    onDownload = {
                        details?.let { d -> vm.download(s.source, s.slug, d.chapters.filter { it.id in selected }.sortedBy { it.number }) }
                        selected = emptySet()
                    },
                    online = online,
                )
            }
        },
    ) { padding ->
        BoxWithConstraints(Modifier.padding(padding).fillMaxSize()) {
            // Wide (a phone on its side, a Fold opened): the series on the left, its chapters on the right.
            val wide = maxWidth >= 600.dp
            val roomy = maxWidth >= 840.dp
            layout.before = if (wide) 1 else 3
            val next = details?.let { vm.nextToRead(s.source, it) }
            @Composable
            fun ReadButton(modifier: Modifier) {
                // Once started, « Continuer » sits on the chapter in progress, in the list (which
                // opens centred on it); this button is only for the first reading.
                if (details == null || next == null || started) return
                Button(
                    onClick = { vm.read(s.source, details, next) },
                    enabled = online || downloaded(next),
                    modifier = modifier.height(52.dp),
                ) {
                    Icon(Icons.Default.PlayArrow, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Lire · " + next.name,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            val chapters: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
                if (details != null) {
                    // Stays at the top while the chapters scroll: how many, the newest, a jump to
                    // either the newest or the chapter in progress, and which chapters to show.
                    stickyHeader(key = "count") {
                        val latest = details.chapters.maxByOrNull { it.number }
                        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(start = 16.dp, end = 4.dp, bottom = 4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                                    val unread = details.chapters.count { !it.locked && it.id !in read }
                                    Text(
                                        "${details.chapters.size} chapitres · " + if (unread == 0) "tout lu" else "$unread non lus",
                                        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                                    )
                                    if (latest != null) {
                                        Text(
                                            "Dernier : ${latest.name}", style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                if (started) TextButton(onClick = { scope.launch { toCurrent(details) } }) { Text("En cours") }
                                TextButton(onClick = { scope.launch { list.scrollToItem(layout.before - 1) } }) { Text("Dernier") }
                            }
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                ChapterFilter.entries.forEach { f ->
                                    FilterChip(chapterFilter == f, { chapterFilter = f }, { Text(f.label, maxLines = 1) })
                                }
                            }
                        }
                    }
                    val current = next?.takeIf { started }?.id
                    items(shown(details), key = { it.id }) { c ->
                        val isRead = c.id in read
                        val isDone = downloaded(c)
                        val pct = running[Downloads.key(s.source, s.slug, c.id)]
                        val available = !c.locked && (online || isDone)
                        val isSelected = c.id in selected
                        val isCurrent = c.id == current
                        val last = progress?.last?.takeIf { it.chapter == c.id }
                        val page = progress?.pages?.get(c.id)?.takeIf { !isRead }
                        Row(
                            Modifier.fillMaxWidth()
                                .background(
                                    when {
                                        isSelected -> MaterialTheme.colorScheme.secondaryContainer
                                        isCurrent -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                        else -> MaterialTheme.colorScheme.surface
                                    },
                                )
                                .combinedClickable(
                                    enabled = available || selected.isNotEmpty(),
                                    onClick = {
                                        if (selected.isNotEmpty()) selected = if (isSelected) selected - c.id else selected + c.id
                                        else vm.read(s.source, details, c)
                                    },
                                    onLongClick = { selected = selected + c.id },
                                )
                                .padding(start = 8.dp, end = 16.dp, top = 10.dp, bottom = 10.dp)
                                .alpha(if (!available) 0.38f else if (isRead) 0.55f else 1f),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // Unread: a dot, so new chapters stand out.
                            Box(Modifier.size(8.dp).clip(CircleShape).background(if (!isRead && !isCurrent && !c.locked) MaterialTheme.colorScheme.primary else Color.Transparent))
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(c.name, fontWeight = if (isRead) FontWeight.Normal else FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    listOfNotNull(
                                        if (isCurrent) "En cours" else c.date.takeIf { it > 0 }?.let { relativeDay(it) },
                                        when {
                                            last != null && last.pages > 0 && !isRead -> "page ${last.page + 1} / ${last.pages}"
                                            page != null -> "page ${page + 1}"
                                            else -> null
                                        },
                                        if (isDone && isRead) "téléchargé" else null,
                                    ).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (isCurrent && last != null && last.pages > 0) {
                                    LinearProgressIndicator(
                                        progress = { (last.page + 1f) / last.pages }, drawStopIndicator = {}, gapSize = 0.dp,
                                        modifier = Modifier.padding(top = 4.dp).fillMaxWidth(0.7f).height(3.dp),
                                    )
                                }
                            }
                            if (isCurrent && !c.locked) {
                                Button(
                                    onClick = { vm.read(s.source, details, c) },
                                    enabled = available,
                                    contentPadding = PaddingValues(start = 10.dp, end = 14.dp),
                                    modifier = Modifier.padding(start = 8.dp).height(36.dp),
                                ) {
                                    Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Continuer", maxLines = 1)
                                }
                            }
                            when {
                                pct != null && pct <= 0f -> CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                                pct != null -> CircularProgressIndicator(progress = { pct }, modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                                isDone -> Icon(Icons.Default.DownloadDone, "Téléchargé", tint = MaterialTheme.colorScheme.primary)
                                !c.locked && online && !isRead -> IconButton(onClick = { vm.download(s.source, s.slug, listOf(c)) }) { Icon(Icons.Default.Download, "Télécharger") }
                            }
                            if (isRead) {
                                Spacer(Modifier.width(4.dp))
                                Icon(Icons.Default.CheckCircle, "Lu", tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(18.dp))
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    }
                    if (shown(details).isEmpty()) item(key = "none") { Empty("Aucun chapitre « ${chapterFilter.label} ».") }
                } else if (view?.loading != true) {
                    item { Empty(if (online) "Fiche indisponible." else "Hors ligne : cette série n'a pas encore été ouverte.") }
                }
            }
            if (wide) {
                Row(Modifier.fillMaxSize()) {
                    Column(Modifier.width(if (roomy) 340.dp else 280.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
                        Header(vm, s, details, stacked = true)
                        view?.error?.let { e -> SuiteBanner(e, tone = Tone.Error, title = "Mise à jour impossible") }
                        if (view?.loading == true) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                        ReadButton(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
                    }
                    VerticalDivider()
                    LazyColumn(Modifier.weight(1f).fillMaxHeight(), state = list, contentPadding = PaddingValues(bottom = 24.dp)) {
                        chapters()
                    }
                }
            } else {
                LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = 24.dp)) {
                    item {
                        Column {
                            Header(vm, s, details)
                            view?.error?.let { e -> SuiteBanner(e, tone = Tone.Error, title = "Mise à jour impossible") }
                            if (view?.loading == true) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                        }
                    }
                    item { ReadButton(Modifier.fillMaxWidth().padding(16.dp)) }
                    chapters()
                }
            }
        }
    }
    if (confirmReset) {
        ConfirmDialog(
            "Réinitialiser la lecture ?", "Tous les chapitres redeviennent non lus et la position de lecture est oubliée.", "Réinitialiser",
            onConfirm = { vm.resetReading(s.source, s.slug) }, onDismiss = { confirmReset = false }, destructive = true,
        )
    }
    if (confirmDelete) {
        ConfirmDialog(
            "Supprimer les téléchargements ?", "Les chapitres téléchargés de cette série sont effacés du téléphone.", "Supprimer",
            onConfirm = { vm.app.downloads.deleteSeries(s.source, s.slug) }, onDismiss = { confirmDelete = false }, destructive = true,
        )
    }
}

@Composable
private fun Header(vm: MainViewModel, s: Screen.Series, details: app.grimoire.source.SeriesDetails?, stacked: Boolean = false) {
    var expanded by remember { mutableStateOf(false) }
    @Composable
    fun Info(modifier: Modifier) = Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(details?.title ?: s.title, style = MaterialTheme.typography.headlineSmall, fontFamily = TitleFont, fontWeight = FontWeight.Bold)
            listOfNotNull(details?.author, details?.artist?.takeIf { it != details?.author }).takeIf { it.isNotEmpty() }?.let {
                Text(it.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            details?.status?.let { Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) }
            val sourceName = vm.data.value.sources.firstOrNull { it.id == s.source }?.name
            if (sourceName != null) Text(sourceName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    if (stacked) {
        // Narrow column next to the chapters: the cover above the title.
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Cover(details?.cover ?: s.cover, s.source, Modifier.width(150.dp).aspectRatio(0.7f).clip(MaterialTheme.shapes.medium))
            Info(Modifier.fillMaxWidth())
        }
    } else {
        Row(Modifier.padding(16.dp)) {
            Cover(details?.cover ?: s.cover, s.source, Modifier.width(110.dp).height(157.dp).clip(MaterialTheme.shapes.medium))
            Info(Modifier.padding(start = 14.dp).weight(1f))
        }
    }
    if (details != null) {
        if (details.genres.isNotEmpty()) {
            Text(details.genres.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
        }
        details.description?.let { d ->
            Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).tappable { expanded = !expanded }) {
                Text(d, style = MaterialTheme.typography.bodyMedium, maxLines = if (expanded) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private enum class ChapterFilter(val label: String) { ALL("Tous"), UNREAD("Non lus"), OFFLINE("Téléchargés") }

@Composable
private fun SelectionBar(count: Int, onClose: () -> Unit, onAll: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer).windowInsetsPadding(topBarInsets()).padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Annuler la sélection") }
        Text(if (count == 1) "1 chapitre" else "$count chapitres", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        TextButton(onClick = onAll) { Text("Tout sélectionner") }
    }
}

/** What to do with the selection: icons with their name below, so the two "read" marks are clear. */
@Composable
private fun SelectionActions(onRead: () -> Unit, onReadBelow: () -> Unit, onUnread: () -> Unit, onDownload: () -> Unit, online: Boolean) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 6.dp)) {
            Action(Icons.Default.Done, "Lu", onRead)
            Action(Icons.Default.DoneAll, "Lus jusqu'ici", onReadBelow)
            Action(Icons.Default.RemoveDone, "Non lu", onUnread)
            Action(Icons.Default.Download, "Télécharger", onDownload, enabled = online)
        }
    }
}

@Composable
private fun RowScope.Action(icon: ImageVector, label: String, onClick: () -> Unit, enabled: Boolean = true) {
    Column(
        Modifier.weight(1f).clip(MaterialTheme.shapes.medium).clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 6.dp).alpha(if (enabled) 1f else 0.38f),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null)
        Text(label, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center, maxLines = 1)
    }
}
