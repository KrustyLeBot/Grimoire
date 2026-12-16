"""The window: one screen at a time, stacked like the phone's navigation (Échap goes back)."""
from __future__ import annotations

from pathlib import Path

from PySide6.QtCore import QEvent, QFileSystemWatcher, QTimer, QUrl
from PySide6.QtGui import QDesktopServices, QKeySequence, QShortcut
from PySide6.QtWidgets import (QApplication, QFileDialog, QFrame, QHBoxLayout, QLabel, QMainWindow, QMessageBox, QStackedWidget,
                               QVBoxLayout, QWidget)

from ..controller import Controller
from ..services import updater
from ..services.async_util import run_async
from . import theme
from . import widgets as w
from .book_reader import BookReaderScreen
from .book_screen import BookScreen
from .history_screen import HistoryScreen
from .home import HomeScreen
from .reader_screen import ReaderScreen
from .series_screen import SeriesScreen
from .settings_screen import SettingsScreen
from .sources_screen import SourceEditScreen, SourcesScreen
from .update_toast import UpdateToast
from .web import WebScreen
from . import audio_screens
from ..audio import store as audio_store

EPUB_FILTER = "Livres EPUB (*.epub);;Tous les fichiers (*)"


def ask_workdir(parent, first_run: bool, start: Path | None = None) -> Path | None:
    if first_run:
        QMessageBox.information(
            parent, "Grimoire",
            "Choisis le dossier Grimoire synchronisé avec le téléphone (Documents/Grimoire) : celui du client Proton Drive, "
            "ou Apps/Grimoire sur le partage du serveur Synchrotron.\n"
            "S'il est vide, Grimoire y créera ta bibliothèque.")
    chosen = QFileDialog.getExistingDirectory(parent, "Dossier Grimoire", str(start or Path.home()))
    return Path(chosen) if chosen else None


