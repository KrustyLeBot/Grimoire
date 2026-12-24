"""The synced data, the same as the Android app's (docs/SPECS.md §3)."""
from __future__ import annotations

from dataclasses import dataclass, field
from enum import Enum
from urllib.parse import quote


class Kind(Enum):
    """How chapters of a series are best read: the reader's default mode follows it."""
    MANGA = "manga"
    WEBTOON = "webtoon"
    NOVEL = "novel"
    AUDIOBOOK = "audiobook"

    @staticmethod
    def of(raw: str | None) -> "Kind":
        return next((k for k in Kind if k.value == raw), Kind.WEBTOON)


def series_key(source: str, slug: str) -> str:
    return f"{source}:{slug}"


WEB_TYPE = "web"
"""The type of a web search: a source like the others (added, enabled or disabled in Sources) that
lists nothing in Grimoire. Its address holds `{q}` where the search goes (a title, an author, an
ISBN…); the search opens in the default browser, with the accounts already signed in there."""
PLACEHOLDER = "{q}"


def valid_web_url(template: str) -> bool:
    return template.startswith("http") and PLACEHOLDER in template


@dataclass(frozen=True)
class SourceConfig:
    id: str
    type: str
    name: str
    base_url: str
    enabled: bool = True
    options: tuple[tuple[str, str], ...] = ()

    def option(self, key: str) -> str | None:
        return dict(self.options).get(key)

    @property
    def is_web(self) -> bool:
        return self.type == WEB_TYPE

    def search_url(self, query: str) -> str:
        """A web search's address for [query]."""
        return self.base_url.replace(PLACEHOLDER, quote(query.strip(), safe=""))


WEB_DEFAULT = SourceConfig("z-library", WEB_TYPE, "Z-Library", "https://fr.z-library.biz/s/{q}")
"""The web search of a fresh install, next to the catalog's sources."""


@dataclass(frozen=True)
class AudioChapter:
    """A chapter of an audiobook: its title and where it starts, in milliseconds."""
    title: str
    start: int


@dataclass(frozen=True)
class AudioInfo:
    """What is known of an audiobook, synced with the library: Audible's ASIN when there is one, the people,
    the length (ms) and the chapters, so every device shows them before having the file."""
    asin: str | None = None
    authors: tuple[str, ...] = ()
    narrators: tuple[str, ...] = ()
    duration: int = 0
    chapters: tuple[AudioChapter, ...] = ()
    description: str | None = None
    series: str | None = None


@dataclass(frozen=True)
class LibraryItem:
    """A series in the library; a book from a file has the source "files" and its book id as slug."""
    source: str
    slug: str
    title: str
    cover: str | None
    kind: Kind
    added: int
    isbns: tuple[str, ...] = ()
    link: str | None = None
    page: str | None = None
    file: str | None = None  # a book's file name in the synced books folder (older books: <id>.epub)
    isbn: str | None = None  # the ISBN typed by the user: the lookup uses it instead of the file's
    audio: AudioInfo | None = None  # an audiobook's description (source "audio"): synced, its file is not

    @property
    def key(self) -> str:
        return series_key(self.source, self.slug)


@dataclass(frozen=True)
class LastRead:
    """Where reading stopped. For a book: chapter = spine index, page = thousandths, pages = spine length,
    overall = position in the whole book in thousandths, each part weighing its amount of text (older entries:
    None)."""
    chapter: str
    chapter_name: str
    page: int
    pages: int
    at: int
    overall: int | None = None


@dataclass(frozen=True)
class SeriesProgress:
    read: tuple[tuple[str, int], ...] = ()
    last: LastRead | None = None
    mode: str | None = None
    pages: tuple[tuple[str, int], ...] = ()

    @property
    def read_ids(self) -> dict[str, int]:
        return dict(self.read)

    @property
    def page_of(self) -> dict[str, int]:
        return dict(self.pages)


@dataclass(frozen=True)
class AppData:
    sources: tuple[SourceConfig, ...] = ()  # web searches included
    library: tuple[LibraryItem, ...] = ()
    progress: tuple[tuple[str, SeriesProgress], ...] = ()

    @property
    def readable(self) -> tuple[SourceConfig, ...]:
        """Enabled sources that list series in Grimoire (Découvrir, Recherche)."""
        return tuple(s for s in self.sources if s.enabled and not s.is_web)

    @property
    def web_searches(self) -> tuple[SourceConfig, ...]:
        """Enabled web searches with a usable address."""
        return tuple(s for s in self.sources if s.enabled and s.is_web and valid_web_url(s.base_url))

    def progress_of(self, key: str) -> SeriesProgress:
        return dict(self.progress).get(key) or SeriesProgress()

    def item(self, key: str) -> LibraryItem | None:
        return next((i for i in self.library if i.key == key), None)

    def source(self, source_id: str) -> SourceConfig | None:
        return next((s for s in self.sources if s.id == source_id), None)


# ---- what sources give ----

@dataclass(frozen=True)
class SeriesSummary:
    slug: str
    title: str
    cover: str | None = None


@dataclass(frozen=True)
class SeriesPage:
    items: tuple[SeriesSummary, ...]
    has_next: bool


@dataclass(frozen=True)
class Genre:
    """A category a source lists its series by (Action, Romance, Manhwa…), browsed in Découvrir."""
    id: str
    name: str


@dataclass(frozen=True)
class ChapterInfo:
    """id is the source's own chapter id (Poseidon: the number as text); locked = premium, not readable."""
    id: str
    name: str
    number: float
    date: int
    locked: bool = False


@dataclass(frozen=True)
class SeriesDetails:
    slug: str
    title: str
    cover: str | None = None
    author: str | None = None
    artist: str | None = None
    status: str | None = None
    genres: tuple[str, ...] = ()
    description: str | None = None
    kind: Kind = Kind.WEBTOON
    chapters: tuple[ChapterInfo, ...] = field(default=())  # newest first
