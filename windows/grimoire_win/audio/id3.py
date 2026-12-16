"""ID3v2.3 / 2.4 tags of an MP3 (as audio/Id3.kt on Android): title, people, comment, cover, length, chapters."""
from __future__ import annotations

from typing import BinaryIO

from ..core.model import AudioChapter
from .mp4 import AudioTags, people


def _syncsafe(b: bytes, at: int) -> int:
    return ((b[at] & 0x7F) << 21) | ((b[at + 1] & 0x7F) << 14) | ((b[at + 2] & 0x7F) << 7) | (b[at + 3] & 0x7F)


def _u32(b: bytes, at: int) -> int:
    return int.from_bytes(b[at:at + 4], "big")


def _decode(enc: int, b: bytes) -> str:
    codec = {1: "utf-16", 2: "utf-16-be", 3: "utf-8"}.get(enc, "latin-1")
    return b.decode(codec, "replace")


def _end(enc: int, b: bytes, start: int) -> int:
    if enc in (1, 2):
        i = start
        while i + 1 < len(b) and not (b[i] == 0 and b[i + 1] == 0):
            i += 2
        return i
    i = b.find(b"\x00", start)
    return len(b) if i < 0 else i


def _term(enc: int) -> int:
    return 2 if enc in (1, 2) else 1


def read(f: BinaryIO) -> AudioTags:
    f.seek(0)
    h = f.read(10)
    if len(h) < 10 or h[:3] != b"ID3" or h[3] < 3:
        return AudioTags()
    major = h[3]
    d = f.read(_syncsafe(h, 6))
    size = (lambda b, at: _syncsafe(b, at)) if major == 4 else _u32
    p = 0
    if h[5] & 0x40:
        p = 4 + (_syncsafe(d, 0) - 4 if major == 4 else _u32(d, 0))
    text: dict[str, str] = {}
    cover = None
    chapters = []
    while p + 10 <= len(d):
        fid = d[p:p + 4].decode("latin-1")
        if not fid.isalnum():
            break
        n = size(d, p + 4)
        start = p + 10
        if n <= 0 or start + n > len(d):
            break
        fr = d[start:start + n]
        if fid == "APIC" and cover is None:
            enc = fr[0]
            mime_end = _end(0, fr, 1)
            desc_end = _end(enc, fr, mime_end + 2)
            cover = fr[desc_end + _term(enc):] or None
        elif fid == "CHAP":
            id_end = _end(0, fr, 0)
            q = id_end + 1
            if q + 16 <= len(fr):
                begin, title = _u32(fr, q), ""
                q += 16
                while q + 10 <= len(fr):
                    sid, sn = fr[q:q + 4], size(fr, q + 4)
                    if sn <= 0 or q + 10 + sn > len(fr):
                        break
                    if sid == b"TIT2":
                        title = _decode(fr[q + 10], fr[q + 11:q + 10 + sn]).strip("\x00 ")
                    q += 10 + sn
                chapters.append(AudioChapter(title, begin))
        elif fid == "COMM" and len(fr) > 4:
            enc = fr[0]
            desc_end = _end(enc, fr, 4)
            text.setdefault("COMM", _decode(enc, fr[desc_end + _term(enc):]).strip("\x00 "))
        elif fid.startswith("T") and fid != "TXXX" and fr:
            text[fid] = _decode(fr[0], fr[1:]).strip("\x00 ")
        p = start + n
    authors = text.get("TPE1") or text.get("TPE2")
    narrators = text.get("TCOM") or text.get("TPE3")
    length = text.get("TLEN", "")
    return AudioTags(
        title=text.get("TIT2") or text.get("TALB"), authors=people(authors) if authors else (),
        narrators=people(narrators) if narrators else (), album=text.get("TALB"), description=text.get("COMM"),
        year=(text.get("TDRC") or text.get("TYER") or "")[:4] or None, duration=int(length) if length.isdigit() else 0,
        chapters=tuple(sorted(chapters, key=lambda c: c.start)), cover=cover,
    )
