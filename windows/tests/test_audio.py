import base64
import hashlib
import shutil
from dataclasses import replace

from Cryptodome.Cipher import AES
from Cryptodome.PublicKey import RSA

from conftest import FIXTURES
from grimoire_win.audio import audible, id3
from grimoire_win.audio import store as audio
from grimoire_win.audio.mp4 import Mp4
from grimoire_win.core import codec, ops
from grimoire_win.core.model import AppData, AudioChapter, AudioInfo, Kind, LibraryItem

M4B = FIXTURES / "audio" / "test.m4b"
MP3 = FIXTURES / "audio" / "test.mp3"


def test_m4b_tags_and_chapters():
    with open(M4B, "rb") as f:
        tags = Mp4(f).tags()
    assert tags.title == "Le Livre Test"
    assert tags.authors == ("Jeanne Auteur", "Paul Second")
    assert [c.title for c in tags.chapters] == ["Prologue", "Chapitre 1"]
    assert tags.chapters[1].start == 1500
    assert 2900 <= tags.duration <= 3200


def test_quicktime_chapter_track(tmp_path):
    data = bytearray(M4B.read_bytes())
    at = data.find(b"chpl")
    data[at:at + 4] = b"xxxx"  # without the Nero chapters, the chapter track is read
    f = tmp_path / "x.m4b"
    f.write_bytes(data)
    with open(f, "rb") as fh:
        tags = Mp4(fh).tags()
    assert [c.title for c in tags.chapters] == ["Prologue", "Chapitre 1"]
    assert 1400 <= tags.chapters[1].start <= 1600


def test_mp3_tags():
    with open(MP3, "rb") as f:
        tags = id3.read(f)
    assert tags.title == "Le Livre Test"
    assert tags.authors[0] == "Jeanne Auteur"
    assert [c.title for c in tags.chapters] == ["Prologue", "Chapitre 1"]


def test_aaxc_decryption(tmp_path):
    """An AAXC made from the fixture (samples encrypted, `aavd` entry) is decrypted back."""
    original = M4B.read_bytes()
    key, iv = bytes(range(16)), bytes(i * 7 % 256 for i in range(16))
    with open(M4B, "rb") as f:
        track = next(t for t in Mp4(f).tracks() if t.handler == "soun")
    enc = bytearray(original)
    for off, size in zip(track.offsets, track.sizes):
        n = size // 16 * 16
        if n:
            enc[off:off + n] = AES.new(key, AES.MODE_CBC, iv).encrypt(bytes(enc[off:off + n]))
    enc[track.format_at:track.format_at + 4] = b"aavd"
    f = tmp_path / "book.aaxc"
    f.write_bytes(enc)
    with open(f, "r+b") as fh:
        Mp4(fh).decrypt_aaxc(key, iv)
    out = f.read_bytes()
    ftyp_end = int.from_bytes(original[:4], "big")
    assert out[ftyp_end:] == original[ftyp_end:]
    assert out[8:12] == b"M4A "


def test_same_as_android_on_the_fixture():
    """Kotlin and Python read the same chapters (the fixture is shared with the Android tests)."""
    with open(M4B, "rb") as f:
        assert Mp4(f).tags().chapters == (AudioChapter("Prologue", 0), AudioChapter("Chapitre 1", 1500))


def test_voucher():
    plain = b'{"key":"000102030405060708090a0b0c0d0e0f","iv":"f0f1f2f3f4f5f6f7f8f9fafbfcfdfeff","refreshDate":"x"}'
    digest = hashlib.sha256(b"A2CZJZGLK2JJVMserialcustomerB000000001").digest()
    padded = plain + b"\x00" * (-len(plain) % 16)
    voucher = base64.b64encode(AES.new(digest[:16], AES.MODE_CBC, digest[16:]).encrypt(padded)).decode()
    key, iv = audible.voucher("A2CZJZGLK2JJVM", "serial", "customer", "B000000001", voucher)
    assert key == bytes(range(16)) and iv[0] == 0xF0


def test_signature_with_a_pkcs1_key():
    from Cryptodome.Hash import SHA256
    from Cryptodome.Signature import pkcs1_15
    key = RSA.generate(1024)
    account = audible.Account("fr", "adp", key.export_key(format="PEM", pkcs=1).decode(), "a", "r", "s", "t", "c")
    headers = audible.sign(account, "GET", "/1.0/library?x=1", "", date="2026-01-01T00:00:00+00:00Z")
    sig, date = headers["x-adp-signature"].split(":", 1)
    assert date == "2026-01-01T00:00:00+00:00Z"
    data = b"GET\n/1.0/library?x=1\n2026-01-01T00:00:00+00:00Z\n\nadp"
    pkcs1_15.new(key.publickey()).verify(SHA256.new(data), base64.b64decode(sig))


def test_login_url_and_code():
    login = audible.start_login(audible.locale("fr"))
    assert login.url.startswith("https://www.amazon.fr/ap/signin?") and "marketPlaceId=A2728XDNODOQ8T" in login.url
    assert audible.code_in("https://www.amazon.fr/ap/maplanding?openid.oa2.authorization_code=ABC%2B%2F&x=1") == "ABC+/"


