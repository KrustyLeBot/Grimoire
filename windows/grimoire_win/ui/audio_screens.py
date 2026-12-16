"""Audiobooks on the computer: a book's page, the player docked at the bottom of the window, Audible (account,
library, downloads) and the Amazon sign-in, as on the phone."""
from __future__ import annotations

import time
from dataclasses import replace
from pathlib import Path

from PySide6.QtCore import QDateTime, Qt, QUrl
from PySide6.QtGui import QPixmap
from PySide6.QtNetwork import QNetworkCookie
from PySide6.QtWidgets import (QButtonGroup, QComboBox, QDialog, QFileDialog, QFrame, QHBoxLayout, QLabel, QLineEdit, QListWidget,
                               QListWidgetItem, QMenu, QMessageBox, QProgressBar, QScrollArea, QSlider, QVBoxLayout, QWidget)

from ..audio import audible
from ..audio import player as player_
from ..audio import store as audio
from ..core import ops
from ..core.model import AudioInfo, series_key
from ..services.async_util import run_async
from . import theme
from . import widgets as w


def _cover(app, label: QLabel, url: str | None) -> None:
    if not url:
        return

    def show(img):
        if img is None:
            return
        try:
            pix = QPixmap.fromImage(img).scaled(label.size() * 2, Qt.AspectRatioMode.KeepAspectRatioByExpanding,
                                                Qt.TransformationMode.SmoothTransformation)
            pix.setDevicePixelRatio(2)
            label.setPixmap(pix)
        except RuntimeError:
            pass  # the widget is gone
    app.images.get(url, None, show)


def cover_label(size: int) -> QLabel:
    lab = QLabel()
    lab.setFixedSize(size, size)
    lab.setStyleSheet(f"background: {theme.scheme().surface_highest}; border-radius: 8px;")
    return lab


def speed_text(v: float) -> str:
    return f"×{v:g}".replace(".", ",")


# ---------------- playing ----------------

def play(window, book_id: str, start: int | None = None) -> None:
    """Plays a book: from its file on this computer, found in the audiobooks folder, or else asked for."""
    app = window.app
    path = app.audio.path_of(book_id)
    if path is None:
        item = app.audio.item(book_id)
        path = app.audio.find_in_folder(item) if item else None
    if path is None:
        path = locate(window, book_id)
        if path is None:
            return
    app.player.play(book_id, path, start)


def locate(window, book_id: str) -> Path | None:
    """"Where is this book's file on this computer?": picked once, then remembered."""
    app = window.app
    item = app.audio.item(book_id)
    QMessageBox.information(window, "Où est ce livre ?",
                            f"Le fichier de « {item.title if item else 'ce livre'} » n'est pas encore connu sur cet ordinateur "
                            f"(rien dans {app.audio.folder}). Choisis-le : Grimoire s'en souviendra, et tu reprendras là où tu en étais.")
    chosen, _ = QFileDialog.getOpenFileName(window, "Fichier du livre audio", str(app.audio.folder if app.audio.folder.is_dir() else Path.home()),
                                            audio.FILE_FILTER)
    if not chosen:
        return None
    import_file(window, Path(chosen), for_id=book_id)
    return Path(chosen)


def import_file(window, path: Path, for_id: str | None = None) -> str | None:
    """An audio file added to the library (it stays where it is); returns the book's id."""
    app = window.app
    try:
        item = app.audio.import_file(path, for_id)
    except (OSError, ValueError, EOFError) as e:
        app.notice.emit(f"Import impossible : {e}")
        return None
    existing = app.data.item(item.key)
    if existing is None:
        app.store.update(ops.add_audiobook(item))
        describe(window, item.slug, automatic=True)
    else:
        a = existing.audio or AudioInfo()
        if not a.chapters or a.duration <= 0:
            app.store.update(ops.add_audiobook(replace(existing, cover=None, audio=replace(
                a, chapters=a.chapters or item.audio.chapters, duration=a.duration or item.audio.duration))))
    if for_id is None:
        app.notice.emit(f"« {item.title} » ajouté à la bibliothèque" if existing is None else f"Fichier de « {existing.title} » retrouvé")
    app.data_changed.emit()
    return item.slug


