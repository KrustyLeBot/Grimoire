"""The MP4 container of .m4b / .m4a / .aaxc files (as audio/Mp4.kt on Android): boxes, iTunes tags, chapters
(Nero `chpl` or a QuickTime chapter track), and Audible's AAXC decryption in place (each audio sample
AES-128-CBC with the book's key and iv, its last incomplete block left clear)."""
from __future__ import annotations

import re
import struct
from dataclasses import dataclass, field
from typing import BinaryIO, Callable

from ..core.model import AudioChapter

ASIN = re.compile(r"^[A-Z0-9]{10}$")


@dataclass(frozen=True)
class AudioTags:
    """What a file says of itself."""
    title: str | None = None
    authors: tuple[str, ...] = ()
    narrators: tuple[str, ...] = ()
    album: str | None = None
    description: str | None = None
    year: str | None = None
    asin: str | None = None
    duration: int = 0  # ms
    chapters: tuple[AudioChapter, ...] = ()
    cover: bytes | None = field(default=None, repr=False)


def people(raw: str) -> tuple[str, ...]:
    """"A, B & C" or "A; B" → the names."""
    return tuple(dict.fromkeys(x.strip() for x in re.split(r"\s*[,;/&]\s*", raw) if x.strip()))


@dataclass(frozen=True)
class Box:
    type: str
    start: int
    size: int
    header: int

    @property
    def body(self) -> int:
        return self.start + self.header

    @property
    def end(self) -> int:
        return self.start + self.size


@dataclass
class Track:
    id: int
    handler: str
    format: str
    format_at: int
    timescale: int
    duration: int
    chapter_refs: list[int]
    sizes: list[int]
    offsets: list[int]
    deltas: list[int]


def _u32(b: bytes, at: int) -> int:
    return struct.unpack_from(">I", b, at)[0]


def _u64(b: bytes, at: int) -> int:
    return struct.unpack_from(">Q", b, at)[0]


