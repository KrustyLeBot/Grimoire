"""An EPUB (2 or 3) opened in place: metadata, reading order (spine) and table of contents.
Paths are zip entry paths, resolved against the package document. Same reading as the Android app.
"""
from __future__ import annotations

import posixpath
import re
import zipfile
from dataclasses import dataclass
from pathlib import Path
from urllib.parse import unquote

import warnings

from bs4 import BeautifulSoup, XMLParsedAsHTMLWarning

from . import isbn as isbns_


# html.parser on purpose: it keeps "dc:title" names and copes with the stray markup of real books.
warnings.filterwarnings("ignore", category=XMLParsedAsHTMLWarning)


class EpubError(Exception):
    pass


@dataclass(frozen=True)
class TocEntry:
    title: str
    path: str
    fragment: str | None
    level: int = 0  # 0 for a part or chapter, 1 for a section inside it, and so on


MIN_WEIGHT = 600  # about a page of text on a phone: what an image or a title page counts for (as on Android)
_TAGS = re.compile(r"<[^>]*>")
_HEAD = re.compile(r"<head\b[\s\S]*?</head\s*>", re.IGNORECASE)


def text_length(markup: str) -> int:
    """Characters of text in a chapter's markup (head, tags and extra spaces left out)."""
    return len(" ".join(_TAGS.sub(" ", _HEAD.sub(" ", markup)).split()))


def _local(tag) -> str:
    return (tag.name or "").split(":")[-1]


def _soup(text: str) -> BeautifulSoup:
    # html.parser keeps prefixed names ("dc:title") and copes with stray markup.
    return BeautifulSoup(text, "html.parser")


def resolve(folder: str, href: str) -> str:
    """href relative to the folder of the document that holds it, as a zip path."""
    href = unquote(href.split("#")[0])
    return posixpath.normpath(posixpath.join(folder, href)).lstrip("/") if href else folder