def _same_title(a: str, b: str) -> bool:
    import unicodedata

    def norm(s):
        s = unicodedata.normalize("NFD", s.lower())
        return "".join(c for c in s if c.isalnum() and c.isascii())
    x, y = norm(a), norm(b)
    return bool(x and y and (x in y or y in x))


def describe(window, book_id: str, automatic: bool = False, done=None) -> None:
    """Describes a book from Audible's catalogue: by its ASIN, or the first result for its title and author when it
    is clearly the same book."""
    app = window.app
    item = app.audio.item(book_id)
    if item is None:
        return
    account = app.audible_account()
    loc = audible.locale(account.locale if account else None)

    def find():
        if item.audio and item.audio.asin:
            found = audible.product(item.audio.asin, loc)
            if found:
                return found
        q = f"{item.title} {item.audio.authors[0] if item.audio and item.audio.authors else ''}"
        return next((b for b in audible.search(q, loc) if _same_title(b.title, item.title)), None)

    def ok(found):
        if found is not None:
            apply_book(app, book_id, found)
        if done:
            done(found)
    run_async(find, ok, lambda _e: done(None) if done else None)


def apply_book(app, book_id: str, b: audible.AudibleBook) -> None:
    """What the user picked in Audible's catalogue becomes the book's description, on every device."""
    item = app.audio.item(book_id)
    if item is None:
        return
    a = item.audio or AudioInfo()
    app.store.update(ops.add_audiobook(replace(item, title=b.title, cover=b.cover, audio=replace(
        a, asin=b.asin, authors=b.authors or a.authors, narrators=b.narrators or a.narrators,
        duration=a.duration or b.minutes * 60_000, description=b.description or a.description, series=b.series or a.series))))


class SearchDialog(QDialog):
    """Audible's catalogue, searched with the title (or what the user types): the book picked describes this one."""

    def __init__(self, window, book_id: str, initial: str):
        super().__init__(window)
        self.window, self.app, self.book_id = window, window.app, book_id
        self.setWindowTitle("Chercher sur Audible")
        self.resize(560, 520)
        root = QVBoxLayout(self)
        row = QHBoxLayout()
        self.query = QLineEdit(initial)
        self.query.setPlaceholderText("Titre, auteur ou ASIN")
        self.query.returnPressed.connect(self.run)
        row.addWidget(self.query, 1)
        row.addWidget(w.button("Chercher", "primary", self.run))
        root.addLayout(row)
        self.status = w.label("", "hint")
        root.addWidget(self.status)
        self.results = QListWidget()
        self.results.itemActivated.connect(self._pick)
        self.results.itemClicked.connect(self._pick)
        root.addWidget(self.results, 1)
        self._books: list[audible.AudibleBook] = []
        self.run()

    def run(self) -> None:
        q = self.query.text().strip()
        if not q:
            return
        self.status.setText("Recherche…")
        self.results.clear()
        account = self.app.audible_account()
        loc = audible.locale(account.locale if account else None)

        def done(books):
            self._books = books
            self.status.setText("" if books else "Aucun livre trouvé.")
            for b in books:
                meta = " · ".join(x for x in (b.authors[0] if b.authors else None,
                                              f"lu par {b.narrators[0]}" if b.narrators else None,
                                              audio.duration(b.minutes * 60_000) if b.minutes else None) if x)
                QListWidgetItem(f"{b.title}\n{meta}", self.results)

        run_async(lambda: audible.search(q, loc), done, lambda e: self.status.setText(f"Audible injoignable : {e}"))

    def _pick(self, list_item) -> None:
        b = self._books[self.results.row(list_item)]
        apply_book(self.app, self.book_id, b)
        self.accept()


