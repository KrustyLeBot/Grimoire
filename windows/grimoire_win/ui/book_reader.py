"""The EPUB reader: chapters shown by Qt's web engine, their files served straight from the EPUB
(nothing goes to the network), with the Android reader's style and script. Pages (columns, arrow
keys, wheel, side clicks) or Défilement; table of contents; text size; reading colours."""
from __future__ import annotations

import json

from PySide6.QtCore import QBuffer, QByteArray, QIODevice, Qt, QTimer, QUrl
from PySide6.QtGui import QColor, QKeySequence, QShortcut
from PySide6.QtWebEngineCore import QWebEnginePage, QWebEngineProfile, QWebEngineUrlRequestJob, QWebEngineUrlScheme, QWebEngineUrlSchemeHandler
from PySide6.QtWebEngineWidgets import QWebEngineView
from PySide6.QtWidgets import QButtonGroup, QFrame, QHBoxLayout, QMenu, QProgressBar, QVBoxLayout, QWidget

from ..books import chapter
from ..books import store as books
from ..books.epub import Epub
from ..core import ops
from ..core.model import series_key
from . import book_page, theme
from . import widgets as w

SCHEME = b"grimoire-book"
THEMES = (("auto", "Auto"), ("light", "Clair"), ("dark", "Sombre"), ("paper", "Papier"))
COLORS = {"light": ("#FFFFFF", "#1C1B1F", "#7B2D8E"), "dark": ("#121212", "#DEDAE0", "#E1A6EE"),
          "paper": ("#F4ECD8", "#4B3A2A", "#8A4B2A")}  # same as the Android app's PageColors

MIME = {"xhtml": "application/xhtml+xml", "xht": "application/xhtml+xml", "xml": "application/xhtml+xml", "html": "text/html",
        "htm": "text/html", "css": "text/css", "jpg": "image/jpeg", "jpeg": "image/jpeg", "png": "image/png", "gif": "image/gif",
        "webp": "image/webp", "svg": "image/svg+xml", "ttf": "font/ttf", "otf": "font/otf", "woff": "font/woff", "woff2": "font/woff2"}


def register_scheme() -> None:
    """Must run before the QApplication is created."""
    s = QWebEngineUrlScheme(SCHEME)
    s.setSyntax(QWebEngineUrlScheme.Syntax.Path)
    s.setFlags(QWebEngineUrlScheme.Flag.SecureScheme | QWebEngineUrlScheme.Flag.LocalScheme | QWebEngineUrlScheme.Flag.LocalAccessAllowed)
    QWebEngineUrlScheme.registerScheme(s)


class _Handler(QWebEngineUrlSchemeHandler):
    """Serves the open book's files; its chapters go through chapter.render first."""

    def __init__(self):
        super().__init__()
        self.reader: "BookReaderScreen | None" = None

    def requestStarted(self, job: QWebEngineUrlRequestJob) -> None:
        reader = self.reader
        path = job.requestUrl().path().lstrip("/")
        data = reader.epub.read_bytes(path) if reader and reader.epub else None
        if data is None:
            job.fail(QWebEngineUrlRequestJob.Error.UrlNotFound)
            return
        ext = path.rsplit(".", 1)[-1].lower()
        mime = MIME.get(ext, "application/octet-stream")
        if path in reader.epub.spine:
            source = chapter.decode(data)
            data = chapter.render(source, reader.css(), reader.script(path)).encode("utf-8")
            if not chapter.keeps_markup(source):
                mime = "text/html"
        buffer = QBuffer(job)
        buffer.setData(QByteArray(data))
        buffer.open(QIODevice.OpenModeFlag.ReadOnly)
        job.reply(mime.encode(), buffer)


_handler: _Handler | None = None


def _install() -> _Handler:
    global _handler
    if _handler is None:
        _handler = _Handler()
        QWebEngineProfile.defaultProfile().installUrlSchemeHandler(SCHEME, _handler)
    return _handler


