"""Audible downloads into the audiobooks folder, one after the other, as plain .m4b files (as AudibleWorker on Android)."""
from __future__ import annotations

import threading
from dataclasses import dataclass, replace
from pathlib import Path

from PySide6.QtCore import QObject, Signal

from ..books.store import base_name
from ..core import ops
from ..core.model import AudioInfo, Kind, LibraryItem
from . import audible
from .mp4 import Mp4
from .store import SOURCE


@dataclass(frozen=True)
class Download:
    progress: float = 0.0
    step: str = "En attente"
    error: str | None = None
    done: bool = False


class AudibleDownloads(QObject):
    changed = Signal(str)
    _finished = Signal(object, object, object)  # book, item, path: applied on the UI thread

    def __init__(self, app):
        super().__init__()
        self.app = app
        self.state: dict[str, Download] = {}
        self._cancel: set[str] = set()
        self._lock = threading.Lock()
        self._finished.connect(self._apply)

    def _report(self, asin: str, d: Download | None) -> None:
        if d is None:
            self.state.pop(asin, None)
        else:
            self.state[asin] = d
        self.changed.emit(asin)

    def start(self, book: audible.AudibleBook) -> None:
        if book.asin in self.state and not self.state[book.asin].error and not self.state[book.asin].done:
            return
        self._cancel.discard(book.asin)
        self._report(book.asin, Download())
        threading.Thread(target=self._run, args=(book,), daemon=True).start()

    def cancel(self, asin: str) -> None:
        self._cancel.add(asin)

    def _run(self, book: audible.AudibleBook) -> None:
        with self._lock:  # one at a time
            account = self.app.audible_account()
            part = None
            try:
                if account is None:
                    raise audible.AudibleError("Pas de compte Audible")
                self._report(book.asin, Download(0, "Licence…"))
                lic = audible.license(account, book.asin)
                folder = self.app.audio.folder
                folder.mkdir(parents=True, exist_ok=True)
                name = base_name(book.title, book.authors)
                target, n = folder / f"{name}.m4b", 2
                while target.exists():
                    target, n = folder / f"{name} ({n}).m4b", n + 1
                part = folder / f".{target.stem}.aaxc.part"

                def progress(got, total):
                    mb = f"{got // 1_000_000} / {total // 1_000_000 if total else '?'} Mo"
                    self._report(book.asin, Download(got / total * 0.85 if total else 0, f"Téléchargement · {mb}"))
                audible.download(lic.url, part, progress, lambda: book.asin in self._cancel)
                with open(part, "r+b") as f:
                    mp4 = Mp4(f)
                    if lic.key and lic.iv:
                        self._report(book.asin, Download(0.85, "Déchiffrement…"))
                        mp4.decrypt_aaxc(lic.key, lic.iv, lambda p: self._report(book.asin, Download(0.85 + p * 0.15, "Déchiffrement…")))
                    else:
                        mp4.ordinary_brand()
                    tags = mp4.tags()
                part.replace(target)
                part = None
                # The library can leave the summary out: the public catalogue has it.
                summary = book.description
                if not summary:
                    found = audible.product(book.asin, audible.locale(account.locale))
                    summary = found.description if found else None
                item = LibraryItem(SOURCE, f"asin-{book.asin}", book.title, book.cover, Kind.AUDIOBOOK, ops.now_ms(), audio=AudioInfo(
                    asin=book.asin, authors=book.authors, narrators=book.narrators, duration=lic.duration or tags.duration,
                    chapters=lic.chapters or tags.chapters, description=summary, series=book.series))
                self._finished.emit(book, (item, tags.cover), target)
            except Exception as e:  # noqa: BLE001 - shown next to the book
                if part is not None:
                    part.unlink(missing_ok=True)
                if book.asin in self._cancel:
                    self._report(book.asin, None)
                else:
                    self._report(book.asin, Download(error=str(e) or type(e).__name__, step="Échec"))

    def _apply(self, book, payload, target: Path) -> None:
        item, cover = payload
        existing = next((i for i in self.app.data.library if i.source == SOURCE and i.audio and i.audio.asin == book.asin), None)
        if existing is not None:
            item = replace(item, slug=existing.slug)
        if cover:
            self.app.audio.save_cover(item.slug, cover)
        self.app.store.update(ops.add_audiobook(item))
        self.app.audio.remember(item.slug, target)
        self._report(book.asin, Download(1.0, "Téléchargé", done=True))
