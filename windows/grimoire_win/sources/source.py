"""What every source gives (the same contract as the Android app's Source)."""
from __future__ import annotations

from dataclasses import dataclass, field
from typing import Callable, Protocol

from ..core.model import ChapterInfo, SeriesDetails, SeriesPage, SourceConfig
from .http import Http


@dataclass(frozen=True)
class Images:
    urls: tuple[str, ...]


@dataclass(frozen=True)
class Text:
    """For sources of regular books: the chapter's paragraphs."""
    paragraphs: tuple[str, ...]


class Source(Protocol):
    config: SourceConfig

    def popular(self, page: int) -> SeriesPage: ...
    def latest(self, page: int) -> SeriesPage: ...
    def search(self, query: str, page: int) -> SeriesPage: ...
    def details(self, slug: str) -> SeriesDetails: ...
    def content(self, slug: str, chapter: ChapterInfo) -> Images | Text: ...
    def image_headers(self) -> dict[str, str]: ...
    def series_url(self, slug: str) -> str: ...
    # Optional: def genres(self) -> tuple[Genre, ...] and def genre(self, genre_id: str, page: int) -> SeriesPage,
    # for a source whose site lists its series by genre (see has_genres).


def has_genres(source) -> bool:
    return hasattr(source, "genres") and hasattr(source, "genre")


# Optional too: def added(self, page) -> SeriesPage (the series most recently added to the site, "Ajouts
# récents"), and def filters(self) -> FilterSpec with search(query, page, filters) (Recherche › Filtres).

def has_added(source) -> bool:
    return hasattr(source, "added")


def has_filters(source) -> bool:
    return hasattr(source, "filters")


@dataclass(frozen=True)
class FilterOption:
    """One choice of a search filter: id is the site's own value."""
    id: str
    label: str


CHAPTER_RANGES = (("lt50", "< 50", 0, 49), ("50-200", "50 – 200", 50, 200), ("gt200", "200 +", 200, None))
"""Number of chapters, a search filter: id, label, min, max (None: no limit)."""


@dataclass(frozen=True)
class FilterSpec:
    """What a site's search can filter on; genres are names as the site spells them (several: any of them)."""
    types: tuple[FilterOption, ...] = ()
    sorts: tuple[FilterOption, ...] = ()
    statuses: tuple[FilterOption, ...] = ()
    genres: tuple[str, ...] = ()
    chapters: bool = False

    @property
    def empty(self) -> bool:
        return not (self.types or self.sorts or self.statuses or self.genres or self.chapters)


@dataclass(frozen=True)
class SearchFilters:
    """The filters picked (ids from a FilterSpec). Empty: a plain search."""
    types: frozenset[str] = frozenset()
    genres: frozenset[str] = frozenset()
    sort: str | None = None
    status: str | None = None
    chapters: str | None = None  # an id of CHAPTER_RANGES

    @property
    def count(self) -> int:
        return len(self.types) + len(self.genres) + sum(1 for x in (self.sort, self.status, self.chapters) if x)

    @property
    def active(self) -> bool:
        return self.count > 0


@dataclass(frozen=True)
class OptionSpec:
    """A boolean option of a source type, shown as a switch in the source's settings."""
    key: str
    label: str
    hint: str
    default: bool


@dataclass(frozen=True)
class SourceType:
    id: str
    name: str
    lang: str
    description: str
    default_base_url: str
    create: Callable[[SourceConfig, Http], Source] | None  # None: a web search, which only opens the browser
    options: tuple[OptionSpec, ...] = field(default=())
    has_login: bool = False
