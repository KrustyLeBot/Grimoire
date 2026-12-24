"""JSON of the synced files, exactly as the Android app writes them (docs/SPECS.md §3)."""
from __future__ import annotations

import json
from dataclasses import replace

from .model import WEB_DEFAULT, WEB_TYPE, AudioChapter, AudioInfo, Kind, LastRead, LibraryItem, SeriesProgress, SourceConfig

FORMAT_VERSION = 1
DEFAULTS = 1
"""`defaults` in sources.json: the default sources the file already had. Without it, the file is older than
WEB_DEFAULT, which is added; with it, one removed by hand stays removed."""


class FormatError(ValueError):
    pass


def _root(text: str) -> dict:
    data = json.loads(text)
    if not isinstance(data, dict):
        raise FormatError("le fichier n'est pas un objet JSON")
    version = int(data.get("format_version", 1))
    if version > FORMAT_VERSION:
        raise FormatError(f"format {version} trop récent pour cette version de Grimoire")
    return data


def _dump(data: dict) -> str:
    return json.dumps({"format_version": FORMAT_VERSION, **data}, ensure_ascii=False, indent=2)


def encode_sources(sources: tuple[SourceConfig, ...]) -> str:
    """Web searches included, as sources of type "web"."""
    return _dump({
        "defaults": DEFAULTS,
        "sources": [{"id": s.id, "type": s.type, "name": s.name, "baseUrl": s.base_url, "enabled": s.enabled,
                     "options": dict(s.options)} for s in sources],
    })


def new_id(type_id: str, taken: set[str]) -> str:
    """"type", then "type-2", "type-3"…: the first id not taken."""
    n = 1
    while (type_id if n == 1 else f"{type_id}-{n}") in taken:
        n += 1
    return type_id if n == 1 else f"{type_id}-{n}"


def decode_sources(text: str) -> tuple[SourceConfig, ...]:
    """Older versions kept the web searches apart (`web_searches`: name and url): they come back as
    enabled sources of type "web", and are written with the others from then on."""
    root = _root(text)
    sources = [
        SourceConfig(o["id"], o["type"], o.get("name", ""), o["baseUrl"], bool(o.get("enabled", True)),
                     tuple((k, str(v)) for k, v in (o.get("options") or {}).items()))
        for o in root.get("sources") or []
    ]
    taken = {s.id for s in sources}
    for o in root.get("web_searches") or []:
        if any(s.is_web and s.base_url == o["url"] for s in sources):
            continue
        sid = new_id(WEB_TYPE, taken)
        taken.add(sid)
        sources.append(SourceConfig(sid, WEB_TYPE, o.get("name") or "Recherche web", o["url"]))
    return with_default(tuple(sources)) if int(root.get("defaults") or 0) < DEFAULTS else tuple(sources)


def with_default(sources: tuple[SourceConfig, ...]) -> tuple[SourceConfig, ...]:
    """WEB_DEFAULT added to sources saved before it existed. The same site added by hand becomes the default
    one, in its place and still off if it was off; its duplicates go."""
    def address(url: str) -> str:
        return url.strip().lower().split("://", 1)[-1].rstrip("/")
    same = [s for s in sources
            if s.id == WEB_DEFAULT.id or (s.is_web and address(s.base_url) == address(WEB_DEFAULT.base_url))]
    if not same:
        return (*sources, WEB_DEFAULT)
    kept = replace(same[0], id=WEB_DEFAULT.id, enabled=any(s.enabled for s in same))
    return tuple(kept if s is same[0] else s for s in sources if s is same[0] or s not in same)


def encode_library(items: tuple[LibraryItem, ...]) -> str:
    out = []
    for i in items:
        o = {"source": i.source, "slug": i.slug, "title": i.title}
        if i.cover:
            o["cover"] = i.cover
        o["kind"] = i.kind.value
        o["added"] = i.added
        if i.isbns:
            o["isbns"] = list(i.isbns)
        if i.link:
            o["link"] = i.link
        if i.page:
            o["page"] = i.page
        if i.file:
            o["file"] = i.file
        if i.isbn:
            o["isbn"] = i.isbn
        if i.audio:
            o["audio"] = _encode_audio(i.audio)
        out.append(o)
    return _dump({"items": out})


def _encode_audio(a: AudioInfo) -> dict:
    o = {}
    if a.asin:
        o["asin"] = a.asin
    o.update({"authors": list(a.authors), "narrators": list(a.narrators), "duration": a.duration,
              "chapters": [{"title": c.title, "start": c.start} for c in a.chapters]})
    if a.description:
        o["description"] = a.description
    if a.series:
        o["series"] = a.series
    return o


def _decode_audio(o: dict | None) -> AudioInfo | None:
    if not isinstance(o, dict):
        return None
    return AudioInfo(
        asin=o.get("asin") or None, authors=tuple(o.get("authors") or ()), narrators=tuple(o.get("narrators") or ()),
        duration=int(o.get("duration") or 0),
        chapters=tuple(AudioChapter(c.get("title", ""), int(c.get("start") or 0)) for c in o.get("chapters") or ()),
        description=_text(o.get("description")), series=_text(o.get("series")),
    )


def decode_library(text: str) -> tuple[LibraryItem, ...]:
    return tuple(
        LibraryItem(o["source"], o["slug"], o.get("title", ""), o.get("cover") or None, Kind.of(o.get("kind")),
                    int(o.get("added") or 0), tuple(o.get("isbns") or ()), o.get("link") or None, o.get("page") or None,
                    o.get("file") or None, o.get("isbn") or None, _decode_audio(o.get("audio")))
        for o in _root(text).get("items") or []
    )


def encode_progress(progress: tuple[tuple[str, SeriesProgress], ...]) -> str:
    series = {}
    for key, p in progress:
        o = {"read": dict(p.read), "pages": dict(p.pages)}
        if p.mode:
            o["mode"] = p.mode
        if p.last:
            o["last"] = {"chapter": p.last.chapter, "name": p.last.chapter_name, "page": p.last.page,
                         "pages": p.last.pages, "at": p.last.at}
            if p.last.overall is not None:
                o["last"]["overall"] = p.last.overall
        series[key] = o
    return _dump({"series": series})


def decode_progress(text: str) -> tuple[tuple[str, SeriesProgress], ...]:
    out = []
    for key, o in (_root(text).get("series") or {}).items():
        last = o.get("last")
        out.append((key, SeriesProgress(
            read=tuple((k, int(v)) for k, v in (o.get("read") or {}).items()),
            last=LastRead(str(last["chapter"]), last.get("name", ""), int(last.get("page") or 0), int(last.get("pages") or 0),
                          int(last.get("at") or 0), int(last["overall"]) if last.get("overall") is not None else None)
            if last else None,
            mode=o.get("mode") or None,
            pages=tuple((k, int(v)) for k, v in (o.get("pages") or {}).items()),
        )))
    return tuple(out)




def _text(v) -> str | None:
    """No text for a JSON null, or the "null" an older Android version could save."""
    return v.strip() if isinstance(v, str) and v.strip() and v.strip() != "null" else None
