package app.grimoire.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.RemoveDone
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Search
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.grimoire.MainViewModel
import app.grimoire.Screen
import app.grimoire.book.Books
import app.grimoire.data.seriesKey
import app.grimoire.suite.ConfirmDialog
import app.grimoire.suite.SettingsCard
import app.grimoire.suite.SettingsHint
import app.grimoire.suite.SuiteBanner
import app.grimoire.suite.SuiteTopBar
import app.grimoire.suite.Tone
import java.util.Locale

/** A book: what the internet says of it (found by ISBN, or one the user typed), how far it is read, and its file. */
@Composable
fun BookScreen(vm: MainViewModel, id: String) {
    val context = LocalContext.current
    val data by vm.data.collectAsState()
    val present by vm.app.books.present.collectAsState()
    val key = seriesKey(Books.SOURCE, id)
    val item = data.library.firstOrNull { it.key == key }
    val progress = data.progress[key]
    val info = vm.bookInfo[id]
    val hasFile = id in present
    val read = Books.READ in progress?.read.orEmpty()
    val isbns = (listOfNotNull(item?.isbn) + (if (item?.isbn != null) info?.isbns.orEmpty() else listOfNotNull(Books.isbnOf(id)) + item?.isbns.orEmpty() + info?.isbns.orEmpty())).distinct()
    var menu by remember { mutableStateOf(false) }
    var askIsbn by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<String?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::openBookFile) }
    LaunchedEffect(id) { vm.describeBook(id) }

    Scaffold(topBar = {
        SuiteTopBar(info?.title ?: item?.title ?: "Livre", onBack = { vm.back() }) {
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Plus") }
            DropdownMenu(menu, { menu = false }) {
                if (read) DropdownMenuItem({ Text("Marquer comme non lu") }, { menu = false; vm.markUnread(Books.SOURCE, id, listOf(Books.READ)) }, leadingIcon = { Icon(Icons.Default.RemoveDone, null) })
                else DropdownMenuItem({ Text("Marquer comme lu") }, { menu = false; vm.markRead(Books.SOURCE, id, listOf(Books.READ)) }, leadingIcon = { Icon(Icons.Default.Done, null) })
                DropdownMenuItem({ Text("Réinitialiser la lecture") }, { menu = false; confirm = "reset" }, leadingIcon = { Icon(Icons.Default.RemoveDone, null) })
                DropdownMenuItem({ Text(if (item?.isbn != null) "Changer l'ISBN" else "Saisir l'ISBN") }, { menu = false; askIsbn = true }, leadingIcon = { Icon(Icons.Default.Search, null) })
                if (hasFile) DropdownMenuItem({ Text("Supprimer le fichier") }, { menu = false; confirm = "file" }, leadingIcon = { Icon(Icons.Default.DeleteOutline, null) })
                DropdownMenuItem({ Text("Retirer de la bibliothèque") }, { menu = false; confirm = "remove" }, leadingIcon = { Icon(Icons.Default.RemoveCircleOutline, null) })
            }
        }
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())) {
            Row(Modifier.padding(16.dp)) {
                Cover(info?.cover ?: item?.cover ?: vm.app.books.localCover(id), Books.SOURCE, Modifier.width(110.dp).height(165.dp).clip(MaterialTheme.shapes.medium))
                Column(Modifier.padding(start = 14.dp).weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(info?.title ?: item?.title.orEmpty(), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    info?.subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    info?.authors?.takeIf { it.isNotEmpty() }?.let { Text(it.joinToString(", "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    listOfNotNull(info?.publisher, info?.published?.take(4), info?.pages?.let { "$it pages" }, info?.language?.let(::languageName))
                        .takeIf { it.isNotEmpty() }
                        ?.let { Text(it.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }

            val last = progress?.last
            val percent = if (read) 100 else last?.let(Books::percent) ?: 0
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text(
                    when {
                        read -> "Lu"
                        last != null -> "$percent % · ${last.chapterName}"
                        else -> "Pas commencé"
                    },
                    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (last != null || read) LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
            }

            if (hasFile) {
                Button(onClick = { vm.open(Screen.BookReader(id)) }, modifier = Modifier.fillMaxWidth().padding(16.dp).height(52.dp)) {
                    Text(if (last != null && !read) "Continuer" else "Lire")
                }
            } else {
                // The file is synced with the library: missing here, it is still on its way, or was never in the folder.
                SuiteBanner(
                    "Les EPUB sont rangés dans Documents/Grimoire/books et synchronisés par Synchrotron. S'il n'arrive pas, récupère l'EPUB de cette édition" +
                        (if (isbns.isNotEmpty()) " (ISBN ${isbns.first()})" else "") + " puis ouvre-le avec Grimoire : tu reprendras où tu en étais.",
                    tone = Tone.Accent, title = "Fichier absent sur ce téléphone", icon = Icons.Default.FileOpen,
                ) {
                    OutlinedButton(onClick = { pick.launch(arrayOf("application/epub+zip", "application/octet-stream")) }) { Text("Choisir le fichier") }
                }
                GetAgain(vm, item?.link, item?.page, isbns.firstOrNull() ?: info?.title ?: item?.title.orEmpty())
                Spacer(Modifier.height(8.dp))
            }

            vm.bookLookup[id]?.takeIf { it.length > 1 && info == null }?.let {
                SuiteBanner(
                    "$it. Saisis son ISBN (au dos du livre, sur la page du site ou dans le fichier) pour le retrouver.",
                    tone = Tone.Info, title = "Livre non reconnu", icon = Icons.Default.Search,
                ) {
                    OutlinedButton(onClick = { askIsbn = true }) { Text("Saisir l'ISBN") }
                }
            }

            info?.description?.let { d ->
                Text(d, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }

            if (isbns.isNotEmpty()) {
                Column(Modifier.padding(16.dp)) {
                    SettingsCard {
                        Text(if (isbns.size == 1) "ISBN" else "ISBN de l'édition", fontWeight = FontWeight.SemiBold)
                        isbns.forEach { isbn ->
                            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Text(isbn, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                                IconButton(onClick = { copy(context, isbn) }) { Icon(Icons.Default.ContentCopy, "Copier l'ISBN") }
                            }
                        }
                        SettingsHint(
                            if (item?.isbn != null) "ISBN saisi à la main : c'est lui qui sert à reconnaître le livre."
                            else "Une autre langue ou une autre édition a son propre ISBN, et donc sa propre lecture.",
                        )
                        TextButton(onClick = { askIsbn = true }) { Text(if (item?.isbn != null) "Changer l'ISBN" else "Ce n'est pas le bon livre ? Saisir l'ISBN") }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (askIsbn) IsbnDialog(vm, id, item?.isbn) { askIsbn = false }

    when (confirm) {
        "reset" -> ConfirmDialog(
            "Réinitialiser la lecture ?", "Le livre redevient non lu et la position de lecture est oubliée.",
            "Réinitialiser", onConfirm = { vm.resetReading(Books.SOURCE, id) }, onDismiss = { confirm = null }, destructive = true,
        )
        "file" -> ConfirmDialog(
            "Supprimer le fichier ?", "Il est supprimé du dossier Grimoire, donc de tous tes appareils. Le livre reste dans ta bibliothèque avec ta progression ; il faudra rouvrir l'EPUB pour le lire.",
            "Supprimer", onConfirm = { vm.deleteBookFile(id) }, onDismiss = { confirm = null }, destructive = true,
        )
        "remove" -> ConfirmDialog(
            "Retirer ce livre ?", "Il disparaît de la bibliothèque et du dossier Grimoire, sur tous tes appareils.",
            "Retirer", onConfirm = { vm.removeBook(id) }, onDismiss = { confirm = null }, destructive = true,
        )
    }
}

/**
 * Ways to get the file back: its download link, the page it came from (when the link has expired:
 * captcha, rotating links), or the enabled web searches with its ISBN; both open in the browser.
 */
@Composable
private fun GetAgain(vm: MainViewModel, link: String?, page: String?, query: String) {
    val data by vm.data.collectAsState()
    val online by vm.app.online.collectAsState()
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (link != null) {
            Button(onClick = { vm.downloadBook(link, page = page) }, enabled = online && !vm.importing, modifier = Modifier.fillMaxWidth()) {
                Text(if (vm.importing) "Téléchargement…" else "Retélécharger")
            }
        }
        if (page != null) {
            OutlinedButton(onClick = { vm.openInBrowser(page) }, enabled = online, modifier = Modifier.fillMaxWidth()) {
                Text("Ouvrir la page de téléchargement")
            }
        }
        data.webSearches.forEach { w ->
            OutlinedButton(onClick = { vm.searchWeb(w, query) }, enabled = online, modifier = Modifier.fillMaxWidth()) {
                Text("Chercher sur ${w.name}", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** The ISBN that identifies the book, typed by the user: the catalogues are searched with it. */
@Composable
private fun IsbnDialog(vm: MainViewModel, id: String, current: String?, onClose: () -> Unit) {
    var text by remember { mutableStateOf(current.orEmpty()) }
    var invalid by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("ISBN du livre") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("ISBN-13 ou ISBN-10, avec ou sans tirets. Grimoire cherche le livre avec, sur tous tes appareils.", style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    text, { text = it; invalid = false }, singleLine = true, isError = invalid,
                    label = { Text("ISBN") }, supportingText = { if (invalid) Text("Cet ISBN n'est pas valide") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                )
                if (current != null) Text("Vide : revenir à l'ISBN du fichier.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = { if (vm.setBookIsbn(id, text)) onClose() else invalid = true }, enabled = text.isNotBlank() || current != null) { Text("Rechercher") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Annuler") } },
    )
}

/**
 * An EPUB opened from outside Grimoire's folder: moved into `books` (renamed after the book and
 * synced with the other devices), or only copied there.
 */
@Composable
fun MoveBookDialog(vm: MainViewModel) {
    AlertDialog(
        onDismissRequest = { vm.answerImport(null) },
        title = { Text("Ranger ce livre dans Grimoire ?") },
        text = {
            Text(
                "Le livre est enregistré dans Documents/Grimoire/books, renommé d'après son titre, et synchronisé avec tes autres appareils. " +
                    "« Déplacer » supprime ensuite le fichier d'origine ; « Copier » le laisse où il est.",
            )
        },
        confirmButton = { TextButton(onClick = { vm.answerImport(true) }) { Text("Déplacer") } },
        dismissButton = {
            Row {
                TextButton(onClick = { vm.answerImport(null) }) { Text("Annuler") }
                TextButton(onClick = { vm.answerImport(false) }) { Text("Copier") }
            }
        },
    )
}

private fun copy(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("ISBN", text))
}

private fun languageName(code: String): String =
    Locale.forLanguageTag(code).getDisplayLanguage(Locale.FRENCH).replaceFirstChar { it.titlecase(Locale.FRENCH) }.ifBlank { code }
