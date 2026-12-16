"""Audible, as Libation reaches it (see audio/Audible.kt on Android): the public catalogue (to describe a book) and,
signed in, the library and the download of a book (license request, file, voucher for its key). This computer is
registered with the account like the official app; the sign-in itself is Amazon's own page."""
from __future__ import annotations

import base64
import hashlib
import html
import json
import re
import secrets
import string
import uuid
from dataclasses import asdict, dataclass, field
from datetime import datetime, timezone
from pathlib import Path
from typing import Callable
from urllib.parse import parse_qs, urlencode, urlsplit

import requests

from ..core.model import AudioChapter


@dataclass(frozen=True)
class Locale:
    code: str
    label: str
    domain: str
    marketplace: str

    @property
    def api(self) -> str:
        return f"https://api.audible.{self.domain}"


LOCALES = (
    Locale("fr", "France", "fr", "A2728XDNODOQ8T"),
    Locale("us", "États-Unis", "com", "AF2M0KC94RCEA"),
    Locale("uk", "Royaume-Uni", "co.uk", "A2I9A3Q2GNFNGQ"),
    Locale("de", "Allemagne", "de", "AN7V1F1VY261K"),
    Locale("ca", "Canada", "ca", "A2CQZ5RBY40XE"),
    Locale("it", "Italie", "it", "A2N7FU2W2BU2ZC"),
    Locale("es", "Espagne", "es", "ALMIKO4SZCSAR"),
    Locale("au", "Australie", "com.au", "AN7EY7DTAW63G"),
    Locale("jp", "Japon", "co.jp", "A1QAP3MOU4173J"),
    Locale("in", "Inde", "in", "AJO3FBRUE6J4S"),
    Locale("br", "Brésil", "com.br", "A10J1VAYUDTYRN"),
)


def locale(code: str | None) -> Locale:
    return next((x for x in LOCALES if x.code == code), LOCALES[0])


DEVICE_TYPE = "A2CZJZGLK2JJVM"
APP_VERSION = "4.60"
SOFTWARE_VERSION = "46000856"
OS_VERSION = "26.2"
DOWNLOAD_AGENT = "Audible/671 CFNetwork/1240.0.4 Darwin/20.6.0"
GROUPS = "contributors,media,product_attrs,product_desc,series"
# The library also tells what is bought and what is borrowed (Audible Plus), as Libation reads it.
LIBRARY_GROUPS = GROUPS + ",customer_rights,product_plans"


class AudibleError(Exception):
    pass


@dataclass(frozen=True)
class AudibleBook:
    asin: str
    title: str
    subtitle: str | None = None
    authors: tuple[str, ...] = ()
    narrators: tuple[str, ...] = ()
    minutes: int = 0
    cover: str | None = None
    description: str | None = None
    series: str | None = None
    language: str | None = None
    # Borrowed through Audible Plus (or another plan), not bought: it leaves the library when the plan ends.
    temporary: bool = False
    # For a temporary book, the day it stops being available (yyyy-MM-dd), when Audible says.
    until: str | None = None


@dataclass(frozen=True)
class Account:
    locale: str
    adp_token: str
    device_private_key: str
    access_token: str
    refresh_token: str
    device_serial: str
    device_type: str
    customer_id: str
    name: str | None = None

    def save(self, path: Path) -> None:
        tmp = path.with_suffix(".tmp")
        tmp.write_text(json.dumps(asdict(self)), encoding="utf-8")
        tmp.replace(path)

    @staticmethod
    def load(path: Path) -> "Account | None":
        try:
            return Account(**json.loads(path.read_text(encoding="utf-8")))
        except (OSError, ValueError, TypeError):
            return None


@dataclass(frozen=True)
class Login:
    url: str
    locale: Locale
    serial: str
    verifier: str

    @property
    def landing(self) -> str:
        return f"https://www.amazon.{self.locale.domain}/ap/maplanding"


@dataclass(frozen=True)
class License:
    url: str
    key: bytes | None
    iv: bytes | None
    chapters: tuple[AudioChapter, ...] = field(default=())
    duration: int = 0


# ---- catalogue ----

def plain(text: str) -> str:
    """Summaries come in HTML."""
    text = re.sub(r"(?i)<br\s*/?>|</p>", "\n", text or "")
    text = html.unescape(re.sub(r"<[^>]+>", "", text))
    text = "\n".join(line.strip() for line in text.splitlines())
    return re.sub(r"\n{3,}", "\n\n", text).strip()


