# Grimoire — specification

A reading app for Android in the personal suite (Synchrotron, Griffonote, Ecoutify, Météorite,
Cerbère): same look, same kit, same release flow. UI in French, code and docs in English.

## 1. Scope

**Now — the "Lecture" section**: manga and webtoons read from *sources* (websites), Mihon-style.
The section is built so a source can also deliver *text* chapters (novels, "regular books"):
the reader has an image mode and a text mode.

**Later**: other sections next to "Lecture" (Reddit, …). The app shell has a list of sections;
the bottom bar only shows up once there are two.

Out of scope for now: loading sources as plugins (Mihon's extension APKs). Source *types* are
built into the app; which sources are added, their address and their options are configured in
the app and stored in a synced file. A new source type comes with an app update.

## 2. Features

| Feature | Behaviour |
|---|---|
| Navigation | Bibliothèque, Découvrir, Recherche, Paramètres (Sources, Historique, settings). Bottom bar below 600 dp (Android) / 640 px (Windows), navigation rail above. From 840 dp / 1280 px, list + detail: a series or a book opens in a pane beside the list (400 dp / 460 px) and the list marks it; narrower, the pane becomes a full screen. Portrait and landscape both, without restarting the activity (Android `configChanges`). |
| Sources | Paramètres › Sources lists the added sources. "Ajouter une source" picks a type from the built-in catalog; each source has a name, a base URL (sites change domain), options, a WebView login when the site has accounts, and "Tester". Sources can be disabled or removed. The "Recherche web" type is a site to search on (address with `{q}`): enabled, it adds a button under the field in Recherche and a button on a book's page, both opening the default browser. |
| Découvrir | Populaires (default, ranked), Nouveaux chapitres, Ajouts récents or one genre across every enabled source (pages of each source interleaved) or one source picked with a chip. Covers in a grid, infinite scroll; a failing source shows its error without hiding the others. |
| Search | Searches every enabled source at once (results together), or the one picked in Filtres; same grid. Under the field, always in sight: « Sur le web », one button per web search, which opens the text in the browser and is never mixed with the results. Filters from the source (`Source.filters()`: types, sorts, genres, statuses, chapter ranges) in a side panel (≥ 720 dp / 760 px) or a bottom sheet / toggled panel; the Filtres button shows how many are set. Filters without text list the catalogue of the sources that have filters. |
| Series page | Cover, title, author/artist, status, genres, description, "Lire"/"Continuer · p. N", add/remove from library, chapter list filtered Tous / Non lus / Téléchargés (with counts). Chapters already read are dimmed, unread ones marked, the chapter in progress highlighted with "En cours · page x / y". Wide (≥ 600 dp / 820 px): details in a left column, chapters on the right. |
| Read marks | A chapter is marked read automatically when its last page is reached. Manual: per chapter, "jusqu'ici", or the whole series (read / unread). |
| Library | Series and books together, most recently read first (never started at the end, tagged « Nouveau »; or A–Z with the « A–Z » chip, kept per device), with the unread count, the last chapter read and a progress bar. Filters: En cours (default: everything not finished, started or not), Toutes, Terminées. A « Reprendre » card resumes the last item in progress, whatever its kind. A series is added when reading starts; it can also be added or removed by hand. |
| History | In Paramètres. Last chapters read, grouped by day; tap to resume at the saved page. |
| Reader | Image chapters: "Défilement" (vertical, webtoons) or "Pages" (horizontal, manga, optional right-to-left). Pinch zoom, tap the middle for the menu (chapter, page slider, mode), next/previous chapter. Position saved per chapter. Text chapters: paragraphs with a font size setting. Default mode per series: guessed from the source (webtoon → défilement), changeable and remembered. |
| Downloads | Per chapter, "à partir d'ici", or the whole series. Background job with a notification; Wi-Fi only option. Stored in the app's private storage, never synced. |
| Books (EPUB) | See §8. |
| Offline | No separate tab: the library shows everything, and what cannot be read offline (series or chapters without a download) is greyed out and not tappable. Series pages and chapter lists open from the last saved copy. |
| Sync | The synced folder holds the configuration and the reading state. On open the app asks Synchrotron for a sync, is read-only while it runs (writes wait and are applied after), and re-reads the files. No sync setup inside the app. |
| Updates, settings | The suite kit: quiet update check on open, banner with download and install, Settings with Synchronisation / Mise à jour / À propos sections. |

## 3. Storage

### Synced folder: `Documents/Grimoire/`

Needs "all files access" (asked on first launch). Until granted, the same files live in the app's
private storage and move to the folder once access is given (a file already in the folder wins).
All files are JSON with `format_version: 1`, written atomically (`.<name>.synctmp-<uuid>`, flushed to disk, then renamed over the file; a parse failure is read again once before being reported). An unreadable
file is reported and never overwritten.

- `sources.json` — `{"format_version":1,"defaults":1,"sources":[{"id","type","name","baseUrl","enabled","options":{…}}]}`.
  A web search is a source of type `web` whose `baseUrl` holds `{q}` (where the URL-encoded query
  goes); it lists nothing and opens in the default browser. Older files kept them apart
  (`"web_searches":[{"name","url"}]`): read as enabled `web` sources, written with the others.
  A file without `defaults` is older than the default web search (Z-Library): it gets it on reading, merged
  with the same site added by hand. With `defaults`, a default source removed by hand stays removed.
- `library.json` — `{"format_version":1,"items":[{"source","slug","title","cover","kind","added"}]}`
- `progress.json` — per series (key `source:slug`): `read` = map chapter id → time read,
  `last` = `{chapter, page, pages, at}`, `mode` = reader mode, `finished` = time or null.
- `.syncignore` — nothing else should ever be there, but temporaries (`.*.synctmp-*`, `*.tmp`) are excluded by Synchrotron anyway.

Chapter ids are the source's own (Poseidon: the chapter number as text, "12", "12.5").

### Private storage (not synced)

- `files/series/<source>/<slug>.json` — last fetched details + chapter list, for offline browsing.
- `getExternalFilesDir("downloads")/<source>/<slug>/<chapter>/0001.webp …` + `chapter.json`
  (title, page count). Deleting a series' downloads removes the folder.
- Cookies (WebView login, anti-bot) in Android's CookieManager.

### Writes during a sync

Every change is an operation on the in-memory state. While a sync runs, operations are kept in a
queue instead of written; when the sync ends the files are re-read and the queued operations are
applied on top, then written. Nothing read during a sync is lost, and nothing synced is overwritten.

## 4. Source model

```kotlin
interface Source {
    val id: String; val name: String; val type: SourceType
    suspend fun popular(page: Int): SeriesPage
    suspend fun latest(page: Int): SeriesPage
    suspend fun search(query: String, page: Int): SeriesPage
    suspend fun details(slug: String): SeriesDetails        // includes the chapter list
    suspend fun content(slug: String, chapter: ChapterInfo): ChapterContent
    fun imageHeaders(): Map<String, String>
}
sealed interface ChapterContent { Images(urls) ; Text(paragraphs) }
```

A `SourceType` (catalog entry) knows its default base URL, its options, whether it has a login,
and builds a `Source` from a `SourceConfig`. Network access goes through one OkHttp client with
Android's cookie store, a mobile Chrome user agent and a per-host pacing (requests to a site are
at least 350 ms apart; images are fetched three at a time at most).