class MainWindow(QMainWindow):
    def __init__(self, app):
        super().__init__()
        self.app = app
        self.ctrl = Controller(app)
        self.toast: UpdateToast | None = None
        self.settings_screen: SettingsScreen | None = None
        self.setWindowTitle("Grimoire")
        self.resize(1200, 820)
        self.setAcceptDrops(True)
        self.stack = QStackedWidget()
        central = QWidget()
        column = QVBoxLayout(central)
        column.setContentsMargins(0, 0, 0, 0)
        column.setSpacing(0)
        column.addWidget(self.stack, 1)
        # The audiobook playing stays at the bottom whatever the screen.
        self.player_bar = audio_screens.PlayerBar(self)
        column.addWidget(self.player_bar)
        self.setCentralWidget(central)
        self.home = HomeScreen(self)
        self.stack.addWidget(self.home)

        self.snack = QFrame(self)
        self.snack.setObjectName("snack")
        row = QHBoxLayout(self.snack)
        row.setContentsMargins(16, 8, 16, 8)
        self.snack_text = QLabel()
        row.addWidget(self.snack_text)
        self.snack.hide()
        self.snack_timer = QTimer(self, singleShot=True, interval=4500)
        self.snack_timer.timeout.connect(self.snack.hide)
        app.notice.connect(self.show_notice)
        app.downloads.failed.connect(lambda m: self.show_notice(f"Téléchargement impossible : {m}"))
        self.ctrl.book_imported.connect(self._book_imported)

        QShortcut(QKeySequence("Escape"), self, activated=self.back)
        QShortcut(QKeySequence("Alt+Left"), self, activated=self.back)
        QShortcut(QKeySequence("Ctrl+O"), self, activated=self.pick_book)
        QShortcut(QKeySequence("F11"), self, activated=lambda: self.showNormal() if self.isFullScreen() else self.showFullScreen())

        # Another device's files can come in at any time (Proton Drive client, server share): debounce, then re-read.
        self.watcher = QFileSystemWatcher(self)
        self.watch_timer = QTimer(self, singleShot=True, interval=1000)
        self.watch_timer.timeout.connect(self._disk_changed)
        self.watcher.directoryChanged.connect(lambda _: self.watch_timer.start())
        self.watcher.fileChanged.connect(lambda _: self.watch_timer.start())
        self._present: set[str] | None = None  # books whose file is in the folder, to notice one arriving
        self._watch()
        # Over the server's SMB share Windows does not always report changes: also look every 30 s and
        # whenever the window comes back to the front (cheap: re-reads three small files).
        self.poll_timer = QTimer(self, interval=30_000)
        self.poll_timer.timeout.connect(self._disk_changed)
        self.poll_timer.start()

        self._cleanup_timer = QTimer(self)
        self._cleanup_timer.timeout.connect(lambda: updater.cleanup_previous() and self._cleanup_timer.stop())
        if not updater.cleanup_previous():
            self._cleanup_timer.start(2000)
        QTimer.singleShot(5000, self.check_updates)
        self._update_timer = QTimer(self)
        self._update_timer.timeout.connect(self.check_updates)
        self._update_timer.start(6 * 3600 * 1000)
        QTimer.singleShot(1500, lambda: self.ctrl.refresh_library(force=False))
        if app.config.geometry:
            self.restoreGeometry(app.config.geometry)
        self.home.shown()

    # ---- navigation ----

    def open(self, screen) -> None:
        self.stack.addWidget(screen)
        self.stack.setCurrentWidget(screen)

    def back(self) -> None:
        current = self.stack.currentWidget()
        if current is self.home:
            self.home.close_side()  # the series shown next to the grid
            return
        if hasattr(current, "closing"):
            current.closing()
        self.stack.removeWidget(current)
        current.deleteLater()
        if current is self.settings_screen:
            self.settings_screen = None
        top = self.stack.widget(self.stack.count() - 1)
        self.stack.setCurrentWidget(top)
        if hasattr(top, "shown"):
            top.shown()

    def show_series(self, source: str, slug: str, title: str, cover: str | None) -> None:
        """From the home screen of a wide window, the series opens next to the grid; otherwise over it."""
        if self.stack.currentWidget() is self.home and self.home.wide():
            self.home.show_side(SeriesScreen(self, source, slug, title, cover))
        else:
            self.open(SeriesScreen(self, source, slug, title, cover))

    def show_reader(self, source: str, details, chapter_id: str) -> None:
        if any(not c.locked for c in details.chapters):
            self.open(ReaderScreen(self, source, details, chapter_id))

    def show_book(self, book_id: str) -> None:
        """Like a series: next to the grid on a wide window, over it otherwise."""
        if self.stack.currentWidget() is self.home and self.home.wide():
            self.home.show_side(BookScreen(self, book_id))
        else:
            self.open(BookScreen(self, book_id))

    def show_audiobook(self, book_id: str) -> None:
        """Like a book: next to the grid on a wide window, over it otherwise."""
        if self.stack.currentWidget() is self.home and self.home.wide():
            self.home.show_side(audio_screens.AudiobookScreen(self, book_id))
        else:
            self.open(audio_screens.AudiobookScreen(self, book_id))

    def show_audible(self) -> None:
        self.home.close_side()
        self.open(audio_screens.AudibleScreen(self))

    def pick_audio(self) -> None:
        folder = self.app.audio.folder
        path, _ = QFileDialog.getOpenFileName(self, "Ajouter un livre audio", str(folder if folder.is_dir() else Path.home()),
                                              audio_store.FILE_FILTER)
        if path:
            book_id = audio_screens.import_file(self, Path(path))
            if book_id:
                self.show_audiobook(book_id)

    def show_book_reader(self, book_id: str) -> None:
        self.open(BookReaderScreen(self, book_id))

    def show_web(self, url: str, title: str) -> None:
        """A site inside Grimoire: only a source's login, whose cookies the app reuses."""
        self.open(WebScreen(self, url, title))

    def open_in_browser(self, url: str) -> None:
        """A web search, or a book's download page: in the default browser, with its accounts."""
        if not QDesktopServices.openUrl(QUrl(url)):
            self.app.notice.emit(f"Aucun navigateur pour ouvrir {url}")

    def show_settings(self) -> None:
        self.settings_screen = SettingsScreen(self)
        self.open(self.settings_screen)

    def show_sources(self) -> None:
        self.open(SourcesScreen(self))

    def show_source(self, source_id: str) -> None:
        self.open(SourceEditScreen(self, source_id))

    def show_history(self) -> None:
        self.open(HistoryScreen(self))

    def _book_imported(self, book_id: str) -> None:
        current = self.stack.currentWidget()
        if isinstance(current, BookScreen) and current.book_id == book_id:
            current.render()
        else:
            self.show_book(book_id)
        self.raise_()
        self.activateWindow()

    # ---- books coming in ----

    def pick_book(self) -> None:
        path, _ = QFileDialog.getOpenFileName(self, "Ajouter un livre", str(Path.home()), EPUB_FILTER)
        if path:
            self.import_files([Path(path)])

    def open_paths(self, paths: list[str]) -> None:
        """EPUBs opened with Grimoire (Explorer's "Ouvrir avec", a second launch) or dropped on the window."""
        files = []
        for p in paths:
            if p.lower().startswith(("http://", "https://")):
                self.ctrl.download_book(p)
            elif Path(p).is_file() and Path(p).suffix.lower() in audio_store.EXTENSIONS:
                book_id = audio_screens.import_file(self, Path(p))
                if book_id:
                    self.show_audiobook(book_id)
            elif Path(p).is_file():
                files.append(Path(p))
        if files:
            self.import_files(files)

    def import_files(self, files: list[Path]) -> None:
        """Files from outside the Grimoire folder are moved there (renamed after the book, synced with the
        other devices), or only copied: the user chooses."""
        inside = [f for f in files if self.app.books.in_folder(f)]
        outside = [f for f in files if f not in inside]
        for f in inside:
            self.ctrl.import_book(f)
        if not outside:
            return
        box = QMessageBox(self)
        box.setWindowTitle("Ranger dans Grimoire")
        box.setText("Ranger ce livre dans Grimoire ?" if len(outside) == 1 else f"Ranger ces {len(outside)} livres dans Grimoire ?")
        box.setInformativeText("Le livre est enregistré dans le dossier Grimoire (books), renommé d'après son titre, et synchronisé "
                               "avec tes autres appareils. « Déplacer » supprime ensuite le fichier d'origine ; « Copier » le laisse "
                               "où il est.")
        move = box.addButton("Déplacer", QMessageBox.ButtonRole.AcceptRole)
        copy = box.addButton("Copier", QMessageBox.ButtonRole.ActionRole)
        box.addButton("Annuler", QMessageBox.ButtonRole.RejectRole)
        box.setDefaultButton(move)
        box.exec()
        if box.clickedButton() in (move, copy):
            for f in outside:
                self.ctrl.import_book(f, move=box.clickedButton() is move)

    def dragEnterEvent(self, e):
        if e.mimeData().hasUrls():
            e.acceptProposedAction()

    def dropEvent(self, e):
        self.open_paths([u.toLocalFile() or u.toString() for u in e.mimeData().urls()])

    # ---- folder ----

    def choose_workdir(self) -> None:
        chosen = ask_workdir(self, first_run=False, start=self.app.store.root)
        if chosen:
            self.app.store.flush()
            self.app.config.workdir = chosen
            self.app.store.root = chosen
            self.app.store.load()
            self._watch()

    def _watch(self) -> None:
        if self.watcher.files():
            self.watcher.removePaths(self.watcher.files())
        if self.watcher.directories():
            self.watcher.removePaths(self.watcher.directories())
        root = self.app.store.root
        if root.is_dir():
            self.watcher.addPath(str(root))
            files = [str(root / n) for n in ("sources.json", "library.json", "progress.json") if (root / n).exists()]
            if files:
                self.watcher.addPaths(files)
            if (root / "books").is_dir():
                self.watcher.addPath(str(root / "books"))

    def changeEvent(self, event) -> None:
        super().changeEvent(event)
        if event.type() == QEvent.Type.ActivationChange and self.isActiveWindow():
            self._disk_changed()

    def _disk_changed(self) -> None:
        self._watch()  # a file replaced by a rename is no longer watched
        if self.app.store.differs_on_disk():
            self.app.store.load()
        present = self.app.books.present()
        if present != self._present:
            self._present = present
            self.app.books_changed.emit()  # an EPUB brought by another device

    # ---- look ----

    def set_theme(self, mode: str) -> None:
        self.app.config.theme = mode
        theme.apply_theme(QApplication.instance(), mode)
        w.retint(self)
        self.home.library.reload()

    def show_notice(self, text: str) -> None:
        self.snack_text.setText(text)
        self.snack.adjustSize()
        self.snack.move((self.width() - self.snack.width()) // 2, self.height() - self.snack.height() - 24)
        self.snack.show()
        self.snack.raise_()
        self.snack_timer.start()

    def resizeEvent(self, e):
        super().resizeEvent(e)
        if self.toast and self.toast.isVisible():
            self.toast.place()

    # ---- self-update ----

    def check_updates(self, manual: bool = False) -> None:
        def done(release):
            if release and updater.is_newer(release):
                if self.toast:
                    self.toast.deleteLater()
                self.toast = UpdateToast(self, release)
                self.toast.show()
                text = f"Build {release.build} disponible."
            else:
                text = "Tu as la dernière version."
            if manual and self.settings_screen:
                self.settings_screen.set_update_status(text)

        def failed(e):
            if manual and self.settings_screen:
                self.settings_screen.set_update_status(f"Vérification impossible : {e}")
        run_async(updater.latest, done, failed)

    def closeEvent(self, e):
        current = self.stack.currentWidget()
        if hasattr(current, "closing"):
            current.closing()
        self.app.player.save(persist=True)
        self.app.store.flush()
        self.app.config.geometry = self.saveGeometry()
        super().closeEvent(e)
