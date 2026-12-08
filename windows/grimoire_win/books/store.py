"""The EPUB files, in the synced Grimoire folder (`books/`): Proton Drive or Synchrotron bring them to
every device with the library. Each is named after its book ("Titre - Auteur.epub"), the name kept in
the library item; books of older versions are `<id>.epub`. A book's id is `isbn-<ISBN-13>`, so the
same edition is the same book on every device; without ISBN it is a hash of the EPUB's own identifier
(as on Android).
"""
from __future__ import annotations

import hashlib
import os
import re
import shutil
from dataclasses import dataclass
from pathlib import Path
from typing import Callable

from ..core import atomic
from ..core.model import LastRead, LibraryItem
from . import info as info_
from .epub import Epub, EpubError

SOURCE = "files"  # library items and progress of books use this as their source
READ = "book"  # the "chapter" marked read when the whole book is


@dataclass(frozen=True)
class Imported:
    id: str
    title: str
    authors: tuple[str, ...]
    language: str | None
    isbns: tuple[str, ...]
    replaced: bool
    file: str  # its name in the synced books folder
    link: str | None = None
    page: str | None = None


def id_of(isbn: str | None, unique_id: str | None, title: str, authors: list[str]) -> str:
    if isbn:
        return f"isbn-{isbn}"
    seed = unique_id or f"{title}|{', '.join(authors)}"
    return "id-" + hashlib.sha1(seed.encode("utf-8")).hexdigest()[:16]


def isbn_of(book_id: str) -> str | None:
    return book_id[5:] if book_id.startswith("isbn-") else None


def overall(weights: list[int], index: int, fraction: float) -> float:
    """Where fraction of part index is in the whole book, 0..1: each part weighs its amount of text
    (Epub.text_weights), so a long chapter counts for more than a title page (as on Android)."""
    total = sum(weights)
    if total <= 0 or not 0 <= index < len(weights):
        return 0.0
    return max(0.0, min(1.0, (sum(weights[:index]) + max(0.0, min(1.0, fraction)) * weights[index]) / total))