## 5. Poseidon Scans

French scanlation site, mostly manhwa/webtoons. Next.js (App Router) site at
`https://poseidon-scans.net`. No public API documentation; this follows the community Mihon
extension (`keiyoushi/extensions-source`, `src/fr/poseidonscans`, Apache-2.0), which is kept up to
date by its users.

- **Account**: not needed to read. Some recent chapters are *premium* (`isPremium` with a
  `premiumUntil` date, after which they become free). They are hidden by default (option "Afficher
  les chapitres premium"); reading one needs a logged-in premium account, done in the source's
  WebView login, whose cookies the app reuses.
- **Latest**: `GET /api/manga/lastchapters?limit=16&page=N` → `{"data":[{"title","slug"}]}`.
- **Popular**: `GET /` with header `RSC: 1` → React Flight stream containing the list of
  `{id, title, slug}`.
- **Search**: `GET /series?search=<q>&page=N` (HTML), with filters `tags=<genres and types,
  comma-separated, any of>`, `sortBy=latest_chapter|popular|recent|most_chapters|alpha`,
  `status=en cours|terminé|en pause|annulé`, `minChapters` / `maxChapters` (0–500). The genre and
  type lists come from `allTags` / `allTypes` in the page's flight data. Ajouts récents =
  `sortBy=recent` with no text. `div.grid a.block.group` → link, `h2` title,
  `img[srcset]` cover; next page when `nav[aria-label=Pagination] a:contains(Suivant)` exists.
- **Genres**: `GET /genres` (HTML): `a[href^=/genres/<id>]` with the name in `h3`. A genre's series:
  `GET /genres/<id>?page=N` (HTML, 24 a page): `ul a[href^=/serie/]` with the title in `h2`; next
  page when a link to `?page=N+1` exists.
- **Cover**: `/api/covers/<slug>.webp`.
- **Details**: `GET /serie/<slug>` (HTML); the flight data inside `self.__next_f.push(...)` scripts
  holds `{title, slug, description, status, author, artist, categories[{name}]}`.
- **Chapters**: `GET /serie/<slug>` with `RSC: 1` → `{isPremiumUser, manga:{slug, chapters:[{number,
  title, createdAt, isPremium, premiumUntil, isVolume}]}}` (dates as `$D<iso>`). The stream can be
  partial on a first hit: retried once with a cache-busting query.
- **Pages**: `GET /serie/<slug>/chapter/<number>` with `RSC: 1` → `{currentChapter:{isPremium,
  premiumUntil}, initialData:{images:[{originalUrl, order}]}, isPremiumUser, sessionStatus}`.
- **Images**: `Accept: image/avif,image/webp,*/*`, `Referer: <baseUrl>/`.
- **Status** words: en cours, terminé, en pause/hiatus, annulé/abandonné.

The React Flight decoding (`self.__next_f` chunks, `<id>:` rows, `T` text rows, `$`-references,
`$D` dates, `$Q`/`$W`/`$L`/`$@`) is a port of keiyoushi's `NextJs.kt` on kotlinx.serialization's
JSON tree, with their fixtures as unit tests.

## 6. Architecture

```
app/src/main/java/app/grimoire/
  GrimoireApp, MainActivity, MainViewModel
  data/       Store (synced files, op queue), Library, Progress, SourcesConfig, SeriesCache, Files
  source/     Source model, catalog, Http (client, pacing, cookies), NextJs, poseidon/PoseidonScans
  download/   Downloads (state), DownloadWorker
  reader/     ReaderScreen (images: pages / scroll, zoom), TextReader, ReaderViewModel
  ui/         Home (Bibliothèque, Découvrir, Recherche), Series, History, Sources, Settings, theme
  suite/      the suite kit (copy)
  sync/       SynchrotronClient (copy)
```

Images through Coil 3 with the shared OkHttp client; a downloaded page is loaded from its file.

## 7. Release

Same as the suite: `.github/workflows/build-apk.yml` builds `assembleRelease` signed with the key
from the `release` environment (`GRIMOIRE_KEYSTORE_BASE64`, `GRIMOIRE_KEYSTORE_PASSWORD`,
`GRIMOIRE_KEY_PASSWORD`, alias `grimoire`), runs the unit tests, and publishes the rolling `latest`
release ("Grimoire build N", `grimoire.apk`). Without the key it compiles and tests but publishes
nothing and fails. The app updates itself from that release (suite kit).

## 8. Books from EPUB files

- **Getting a file in**: "Ouvrir avec Grimoire" on an EPUB (file manager, browser download), an
  EPUB or a link to one shared to Grimoire, an https link ending in `.epub`, or « + » on the home
  screen. The file is written to the synced folder, `books/<Titre - Auteur>.epub` (characters
  Windows refuses removed, " (2)" for a name taken), through a `.import.synctmp-<uuid>` temporary;
  its name goes to the library item (`file`). Books of older versions are `books/<id>.epub`; files
  they kept in private storage are moved to the folder on start. A file opened from outside the
  folder asks "Déplacer" (the original is deleted once the copy is safe; on Android when the app
  that gave it allows it) or "Copier"; one already in the folder keeps its name. A download keeps
  `link` and `page` as well.
- **Identity**: the book id is `isbn-<ISBN-13>` from the file's identifiers (declared ISBNs, other
  identifiers holding one, then `dc:source`, often the print edition); ISBN-10s are converted.
  Without ISBN: `id-<hash of the package identifier>`. On import, a library book sharing any ISBN
  with the file gets the file (same edition in another file, or on another phone). Each language
  or edition has its own ISBN, hence its own progress.