def book(o: dict) -> AudibleBook:
    def names(key):
        return tuple(x.get("name", "") for x in o.get(key) or () if x.get("name"))
    series = None
    if o.get("series"):
        s = o["series"][0]
        if s.get("title"):
            series = f"{s['title']}, tome {s['sequence']}" if s.get("sequence") else s["title"]
    images = o.get("product_images") or {}
    return AudibleBook(
        asin=o.get("asin", ""), title=o.get("title", ""), subtitle=_text(o.get("subtitle")), authors=names("authors"),
        narrators=names("narrators"), minutes=int(o.get("runtime_length_min") or 0),
        cover=next(iter(images.values()), None), description=_text(plain(_text(o.get("publisher_summary")) or _text(o.get("merchandising_summary")) or "")),
        series=series, language=o.get("language") or None, temporary=_temporary(o), until=_until(o),
    )


def _text(v) -> str | None:
    """No text for a JSON null, or the "null" an older Android version could keep."""
    return v.strip() if isinstance(v, str) and v.strip() and v.strip() != "null" else None


def _temporary(o: dict) -> bool:
    """Libation's rule: is_ayce marks a book borrowed through a plan; a right that is not indefinite says the same."""
    if o.get("is_ayce") is True:
        return True
    return (o.get("customer_rights") or {}).get("is_consumable_indefinitely") is False


def _until(o: dict) -> str | None:
    """The end of a borrowed book's rights, or of its plan; far-off dates (2099…) mean none."""
    if not _temporary(o):
        return None
    dates = [(o.get("customer_rights") or {}).get("is_consumable_until")]
    for p in o.get("plans") or ():
        name = str(p.get("plan_name") or "").lower()
        if "ayce" in name or "minerva" in name or p.get("is_ayce") is True:
            dates.append(p.get("end_date"))
    days = [d[:10] for d in dates if isinstance(d, str) and re.fullmatch(r"\d{4}-\d{2}-\d{2}", d[:10]) and d[:10] < "2090"]
    return min(days) if days else None


def ownership(b: AudibleBook) -> str:
    """"Acheté" or "Audible Plus · temporaire", so a borrowed book is never taken for one that stays."""
    if not b.temporary:
        return "Acheté · définitif"
    if b.until:
        return "Audible Plus · temporaire, jusqu'au " + "/".join(reversed(b.until.split("-")))
    return "Audible Plus · temporaire"


def encode(b: AudibleBook) -> dict:
    """In the shape of the catalogue's answers, so book() reads it back."""
    o = {"asin": b.asin, "title": b.title, "subtitle": b.subtitle, "authors": [{"name": x} for x in b.authors],
         "narrators": [{"name": x} for x in b.narrators], "runtime_length_min": b.minutes,
         "product_images": {"500": b.cover} if b.cover else {}, "publisher_summary": b.description or "", "language": b.language}
    if b.series:
        o["series"] = [{"title": b.series}]
    o["is_ayce"] = b.temporary
    if b.until:
        o["customer_rights"] = {"is_consumable_until": b.until}
    return o


def products(items) -> list[AudibleBook]:
    return [b for b in (book(o) for o in items or ()) if b.title]


def _check(r: requests.Response) -> dict:
    if r.status_code in (401, 403):
        raise AudibleError(f"Audible refuse l'accès ({r.status_code}) : reconnecte ton compte")
    if not r.ok:
        try:
            msg = r.json().get("message")
        except ValueError:
            msg = None
        raise AudibleError(f"Audible a répondu {r.status_code}" + (f" : {msg}" if msg else ""))
    return r.json()


def search(query: str, loc: Locale = LOCALES[0]) -> list[AudibleBook]:
    r = requests.get(f"{loc.api}/1.0/catalog/products", params={
        "keywords": query.strip(), "num_results": 20, "products_sort_by": "Relevance", "response_groups": GROUPS,
        "image_sizes": 500}, timeout=30)
    return products(_check(r).get("products"))


def product(asin: str, loc: Locale = LOCALES[0]) -> AudibleBook | None:
    try:
        r = requests.get(f"{loc.api}/1.0/catalog/products/{asin}", params={"response_groups": GROUPS, "image_sizes": 500}, timeout=30)
        b = book(_check(r).get("product") or {})
    except (AudibleError, requests.RequestException, ValueError):
        return None
    return b if b.title else None


# ---- sign-in ----

def _client_id(serial: str) -> str:
    return (serial + "#" + DEVICE_TYPE).encode().hex()