def percent(last: LastRead) -> int:
    """How far into the book a position is, in percent."""
    if last.overall is not None:
        return max(0, min(100, last.overall // 10))
    try:
        index = int(last.chapter)
    except ValueError:
        return 0
    return 0 if last.pages <= 0 else max(0, min(100, int((index + last.page / 1000) / last.pages * 100)))


def _clean(s: str) -> str:
    s = re.sub(r'[\\/:*?"<>|\x00-\x1f\x7f]+', " ", s)
    return " ".join(s.split()).strip(". ")


def base_name(title: str, authors: list[str] | tuple[str, ...]) -> str:
    """"Titre - Auteur", without the characters Windows or Android refuse in a file name (as on Android)."""
    parts = [_clean(title) or "Livre"] + [a for a in (_clean(x) for x in list(authors)[:1]) if a]
    return " - ".join(parts)[:120].strip().rstrip(".")


class Books:
    def __init__(self, store, private: Path):
        self.store = store
        self.private = Path(private)
        self.legacy_dir = self.private / "books"  # where versions before the synced folder kept the files
        self.cover_dir = self.private / "book-covers"
        self.info_dir = self.private / "book-info"
        self.cover_dir.mkdir(parents=True, exist_ok=True)
        self.info_dir.mkdir(parents=True, exist_ok=True)

    @property
    def dir(self) -> Path:
        d = Path(self.store.root) / "books"
        d.mkdir(parents=True, exist_ok=True)
        return d

    def _item(self, book_id: str) -> LibraryItem | None:
        return next((i for i in self.store.data.library if i.source == SOURCE and i.slug == book_id), None)

    @staticmethod
    def _name(item: LibraryItem) -> str:
        return item.file or f"{item.slug}.epub"

    def file(self, book_id: str) -> Path:
        item = self._item(book_id)
        return self.dir / (self._name(item) if item else f"{book_id}.epub")

    def present(self) -> set[str]:
        """Ids of the books whose file is in the folder (it may still be on its way from another device)."""
        names = {p.name for p in self.dir.iterdir()}
        return {i.slug for i in self.store.data.library if i.source == SOURCE and self._name(i) in names}

    def in_folder(self, path: Path) -> bool:
        return Path(path).resolve().parent == self.dir.resolve()

    def local_cover(self, book_id: str) -> str | None:
        """The cover inside the EPUB, extracted on this computer: shown when the catalogues have none."""
        f = self.cover_dir / f"{book_id}.cover"
        return f.as_uri() if f.exists() else None

    def ensure_cover(self, book_id: str, epub: Epub) -> None:
        """Extracts the EPUB's cover if this computer does not have it yet (a file brought by a sync)."""
        if not (self.cover_dir / f"{book_id}.cover").exists():
            self._save_cover(book_id, epub)

    def _save_cover(self, book_id: str, epub: Epub) -> None:
        if epub.cover_path:
            data = epub.read_bytes(epub.cover_path)
            if data:
                (self.cover_dir / f"{book_id}.cover").write_bytes(data)

    def import_file(self, path: Path, known: Callable[[list[str]], str | None], link: str | None = None,
                    page: str | None = None) -> Imported:
        """Copies the file into the folder, under a name Synchrotron ignores until it is complete. A file
        already in the folder keeps its name."""
        path = Path(path)
        keep = path.name if self.in_folder(path) else None
        tmp = self.dir / atomic.temp_name("import")
        try:
            shutil.copyfile(path, tmp)
            with open(tmp, "rb") as f:
                if f.read(2) != b"PK":
                    raise EpubError("Ce fichier n'est pas un EPUB")
            with Epub(tmp) as e:
                book_id = known(e.isbns) or id_of(e.isbn, e.unique_id, e.title, e.authors)
                self._save_cover(book_id, e)
                item = self._item(book_id)
                current = self._name(item) if item and (self.dir / self._name(item)).exists() else None
                name = keep or current or self._free_name(e.title, e.authors)
                imported = Imported(book_id, e.title, tuple(e.authors), e.language, tuple(e.isbns),
                                    current is not None, name, link, page)
            os.replace(tmp, self.dir / name)
            return imported
        finally:
            if tmp.exists():
                tmp.unlink()

    def _free_name(self, title: str, authors) -> str:
        base = base_name(title, authors)
        n = 1
        while True:
            name = f"{base}.epub" if n == 1 else f"{base} ({n}).epub"
            if not (self.dir / name).exists():
                return name
            n += 1

    def migrate(self) -> dict[str, str]:
        """Files of older versions, in the app's own folder, go to the synced folder under their book's
        name. Gives the names to record in the library, by book id."""
        if not self.legacy_dir.is_dir():
            return {}
        moved: dict[str, str] = {}
        for f in list(self.legacy_dir.iterdir()):
            if f.suffix == ".cover":
                os.replace(f, self.cover_dir / f.name)
            elif f.suffix == ".epub":
                item = self._item(f.stem)
                if item is None:
                    continue
                try:
                    with Epub(f) as e:
                        authors = e.authors
                except (OSError, EpubError, ValueError):
                    authors = []
                name = self._free_name(item.title, authors)
                tmp = self.dir / atomic.temp_name("move")
                shutil.copyfile(f, tmp)
                os.replace(tmp, self.dir / name)
                f.unlink()
                moved[item.slug] = name
            elif f.is_file():
                f.unlink()
        if not any(self.legacy_dir.iterdir()):
            self.legacy_dir.rmdir()
        return moved

    def delete(self, book_id: str) -> None:
        """Deletes the book's file from the folder, hence from every synced device."""
        for f in (self.file(book_id), self.cover_dir / f"{book_id}.cover"):
            if f.exists():
                f.unlink()

    def size_bytes(self) -> int:
        return sum(f.stat().st_size for f in self.dir.iterdir() if f.is_file())

    def info(self, book_id: str) -> info_.BookInfo | None:
        f = self.info_dir / f"{book_id}.json"
        try:
            return info_.decode(f.read_text(encoding="utf-8")) if f.exists() else None
        except (OSError, ValueError, TypeError):
            return None

    def save_info(self, book_id: str, value: info_.BookInfo) -> None:
        (self.info_dir / f"{book_id}.json").write_text(info_.encode(value), encoding="utf-8")

    def forget_info(self, book_id: str) -> None:
        (self.info_dir / f"{book_id}.json").unlink(missing_ok=True)
