"""Audiobooks: in the synced library (source "audio"), but their files are not synced. Each computer remembers
where it has each book's file (private), in the audiobooks folder or anywhere the user pointed to; the position
is synced like a book's (as audio/AudioBooks.kt on Android)."""
from __future__ import annotations

import hashlib
import json
from pathlib import Path

from ..books.store import base_name
from ..core.model import AudioChapter, AudioInfo, Kind, LibraryItem
from ..core.ops import now_ms
from . import id3
from .mp4 import AudioTags, Mp4

SOURCE = "audio"
READ = "book"  # marked in `read` once the book is listened to the end
EXTENSIONS = {".m4b", ".m4a", ".mp4", ".mp3", ".aac", ".ogg", ".opus", ".flac", ".wav"}
FILE_FILTER = "Livres audio (*.m4b *.m4a *.mp3 *.aac *.ogg *.opus *.flac);;Tous les fichiers (*)"


def id_of(tags: AudioTags, fallback_title: str | None) -> str:
    """"asin-…" for an Audible book (the same on every device), else a hash of title and author."""
    if tags.asin:
        return f"asin-{tags.asin}"
    key = f"{(tags.title or fallback_title or '').lower().strip()}|{(tags.authors[0] if tags.authors else '').lower().strip()}"
    return "a-" + hashlib.sha1(key.encode("utf-8")).hexdigest()[:16]


def duration(ms: int) -> str:
    """"1 h 05", "42 min"."""
    minutes = ms // 60_000
    return f"{minutes // 60} h {minutes % 60:02d}" if minutes >= 60 else f"{minutes} min"


def clock(ms: int) -> str:
    s = max(0, ms // 1000)
    return f"{s // 3600}:{s // 60 % 60:02d}:{s % 60:02d}" if s >= 3600 else f"{s // 60:02d}:{s % 60:02d}"


def chapter_at(chapters, position: int) -> int:
    """The chapter a position (ms) is in."""
    index = 0
    for i, c in enumerate(chapters):
        if c.start <= position:
            index = i
    return index


def percent(last) -> int:
    return (last.overall or 0) // 10 if last else 0


def read_tags(path: Path) -> AudioTags:
    with open(path, "rb") as f:
        head = f.read(12)
        if head[4:8] == b"ftyp":
            tags = Mp4(f).tags()
        elif head[:3] == b"ID3":
            tags = id3.read(f)
        else:
            tags = AudioTags()
    if not tags.title:
        from dataclasses import replace
        tags = replace(tags, title=path.stem)
    return tags


class AudioBooks:
    def __init__(self, store, private: Path, config):
        self.store, self.config = store, config
        self.paths_file = private / "audio-paths.json"
        self.cover_dir = private / "audio-covers"
        self.cover_dir.mkdir(parents=True, exist_ok=True)
        try:
            self._paths: dict[str, str] = json.loads(self.paths_file.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            self._paths = {}

    @property
    def folder(self) -> Path:
        """Where Audible downloads go, and where a missing file is looked for first (this computer only)."""
        value = self.config.audio_folder
        return Path(value) if value else Path.home() / "Music" / "Livres audio"

    @folder.setter
    def folder(self, path: Path) -> None:
        self.config.audio_folder = str(path)

    def item(self, book_id: str) -> LibraryItem | None:
        return next((i for i in self.store.data.library if i.source == SOURCE and i.slug == book_id), None)

    # ---- where the files are ----

    def located(self) -> dict[str, str]:
        return dict(self._paths)

    def _save(self) -> None:
        tmp = self.paths_file.with_suffix(".tmp")
        tmp.write_text(json.dumps(self._paths), encoding="utf-8")
        tmp.replace(self.paths_file)

    def remember(self, book_id: str, path: Path) -> None:
        self._paths[book_id] = str(path)
        self._save()

    def forget(self, book_id: str) -> None:
        if self._paths.pop(book_id, None) is not None:
            self._save()

    def path_of(self, book_id: str) -> Path | None:
        """The file of the book on this computer, if it is still there."""
        p = self._paths.get(book_id)
        return Path(p) if p and Path(p).is_file() else None

    def find_in_folder(self, item: LibraryItem) -> Path | None:
        """A file named after the book (as downloads are), or one whose tags carry its ASIN: remembered once found."""
        root = self.folder
        if not root.is_dir():
            return None
        files = [p for p in root.rglob("*") if p.suffix.lower() in EXTENSIONS and p.is_file() and len(p.relative_to(root).parts) <= 3]
        name = base_name(item.title, item.audio.authors if item.audio else ()).lower()
        found = next((p for p in files if p.stem.lower() == name), None)
        asin = item.audio.asin if item.audio else None
        if found is None:
            for p in files:
                try:
                    tags = read_tags(p)
                except (OSError, ValueError, EOFError):
                    continue
                if (asin and tags.asin == asin) or id_of(tags, p.stem) == item.slug:
                    found = p
                    break
        if found is not None:
            self.remember(item.slug, found)
        return found

    def import_file(self, path: Path, for_id: str | None = None) -> LibraryItem:
        """The file read from its tags; the same book as one already in the library when it has its id or ASIN."""
        tags = read_tags(path)
        library = [i for i in self.store.data.library if i.source == SOURCE]
        book_id = for_id or next((i.slug for i in library if tags.asin and i.audio and i.audio.asin == tags.asin), None) \
            or id_of(tags, path.stem)
        if tags.cover:
            (self.cover_dir / f"{book_id}.jpg").write_bytes(tags.cover)
        self.remember(book_id, path)
        return LibraryItem(SOURCE, book_id, tags.title or "Livre audio", None, Kind.AUDIOBOOK, now_ms(), audio=AudioInfo(
            asin=tags.asin, authors=tags.authors, narrators=tags.narrators, duration=tags.duration,
            chapters=tuple(AudioChapter(c.title, c.start) for c in tags.chapters), description=tags.description))

    def delete_file(self, book_id: str) -> bool:
        """Deletes the book's file from this computer (the other devices keep theirs), then forgets it."""
        p = self._paths.get(book_id)
        if p is None:
            return False
        try:
            Path(p).unlink(missing_ok=True)
        except OSError:
            return False
        self.forget(book_id)
        return True

    def local_cover(self, book_id: str) -> str | None:
        f = self.cover_dir / f"{book_id}.jpg"
        return f.as_uri() if f.exists() else None

    def save_cover(self, book_id: str, data: bytes) -> None:
        (self.cover_dir / f"{book_id}.jpg").write_bytes(data)

    def delete(self, book_id: str) -> None:
        self.forget(book_id)
        (self.cover_dir / f"{book_id}.jpg").unlink(missing_ok=True)