def start_login(loc: Locale) -> Login:
    """The Amazon sign-in page for this computer; two-step verification and captchas happen there."""
    serial = "".join(secrets.choice(string.ascii_letters + string.digits) for _ in range(40))
    verifier = base64.urlsafe_b64encode(secrets.token_bytes(32)).rstrip(b"=").decode()
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
    params = {
        "openid.oa2.response_type": "code",
        "openid.oa2.code_challenge_method": "S256",
        "openid.oa2.code_challenge": challenge,
        "openid.return_to": f"https://www.amazon.{loc.domain}/ap/maplanding",
        "openid.assoc_handle": f"amzn_audible_ios_{loc.code}",
        "openid.identity": "http://specs.openid.net/auth/2.0/identifier_select",
        "pageId": "amzn_audible_ios",
        "accountStatusPolicy": "P1",
        "openid.claimed_id": "http://specs.openid.net/auth/2.0/identifier_select",
        "openid.mode": "checkid_setup",
        "openid.ns.oa2": "http://www.amazon.com/ap/ext/oauth/2",
        "openid.oa2.client_id": f"device:{_client_id(serial)}",
        "openid.ns.pape": "http://specs.openid.net/extensions/pape/1.0",
        "marketPlaceId": loc.marketplace,
        "openid.oa2.scope": "device_auth_access",
        "forceMobileLayout": "true",
        "openid.ns": "http://specs.openid.net/auth/2.0",
        "openid.pape.max_auth_age": "0",
    }
    return Login(f"https://www.amazon.{loc.domain}/ap/signin?{urlencode(params)}", loc, serial, verifier)


def init_cookies() -> dict[str, str]:
    """Cookies that spare most captchas, as the official app sends them."""
    map_md = {"device_user_dictionary": [], "device_registration_data": {"software_version": SOFTWARE_VERSION},
              "app_identifier": {"app_version": APP_VERSION, "bundle_id": "com.audible.iphone"}}
    return {
        "frc": base64.b64encode(secrets.token_bytes(313)).decode().rstrip("="),
        "map-md": base64.b64encode(json.dumps(map_md).encode()).decode().rstrip("="),
        "amzn-app-id": "MAPiOSLib/6.0/ToHideRetailLink",
    }


def code_in(url: str) -> str | None:
    """The authorization code in the address Amazon sends back to, once signed in."""
    values = parse_qs(urlsplit(url).query).get("openid.oa2.authorization_code")
    return values[0] if values else None


def register(login: Login, code: str) -> Account:
    body = {
        "requested_token_type": ["bearer", "mac_dms", "website_cookies", "store_authentication_cookie"],
        "cookies": {"website_cookies": [], "domain": f".amazon.{login.locale.domain}"},
        "registration_data": {
            "domain": "Device", "app_version": APP_VERSION, "device_serial": login.serial, "device_type": DEVICE_TYPE,
            "device_name": "%FIRST_NAME%%FIRST_NAME_POSSESSIVE_STRING%%DUPE_STRATEGY_1ST%Audible for iPhone",
            "os_version": OS_VERSION, "software_version": SOFTWARE_VERSION, "device_model": "iPhone", "app_name": "Audible",
        },
        "auth_data": {"client_id": _client_id(login.serial), "authorization_code": code, "code_verifier": login.verifier,
                      "code_algorithm": "SHA-256", "client_domain": "DeviceLegacy"},
        "requested_extensions": ["device_info", "customer_info"],
    }
    r = requests.post(f"https://api.amazon.{login.locale.domain}/auth/register", json=body, timeout=30)
    if not r.ok:
        raise AudibleError(f"Enregistrement refusé par Amazon ({r.status_code})")
    success = r.json()["response"]["success"]
    tokens, ext = success["tokens"], success["extensions"]
    customer = ext["customer_info"]
    return Account(
        locale=login.locale.code, adp_token=tokens["mac_dms"]["adp_token"], device_private_key=tokens["mac_dms"]["device_private_key"],
        access_token=tokens["bearer"]["access_token"], refresh_token=tokens["bearer"]["refresh_token"],
        device_serial=ext["device_info"].get("device_serial_number", login.serial),
        device_type=ext["device_info"].get("device_type", DEVICE_TYPE), customer_id=customer["user_id"],
        name=customer.get("given_name") or customer.get("name") or None,
    )


# ---- signed API ----

def sign(account: Account, method: str, path: str, body: str = "", date: str | None = None) -> dict[str, str]:
    from Cryptodome.Hash import SHA256
    from Cryptodome.PublicKey import RSA
    from Cryptodome.Signature import pkcs1_15

    date = date or datetime.now(timezone.utc).isoformat("T") + "Z"
    data = f"{method}\n{path}\n{date}\n{body}\n{account.adp_token}".encode()
    signature = pkcs1_15.new(RSA.import_key(account.device_private_key)).sign(SHA256.new(data))
    return {"x-adp-token": account.adp_token, "x-adp-alg": "SHA256withRSA:1.0",
            "x-adp-signature": f"{base64.b64encode(signature).decode()}:{date}"}


