"""Everything the screens share: the synced store, the sources, caches, downloads and books."""
from __future__ import annotations

from pathlib import Path

from PySide6.QtCore import QObject, QStandardPaths, Signal

from .audio import audible
from .audio.downloads import AudibleDownloads
from .audio.player import AudioPlayer
from .audio.store import AudioBooks
from .books.lookup import Lookup
from .books.store import Books
from .config import Config
from .core.series_cache import SeriesCache
from .core.store import Store
from .services.downloads import Downloads
from .services.images import Images
from .sources.catalog import Sources, default_sources
from .sources.http import Http


def data_dir() -> Path:
    path = Path(QStandardPaths.writableLocation(QStandardPaths.StandardLocation.AppLocalDataLocation) or Path.home() / ".grimoire")
    path.mkdir(parents=True, exist_ok=True)
    return path


class App(QObject):
    data_changed = Signal()
    books_changed = Signal()
    notice = Signal(str)

    def __init__(self, config: Config, workdir: Path, private: Path | None = None):
        super().__init__()
        self.config = config
        private = private or data_dir()
        self.private = private
        self.http = Http()
        self.store = Store(workdir, default_sources)
        self.store.listen(lambda _: self.data_changed.emit())
        self.sources = Sources(self.store, self.http)
        self.cache = SeriesCache(private / "series")
        self.images = Images(private, self.http)
        self.downloads = Downloads(private, self.sources)
        self.books = Books(self.store, private)
        self.lookup = Lookup(self.http)
        self.audio = AudioBooks(self.store, private, config)
        self.player = AudioPlayer(self)
        self.audible_downloads = AudibleDownloads(self)
        self.store.load()
        self.migrate_books()

    def migrate_books(self) -> None:
        """EPUBs kept by older versions in the app's own folder go to the synced folder (once)."""
        if self.store.error is not None:
            return
        try:
            moved = self.books.migrate()
        except OSError:
            return  # tried again at next start
        if moved:
            from .core import ops
            self.store.update(ops.book_files(moved))

    # ---- Audible account of this computer (private, never synced) ----

    def audible_account(self) -> audible.Account | None:
        return audible.Account.load(self.private / "audible.json")

    def set_audible_account(self, account: audible.Account | None) -> None:
        path = self.private / "audible.json"
        if account is None:
            path.unlink(missing_ok=True)
            (self.private / "audible-library.json").unlink(missing_ok=True)
        else:
            account.save(path)

    @property
    def data(self):
        return self.store.data