class _Page(QWebEnginePage):
    def __init__(self, reader: "BookReaderScreen"):
        super().__init__(QWebEngineProfile.defaultProfile(), reader)
        self.reader = reader

    def javaScriptConsoleMessage(self, level, message: str, line: int, source: str) -> None:
        if message.startswith("grimoire:"):
            self.reader.message(json.loads(message[len("grimoire:"):]))

    def acceptNavigationRequest(self, url: QUrl, kind, main_frame: bool) -> bool:
        if url.scheme() == SCHEME.decode() and kind == QWebEnginePage.NavigationType.NavigationTypeLinkClicked:
            # Loading another page from inside this callback crashes the web engine: done just after.
            path, fragment = url.path().lstrip("/"), url.fragment() or None
            QTimer.singleShot(0, lambda: self.reader.follow_link(path, fragment))
            return False
        return url.scheme() == SCHEME.decode()


class BookReaderScreen(QWidget):
    def __init__(self, window, book_id: str):
        super().__init__()
        self.window, self.app, self.ctrl = window, window.app, window.ctrl
        self.book_id = book_id
        self.key = series_key(books.SOURCE, book_id)
        cfg = self.app.config
        self.paged = self.ctrl.progress(self.key).mode != "scroll"
        self.text_size = cfg.text_size
        self.theme = cfg.book_theme
        self.epub: Epub | None = None
        last = self.ctrl.progress(self.key).last
        self.index = 0
        self.start = self.fraction = 0.0
        self.section: str | None = None  # the table-of-contents section the page reports having reached
        self.anchor: str | None = None  # the id the part being loaded opens at (a note, a section)
        self.returns: list[tuple[int, float]] = []  # where links of the book were followed from, latest last
        self.weights: list[int] = []  # text amount of each part: the progress counts pages rather than parts

        root = QVBoxLayout(self)
        root.setContentsMargins(0, 0, 0, 0)
        root.setSpacing(0)
        top = QFrame()
        top.setObjectName("bar")
        row = QHBoxLayout(top)
        row.setContentsMargins(6, 4, 8, 4)
        row.addWidget(w.tool("back", "Retour (Échap)", window.back))
        names = QVBoxLayout()
        names.setSpacing(0)
        item = self.app.data.item(self.key)
        self.title = w.label(item.title if item else "", wrap=False)
        self.title.setStyleSheet("font-weight: 600;")
        self.part = w.label("", "hint", wrap=False)
        self.part.setMinimumWidth(1)  # a long "Chapitre › Section" is cut rather than widening the window
        names.addWidget(self.title)
        names.addWidget(self.part)
        row.addLayout(names, 1)
        self.return_button = w.button("Retour au texte", "outlined", self.return_back)
        self.return_button.setToolTip("Revenir où tu étais avant de suivre le lien (Retour arrière)")
        self.return_button.hide()
        row.addWidget(self.return_button)
        # Read to 100 %: for a book whose last pages (index, glossary…) will not be read.
        self.read_button = w.button("Marquer comme lu", "outlined", self._toggle_read)
        row.addWidget(self.read_button)
        row.addWidget(w.tool("toc", "Table des matières", self._toc))
        root.addWidget(top)

        self.view = QWebEngineView()
        self.page = _Page(self)
        self.view.setPage(self.page)
        self.view.setContextMenuPolicy(Qt.ContextMenuPolicy.NoContextMenu)
        root.addWidget(self.view, 1)

        bottom = QFrame()
        bottom.setObjectName("bar")
        b = QHBoxLayout(bottom)
        b.setContentsMargins(6, 4, 8, 4)
        self.prev = w.tool("skip_previous", "Partie précédente", self.previous)
        b.addWidget(self.prev)
        self.progress = QProgressBar()
        self.progress.setTextVisible(False)
        self.progress.setFixedHeight(4)
        self.progress.setRange(0, 1000)
        middle = QVBoxLayout()
        self.percent = w.label("", "hint", wrap=False)
        self.percent.setAlignment(Qt.AlignmentFlag.AlignCenter)
        middle.addWidget(self.percent)
        middle.addWidget(self.progress)
        b.addLayout(middle, 1)
        self.next = w.tool("skip_next", "Partie suivante", self.next_part)
        b.addWidget(self.next)
        b.addSpacing(16)
        modes = QButtonGroup(self)
        for paged, text in ((True, "Pages"), (False, "Défilement")):
            c = w.chip(text)
            c.setChecked(paged == self.paged)
            c.clicked.connect(lambda _=False, p=paged: self.set_mode(p))
            modes.addButton(c)
            b.addWidget(c)
        b.addWidget(w.tool("text_decrease", "Texte plus petit", lambda: self.change_size(-1)))
        b.addWidget(w.tool("text_increase", "Texte plus grand", lambda: self.change_size(1)))
        themes = QButtonGroup(self)
        for tid, text in THEMES:
            c = w.chip(text)
            c.setChecked(tid == self.theme)
            c.clicked.connect(lambda _=False, t=tid: self.set_theme(t))
            themes.addButton(c)
            b.addWidget(c)
        root.addWidget(bottom)

        for keys, fn in ((("Backspace",), self.return_back), (("Right", "PgDown", "Space"), lambda: self.turn(1)), (("Left", "PgUp"), lambda: self.turn(-1)),
                         (("Ctrl++", "Ctrl+="), lambda: self.change_size(1)), (("Ctrl+-",), lambda: self.change_size(-1))):
            for k in keys:
                QShortcut(QKeySequence(k), self, activated=fn)

        _install().reader = self
        try:
            self.epub = Epub(self.app.books.file(book_id))
            self.weights = self.epub.text_weights()
        except Exception as e:  # noqa: BLE001 - shown in the page
            self.view.setHtml(f"<p style='font: 12pt sans-serif; padding: 2em'>Livre illisible : {e}</p>")
            return
        if last:
            try:
                self.index = max(0, min(len(self.epub.spine) - 1, int(last.chapter)))
            except ValueError:
                self.index = 0
            self.start = self.fraction = max(0.0, min(1.0, last.page / 1000))
        self.load()

    # ---- page ----

    def colors(self) -> tuple[str, str, str]:
        t = self.theme if self.theme != "auto" else ("dark" if theme.is_dark() else "light")
        return COLORS[t]

    def css(self) -> str:
        bg, fg, link = self.colors()
        return book_page.css(bg, fg, link, self.text_size, self.paged)

    def script(self, path: str) -> str:
        start = self.start if self.epub and path == self.epub.spine[self.index] else 0.0
        anchor = self.anchor if self.epub and path == self.epub.spine[self.index] else None
        return book_page.script(self.paged, start, path == self.epub.spine[-1], anchor=anchor,
                                sections=self.epub.section_ids(self.epub.spine.index(path)) if self.epub and path in self.epub.spine else None)

    def load(self) -> None:
        self.page.setBackgroundColor(QColor(self.colors()[0]))
        path = "/".join(QUrl.toPercentEncoding(p).data().decode() for p in self.epub.spine[self.index].split("/"))
        self.view.setUrl(QUrl(f"{SCHEME.decode()}:/{path}"))
        self.view.setFocus()
        self._status()

    def message(self, m: dict) -> None:
        kind = m.get("t")
        if kind == "position":
            self.fraction = max(0.0, min(1.0, float(m.get("f") or 0)))
            self._save()
        elif kind == "next":
            self.next_part()
        elif kind == "prev":
            self.previous()
        elif kind == "link":
            self.remember_place()
        elif kind == "section":
            section = m.get("id") or None
            if section != self.section:
                self.section = section
                self._save()
        elif kind == "tap" and self.paged:
            x = float(m.get("x") or 0.5)
            if x < 0.3:
                self.turn(-1)
            elif x > 0.7:
                self.turn(1)

    def turn(self, delta: int) -> None:
        if self.paged:
            self.page.runJavaScript(f"window.grimoire && grimoire.turn({delta})")
        else:
            self.page.runJavaScript(f"window.scrollBy(0, {delta} * window.innerHeight * 0.85)")

    def open(self, index: int, at: float = 0.0, anchor: str | None = None) -> None:
        if not self.epub or not 0 <= index < len(self.epub.spine):
            return
        self.index, self.start, self.fraction, self.anchor = index, at, at, anchor
        self.section = anchor if anchor in self.epub.section_ids(index) else None
        self._save()
        self.load()

    def next_part(self) -> None:
        self.open(self.index + 1)

    def previous(self) -> None:
        self.open(self.index - 1, 1.0)  # the previous part opens on its last page

    def remember_place(self) -> None:
        """A link is about to be followed: the place it leaves is kept to come back to."""
        if self.epub:
            self.returns = (self.returns + [(self.index, self.fraction)])[-50:]
            self.return_button.show()

    def follow_link(self, path: str, fragment: str | None) -> None:
        """A link of the book clicked in the page, to another part."""
        if self.epub and path in self.epub.spine:
            self.remember_place()
            self.open(self.epub.spine.index(path), 0.0, fragment)

    def return_back(self) -> None:
        """Back to where the last followed link was clicked."""
        if self.returns:
            index, at = self.returns.pop()
            self.return_button.setVisible(bool(self.returns))
            self.open(index, at)

    def open_path(self, path: str, fragment: str | None = None, always: bool = False) -> None:
        """A link of the book: its part, at the element it points to."""
        if self.epub and path in self.epub.spine:
            i = self.epub.spine.index(path)
            if i != self.index or fragment or always:
                self.open(i, 0.0, fragment)

    def set_mode(self, paged: bool) -> None:
        if paged != self.paged:
            self.paged = paged
            self.start = self.fraction
            self.anchor = None
            self.app.store.update(ops.set_mode(self.key, "pages" if paged else "scroll"))
            self.load()

    def change_size(self, delta: int) -> None:
        size = max(12, min(32, self.text_size + delta))
        if size != self.text_size:
            self.text_size = self.app.config.text_size = size
            self.start = self.fraction
            self.anchor = None
            self.load()

    def set_theme(self, t: str) -> None:
        if t != self.theme:
            self.theme = self.app.config.book_theme = t
            self.start = self.fraction
            self.anchor = None
            self.load()

    def _toc(self) -> None:
        if not self.epub or not self.epub.toc:
            return
        menu = QMenu(self)
        here = self._toc_index()
        chosen = None
        for i, entry in enumerate(self.epub.toc):
            # Parts in bold, their sections indented under them.
            action = menu.addAction("      " * min(entry.level, 3) + entry.title,
                                    lambda e=entry: self.open_path(e.path, e.fragment, always=True))
            action.setCheckable(True)
            action.setChecked(i == here)
            if entry.level == 0:
                font = action.font()
                font.setBold(True)
                action.setFont(font)
            if i == here:
                chosen = action
        menu.exec(self.cursor().pos(), chosen)

    def _toc_index(self) -> int | None:
        return self.epub.section_at(self.index, self.section) if self.epub else None

    def _place(self) -> str:
        """Where the reader is, from the chapter down: "Chapitre › Section"."""
        i = self._toc_index()
        return " › ".join(e.title for e in self.epub.trail(i)) if i is not None else f"Partie {self.index + 1}"

    # ---- position ----

    def _overall(self) -> float:
        n = len(self.epub.spine) if self.epub else 0
        if n and len(self.weights) == n:
            return books.overall(self.weights, self.index, self.fraction)
        return (self.index + self.fraction) / n if n else 0.0

    def _read(self) -> bool:
        return books.READ in self.ctrl.progress(self.key).read_ids

    def _toggle_read(self) -> None:
        if self._read():
            self.app.store.update(ops.mark_unread(self.key, [books.READ]))
        else:
            self.app.store.update(ops.mark_read(self.key, [books.READ]))
        self._status()

    def _save(self) -> None:
        if not self.epub:
            return
        i = self._toc_index()
        title = self.epub.toc[i].title if i is not None else f"Partie {self.index + 1}"
        whole = int(self._overall() * 1000) if len(self.weights) == len(self.epub.spine) else None
        self.app.store.update(ops.book_position(self.key, self.index, title, int(self.fraction * 1000), len(self.epub.spine), whole),
                              persist=False)
        if self.index == len(self.epub.spine) - 1 and self.fraction >= 0.98 and books.READ not in self.ctrl.progress(self.key).read_ids:
            self.app.store.update(ops.mark_read(self.key, [books.READ]))
        self._status()

    def _status(self) -> None:
        if not self.epub:
            return
        n = len(self.epub.spine)
        place = self._place()
        self.part.setText(place)
        self.part.setToolTip(place)
        read = self._read()
        self.percent.setText("Lu · 100 % du livre" if read else f"{int(self._overall() * 100)} % du livre")
        self.progress.setValue(1000 if read else int(self._overall() * 1000))
        self.read_button.setText("Lu ✓" if read else "Marquer comme lu")
        self.read_button.setToolTip("Marquer comme non lu" if read else "Le livre passe à 100 % et dans Terminés")
        self.prev.setEnabled(self.index > 0)
        self.next.setEnabled(self.index < n - 1)

    def closing(self) -> None:
        self.app.store.flush()
        if _handler and _handler.reader is self:
            _handler.reader = None
        if self.epub:
            self.epub.close()

