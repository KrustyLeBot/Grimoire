package app.grimoire.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.RemoveDone
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.grimoire.MainViewModel
import app.grimoire.Screen
import app.grimoire.audio.Audible
import app.grimoire.audio.AudibleBook
import app.grimoire.audio.AudioBooks
import app.grimoire.audio.AudioPlayer
import app.grimoire.data.seriesKey
import app.grimoire.suite.ConfirmDialog
import app.grimoire.suite.SectionTitle
import app.grimoire.suite.SettingsCard
import app.grimoire.suite.SettingsHint
import app.grimoire.suite.SuiteBanner
import app.grimoire.suite.SuiteTopBar
import app.grimoire.suite.Tone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** "62 %" of a book listened to, from its synced position. */
fun audioPercent(last: app.grimoire.data.LastRead?): Int = (last?.overall ?: 0) / 10

/** An audiobook's page: what it is, how far it is listened to, its chapters, and where its file is on this device. */
@Composable
fun AudiobookScreen(vm: MainViewModel, id: String) {
    val data by vm.data.collectAsState()
    val located by vm.app.audio.located.collectAsState()
    val playing by vm.app.player.state.collectAsState()
    val key = seriesKey(AudioBooks.SOURCE, id)
    val item = data.library.firstOrNull { it.key == key }
    val progress = data.progress[key]
    val audio = item?.audio
    val read = AudioBooks.READ in progress?.read.orEmpty()
    val last = progress?.last
    var menu by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<String?>(null) }
    val file = located[id]
    // No summary yet: Audible's catalogue gives one (by ASIN, else by title and author), once per visit.
    LaunchedEffect(id, audio?.description == null) {
        if (item != null && audio?.description == null && vm.audioLookup[id] == null) vm.describeAudio(id, automatic = true)
    }

    Scaffold(topBar = {
        SuiteTopBar(item?.title ?: "Livre audio", onBack = { vm.back() }) {
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Plus") }
            DropdownMenu(menu, { menu = false }) {
                if (read) DropdownMenuItem({ Text("Marquer comme non écouté") }, { menu = false; vm.markUnread(AudioBooks.SOURCE, id, listOf(AudioBooks.READ)) }, leadingIcon = { Icon(Icons.Default.RemoveDone, null) })
                else DropdownMenuItem({ Text("Marquer comme écouté") }, { menu = false; vm.markRead(AudioBooks.SOURCE, id, listOf(AudioBooks.READ)) }, leadingIcon = { Icon(Icons.Default.Done, null) })
                DropdownMenuItem({ Text("Réinitialiser l'écoute") }, { menu = false; confirm = "reset" }, leadingIcon = { Icon(Icons.Default.RemoveDone, null) })
                DropdownMenuItem({ Text("Chercher les infos sur Audible") }, { menu = false; search = true }, leadingIcon = { Icon(Icons.Default.Search, null) })
                DropdownMenuItem({ Text(if (file != null) "Changer de fichier" else "Choisir le fichier") }, { menu = false; vm.askFile(id) }, leadingIcon = { Icon(Icons.Default.FileOpen, null) })
                if (file != null) DropdownMenuItem({ Text("Supprimer le fichier de cet appareil") }, { menu = false; confirm = "delete" }, leadingIcon = { Icon(Icons.Default.DeleteOutline, null) })
                if (file != null) DropdownMenuItem({ Text("Oublier le fichier (sans le supprimer)") }, { menu = false; vm.forgetAudioFile(id) }, leadingIcon = { Icon(Icons.Default.RemoveCircleOutline, null) })
                DropdownMenuItem({ Text("Retirer de la bibliothèque") }, { menu = false; confirm = "remove" }, leadingIcon = { Icon(Icons.Default.RemoveCircleOutline, null) })
            }
        }
    }) { padding ->
        if (item == null) {
            Box(Modifier.padding(padding).fillMaxSize()) { Empty("Ce livre n'est plus dans la bibliothèque") }
            return@Scaffold
        }
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Row(Modifier.padding(16.dp)) {
                    Cover(item.cover ?: vm.app.audio.localCover(id), AudioBooks.SOURCE, Modifier.width(130.dp).aspectRatio(1f).clip(MaterialTheme.shapes.medium))
                    Column(Modifier.padding(start = 14.dp).weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(item.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        audio?.authors?.takeIf { it.isNotEmpty() }?.let { Text(it.joinToString(", "), style = MaterialTheme.typography.bodyMedium) }
                        audio?.narrators?.takeIf { it.isNotEmpty() }?.let {
                            Text("Lu par ${it.joinToString(", ")}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        listOfNotNull(audio?.series, audio?.duration?.takeIf { it > 0 }?.let(AudioBooks::duration), audio?.chapters?.size?.takeIf { it > 1 }?.let { "$it chapitres" })
                            .takeIf { it.isNotEmpty() }
                            ?.let { Text(it.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
            item {
                val percent = if (read) 100 else audioPercent(last)
                Column(Modifier.padding(horizontal = 16.dp)) {
                    val left = last?.let { (it.pages - it.page).coerceAtLeast(0) * 1000L }
                    Text(
                        when {
                            read -> "Écouté"
                            last != null -> "$percent % · ${last.chapterName}" + (left?.let { " · reste ${AudioBooks.duration(it)}" } ?: "")
                            else -> "Pas commencé"
                        },
                        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    if (last != null || read) LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
                }
                val current = playing.id == id
                Button(
                    onClick = { if (current) vm.open(Screen.Player) else vm.playAudio(id) },
                    modifier = Modifier.fillMaxWidth().padding(16.dp).height(52.dp),
                ) {
                    Icon(Icons.Default.PlayArrow, null)
                    Spacer(Modifier.width(8.dp))
                    Text(if (current) "Ouvrir le lecteur" else if (last != null && !read) "Reprendre" else "Écouter")
                }
                if (file == null) {
                    SuiteBanner(
                        "Les fichiers audio ne sont pas synchronisés : à la première écoute, Grimoire cherche dans ${vm.app.audio.folder.path}, sinon il te demande où est le fichier. Ta progression, elle, suit sur tous tes appareils.",
                        tone = Tone.Accent, title = "Pas encore sur cet appareil", icon = Icons.Default.FileOpen,
                    ) { OutlinedButton(onClick = { vm.askFile(id) }) { Text("Choisir") } }
                } else {
                    val name = remember(file) { vm.app.audio.displayName(android.net.Uri.parse(file)) ?: file }
                    Row(Modifier.padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Fichier : $name",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { confirm = "delete" }) { Icon(Icons.Default.DeleteOutline, "Supprimer le fichier de cet appareil") }
                    }
                    if (read) SuiteBanner(
                        "Écouté jusqu'au bout. Tu peux supprimer le fichier de cet appareil pour libérer de la place ; le livre reste dans ta bibliothèque.",
                        tone = Tone.Info, title = "Livre terminé", icon = Icons.Default.Done,
                    ) { OutlinedButton(onClick = { confirm = "delete" }) { Text("Supprimer") } }
                }
                vm.audioLookup[id]?.takeIf { it.length > 1 }?.let {
                    SuiteBanner(it, tone = Tone.Info, title = "Infos en ligne", icon = Icons.Default.Search) {
                        OutlinedButton(onClick = { search = true }) { Text("Chercher") }
                    }
                }
                if (audio?.asin == null && vm.audioLookup[id] != "…") {
                    TextButton(onClick = { search = true }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Pas les bonnes infos ? Chercher sur Audible") }
                }
                audio?.description?.let { d ->
                    Text(d, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                }
            }
            val chapters = audio?.chapters.orEmpty()
            if (chapters.size > 1) {
                item { Box(Modifier.padding(horizontal = 16.dp)) { SectionTitle("Chapitres") } }
                val position = if (playing.id == id) playing.position else (last?.page ?: -1) * 1000L
                val now = if (position >= 0) AudioBooks.chapterAt(chapters, position) else -1
                itemsIndexed(chapters) { i, c ->
                    ChapterRow(i, c.title, c.start, chapters.getOrNull(i + 1)?.start ?: audio?.duration ?: 0, i == now) { vm.playAudio(id, start = c.start) }
                }
            }
        }
    }

    if (search) AudibleSearchDialog(vm, id, item?.let { "${it.title} ${it.audio?.authors?.firstOrNull().orEmpty()}".trim() }.orEmpty()) { search = false }
    if (confirm == "reset") ConfirmDialog(
        "Réinitialiser l'écoute ?", "Le livre redevient non écouté et la position d'écoute est oubliée.", "Réinitialiser",
        onConfirm = {
            // Playing it: stopped first, or its next save would bring the position back.
            if (playing.id == id) vm.app.player.stop()
            vm.resetReading(AudioBooks.SOURCE, id)
        },
        onDismiss = { confirm = null }, destructive = true,
    )
    if (confirm == "delete") ConfirmDialog(
        "Supprimer le fichier ?", "Le fichier audio est supprimé de cet appareil seulement. Le livre reste dans ta bibliothèque avec ta progression, et tes autres appareils gardent leur copie.",
        "Supprimer", onConfirm = { vm.deleteAudioFile(id) }, onDismiss = { confirm = null }, destructive = true,
    )
    if (confirm == "remove") ConfirmDialog(
        "Retirer ce livre ?", "Il disparaît de la bibliothèque sur tous tes appareils, avec sa progression. Le fichier audio n'est pas supprimé.",
        "Retirer", onConfirm = { vm.removeAudiobook(id) }, onDismiss = { confirm = null }, destructive = true,
    )
}

@Composable
private fun ChapterRow(index: Int, title: String, start: Long, end: Long, current: Boolean, onClick: () -> Unit) {
    val color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title.ifBlank { "Chapitre ${index + 1}" }, color = color, fontWeight = if (current) FontWeight.SemiBold else null, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text(
            if (end > start) AudioBooks.clock(end - start) else AudioBooks.clock(start),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 12.dp),
        )
    }
}

/** Audible's catalogue, searched with the title (or what the user types): the book picked describes this one. */
@Composable
fun AudibleSearchDialog(vm: MainViewModel, id: String, initial: String, onClose: () -> Unit) {
    var query by rememberSaveable { mutableStateOf(initial) }
    var results by remember { mutableStateOf<List<AudibleBook>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun run() {
        if (query.isBlank()) return
        busy = true
        error = null
        scope.launch {
            try {
                results = vm.searchAudible(query)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = vm.describe(e)
            } finally {
                busy = false
            }
        }
    }
    LaunchedEffect(Unit) { run() }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Chercher sur Audible") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    query, { query = it }, singleLine = true, label = { Text("Titre, auteur ou ASIN") },
                    trailingIcon = { IconButton(onClick = ::run) { Icon(Icons.Default.Search, "Chercher") } },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { run() }),
                    modifier = Modifier.fillMaxWidth(),
                )
                when {
                    busy -> Box(Modifier.fillMaxWidth().padding(16.dp), Alignment.Center) { CircularProgressIndicator() }
                    error != null -> Text(error!!, color = MaterialTheme.colorScheme.error)
                    results?.isEmpty() == true -> Text("Aucun livre trouvé.")
                    else -> LazyColumn(Modifier.heightIn(max = 380.dp)) {
                        items(results.orEmpty(), key = { it.asin }) { b ->
                            AudibleRow(b, onClick = { vm.applyAudible(id, b); onClose() })
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Fermer") } },
    )
}

@Composable
private fun AudibleRow(b: AudibleBook, trailing: @Composable () -> Unit = {}, owned: Boolean? = null, onClick: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Cover(b.cover, AudioBooks.SOURCE, Modifier.size(56.dp).clip(MaterialTheme.shapes.extraSmall))
        Column(Modifier.weight(1f)) {
            Text(b.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(b.authors.firstOrNull(), b.narrators.firstOrNull()?.let { "lu par $it" }, b.minutes.takeIf { it > 0 }?.let { AudioBooks.duration(it * 60_000L) })
                    .joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (owned != null) OwnershipTag(b)
        }
        trailing()
    }
}

/** "Acheté" or "Audible Plus · temporaire", so a borrowed book is never taken for one that stays. */
@Composable
private fun OwnershipTag(b: AudibleBook) {
    val scheme = MaterialTheme.colorScheme
    val (bg, fg) = if (b.temporary) scheme.tertiaryContainer to scheme.onTertiaryContainer else scheme.secondaryContainer to scheme.onSecondaryContainer
    Text(
        ownership(b), style = MaterialTheme.typography.labelSmall, color = fg, maxLines = 1,
        modifier = Modifier.padding(top = 4.dp).clip(MaterialTheme.shapes.small).background(bg).padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

fun ownership(b: AudibleBook): String = when {
    !b.temporary -> "Acheté · définitif"
    b.until != null -> "Audible Plus · temporaire, jusqu'au ${b.until.split("-").reversed().joinToString("/")}"
    else -> "Audible Plus · temporaire"
}

/** The player: cover, chapter, position, jumps, speed, sleep timer, chapters. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(vm: MainViewModel) {
    val s by vm.app.player.state.collectAsState()
    val data by vm.data.collectAsState()
    val id = s.id
    val item = id?.let { i -> data.library.firstOrNull { it.key == seriesKey(AudioBooks.SOURCE, i) } }
    var chaptersOpen by remember { mutableStateOf(false) }
    var speedMenu by remember { mutableStateOf(false) }
    var sleepMenu by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf<Float?>(null) }
    Scaffold(topBar = {
        SuiteTopBar("Lecture", onBack = { vm.back() }) {
            if (id != null) TextButton(onClick = { vm.openDetail(Screen.Audiobook(id)) }) { Text("Fiche") }
        }
    }) { padding ->
        if (id == null || item == null) {
            Box(Modifier.padding(padding).fillMaxSize()) { Empty("Rien en lecture") }
            return@Scaffold
        }
        val chapters = item.audio?.chapters.orEmpty()
        val index = AudioBooks.chapterAt(chapters, s.position)
        val start = chapters.getOrNull(index)?.start ?: 0
        val end = chapters.getOrNull(index + 1)?.start ?: s.duration
        val span = (end - start).coerceAtLeast(1)
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(8.dp))
            Cover(item.cover ?: vm.app.audio.localCover(id), AudioBooks.SOURCE, Modifier.widthIn(max = 340.dp).fillMaxWidth(0.8f).aspectRatio(1f).clip(MaterialTheme.shapes.large))
            Spacer(Modifier.height(20.dp))
            Text(item.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            item.audio?.authors?.takeIf { it.isNotEmpty() }?.let {
                Text(it.joinToString(", "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            }
            Text(
                chapters.getOrNull(index)?.title?.ifBlank { null } ?: if (chapters.isNotEmpty()) "Chapitre ${index + 1}" else "",
                style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, textAlign = TextAlign.Center,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 10.dp).clickable(enabled = chapters.size > 1) { chaptersOpen = true },
            )
            s.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
            val inChapter = dragging ?: ((s.position - start).toFloat() / span).coerceIn(0f, 1f)
            Slider(
                value = inChapter, onValueChange = { dragging = it },
                onValueChangeFinished = { dragging?.let { vm.app.player.seekTo(start + (it * span).toLong()) }; dragging = null },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            Row(Modifier.fillMaxWidth()) {
                Text(AudioBooks.clock((inChapter * span).toLong()), style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.weight(1f))
                Text("-" + AudioBooks.clock(span - (inChapter * span).toLong()), style = MaterialTheme.typography.labelMedium)
            }
            val left = ((s.duration - s.position) / s.speed).toLong().coerceAtLeast(0)
            if (s.duration > 0) Text(
                "${(s.position * 100 / s.duration).toInt()} % · reste ${AudioBooks.duration(left)}" + if (s.speed != 1f) " à ×${speed(s.speed)}" else "",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp),
            )
            Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { vm.app.player.previousChapter() }, enabled = chapters.size > 1) { Icon(Icons.Default.SkipPrevious, "Chapitre précédent") }
                IconButton(onClick = { vm.app.player.back() }) { Icon(Icons.Default.Replay10, "Reculer de ${AudioPlayer.BACK_MS / 1000} s", Modifier.size(32.dp)) }
                FilledIconButton(onClick = { vm.app.player.toggle() }, modifier = Modifier.size(72.dp), colors = IconButtonDefaults.filledIconButtonColors()) {
                    Icon(if (s.playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (s.playing) "Pause" else "Lecture", Modifier.size(40.dp))
                }
                IconButton(onClick = { vm.app.player.forward() }) { Icon(Icons.Default.Forward30, "Avancer de ${AudioPlayer.FORWARD_MS / 1000} s", Modifier.size(32.dp)) }
                IconButton(onClick = { vm.app.player.nextChapter() }, enabled = chapters.size > 1) { Icon(Icons.Default.SkipNext, "Chapitre suivant") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box {
                    FilledTonalButton(onClick = { speedMenu = true }) { Text("×${speed(s.speed)}") }
                    DropdownMenu(speedMenu, { speedMenu = false }) {
                        AudioPlayer.SPEEDS.forEach { v -> DropdownMenuItem({ Text("×${speed(v)}") }, { speedMenu = false; vm.app.player.setSpeed(v) }) }
                    }
                }
                Box {
                    FilledTonalButton(onClick = { sleepMenu = true }) {
                        Icon(Icons.Default.Bedtime, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            when (val at = s.sleepAt) {
                                null -> "Minuterie"
                                -1L -> "Fin du chapitre"
                                else -> "${((at - System.currentTimeMillis()) / 60_000 + 1).coerceAtLeast(1)} min"
                            },
                        )
                    }
                    DropdownMenu(sleepMenu, { sleepMenu = false }) {
                        listOf(5, 10, 15, 30, 45, 60).forEach { m -> DropdownMenuItem({ Text("$m min") }, { sleepMenu = false; vm.app.player.sleep(m) }) }
                        if (chapters.size > 1) DropdownMenuItem({ Text("Fin du chapitre") }, { sleepMenu = false; vm.app.player.sleep(-1) })
                        if (s.sleepAt != null) DropdownMenuItem({ Text("Désactiver") }, { sleepMenu = false; vm.app.player.sleep(null) })
                    }
                }
                if (chapters.size > 1) FilledTonalButton(onClick = { chaptersOpen = true }) {
                    Icon(Icons.AutoMirrored.Filled.List, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Chapitres")
                }
            }
            Spacer(Modifier.height(24.dp))
        }
        if (chaptersOpen) {
            ModalBottomSheet(onDismissRequest = { chaptersOpen = false }) {
                val list = rememberLazyListState(initialFirstVisibleItemIndex = (index - 2).coerceAtLeast(0))
                LazyColumn(state = list, contentPadding = PaddingValues(bottom = 24.dp)) {
                    itemsIndexed(chapters) { i, c ->
                        ChapterRow(i, c.title, c.start, chapters.getOrNull(i + 1)?.start ?: s.duration, i == index) {
                            vm.app.player.chapter(i)
                            chaptersOpen = false
                        }
                    }
                }
            }
        }
    }
}

private fun speed(v: Float) = if (v == v.toInt().toFloat()) v.toInt().toString() else v.toString().trimEnd('0').replace('.', ',')

/** The book playing, at the bottom of the home screen: play / pause, and a touch opens the player. */
@Composable
fun MiniPlayer(vm: MainViewModel) {
    val s by vm.app.player.state.collectAsState()
    val data by vm.data.collectAsState()
    val id = s.id ?: return
    val item = data.library.firstOrNull { it.key == seriesKey(AudioBooks.SOURCE, id) } ?: return
    val chapters = item.audio?.chapters.orEmpty()
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth().clickable { vm.open(Screen.Player) }) {
        Column {
            if (s.duration > 0) LinearProgressIndicator(progress = { (s.position.toFloat() / s.duration).coerceIn(0f, 1f) }, drawStopIndicator = {}, gapSize = 0.dp, modifier = Modifier.fillMaxWidth().height(2.dp))
            Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Cover(item.cover ?: vm.app.audio.localCover(id), AudioBooks.SOURCE, Modifier.size(42.dp).clip(MaterialTheme.shapes.extraSmall))
                Column(Modifier.weight(1f)) {
                    Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        chapters.getOrNull(AudioBooks.chapterAt(chapters, s.position))?.title?.ifBlank { null } ?: AudioBooks.clock(s.position),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = { vm.app.player.back() }) { Icon(Icons.Default.Replay10, "Reculer") }
                FilledIconButton(onClick = { vm.app.player.toggle() }) { Icon(if (s.playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (s.playing) "Pause" else "Lecture") }
                if (!s.playing) IconButton(onClick = { vm.app.player.stop() }) { Icon(Icons.Default.Close, "Fermer le lecteur") }
            }
        }
    }
}

/** "Where is this book's file on this device?", before the file picker. */
@Composable
fun LocateDialog(vm: MainViewModel, id: String, onPick: () -> Unit) {
    val item = vm.app.audio.item(id)
    AlertDialog(
        onDismissRequest = { vm.located(null) },
        icon = { Icon(Icons.Default.Headphones, null) },
        title = { Text("Où est ce livre ?") },
        text = {
            Text(
                "Le fichier de « ${item?.title ?: "ce livre"} » n'est pas encore connu sur cet appareil (rien dans ${vm.app.audio.folder.path}). " +
                    "Choisis-le : Grimoire s'en souviendra, et tu reprendras là où tu en étais.",
            )
        },
        confirmButton = { TextButton(onClick = onPick) { Text("Choisir le fichier") } },
        dismissButton = { TextButton(onClick = { vm.located(null) }) { Text("Annuler") } },
    )
}

// ---------------- Audible ----------------

/** Audible: the account of this device, and its books to download into the audiobooks folder. */
@Composable
fun AudibleScreen(vm: MainViewModel) {
    val account by vm.app.audible.account.collectAsState()
    val downloads by vm.app.audible.downloads.collectAsState()
    val data by vm.data.collectAsState()
    val located by vm.app.audio.located.collectAsState()
    val online by vm.app.online.collectAsState()
    var locale by rememberSaveable { mutableStateOf("fr") }
    var localeMenu by remember { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf(0) } // 0 all, 1 bought, 2 Audible Plus
    var confirmOut by remember { mutableStateOf(false) }
    LaunchedEffect(account) { if (account != null) vm.loadAudible() }

    Scaffold(topBar = {
        SuiteTopBar("Audible", onBack = { vm.back() }) {
            if (account != null) {
                if (vm.audibleLoading) CircularProgressIndicator(Modifier.padding(12.dp).size(22.dp), strokeWidth = 2.dp)
                else IconButton(onClick = { vm.loadAudible() }, enabled = online) { Icon(Icons.Default.Refresh, "Actualiser") }
                IconButton(onClick = { confirmOut = true }) { Icon(Icons.Default.Logout, "Déconnecter") }
            }
        }
    }) { padding ->
        val acc = account
        if (acc == null) {
            Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SettingsCard {
                    Text("Connecte ton compte Audible", fontWeight = FontWeight.SemiBold)
                    SettingsHint(
                        "Tu te connectes sur la vraie page d'Amazon (double authentification et captcha compris). Cet appareil est alors enregistré " +
                            "comme une appli Audible : Grimoire liste tes livres et les télécharge en .m4b sans DRM dans ${vm.app.audio.folder.path}. " +
                            "La connexion reste sur cet appareil, elle n'est pas synchronisée.",
                    )
                    Box {
                        OutlinedButton(onClick = { localeMenu = true }) { Text("Boutique : ${Audible.locale(locale).label}") }
                        DropdownMenu(localeMenu, { localeMenu = false }) {
                            Audible.locales.forEach { l -> DropdownMenuItem({ Text(l.label) }, { localeMenu = false; locale = l.code }) }
                        }
                    }
                    Button(onClick = { vm.startAudibleLogin(locale) }, enabled = online) { Text("Se connecter") }
                }
                vm.audibleError?.let { SuiteBanner(it, tone = Tone.Error) }
                if (vm.audibleLoading) Box(Modifier.fillMaxWidth(), Alignment.Center) { CircularProgressIndicator() }
            }
            return@Scaffold
        }
        val known = data.library.filter { it.source == AudioBooks.SOURCE }
        val books = vm.audibleBooks.filter { b ->
            (kind == 0 || (kind == 1) == !b.temporary) && (filter.isBlank() || b.title.contains(filter, true) || b.authors.any { it.contains(filter, true) })
        }
        val borrowed = vm.audibleBooks.count { it.temporary }
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsHint("${acc.name?.let { "$it · " }.orEmpty()}Audible ${Audible.locale(acc.locale).label} · ${vm.audibleBooks.size} livres. Téléchargés dans ${vm.app.audio.folder.path}.")
                    vm.audibleError?.let { SuiteBanner(it, tone = Tone.Error, inset = false) }
                    OutlinedTextField(filter, { filter = it }, singleLine = true, label = { Text("Filtrer") }, leadingIcon = { Icon(Icons.Default.Search, null) }, modifier = Modifier.fillMaxWidth())
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("Tous (${vm.audibleBooks.size})", "Achetés (${vm.audibleBooks.size - borrowed})", "Audible Plus ($borrowed)").forEachIndexed { i, label ->
                            FilterChip(kind == i, { kind = i }, { Text(label, maxLines = 1, softWrap = false) })
                        }
                    }
                    if (borrowed > 0) SettingsHint("Les livres Audible Plus sont empruntés : ils quittent ton compte si l'abonnement s'arrête ou si Audible les retire du catalogue. Un fichier déjà téléchargé reste lisible dans Grimoire.")
                }
            }
            if (books.isEmpty() && !vm.audibleLoading) item { Empty(if (filter.isBlank()) "Aucun livre dans ce compte Audible." else "Aucun livre ne correspond.") }
            items(books, key = { it.asin }) { b ->
                val inLibrary = known.firstOrNull { it.audio?.asin == b.asin }
                val here = inLibrary != null && located.containsKey(inLibrary.slug)
                val d = downloads[b.asin]
                Column {
                    AudibleRow(b, owned = true, trailing = {
                        when {
                            d != null && !d.done && d.error == null -> IconButton(onClick = { vm.app.audible.cancel(b.asin) }) { Icon(Icons.Default.Close, "Annuler") }
                            here -> TextButton(onClick = { vm.openDetail(Screen.Audiobook(inLibrary!!.slug)) }) { Text("Ouvrir") }
                            else -> IconButton(onClick = { vm.app.audible.download(b) }, enabled = online) { Icon(Icons.Default.CloudDownload, "Télécharger") }
                        }
                    })
                    if (d != null && !d.done) {
                        if (d.error != null) Text(d.error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        else {
                            LinearProgressIndicator(progress = { d.progress }, modifier = Modifier.fillMaxWidth())
                            Text(d.step, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
    if (confirmOut) ConfirmDialog(
        "Déconnecter Audible ?", "Cet appareil est retiré de ton compte Amazon. Les livres déjà téléchargés restent.",
        "Déconnecter", onConfirm = { vm.signOutAudible() }, onDismiss = { confirmOut = false }, destructive = true,
    )
}

/** Amazon's own sign-in page; once it sends back to its landing page with a code, this device is registered. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun AudibleLoginScreen(vm: MainViewModel) {
    val login = vm.audibleLogin
    Scaffold(topBar = { SuiteTopBar("Connexion Amazon", onBack = { vm.back() }) }) { padding ->
        if (login == null) {
            Box(Modifier.padding(padding).fillMaxSize()) { Empty("Connexion terminée") }
            return@Scaffold
        }
        var done by remember { mutableStateOf(false) }
        DisposableEffect(Unit) { onDispose { CookieManager.getInstance().flush() } }
        AndroidView(
            factory = { context ->
                val cookies = CookieManager.getInstance()
                Audible.initCookies().forEach { (k, v) -> cookies.setCookie("https://www.amazon.${login.locale.domain}", "$k=$v; Domain=.amazon.${login.locale.domain}; Path=/; Secure") }
                WebView(context).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    webViewClient = object : WebViewClient() {
                        fun check(url: String?): Boolean {
                            val code = url?.takeIf { it.startsWith(login.landing) }?.let(Audible::codeIn) ?: return false
                            if (!done) {
                                done = true
                                vm.finishAudibleLogin(code)
                            }
                            return true
                        }

                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = check(request.url.toString())

                        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                            if (check(url)) view.stopLoading() else super.onPageStarted(view, url, favicon)
                        }
                    }
                    loadUrl(login.url)
                }
            },
            modifier = Modifier.padding(padding).fillMaxSize(),
        )
    }
}
