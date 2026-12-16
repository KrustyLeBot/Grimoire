# Grimoire

Android reader for manga and webtoons (and, later, regular books), built on *sources* the way
[Mihon](https://mihon.app) is: each source is a website the app knows how to read, added and
configured in the app. First source: **Poseidon Scans** (French scanlation site).

Part of the personal suite (Synchrotron · Griffonote · Ecoutify · Météorite · Cerbère): same look,
same self-update, same Proton Drive sync through Synchrotron.

## Features

- **Responsive**: the same screens fit a phone, a folded or unfolded foldable, a tablet and a
  window, in portrait and landscape: navigation bar at the bottom when narrow (< 600 dp / 640 px),
  rail on the left when wider; from 840 dp (Android) or 1280 px (Windows) a series opens beside the
  list instead of over it. A series page shows its details in a column next to the chapters once
  there is room (600 dp / 820 px).
- **Bibliothèque**: series and books together, filters En cours (everything not finished) / Toutes /
  Terminées, a « Reprendre » card for the last thing read (chapter or book), and covers with their
  progress bar. Folding / unfolding or turning the device keeps every list, tab and screen as it was. Offline, only what is downloaded can be opened; the rest is greyed out.
- **Découvrir**: Populaires, Nouveaux chapitres or Ajouts récents across every enabled source (or
  one), interleaved, or the series of one genre (Action, Romance, Manhwa…) for sources that list
  them so (Poseidon Scans).
- Coming back from a series finds the list (library, Découvrir, Recherche) where it was. A series
  being read opens its chapter list on the chapter in progress (highlighted, with its page),
  filtered Tous / Non lus / Téléchargés; the count, the newest chapter and
  jumps to either stay visible above the list.
- **Recherche**: search everywhere, or in one source, with the site's filters where it has some
  (Poseidon Scans: type, sort, genres, status, number of chapters), in a panel on the left when
  wide or a sheet / toggle when narrow; filters alone list the catalogue. Enabled *web searches* (a source type: a
  site address with `{q}`) add a chip per site that opens the same search in the default browser.
- **Historique** (in Paramètres): last chapters read, by day.
- **Lecteur**: vertical scroll (webtoons) or pages (manga, optional right-to-left), zoom, keeps the
  page, marks a chapter read when its last page is reached. Text sources get a text reader. In
  Pages mode the books' movable menu button shows too (Android).
- Manual marking: one chapter, a selection, everything up to a chapter, or the whole series.
- Offline downloads (Wi-Fi only by default), stored in the app's private storage: never synced.
- **Books (EPUB)**: open an EPUB from a file manager, a browser download or a shared link, or
  with « + ». The file goes to `Documents/Grimoire/books`, named after the book ("Titre -
  Auteur.epub"), and is synced with the library; a file opened from elsewhere can be moved there
  (the original is deleted) or copied. A downloaded book also keeps its link and page. The book is
  identified by its ISBN; title, authors, summary, language and cover come from the BnF catalogue
  and Open Library rather than from the file. When they do not find it (or find another book),
  the ISBN can be typed on the book's page at any time, and every device then uses it. Reader in
  pages or scroll, light / dark / paper colours, table of contents, text size; position and "read"
  are synced.
- **Audiobooks**: « + » › Livre audio (an .m4b, .m4a, .mp3… anywhere on the device), or « + » ›
  Audible: sign in on Amazon's own page (two-step verification included; once per device), list
  the account's books and download one as a plain .m4b (no DRM) into the device's audiobooks folder,
  as [Libation](https://github.com/rmcrackan/Libation) does. Title, people, chapters and cover come
  from the file's tags, then Audible's public catalogue (correctable with a search on the book's
  page). The files are **not synced**: each device remembers where its copy is (a file is first looked
  for in its audiobooks folder by name or ASIN, otherwise asked for once). The position, the chapter
  and "écouté" are synced like a book's, so the phone and the computer go on from each other.
  Player in the style of [Audiobookshelf](https://github.com/advplyr/audiobookshelf): chapters,
  −10 s / +30 s, speed, sleep timer (minutes or end of chapter); in the background with the media
  notification on Android, docked at the bottom of the window on Windows.
- **Browser**: web searches and a book's download page open in the default browser (its accounts,
  its downloads; an EPUB is then opened with Grimoire). Only a source's login stays inside the app,
  whose cookies it reuses: windows that site opens (a login with Google, a "connect" popup) open
  above the page and close when the site is done.

## Data

`Documents/Grimoire/` — add this folder in Synchrotron to sync it with Proton Drive:

| File | Content |
|---|---|
| `sources.json` | configured sources (type, name, address, options) |
| `library.json` | series in the library |
| `progress.json` | per series or book: chapters read, last position, reader mode |
| `books/` | the EPUB files, one per book, named after it |
| `.syncignore` | created by the app; keeps temporary files out of the sync |

Every write is atomic; an unreadable file is reported and never overwritten. While Synchrotron
syncs (on each opening), changes wait in memory and are applied on top of what it brought.

Private (never synced): series cache, downloaded chapters, online descriptions of books and
their extracted covers, image cache, site cookies.

## Sources

Built in (`source/Catalog`); adding a new *kind* of source means an app update, but any number
of configured instances can exist (another address if the site moves, options, login).
Poseidon Scans needs no account; premium chapters need a premium login, done in a WebView from
the source's settings. Protocol details: [docs/SPECS.md](docs/SPECS.md).

## Windows app

`windows/`: the same app for the computer (Python, PySide6 with Qt WebEngine, one `Grimoire.exe`),
with the same features and the same files. Pick the Grimoire folder that the Proton Drive client
syncs (`Documents/Grimoire` on the phone): library, progress and sources (web searches included) are shared;
the file is re-read whenever Proton brings another device's version, and EPUBs are in its `books`
folder. Downloads and caches stay in `%LOCALAPPDATA%\Grimoire`. EPUBs open with "Ouvrir avec", by
drag and drop or with « + » (moved or copied into the folder); a second launch hands its file to the
open window. Self-update from the same `latest`
release (the `.exe` asset). Tests: `cd windows && python -m pytest tests -q`.

## Build & release

CI only (`.github/workflows/build-apk.yml`): tests, signed APK, Windows exe, rolling `latest`
release carrying both. Signing
key and secrets: [docs/RELEASE.md](docs/RELEASE.md). Install:
<https://github.com/KrustyLeBot/Grimoire/releases/download/latest/grimoire.apk> (Android),
<https://github.com/KrustyLeBot/Grimoire/releases/download/latest/Grimoire.exe> (Windows)