class AudiobookScreen(QWidget):
    """An audiobook's page: what it is, how far it is listened to, its chapters, and where its file is here."""

    def __init__(self, window, book_id: str):
        super().__init__()
        self.window, self.app, self.ctrl = window, window.app, window.ctrl
        self.book_id = book_id
        self.key = series_key(audio.SOURCE, book_id)
        root = QVBoxLayout(self)
        root.setContentsMargins(8, 8, 8, 8)
        self.bar = w.TopBar("Livre audio", window.back)
        self.bar.add(w.tool("more", "Plus", self._menu))
        root.addWidget(self.bar)
        scroll = QScrollArea()
        scroll.setWidgetResizable(True)
        host = QWidget()
        self.body = QVBoxLayout(host)
        self.body.setContentsMargins(8, 8, 8, 24)
        scroll.setWidget(host)
        root.addWidget(scroll, 1)
        self.app.data_changed.connect(self.render)
        self._shown_chapter = None
        self.app.player.changed.connect(self._player_changed)
        self.render()
        # No summary yet: Audible's catalogue gives one (by ASIN, else by title and author).
        item = self.app.audio.item(book_id)
        if item is not None and not (item.audio and item.audio.description):
            describe(window, book_id, automatic=True)

    def _player_changed(self) -> None:
        s = self.app.player.state
        if s.id == self.book_id:
            item = self.app.audio.item(self.book_id)
            chapter = audio.chapter_at(item.audio.chapters if item and item.audio else (), s.position)
            if chapter != self._shown_chapter:
                self.render()

    def render(self) -> None:
        try:
            w.clear_layout(self.body)
        except RuntimeError:
            return
        item = self.app.audio.item(self.book_id)
        if item is None:
            self.body.addWidget(w.label("Ce livre n'est plus dans la bibliothèque.", "hint"))
            return
        a = item.audio or AudioInfo()
        p = self.app.data.progress_of(self.key)
        read = audio.READ in p.read_ids
        last = p.last
        self.bar.title.setText(item.title)

        header = QHBoxLayout()
        cover = cover_label(170)
        header.addWidget(cover, 0, Qt.AlignmentFlag.AlignTop)
        _cover(self.app, cover, item.cover or self.app.audio.local_cover(self.book_id))
        col = QVBoxLayout()
        col.addWidget(w.label(item.title, "heading"))
        if a.authors:
            col.addWidget(w.label(", ".join(a.authors)))
        if a.narrators:
            col.addWidget(w.label("Lu par " + ", ".join(a.narrators), "hint"))
        meta = [x for x in (a.series, audio.duration(a.duration) if a.duration else None,
                            f"{len(a.chapters)} chapitres" if len(a.chapters) > 1 else None) if x]
        if meta:
            col.addWidget(w.label(" · ".join(meta), "hint"))
        percent = 100 if read else audio.percent(last)
        left = max(0, last.pages - last.page) * 1000 if last else 0
        col.addWidget(w.label("Écouté" if read else f"{percent} % · {last.chapter_name} · reste {audio.duration(left)}" if last
                              else "Pas commencé", "section"))
        if last or read:
            bar = QProgressBar()
            bar.setTextVisible(False)
            bar.setFixedHeight(4)
            bar.setValue(percent)
            col.addWidget(bar)
        current = self.app.player.state.id == self.book_id
        col.addWidget(w.button("Lecture en cours" if current else "Reprendre" if last and not read else "Écouter", "primary",
                               lambda: play(self.window, self.book_id)), 0, Qt.AlignmentFlag.AlignLeft)
        col.addStretch()
        header.addLayout(col, 1)
        self.body.addLayout(header)

        path = self.app.audio.located().get(self.book_id)
        if path is None:
            banner = w.Banner("Les fichiers audio ne sont pas synchronisés : à la première écoute, Grimoire cherche dans "
                              f"{self.app.audio.folder}, sinon il te demande où est le fichier. Ta progression, elle, suit sur tous "
                              "tes appareils.", "Pas encore sur cet ordinateur")
            banner.action("Choisir le fichier", lambda: locate(self.window, self.book_id))
            self.body.addWidget(banner)
        else:
            row = QHBoxLayout()
            lab = w.label(f"Fichier : {path}", "hint")
            lab.setTextInteractionFlags(Qt.TextInteractionFlag.TextSelectableByMouse)
            row.addWidget(lab, 1)
            row.addWidget(w.tool("delete", "Supprimer le fichier de cet ordinateur", self._delete_file))
            self.body.addLayout(row)
            if read:
                banner = w.Banner("Écouté jusqu'au bout. Tu peux supprimer le fichier de cet ordinateur pour libérer de la place ; "
                                  "le livre reste dans ta bibliothèque.", "Livre terminé")
                banner.action("Supprimer le fichier", self._delete_file)
                self.body.addWidget(banner)
        if not a.asin:
            self.body.addWidget(w.button("Pas les bonnes infos ? Chercher sur Audible", "outlined", self._search), 0,
                                Qt.AlignmentFlag.AlignLeft)
        if a.description:
            d = w.label(a.description)
            d.setTextInteractionFlags(Qt.TextInteractionFlag.TextSelectableByMouse)
            self.body.addWidget(d)
        if len(a.chapters) > 1:
            self.body.addWidget(w.label("Chapitres", "section"))
            s = self.app.player.state
            position = s.position if s.id == self.book_id else (last.page * 1000 if last else -1)
            now = audio.chapter_at(a.chapters, position) if position >= 0 else -1
            self._shown_chapter = now if s.id == self.book_id else None
            for i, c in enumerate(a.chapters):
                end = a.chapters[i + 1].start if i + 1 < len(a.chapters) else a.duration
                row = QHBoxLayout()
                b = w.button(c.title or f"Chapitre {i + 1}", "",
                             lambda _=False, c=c: play(self.window, self.book_id, c.start))
                b.setStyleSheet("text-align: left;" + (f"color: {theme.scheme().primary}; font-weight: 700;" if i == now else ""))
                row.addWidget(b, 1)
                row.addWidget(w.label(audio.clock(end - c.start if end > c.start else c.start), "hint", wrap=False))
                self.body.addLayout(row)
        self.body.addStretch()

    def _search(self) -> None:
        item = self.app.audio.item(self.book_id)
        if item:
            SearchDialog(self.window, self.book_id,
                         f"{item.title} {item.audio.authors[0] if item.audio and item.audio.authors else ''}".strip()).exec()

    def _menu(self) -> None:
        menu = QMenu(self)
        read = audio.READ in self.app.data.progress_of(self.key).read_ids
        if read:
            menu.addAction("Marquer comme non écouté", lambda: self.ctrl.mark_unread(audio.SOURCE, self.book_id, [audio.READ]))
        else:
            menu.addAction("Marquer comme écouté", lambda: self.ctrl.mark_read(audio.SOURCE, self.book_id, [audio.READ]))
        menu.addAction("Réinitialiser l'écoute", self._reset)
        menu.addAction("Chercher les infos sur Audible", self._search)
        has = self.book_id in self.app.audio.located()
        menu.addAction("Changer de fichier" if has else "Choisir le fichier", lambda: locate(self.window, self.book_id))
        if has:
            menu.addAction("Supprimer le fichier de cet ordinateur", self._delete_file)
            menu.addAction("Oublier le fichier (sans le supprimer)", self._forget)
        menu.addAction("Retirer de la bibliothèque", self._remove)
        menu.exec(self.cursor().pos())

    def _delete_file(self) -> None:
        if QMessageBox.question(self, "Supprimer le fichier ?", "Le fichier audio est supprimé de cet ordinateur seulement. Le livre "
                                "reste dans ta bibliothèque avec ta progression, et tes autres appareils gardent leur copie."
                                ) != QMessageBox.StandardButton.Yes:
            return
        if self.app.player.state.id == self.book_id:
            self.app.player.stop()
        ok = self.app.audio.delete_file(self.book_id)
        self.app.notice.emit("Fichier supprimé de cet ordinateur" if ok else "Le fichier n'a pas pu être supprimé")
        self.render()

    def _reset(self) -> None:
        if QMessageBox.question(self, "Réinitialiser l'écoute ?", "Le livre redevient non écouté et la position d'écoute est oubliée.") != QMessageBox.StandardButton.Yes:
            return
        if self.app.player.state.id == self.book_id:
            self.app.player.stop()  # or its next save would bring the position back
        self.ctrl.reset_reading(audio.SOURCE, self.book_id)

    def _forget(self) -> None:
        if self.app.player.state.id == self.book_id:
            self.app.player.stop()
        self.app.audio.forget(self.book_id)
        self.render()

    def _remove(self) -> None:
        if QMessageBox.question(self, "Retirer ce livre ?", "Il disparaît de la bibliothèque sur tous tes appareils, avec sa "
                                "progression. Le fichier audio n'est pas supprimé.") == QMessageBox.StandardButton.Yes:
            if self.app.player.state.id == self.book_id:
                self.app.player.stop()
            self.app.store.update(ops.remove_from_library(self.key))
            self.app.audio.delete(self.book_id)
            self.window.back()