class Mp4:
    def __init__(self, f: BinaryIO):
        self.f = f
        f.seek(0, 2)
        self.size = f.tell()

    def read(self, pos: int, n: int) -> bytes:
        self.f.seek(pos)
        data = self.f.read(n)
        if len(data) < n:
            raise EOFError("fichier tronqué")
        return data

    def boxes(self, start: int = 0, end: int | None = None) -> list[Box]:
        end = self.size if end is None else end
        out, pos = [], start
        while pos + 8 <= end:
            h = self.read(pos, 8)
            size, kind, header = _u32(h, 0), h[4:8].decode("latin-1"), 8
            if size == 1:
                size, header = _u64(self.read(pos + 8, 8), 0), 16
            elif size == 0:
                size = end - pos
            if size < header or pos + size > end:
                break
            out.append(Box(kind, pos, size, header))
            pos += size
        return out

    def children(self, box: Box) -> list[Box]:
        start = box.body
        if box.type == "meta":
            # ISO `meta` is a full box (4 bytes of version and flags); QuickTime's is not.
            if self.read(box.body, 8)[4:8] != b"hdlr":
                start += 4
        if box.type == "stsd":
            start += 8
        return self.boxes(start, box.end)

    def find(self, path: str, within: list[Box] | None = None) -> Box | None:
        boxes = self.boxes() if within is None else within
        found = None
        for name in path.split("/"):
            found = next((b for b in boxes if b.type == name), None)
            if found is None:
                return None
            boxes = self.children(found)
        return found

    def body(self, box: Box) -> bytes:
        return self.read(box.body, box.size - box.header)

    # ---- tracks ----

    def tracks(self) -> list[Track]:
        moov = self.find("moov")
        if moov is None:
            return []
        out = []
        for trak in (b for b in self.children(moov) if b.type == "trak"):
            try:
                out.append(self._track(trak))
            except (StopIteration, EOFError, struct.error, AttributeError):
                pass
        return out

    def _track(self, trak: Box) -> Track:
        kids = self.children(trak)
        tkhd = self.body(next(b for b in kids if b.type == "tkhd"))
        track_id = _u32(tkhd, 20) if tkhd[0] == 1 else _u32(tkhd, 12)
        refs = []
        for tref in (b for b in kids if b.type == "tref"):
            for chap in (b for b in self.children(tref) if b.type == "chap"):
                d = self.body(chap)
                refs += [_u32(d, i * 4) for i in range(len(d) // 4)]
        mkids = self.children(next(b for b in kids if b.type == "mdia"))
        mdhd = self.body(next(b for b in mkids if b.type == "mdhd"))
        timescale, duration = (_u32(mdhd, 20), _u64(mdhd, 24)) if mdhd[0] == 1 else (_u32(mdhd, 12), _u32(mdhd, 16))
        handler = self.body(next(b for b in mkids if b.type == "hdlr"))[8:12].decode("latin-1")
        stbl = self.find("minf/stbl", mkids)
        st = self.children(stbl)
        stsd = next(b for b in st if b.type == "stsd")
        entry = next(iter(self.children(stsd)), None)
        stsz = self.body(next(b for b in st if b.type == "stsz"))
        fixed, count = _u32(stsz, 4), _u32(stsz, 8)
        sizes = [fixed] * count if fixed else list(struct.unpack_from(f">{count}I", stsz, 12))
        stco = next((b for b in st if b.type == "stco"), None)
        if stco is not None:
            d = self.body(stco)
            chunks = list(struct.unpack_from(f">{_u32(d, 4)}I", d, 8))
        else:
            d = self.body(next(b for b in st if b.type == "co64"))
            chunks = list(struct.unpack_from(f">{_u32(d, 4)}Q", d, 8))
        stsc = self.body(next(b for b in st if b.type == "stsc"))
        runs = [(_u32(stsc, 8 + i * 12), _u32(stsc, 12 + i * 12)) for i in range(_u32(stsc, 4))]
        offsets = [0] * count
        sample = 0
        run = 0
        for chunk, at in enumerate(chunks):
            while run + 1 < len(runs) and runs[run + 1][0] <= chunk + 1:
                run += 1
            per = runs[run][1] if runs and runs[run][0] <= chunk + 1 else 0
            for _ in range(per):
                if sample >= count:
                    break
                offsets[sample] = at
                at += sizes[sample]
                sample += 1
        stts = self.body(next(b for b in st if b.type == "stts"))
        deltas = []
        for i in range(_u32(stts, 4)):
            deltas += [_u32(stts, 12 + i * 8)] * _u32(stts, 8 + i * 8)
        deltas = (deltas + [0] * count)[:count]
        return Track(track_id, handler, entry.type if entry else "", entry.start + 4 if entry else -1, timescale, duration,
                     refs, sizes, offsets, deltas)

    # ---- tags ----

    def tags(self) -> AudioTags:
        moov = self.find("moov")
        if moov is None:
            return AudioTags()
        kids = self.children(moov)
        duration = 0
        mvhd = self.find("mvhd", kids)
        if mvhd is not None:
            d = self.body(mvhd)
            scale, length = (_u32(d, 20), _u64(d, 24)) if d[0] == 1 else (_u32(d, 12), _u32(d, 16))
            duration = length * 1000 // scale if scale else 0
        items: dict[str, str] = {}
        cover = None
        ilst = self.find("udta/meta/ilst", kids) or self.find("meta/ilst", kids)
        if ilst is not None:
            for item in self.children(ilst):
                sub = self.children(item)
                data = next((b for b in sub if b.type == "data"), None)
                if data is None:
                    continue
                raw = self.body(data)
                if len(raw) < 8:
                    continue
                kind, value = _u32(raw, 0) & 0xFFFFFF, raw[8:]
                name = item.type
                if name == "----":
                    n = next((b for b in sub if b.type == "name"), None)
                    if n is None:
                        continue
                    name = self.body(n)[4:].decode("utf-8", "replace")
                if name == "covr":
                    cover = cover or value
                elif kind in (0, 1):
                    items[name] = value.decode("utf-8", "replace").strip("\x00 ")

        def tag(*names):
            return next((items[n] for n in names if items.get(n)), None)

        authors, narrators = tag("©ART", "aART", "©aut"), tag("©nrt", "©wrt", "©com", "NARRATOR", "narrator")
        asin = tag("CDEK", "ASIN", "asin", "AUDIBLE_ASIN")
        return AudioTags(
            title=tag("©nam", "©alb"), authors=people(authors) if authors else (), narrators=people(narrators) if narrators else (),
            album=tag("©alb"), description=tag("ldes", "desc", "©des", "©cmt"), year=(tag("©day") or "")[:4] or None,
            asin=asin if asin and ASIN.match(asin) else None, duration=duration,
            chapters=self._nero(kids) or self._track_chapters(self.tracks()), cover=cover,
        )

    def _nero(self, moov_kids: list[Box]) -> tuple[AudioChapter, ...]:
        chpl = self.find("udta/chpl", moov_kids)
        if chpl is None:
            return ()
        d = self.body(chpl)
        count_at = 8 if d[0] == 1 else 4
        if len(d) <= count_at:
            return ()
        p, out = count_at + 1, []
        for _ in range(d[count_at]):
            if p + 9 > len(d):
                break
            n = d[p + 8]
            out.append(AudioChapter(d[p + 9:p + 9 + n].decode("utf-8", "replace"), _u64(d, p) // 10_000))
            p += 9 + n
        return tuple(out)

    def _track_chapters(self, tracks: list[Track]) -> tuple[AudioChapter, ...]:
        audio = next((t for t in tracks if t.handler == "soun"), None)
        ref = audio.chapter_refs[0] if audio and audio.chapter_refs else None
        text = next((t for t in tracks if t.id == ref), None) or next((t for t in tracks if t.handler == "text"), None)
        if text is None or text.timescale <= 0:
            return ()
        out, t = [], 0
        for i, size in enumerate(text.sizes):
            raw = self.read(text.offsets[i], size)
            n = int.from_bytes(raw[:2], "big") if len(raw) >= 2 else 0
            b = raw[2:2 + n]
            title = b.decode("utf-16") if b[:2] == b"\xfe\xff" else b.decode("utf-8", "replace")
            out.append(AudioChapter(title.strip(), t * 1000 // text.timescale))
            t += text.deltas[i]
        return tuple(out)

    # ---- Audible ----

    def decrypt_aaxc(self, key: bytes, iv: bytes, progress: Callable[[float], None] = lambda _p: None) -> None:
        """Decrypts in place (the file opened "r+b"): the audio samples, then the sample entry `aavd` becomes `mp4a`
        and the file type an ordinary M4A, which players accept."""
        from Cryptodome.Cipher import AES

        tracks = self.tracks()
        audio = next((t for t in tracks if t.format == "aavd"), None) or next((t for t in tracks if t.handler == "soun"), None)
        if audio is None:
            raise ValueError("Pas de piste audio")
        n, i, reported = len(audio.sizes), 0, 0
        while i < n:
            j, end = i + 1, audio.offsets[i] + audio.sizes[i]
            while j < n and audio.offsets[j] == end and end - audio.offsets[i] < (1 << 20):
                end += audio.sizes[j]
                j += 1
            start = audio.offsets[i]
            buf = bytearray(self.read(start, end - start))
            at = 0
            for s in range(i, j):
                blocks = audio.sizes[s] // 16 * 16
                if blocks:
                    buf[at:at + blocks] = AES.new(key, AES.MODE_CBC, iv).decrypt(bytes(buf[at:at + blocks]))
                at += audio.sizes[s]
            self.f.seek(start)
            self.f.write(buf)
            i = j
            if i - reported >= 2000 or i == n:
                reported = i
                progress(i / n)
        if audio.format == "aavd":
            self.f.seek(audio.format_at)
            self.f.write(b"mp4a")
        self.ordinary_brand()

    def ordinary_brand(self) -> None:
        """`ftyp` says M4A (then M4B, isom): players that check the brand do not know Audible's "aax "."""
        ftyp = next((b for b in self.boxes() if b.type == "ftyp"), None)
        if ftyp is None:
            return
        d = bytearray(self.body(ftyp))
        d[0:4] = b"M4A "
        first = True
        for p in range(8, len(d) - 3, 4):
            d[p:p + 4] = b"M4B " if first else b"isom"
            first = False
        self.f.seek(ftyp.body)
        self.f.write(d)