class Epub:
    def __init__(self, path: Path | str):
        try:
            self._zip = zipfile.ZipFile(path)
        except (zipfile.BadZipFile, OSError) as e:
            raise EpubError(f"Pas un EPUB : {e}") from e
        container = self._read("META-INF/container.xml")
        if container is None:
            raise EpubError("Pas un EPUB : META-INF/container.xml manque")
        rootfile = next((t for t in _soup(container).find_all(True) if _local(t) == "rootfile" and t.get("full-path")), None)
        if rootfile is None:
            raise EpubError("EPUB sans document de paquetage")
        opf_path = rootfile["full-path"]
        opf_text = self._read(opf_path)
        if opf_text is None:
            raise EpubError(f"EPUB incomplet : {opf_path} manque")
        opf = _soup(opf_text)
        base = posixpath.dirname(opf_path)
        package = next((t for t in opf.find_all(True) if _local(t) == "package"), None)
        metadata = next((t for t in opf.find_all(True) if _local(t) == "metadata"), None)

        def meta(name: str):
            return [t for t in metadata.find_all(True) if _local(t) == name] if metadata else []

        def text(t) -> str:
            return t.get_text().strip()

        title = next((text(t) for t in meta("title") if text(t)), "")
        self.title = title or Path(str(path)).stem
        self.authors = [text(t) for t in meta("creator") if text(t)]
        self.language = next((text(t) for t in meta("language")), None) or None
        description = next((text(t) for t in meta("description")), None)
        # Often HTML escaped inside the XML: parsed again to keep only the text.
        self.description = (" ".join(BeautifulSoup(description, "html.parser").get_text().split()) or None) if description else None
        identifiers = meta("identifier")

        def declared(t) -> bool:
            return any(k.split(":")[-1] == "scheme" and v.lower() == "isbn" for k, v in t.attrs.items()) or "isbn" in text(t).lower()
        first = [t for t in identifiers if declared(t)]
        # A UUID can hold digit runs that pass an ISBN-10 check by chance.
        others = [t for t in identifiers if t not in first and "uuid" not in text(t).lower()]
        found: list[str] = []
        for t in first + others + meta("source"):
            for i in isbns_.all_in(text(t)):
                if i not in found:
                    found.append(i)
        self.isbns = found
        unique_key = package.get("unique-identifier") if package else None
        unique = next((t for t in identifiers if t.get("id") == unique_key), identifiers[0] if identifiers else None)
        self.unique_id = (text(unique) or None) if unique is not None else None

        items = [t for t in opf.find_all(True) if _local(t) == "item"]
        manifest = {t.get("id"): t for t in items}

        def path_of(item) -> str | None:
            href = item.get("href") if item is not None else None
            return resolve(base, href) if href else None
        spine_el = next((t for t in opf.find_all(True) if _local(t) == "spine"), None)
        self.spine = [p for p in (path_of(manifest.get(t.get("idref"))) for t in (spine_el.find_all(True) if spine_el else [])
                                  if _local(t) == "itemref") if p]
        if not self.spine:
            raise EpubError("EPUB sans contenu lisible")

        nav = next((t for t in items if "nav" in (t.get("properties") or "").split()), None)
        ncx = manifest.get(spine_el.get("toc")) if spine_el is not None and spine_el.get("toc") else None
        ncx = ncx or next((t for t in items if t.get("media-type") == "application/x-dtbncx+xml"), None)
        self.toc = (self._nav_toc(path_of(nav)) if nav is not None else []) or (self._ncx_toc(path_of(ncx)) if ncx is not None else [])

        cover_id = next((t.get("content") for t in meta("meta") if t.get("name") == "cover"), None)
        cover = next((t for t in items if "cover-image" in (t.get("properties") or "").split()), None)
        cover = cover or (manifest.get(cover_id) if cover_id else None)
        cover = cover or next((t for t in items if (t.get("media-type") or "").startswith("image/") and "cover" in (t.get("id") or "").lower()), None)
        self.cover_path = path_of(cover) if cover is not None else None

    @property
    def isbn(self) -> str | None:
        return self.isbns[0] if self.isbns else None

    def read_bytes(self, path: str) -> bytes | None:
        try:
            return self._zip.read(path)
        except KeyError:
            return None

    def _read(self, path: str) -> str | None:
        data = self.read_bytes(path)
        return data.decode("utf-8", "replace") if data is not None else None

    def chapter_title(self, index: int) -> str | None:
        at = self.section_at(index, None)
        return self.toc[at].title if at is not None else None

    def section_at(self, index: int, fragment: str | None) -> int | None:
        """The table-of-contents entry being read (an index in toc), in part [index] at section [fragment]."""
        if not 0 <= index < len(self.spine):
            return None
        path = self.spine[index]
        if fragment is not None:
            hit = next((i for i, e in enumerate(self.toc) if e.path == path and e.fragment == fragment), None)
            if hit is not None:
                return hit
        hit = next((i for i, e in enumerate(self.toc) if e.path == path and e.fragment is None), None)
        if hit is not None:
            return hit
        first = next((i for i, e in enumerate(self.toc) if e.path == path), None)
        if first is not None:
            # Only sections, none reached yet: the chapter holding them when it comes just before, else the first.
            return first - 1 if first > 0 and self.toc[first - 1].level < self.toc[first].level else first
        for k in range(index - 1, -1, -1):
            last = next((i for i in range(len(self.toc) - 1, -1, -1) if self.toc[i].path == self.spine[k]), None)
            if last is not None:
                while last > 0 and self.toc[last].level > 0:
                    last -= 1
                return last
        return None

    def trail(self, toc_index: int) -> list[TocEntry]:
        """The entry and the ones it is inside, outermost first: "Chapitre", "Section"."""
        out = [self.toc[toc_index]]
        level = self.toc[toc_index].level
        for i in range(toc_index - 1, -1, -1):
            if level == 0:
                break
            if self.toc[i].level < level:
                out.insert(0, self.toc[i])
                level = self.toc[i].level
        return out

    def section_ids(self, index: int) -> list[str]:
        """The sections of part [index] the page reports reaching (ids, in table-of-contents order)."""
        path = self.spine[index] if 0 <= index < len(self.spine) else None
        return list(dict.fromkeys(e.fragment for e in self.toc if e.path == path and e.fragment))

    def text_weights(self) -> list[int]:
        """How much each spine item weighs in the book, close to its number of pages: its text length, at
        least a page's worth (a cover, a title page, an image)."""
        from . import chapter
        out = []
        for path in self.spine:
            data = self.read_bytes(path)
            out.append(max(MIN_WEIGHT, text_length(chapter.decode(data)) if data else 0))
        return out

    def close(self) -> None:
        self._zip.close()

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        self.close()

    def _entry(self, title: str, folder: str, href: str, level: int = 0) -> TocEntry | None:
        if not href.strip() or not title.strip():
            return None
        return TocEntry(" ".join(title.split()), resolve(folder, href), href.split("#", 1)[1] if "#" in href else None,
                        level)

    def _nav_toc(self, path: str | None) -> list[TocEntry]:
        text = self._read(path) if path else None
        if not text:
            return []
        doc = BeautifulSoup(text, "html.parser")
        navs = doc.find_all("nav")
        nav = next((n for n in navs if n.get("epub:type") == "toc"), navs[0] if navs else None)
        if nav is None:
            return []
        folder = posixpath.dirname(path)
        out = []
        for a in nav.find_all("a"):
            # Nested lists make sections: the level is how deep the link sits.
            depth = 0
            for p in a.parents:
                if p is nav:
                    break
                if p.name in ("ol", "ul"):
                    depth += 1
            e = self._entry(a.get_text(), folder, a.get("href", ""), max(0, depth - 1))
            if e:
                out.append(e)
        return out

    def _ncx_toc(self, path: str | None) -> list[TocEntry]:
        text = self._read(path) if path else None
        if not text:
            return []
        doc = _soup(text)
        folder = posixpath.dirname(path)
        out = []
        for point in (t for t in doc.find_all(True) if _local(t) == "navpoint"):
            label = next((c for c in point.find_all(True, recursive=False) if _local(c) == "navlabel"), None)
            content = next((c for c in point.find_all(True, recursive=False) if _local(c) == "content"), None)
            level = sum(1 for p in point.parents if _local(p) == "navpoint")
            e = self._entry(label.get_text() if label else "", folder, content.get("src", "") if content else "", level)
            if e:
                out.append(e)
        return out