class PlayerBar(QFrame):
    """The book playing, docked at the bottom of the window: chapter, position, jumps, speed, sleep timer, chapters."""

    def __init__(self, window):
        super().__init__()
        self.window, self.app = window, window.app
        self.setObjectName("card")
        root = QHBoxLayout(self)
        root.setContentsMargins(12, 8, 12, 8)
        root.setSpacing(10)
        self.cover = cover_label(56)
        self.cover.setCursor(Qt.CursorShape.PointingHandCursor)
        self.cover.mousePressEvent = lambda _e: self._open_book()
        root.addWidget(self.cover)
        text = QVBoxLayout()
        text.setSpacing(0)
        self.title = w.label("", wrap=False)
        self.title.setStyleSheet("font-weight: 700;")
        self.chapter = w.label("", "hint", wrap=False)
        text.addWidget(self.title)
        text.addWidget(self.chapter)
        holder = QWidget()
        holder.setLayout(text)
        holder.setMaximumWidth(300)
        holder.setMinimumWidth(120)
        root.addWidget(holder)
        p = self.app.player
        root.addWidget(w.tool("skip_previous", "Chapitre précédent", p.previous_chapter))
        root.addWidget(w.tool("replay", f"Reculer de {player_.BACK_MS // 1000} s", p.back))
        self.toggle = w.tool("play", "Lecture / pause", p.toggle, size=30)
        root.addWidget(self.toggle)
        root.addWidget(w.tool("forward", f"Avancer de {player_.FORWARD_MS // 1000} s", p.forward))
        root.addWidget(w.tool("skip_next", "Chapitre suivant", p.next_chapter))
        middle = QVBoxLayout()
        middle.setSpacing(0)
        self.slider = QSlider(Qt.Orientation.Horizontal)
        self.slider.setRange(0, 1000)
        self.slider.sliderReleased.connect(self._seek)
        middle.addWidget(self.slider)
        times = QHBoxLayout()
        self.elapsed = w.label("", "hint", wrap=False)
        self.left = w.label("", "hint", wrap=False)
        self.total = w.label("", "hint", wrap=False)
        times.addWidget(self.elapsed)
        times.addStretch()
        times.addWidget(self.total)
        times.addStretch()
        times.addWidget(self.left)
        middle.addLayout(times)
        root.addLayout(middle, 1)
        self.speed = w.button("×1", "outlined", self._speed_menu)
        root.addWidget(self.speed)
        self.sleep = w.tool("bedtime", "Minuterie", self._sleep_menu)
        root.addWidget(self.sleep)
        root.addWidget(w.tool("toc", "Chapitres", self._chapters_menu))
        root.addWidget(w.tool("close", "Fermer le lecteur", p.stop))
        self._span = (0, 1)
        self._book = None
        p.changed.connect(self.render)
        self.render()

    def render(self) -> None:
        s = self.app.player.state
        self.setVisible(s.id is not None)
        if s.id is None:
            self._book = None
            return
        item = self.app.audio.item(s.id)
        if item is None:
            return
        if self._book != s.id:
            self._book = s.id
            self.cover.clear()
            _cover(self.app, self.cover, item.cover or self.app.audio.local_cover(s.id))
        chapters = item.audio.chapters if item.audio else ()
        i = audio.chapter_at(chapters, s.position)
        start = chapters[i].start if chapters else 0
        end = chapters[i + 1].start if i + 1 < len(chapters) else s.duration
        span = max(1, end - start)
        self._span = (start, span)
        self.title.setText(item.title)
        self.chapter.setText((chapters[i].title if chapters else "") or (f"Chapitre {i + 1}" if chapters else ""))
        if not self.slider.isSliderDown():
            self.slider.setValue(int((s.position - start) * 1000 / span))
        self.elapsed.setText(audio.clock(s.position - start))
        self.left.setText("-" + audio.clock(max(0, end - s.position)))
        if s.duration:
            rest = int((s.duration - s.position) / s.speed)
            self.total.setText(f"{s.position * 100 // s.duration} % · reste {audio.duration(rest)}")
        self.toggle.setProperty("icon_name", "pause" if s.playing else "play")
        w.retint(self)
        self.speed.setText(speed_text(s.speed))
        self.sleep.setToolTip("Minuterie" if s.sleep_at is None else "Arrêt à la fin du chapitre" if s.sleep_at == -1
                              else f"Arrêt dans {max(1, int((s.sleep_at - time.time()) // 60) + 1)} min")
        if s.error:
            self.chapter.setText(s.error)

    def _seek(self) -> None:
        start, span = self._span
        self.app.player.seek(start + self.slider.value() * span // 1000)

    def _open_book(self) -> None:
        if self.app.player.state.id:
            self.window.show_audiobook(self.app.player.state.id)

    def _speed_menu(self) -> None:
        menu = QMenu(self)
        for v in player_.SPEEDS:
            menu.addAction(speed_text(v), lambda v=v: self.app.player.set_speed(v))
        menu.exec(self.speed.mapToGlobal(self.speed.rect().topLeft()))

    def _sleep_menu(self) -> None:
        menu = QMenu(self)
        for m in (5, 10, 15, 30, 45, 60):
            menu.addAction(f"{m} min", lambda m=m: self.app.player.sleep(m))
        menu.addAction("Fin du chapitre", lambda: self.app.player.sleep(-1))
        if self.app.player.state.sleep_at is not None:
            menu.addAction("Désactiver", lambda: self.app.player.sleep(None))
        menu.exec(self.sleep.mapToGlobal(self.sleep.rect().topLeft()))

    def _chapters_menu(self) -> None:
        s = self.app.player.state
        item = self.app.audio.item(s.id) if s.id else None
        chapters = item.audio.chapters if item and item.audio else ()
        menu = QMenu(self)
        now = audio.chapter_at(chapters, s.position)
        for i, c in enumerate(chapters):
            act = menu.addAction(c.title or f"Chapitre {i + 1}", lambda i=i: self.app.player.chapter(i))
            act.setCheckable(True)
            act.setChecked(i == now)
        if not chapters:
            menu.addAction("Pas de chapitres").setEnabled(False)
        menu.exec(self.mapToGlobal(self.rect().topRight()))


# ---------------- Audible ----------------

class AudibleScreen(QWidget):
    """Audible: the account of this computer, and its books to download into the audiobooks folder."""

    def __init__(self, window):
        super().__init__()
        self.window, self.app = window, window.app
        root = QVBoxLayout(self)
        root.setContentsMargins(8, 8, 8, 8)
        self.bar = w.TopBar("Audible", window.back)
        self.refresh = self.bar.add(w.tool("refresh", "Actualiser", self.load))
        self.logout = self.bar.add(w.tool("logout", "Déconnecter", self._sign_out))
        root.addWidget(self.bar)
        self.body = QVBoxLayout()
        root.addLayout(self.body, 1)
        self.books: list[audible.AudibleBook] = self._cached()
        self.error: str | None = None
        self.loading = False
        self.filter = ""
        self.kind = "all"  # all, bought, plus
        self.app.audible_downloads.changed.connect(lambda _a: self.render())
        self.app.data_changed.connect(self.render)
        self.render()
        if self.app.audible_account():
            self.load()

    def _cache_path(self) -> Path:
        return self.app.private / "audible-library.json"

    def _cached(self) -> list[audible.AudibleBook]:
        import json
        try:
            return audible.products(json.loads(self._cache_path().read_text(encoding="utf-8")))
        except (OSError, ValueError):
            return []

    def load(self) -> None:
        account = self.app.audible_account()
        if account is None or self.loading:
            return
        self.loading, self.error = True, None
        self.render()

        def fetch():
            import json
            books = audible.library(account)
            self._cache_path().write_text(json.dumps([audible.encode(b) for b in books]), encoding="utf-8")
            return books

        def done(books):
            self.loading, self.books = False, books
            self.render()

        def failed(e):
            self.loading, self.error = False, str(e)
            self.render()
        run_async(fetch, done, failed)

    def render(self) -> None:
        try:
            w.clear_layout(self.body)
        except RuntimeError:
            return
        account = self.app.audible_account()
        self.refresh.setVisible(account is not None)
        self.logout.setVisible(account is not None)
        if account is None:
            card = w.Card()
            card.body.addWidget(w.label("Connecte ton compte Audible", "section"))
            card.body.addWidget(w.label(
                "Tu te connectes sur la vraie page d'Amazon (double authentification et captcha compris). Cet ordinateur est alors "
                "enregistré comme une appli Audible : Grimoire liste tes livres et les télécharge en .m4b sans DRM dans "
                f"{self.app.audio.folder}. La connexion reste sur cet ordinateur, elle n'est pas synchronisée.", "hint"))
            self.store_box = QComboBox()
            for loc in audible.LOCALES:
                self.store_box.addItem(f"Boutique : {loc.label}", loc.code)
            card.body.addWidget(self.store_box, 0, Qt.AlignmentFlag.AlignLeft)
            card.body.addWidget(w.button("Se connecter", "primary",
                                         lambda: self.window.open(AudibleLoginScreen(self.window, self, self.store_box.currentData()))),
                                0, Qt.AlignmentFlag.AlignLeft)
            self.body.addWidget(card)
            if self.error:
                self.body.addWidget(w.Banner(self.error, error=True))
            self.body.addStretch()
            return
        loc = audible.locale(account.locale)
        self.body.addWidget(w.label(f"{account.name + ' · ' if account.name else ''}Audible {loc.label} · {len(self.books)} livres. "
                                    f"Téléchargés dans {self.app.audio.folder}." + (" Actualisation…" if self.loading else ""), "hint"))
        if self.error:
            self.body.addWidget(w.Banner(self.error, error=True))
        search = QLineEdit(self.filter)
        search.setPlaceholderText("Filtrer")
        search.textChanged.connect(self._filter)
        self.body.addWidget(search)
        borrowed = sum(1 for b in self.books if b.temporary)
        kinds = QHBoxLayout()
        group = self._kinds = QButtonGroup()
        for kid, text in (("all", f"Tous ({len(self.books)})"), ("bought", f"Achetés ({len(self.books) - borrowed})"), ("plus", f"Audible Plus ({borrowed})")):
            c = w.chip(text)
            c.setChecked(kid == self.kind)
            c.clicked.connect(lambda _=False, k=kid: self._kind(k))
            group.addButton(c)
            kinds.addWidget(c)
        kinds.addStretch()
        self.body.addLayout(kinds)
        if borrowed:
            self.body.addWidget(w.label("Les livres Audible Plus sont empruntés : ils quittent ton compte si l'abonnement s'arrête ou si "
                                        "Audible les retire du catalogue. Un fichier déjà téléchargé reste lisible dans Grimoire.", "hint"))
        scroll = QScrollArea()
        scroll.setWidgetResizable(True)
        host = QWidget()
        self.rows = QVBoxLayout(host)
        scroll.setWidget(host)
        self.body.addWidget(scroll, 1)
        self._fill()
        search.setFocus()
        search.setCursorPosition(len(self.filter))

    def _kind(self, kind: str) -> None:
        self.kind = kind
        w.clear_layout(self.rows)
        self._fill()

    def _filter(self, text: str) -> None:
        self.filter = text
        w.clear_layout(self.rows)
        self._fill()

    def _fill(self) -> None:
        q = self.filter.lower().strip()
        known = {i.audio.asin: i for i in self.app.data.library if i.source == audio.SOURCE and i.audio and i.audio.asin}
        located = self.app.audio.located()
        shown = [b for b in self.books if (self.kind == "all" or (self.kind == "plus") == b.temporary)
                 and (not q or q in b.title.lower() or any(q in a.lower() for a in b.authors))]
        if not shown and not self.loading:
            self.rows.addWidget(w.label("Aucun livre dans ce compte Audible." if not q else "Aucun livre ne correspond.", "hint"))
        for b in shown[:300]:
            row = QHBoxLayout()
            cover = cover_label(52)
            _cover(self.app, cover, b.cover)
            row.addWidget(cover)
            col = QVBoxLayout()
            col.setSpacing(0)
            t = w.label(b.title)
            t.setStyleSheet("font-weight: 700;")
            col.addWidget(t)
            col.addWidget(w.label(" · ".join(x for x in (b.authors[0] if b.authors else None,
                                                       f"lu par {b.narrators[0]}" if b.narrators else None,
                                                       audio.duration(b.minutes * 60_000) if b.minutes else None) if x), "hint"))
            tag = w.label(audible.ownership(b), "borrowed" if b.temporary else "owned", wrap=False)
            col.addWidget(tag, 0, Qt.AlignmentFlag.AlignLeft)
            d = self.app.audible_downloads.state.get(b.asin)
            if d and not d.done:
                if d.error:
                    col.addWidget(w.label(d.error, "error"))
                else:
                    bar = QProgressBar()
                    bar.setTextVisible(False)
                    bar.setFixedHeight(4)
                    bar.setValue(int(d.progress * 100))
                    col.addWidget(bar)
                    col.addWidget(w.label(d.step, "hint"))
            row.addLayout(col, 1)
            item = known.get(b.asin)
            if d and not d.done and not d.error:
                row.addWidget(w.tool("close", "Annuler", lambda _=False, a=b.asin: self.app.audible_downloads.cancel(a)))
            elif item is not None and item.slug in located:
                row.addWidget(w.button("Ouvrir", "outlined", lambda _=False, s=item.slug: self.window.show_audiobook(s)))
            else:
                row.addWidget(w.tool("download", "Télécharger", lambda _=False, b=b: self.app.audible_downloads.start(b)))
            self.rows.addLayout(row)
        self.rows.addStretch()

    def _sign_out(self) -> None:
        if QMessageBox.question(self, "Déconnecter Audible ?", "Cet ordinateur est retiré de ton compte Amazon. Les livres déjà "
                                "téléchargés restent.") != QMessageBox.StandardButton.Yes:
            return
        account = self.app.audible_account()
        self.app.set_audible_account(None)
        self.books = []
        if account:
            run_async(lambda: audible.deregister(account))
        self.render()

    def signed_in(self, login: audible.Login, code: str) -> None:
        self.loading = True
        self.render()

        def ok(account):
            self.app.set_audible_account(account)
            self.loading = False
            self.app.notice.emit("Compte Audible connecté")
            self.load()

        def failed(e):
            self.loading, self.error = False, f"Connexion impossible : {e}"
            self.render()
        run_async(lambda: audible.register(login, code), ok, failed)


class AudibleLoginScreen(QWidget):
    """Amazon's own sign-in page (two-step verification, captcha); once it sends back to its landing page with a
    code, this computer is registered. A private profile: nothing of it is kept."""

    def __init__(self, window, audible_screen: AudibleScreen, locale_code: str):
        super().__init__()
        from PySide6.QtWebEngineCore import QWebEnginePage, QWebEngineProfile
        from PySide6.QtWebEngineWidgets import QWebEngineView

        self.window = window
        self.login = audible.start_login(audible.locale(locale_code))
        self.done = False
        root = QVBoxLayout(self)
        root.setContentsMargins(8, 8, 8, 0)
        root.addWidget(w.TopBar("Connexion Amazon", window.back))
        self.profile = QWebEngineProfile(self)  # off the record
        domain = f".amazon.{self.login.locale.domain}"
        for k, v in audible.init_cookies().items():
            c = QNetworkCookie(k.encode(), v.encode())
            c.setDomain(domain)
            c.setPath("/")
            c.setSecure(True)
            c.setExpirationDate(QDateTime.currentDateTime().addDays(1))
            self.profile.cookieStore().setCookie(c, QUrl(f"https://www{domain}"))
        screen = self

        class Page(QWebEnginePage):
            def acceptNavigationRequest(self, url, kind, main_frame):  # noqa: N802 - Qt's name
                if screen._check(url.toString()):
                    return False
                return super().acceptNavigationRequest(url, kind, main_frame)

        self.view = QWebEngineView()
        self.view.setPage(Page(self.profile, self.view))
        self.view.urlChanged.connect(lambda u: self._check(u.toString()))
        root.addWidget(self.view, 1)
        self.audible_screen = audible_screen
        self.view.setUrl(QUrl(self.login.url))

    def _check(self, url: str) -> bool:
        if not url.startswith(self.login.landing):
            return False
        code = audible.code_in(url)
        if code and not self.done:
            self.done = True
            login, target = self.login, self.audible_screen
            self.window.back()
            target.signed_in(login, code)
        return bool(code)

    def closing(self) -> None:
        self.view.setUrl(QUrl("about:blank"))