- **Description**: looked up online, not taken from the file, without account or key: the BnF
  catalogue (SRU, Dublin Core) and Open Library (data, covers, the work's summary) by ISBN, each
  ISBN of the file in turn; without ISBN, an Open Library search by title and author. The summary
  is the first one in the book's language (guessed from common words) among the publisher's in the
  EPUB, the BnF's and Open Library's (mostly English). Cached per phone (`book-info-2/<id>.json`); the title, cover
  URL and the edition's ISBNs go to `library.json` so every phone shows them. The EPUB's own cover
  is only a fallback on the phone that has the file.
- **Progress**: in `progress.json` under `files:<id>`: `last.chapter` = spine index, `last.page` =
  position in it in thousandths, `last.pages` = spine length, `last.overall` = position in the
  whole book in thousandths, each part weighing its text length (at least 600 characters, about a
  page): close to a count of pages, where parts are of very unequal size (cover, notes, long
  chapters). Entries without `overall` fall back to counting parts. `read` holds `book` once
  finished: automatically at the end, or by hand ("Marquer comme lu", in the reader's menu or on the
  book's page), which shows 100 % and moves it to Terminés.
- **Typed ISBN**: when the catalogues know nothing (or the wrong book), the ISBN can be typed on
  the book's page, at any time: kept in the library item (`isbn`, synced), it is then the only ISBN
  looked up (no title search); blank goes back to the file's. The book keeps its id and progress.
- **Missing file**: a book in the library whose file is not in the folder (not synced yet, or
  never added) shows "fichier absent", its ISBN(s) to copy, its link and page, and "Choisir le
  fichier".
- **Reader**: WebView fed from the zip (no network), text size and page colours forced (Auto,
  Clair, Sombre, Papier, apart from the app's theme), "Pages" (CSS columns sized in pixels, swipe
  or side taps) or "Défilement", table of contents, previous/next part. Links inside the book (table
  of contents sections, note calls and their way back) open their part at the element they point
  to; after following one, "Retour au texte" (and Back on Android, Backspace on Windows) goes back to
  the place it was clicked from. On Android a see-through round button (bottom left by default, dragged anywhere, kept per
  phone) shows the menu like a tap in the middle of the page, without turning a page.
- **Parts and sections**: the table of contents keeps its nesting (`level` from the nav's nested
  lists or the NCX's nested navPoints; the page-list nav is ignored): parts in bold, sections
  indented under them, the one being read highlighted, and a section opens at its own heading. The
  page reports the last section reached (its heading on the current page or before, or in the top
  third when scrolling); the top bar shows "Chapitre › Section" and the position is saved under the
  section's name. A part with no entry of its own (notes after a chapter) counts as the chapter
  before it. The bottom bar shows the progress in the whole book ("x % du livre").


## 9. Audiobooks

- **Library item**: source `audio`, kind `audiobook`, id `asin-<ASIN>` (Audible) or `a-<hash of title|first
  author>`. Its `audio` object is synced: `{asin, authors, narrators, duration (ms), chapters: [{title, start
  (ms)}], description, series}`, so every device shows the book before having its file.
- **Files are never synced.** Each device keeps, privately, book id → its file (`audio-paths.json`; Android: a
  `file://` path when the file is on the phone's storage, else a content uri with a persisted permission).
  Playing a book with no known file looks in the device's audiobooks folder (setting; Android
  `Audiobooks`, Windows `Musique/Livres audio`) for `<Titre - Auteur>.<ext>` or a file whose tags carry its
  ASIN (or give its id), then asks for the file once. « Supprimer le fichier » (book page; offered once the
  book is listened to) deletes it from this device only; the book and its progress stay.
- **Import**: tags of MP4 (`ilst`: ©nam, ©ART/aART, ©nrt/©wrt, desc/ldes, covr, CDEK/ASIN; length from
  `mvhd`; chapters from Nero `chpl` or the QuickTime chapter track) or MP3 (ID3v2.3/2.4: TIT2, TPE1,
  TCOM, COMM, APIC, TLEN, CHAP). A file with the ASIN of a library book is that book. Right after an
  import the public catalogue (`api.audible.<tld>/1.0/catalog/products`, no account) is asked by ASIN, or
  by title and author (first result with the same title); « Chercher sur Audible » on the book's page
  lets the user pick. The catalogue gives title, cover, people, summary, series; chapters and length stay
  the file's.
- **Progress** (`progress.json`, key `audio:<id>`): `last.chapter` = chapter index, `last.name` its title,
  `last.page` = position in seconds, `last.pages` = length in seconds, `last.overall` = thousandths;
  `read` holds `book` once listened to the end (or marked by hand). Saved in memory every 10 s while
  playing, to the file every minute, on pause and when leaving.
- **Audible** (after Libation / mkb79's `audible`): the device registers like the iPhone app — Amazon
  sign-in page (`/ap/signin`, PKCE, `openid.oa2.client_id=device:<hex(serial#A2CZJZGLK2JJVM)>`) in a
  WebView, the code read from the `/ap/maplanding` redirect, then `POST api.amazon.<tld>/auth/register`
  → adp token, device RSA key, customer id. Kept privately on the device (`audible.json`), never synced;
  « Déconnecter » deregisters. Requests are signed (`x-adp-token`, `x-adp-alg: SHA256withRSA:1.0`,
  `x-adp-signature: <base64 sig of "METHOD\npath?query\ndate\nbody\nadp_token">:<date>`). Library:
  `GET /1.0/library` (with `customer_rights,product_plans`: a book is **temporary** — Audible Plus,
  borrowed — when `is_ayce` is true or `customer_rights.is_consumable_indefinitely` is false; its end date
  is `is_consumable_until` or a plan's `end_date` before 2090). The list tags each book « Acheté ·
  définitif » or « Audible Plus · temporaire[, jusqu'au …] », with chips Tous / Achetés / Audible Plus. Download: `POST /1.0/content/<asin>/licenserequest` (`Mpeg`/`Adrm`, High) → offline
  URL, chapters, and the voucher: AES-128-CBC under SHA-256(device type + serial + customer id + ASIN)
  (key = first 16 bytes, iv = last 16) → the book's key and iv. The AAXC is downloaded next to its final
  name (`.<name>.aaxc.part`), decrypted in place (each audio sample AES-CBC with key/iv, the last
  incomplete block clear; `aavd` → `mp4a`; `ftyp` → `M4A ` for ExoPlayer), then renamed
  `<Titre - Auteur>.m4b`.
- **Player**: Android — Media3 ExoPlayer in a `MediaSessionService` (notification, lock screen, headset,
  audio focus, pause when unplugged), a mini player above the navigation, a full player (chapter slider,
  chapters sheet, speed 0.75–2.5, sleep timer). Windows — Qt Multimedia (FFmpeg), a bar at the bottom of
  the window with the same controls.
