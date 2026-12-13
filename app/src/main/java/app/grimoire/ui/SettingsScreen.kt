package app.grimoire.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Arrangement
import app.grimoire.book.BookTheme
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.FilterChip
import app.grimoire.MainViewModel
import app.grimoire.Screen
import app.grimoire.suite.AboutSettings
import app.grimoire.suite.ConfirmDialog
import app.grimoire.suite.SectionTitle
import app.grimoire.suite.SettingsCard
import app.grimoire.suite.SettingsHint
import app.grimoire.suite.SuiteTopBar
import app.grimoire.suite.SyncSettings
import app.grimoire.suite.UpdateSettings

@Composable
/** [embedded]: the home screen's "Paramètres" destination, without a back arrow. */
fun SettingsScreen(vm: MainViewModel, embedded: Boolean = false) {
    val settings = vm.app.settings
    var rtl by remember { mutableStateOf(settings.rightToLeft) }
    var keepOn by remember { mutableStateOf(settings.keepScreenOn) }
    var textSize by remember { mutableFloatStateOf(settings.textSize.toFloat()) }
    var wifiOnly by remember { mutableStateOf(settings.wifiOnlyDownloads) }
    var size by remember { mutableLongStateOf(vm.app.downloads.sizeBytes()) }
    var confirmDelete by remember { mutableStateOf(false) }
    val bookBytes = remember { vm.app.books.sizeBytes() }
    var bookTheme by remember { mutableStateOf(BookTheme.of(settings.bookTheme)) }

    Scaffold(topBar = { SuiteTopBar("Paramètres", onBack = if (embedded) null else ({ vm.back() })) }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            SectionTitle("Sources")
            SettingsCard {
                Text("${vm.data.value.sources.size} source(s)", fontWeight = FontWeight.SemiBold)
                SettingsHint("Ajouter, activer ou désactiver, régler l'adresse d'un site, se connecter, activer les chapitres premium… Les recherches web (sites où chercher un livre, ouverts dans le navigateur) sont des sources aussi.")
                OutlinedButton(onClick = { vm.open(Screen.Sources) }) { Text("Gérer les sources") }
            }

            SectionTitle("Historique")
            SettingsCard {
                Text("${vm.data.value.progress.values.count { it.last != null }} série(s) commencée(s)", fontWeight = FontWeight.SemiBold)
                SettingsHint("Les derniers chapitres lus, par jour : reprends l'un d'eux où tu l'avais laissé.")
                OutlinedButton(onClick = { vm.open(Screen.History) }) { Text("Voir l'historique") }
            }

            SectionTitle("Lecture")
            SettingsCard {
                Toggle("Mode Pages de droite à gauche", "Pour les mangas japonais", rtl) { rtl = it; settings.rightToLeft = it }
                Toggle("Garder l'écran allumé", "Pendant la lecture", keepOn) { keepOn = it; settings.keepScreenOn = it }
                Text("Taille du texte (livres) : ${textSize.toInt()}", fontWeight = FontWeight.SemiBold)
                Slider(textSize, { textSize = it }, valueRange = 14f..28f, steps = 13, onValueChangeFinished = { settings.textSize = textSize.toInt() })
                SettingsHint("Le mode (Défilement ou Pages) se choisit dans le lecteur et est retenu pour chaque série.")
            }

            SectionTitle("Téléchargements")
            SettingsCard {
                Toggle("Wi-Fi uniquement", "Les téléchargements attendent le Wi-Fi", wifiOnly) { wifiOnly = it; settings.wifiOnlyDownloads = it }
                Text("Espace utilisé : ${size / 1_000_000} Mo", fontWeight = FontWeight.SemiBold)
                SettingsHint("Gardés sur le téléphone seulement : ils ne sont pas synchronisés.")
                OutlinedButton(onClick = { confirmDelete = true }, enabled = size > 0) { Text("Tout supprimer") }
            }

            SectionTitle("Livres")
            SettingsCard {
                Text("Fichiers EPUB : ${bookBytes / 1_000_000} Mo", fontWeight = FontWeight.SemiBold)
                SettingsHint("Rangés dans Documents/Grimoire/books, au nom de chaque livre, et synchronisés avec tes autres appareils comme ta lecture. Le lien de téléchargement d'un livre est gardé aussi.")
                Text("Couleurs de lecture", fontWeight = FontWeight.SemiBold)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    BookTheme.entries.forEach { t ->
                        FilterChip(bookTheme == t, { bookTheme = t; settings.bookTheme = t.raw }, { Text(t.label) })
                    }
                }
                SettingsHint("Indépendant du thème de l'app : Papier imite le papier, Auto suit le thème du téléphone. Aussi réglable dans le lecteur.")
                SettingsHint("Les infos des livres (couverture, auteurs, résumé) viennent d'Open Library et du catalogue de la BnF, d'après l'ISBN. Un livre non reconnu se retrouve en saisissant son ISBN sur sa page.")
            }

            SyncSettings(vm.store.syncPath)
            UpdateSettings(vm.updates)
            AboutSettings(
                "Grimoire",
                "Lecture de mangas et webtoons depuis des sources, comme Mihon. Bibliothèque et lectures synchronisées, téléchargements hors ligne.",
            )
            Spacer(Modifier.height(32.dp))
        }
    }
    if (confirmDelete) {
        ConfirmDialog(
            "Supprimer tous les téléchargements ?", "${size / 1_000_000} Mo libérés. Tes lectures sont gardées.", "Tout supprimer",
            onConfirm = { vm.app.downloads.deleteAll(); size = 0 }, onDismiss = { confirmDelete = false }, destructive = true,
        )
    }
}

@Composable
private fun Toggle(title: String, hint: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            SettingsHint(hint)
        }
        Switch(value, onChange)
    }
}