def test_catalogue_product():
    b = audible.book({"asin": "B07SC4FK1Y", "title": "Le Messie de Dune", "authors": [{"name": "Frank Herbert"}],
                      "narrators": [{"name": "Benjamin Jungers"}], "runtime_length_min": 620,
                      "product_images": {"500": "https://x/y.jpg"}, "publisher_summary": "<p>Paul &amp; les Fremen.</p>",
                      "series": [{"title": "Dune", "sequence": "2"}]})
    assert (b.title, b.description, b.series, b.minutes) == ("Le Messie de Dune", "Paul & les Fremen.", "Dune, tome 2", 620)
    assert audible.book(audible.encode(b)).asin == b.asin
    assert not b.temporary and audible.ownership(b) == "Acheté · définitif"


def test_bought_or_borrowed():
    plus = audible.book({"asin": "B1", "title": "Emprunté", "is_ayce": True,
                         "customer_rights": {"is_consumable_indefinitely": False, "is_consumable_until": "2027-03-01T00:00:00Z"},
                         "plans": [{"plan_name": "AyceRomance", "end_date": "2099-12-31T00:00:00Z"}]})
    assert plus.temporary and plus.until == "2027-03-01"
    assert audible.book(audible.encode(plus)) == plus
    assert audible.ownership(plus) == "Audible Plus · temporaire, jusqu'au 01/03/2027"
    rights = audible.book({"asin": "B2", "title": "Sans date", "customer_rights": {"is_consumable_indefinitely": False}})
    assert rights.temporary and rights.until is None
    bought = audible.book({"asin": "B3", "title": "Acheté", "is_ayce": False,
                           "customer_rights": {"is_consumable_indefinitely": True, "is_consumable_until": None}})
    assert not bought.temporary and bought.until is None
    bare = audible.book({"asin": "B4", "title": "Sans résumé", "publisher_summary": None, "subtitle": None})
    assert bare.description is None and bare.subtitle is None
    assert audible.book(audible.encode(replace(bare, description="null"))).description is None
    old = '{"items": [{"source": "audio", "slug": "a-1", "title": "T", "kind": "audiobook", "added": 1, "audio": {"description": "null"}}]}'
    assert codec.decode_library(old)[0].audio.description is None


def test_library_codec_keeps_audio():
    item = LibraryItem("audio", "asin-B07SC4FK1Y", "Le Messie de Dune", "https://c", Kind.AUDIOBOOK, 5, audio=AudioInfo(
        asin="B07SC4FK1Y", authors=("Frank Herbert",), narrators=("Benjamin Jungers",), duration=37_200_000,
        chapters=(AudioChapter("Un", 0), AudioChapter("Deux", 60_000)), description="Résumé", series="Dune, tome 2"))
    assert codec.decode_library(codec.encode_library((item,))) == (item,)


def test_audio_position_and_merge():
    item = LibraryItem("audio", "a-1", "Titre", None, Kind.AUDIOBOOK, 5, audio=AudioInfo(chapters=(AudioChapter("Un", 0),)))
    d = ops.add_audiobook(item)(AppData())
    d = ops.add_audiobook(LibraryItem("audio", "a-1", "Vrai titre", "https://c", Kind.AUDIOBOOK, 9,
                                      audio=AudioInfo(asin="B000000001", duration=1000)))(d)
    merged = d.item("audio:a-1")
    assert merged.title == "Vrai titre" and merged.audio.chapters == (AudioChapter("Un", 0),) and merged.audio.asin == "B000000001"
    d = ops.audio_position("audio:a-1", 0, "Un", 30, 120, now=7)(d)
    last = d.progress_of("audio:a-1").last
    assert (last.page, last.pages, last.overall, last.chapter) == (30, 120, 250, "0")


def test_import_and_find_in_folder(tmp_path):
    from grimoire_win.core.store import Store

    class Config:
        audio_folder = str(tmp_path / "books")
    (tmp_path / "books").mkdir()
    s = Store(tmp_path / "sync", lambda: ())
    (tmp_path / "sync").mkdir()
    s.load()
    books = audio.AudioBooks(s, tmp_path / "private", Config())
    item = books.import_file(M4B)
    assert item.title == "Le Livre Test" and item.slug.startswith("a-") and len(item.audio.chapters) == 2
    s.update(ops.add_audiobook(item))
    # Another computer: nothing known, but the file is in the audiobooks folder under the book's name.
    books.forget(item.slug)
    shutil.copy(M4B, tmp_path / "books" / "Le Livre Test - Jeanne Auteur.m4b")
    assert books.find_in_folder(item).name == "Le Livre Test - Jeanne Auteur.m4b"
    assert books.path_of(item.slug) is not None
    assert audio.chapter_at(item.audio.chapters, 2000) == 1


def test_delete_file(tmp_path):
    from grimoire_win.core.store import Store

    class Config:
        audio_folder = str(tmp_path)
    (tmp_path / "sync").mkdir()
    s = Store(tmp_path / "sync", lambda: ())
    s.load()
    books = audio.AudioBooks(s, tmp_path / "private", Config())
    f = tmp_path / "book.m4b"
    shutil.copy(M4B, f)
    item = books.import_file(f)
    assert books.delete_file(item.slug) and not f.exists() and books.path_of(item.slug) is None