def _signed(account: Account, method: str, url: str, body: dict | None = None, headers: dict | None = None) -> dict:
    text = json.dumps(body) if body is not None else ""
    req = requests.Request(method, url, data=text.encode() if body is not None else None,
                           headers={"Accept": "application/json", **({"Content-Type": "application/json"} if body is not None else {}),
                                    **(headers or {})}).prepare()
    parts = urlsplit(req.url)
    req.headers.update(sign(account, method, parts.path + (f"?{parts.query}" if parts.query else ""), text))
    with requests.Session() as s:
        return _check(s.send(req, timeout=60))


def deregister(account: Account) -> None:
    """Removes this computer from the Amazon account (best effort)."""
    try:
        _signed(account, "POST", f"https://api.amazon.{locale(account.locale).domain}/auth/deregister",
                {"deregister_all_existing_accounts": False})
    except Exception:  # noqa: BLE001 - signing out works without it
        pass


def library(account: Account) -> list[AudibleBook]:
    """The books of the account, most recently bought first."""
    api, out, page = locale(account.locale).api, [], 1
    while True:
        query = urlencode({"num_results": 200, "page": page, "response_groups": LIBRARY_GROUPS, "image_sizes": 500, "sort_by": "-PurchaseDate"})
        items = products(_signed(account, "GET", f"{api}/1.0/library?{query}").get("items"))
        out += items
        if len(items) < 200 or page >= 50:
            break
        page += 1
    return list({b.asin: b for b in out}.values())


def _flatten(chapters) -> list[AudioChapter]:
    out = []
    for c in chapters or ():
        out.append(AudioChapter(c.get("title", ""), int(c.get("start_offset_ms") or 0)))
        out += _flatten(c.get("chapters"))
    return sorted(out, key=lambda c: c.start)


def voucher(device_type: str, serial: str, customer_id: str, asin: str, encrypted: str) -> tuple[bytes, bytes]:
    """The book's key and iv, in the license's voucher (AES-CBC under a key derived from the device and the book)."""
    from Cryptodome.Cipher import AES

    digest = hashlib.sha256((device_type + serial + customer_id + asin).encode("ascii")).digest()
    raw = base64.b64decode(encrypted)
    plain_text = AES.new(digest[:16], AES.MODE_CBC, digest[16:]).decrypt(raw[:len(raw) // 16 * 16]).decode("utf-8", "replace").rstrip("\x00")
    key = re.search(r'"key"\s*:\s*"([0-9a-fA-F]+)"', plain_text)
    iv = re.search(r'"iv"\s*:\s*"([0-9a-fA-F]+)"', plain_text)
    if not key or not iv:
        raise AudibleError("Clé du livre illisible")
    return bytes.fromhex(key.group(1)), bytes.fromhex(iv.group(1))


def license(account: Account, asin: str) -> License:
    """Asks for a book's file: its address, and the key to decrypt it with."""
    body = {"supported_drm_types": ["Mpeg", "Adrm"], "quality": "High", "consumption_type": "Download",
            "response_groups": "last_position_heard,pdf_url,content_reference,chapter_info"}
    headers = {"X-Amzn-RequestId": uuid.uuid4().hex.upper(), "X-ADP-SW": "37801821", "X-ADP-Transport": "WIFI",
               "X-ADP-LTO": "120", "X-Device-Type-Id": DEVICE_TYPE, "device_idiom": "phone"}
    lr = _signed(account, "POST", f"{locale(account.locale).api}/1.0/content/{asin}/licenserequest", body, headers)["content_license"]
    if lr.get("status_code") == "Denied":
        raise AudibleError(f"Audible refuse ce livre : {lr.get('message', '')}")
    meta = lr.get("content_metadata") or {}
    url = (meta.get("content_url") or {}).get("offline_url")
    if not url:
        raise AudibleError("Pas de fichier à télécharger pour ce livre")
    info = meta.get("chapter_info") or {}
    chapters, duration = tuple(_flatten(info.get("chapters"))), int(info.get("runtime_length_ms") or 0)
    if lr.get("drm_type") == "Adrm" and lr.get("license_response"):
        key, iv = voucher(account.device_type, account.device_serial, account.customer_id, lr.get("asin", asin), lr["license_response"])
        return License(url, key, iv, chapters, duration)
    return License(url, None, None, chapters, duration)


def download(url: str, target: Path, progress: Callable[[int, int], None], cancelled: Callable[[], bool] = lambda: False) -> None:
    with requests.get(url, headers={"User-Agent": DOWNLOAD_AGENT}, stream=True, timeout=120) as r:
        if not r.ok:
            raise AudibleError(f"Téléchargement refusé ({r.status_code})")
        total, got, last = int(r.headers.get("Content-Length") or 0), 0, 0
        with open(target, "wb") as out:
            for chunk in r.iter_content(256 * 1024):
                if cancelled():
                    raise AudibleError("Annulé")
                out.write(chunk)
                got += len(chunk)
                if got - last > 1_000_000:
                    last = got
                    progress(got, total)
        progress(got, total)
