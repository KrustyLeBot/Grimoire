"""Home: Bibliothèque, Découvrir and Recherche, as on the phone, with a navigation rail on the left (a bar at the
bottom when the window is narrow) and, when the window is wide, the series picked shown on the right."""
from __future__ import annotations

from PySide6.QtCore import Qt
from PySide6.QtWidgets import (QBoxLayout, QButtonGroup, QFrame, QHBoxLayout, QLineEdit, QMenu, QProgressBar, QScrollArea,
                               QStackedWidget, QTabBar, QVBoxLayout, QWidget)

from ..audio import store as audio
from ..books import store as books
from ..services.async_util import run_async
from ..services.lister import Lister
from ..sources.source import CHAPTER_RANGES, FilterSpec, SearchFilters, has_added, has_filters, has_genres
from . import widgets as w

FEEDS = (("popular", "Populaires"), ("latest", "Nouveaux chapitres"), ("added", "Ajouts récents"))
# "En cours" = everything not finished, started or not ("Non lus" was merged into it).
FILTERS = (("reading", "En cours"), ("all", "Toutes"), ("done", "Terminées"))
NARROW = 640  # below, the rail becomes a bar at the bottom
SIDE_MIN = 1280  # from this window width, a series opens next to the home screen
SIDE_W = 460


class HomeScreen(QWidget):
    def __init__(self, window):
        super().__init__()
        self.window, self.app, self.ctrl = window, window.app, window.ctrl
        self.side_screen = None
        self.outer = QBoxLayout(QBoxLayout.Direction.LeftToRight, self)
        self.outer.setContentsMargins(0, 0, 0, 0)
        self.outer.setSpacing(0)

        self.rail = QFrame()
        self.rail.setObjectName("rail")
        self.rail_layout = QBoxLayout(QBoxLayout.Direction.TopToBottom, self.rail)
        self.rail_layout.setContentsMargins(6, 12, 6, 12)
        self.rail_layout.setSpacing(6)
        self.nav = QButtonGroup(self)
        self.nav_items = []
        for i, (icon, text) in enumerate((("book", "Bibliothèque"), ("explore", "Découvrir"), ("search", "Recherche"))):
            b = w.nav_item(icon, text, lambda _=False, x=i: self._tab(x))
            self.nav.addButton(b)
            self.nav_items.append(b)
            self.rail_layout.addWidget(b, 0, Qt.AlignmentFlag.AlignHCenter)
        settings = w.nav_item("tune", "Paramètres", lambda: (self.close_side(), window.show_settings()))
        settings.setCheckable(False)
        self.nav_items.append(settings)
        self.rail_layout.addWidget(settings, 0, Qt.AlignmentFlag.AlignHCenter)
        self.rail_layout.addStretch()
        self.nav_items[0].setChecked(True)

        content = QWidget()
        root = QVBoxLayout(content)
        root.setContentsMargins(16, 8, 16, 0)
        self.banners = QVBoxLayout()
        root.addLayout(self.banners)
        self.pages = QStackedWidget()
        self.library = LibraryTab(window)
        self.discover = DiscoverTab(window)
        self.search = SearchTab(window)
        for page in (self.library, self.discover, self.search):
            self.pages.addWidget(page)
        # The tabs fit themselves to the width (filters hidden, chips wrapped): their own
        # minimum must not keep the window from becoming phone-narrow.
        self.pages.setMinimumWidth(300)
        root.addWidget(self.pages, 1)

        self.side = QFrame()
        self.side.setObjectName("side")
        self.side.setFixedWidth(SIDE_W)
        self.side_layout = QVBoxLayout(self.side)
        self.side_layout.setContentsMargins(0, 0, 0, 0)
        self.side.hide()

        self.outer.addWidget(self.rail)
        self.outer.addWidget(content, 1)
        self.outer.addWidget(self.side)
        self.app.data_changed.connect(self.refresh_banners)
        self.refresh_banners()

    def _tab(self, index: int) -> None:
        if index != self.pages.currentIndex():
            self.close_side()  # the series or book beside the list belonged to the other tab
        self.nav_items[index].setChecked(True)
        self.pages.setCurrentIndex(index)
        self.pages.currentWidget().shown()

    def shown(self) -> None:
        self.pages.currentWidget().shown()
        if self.side_screen is not None and hasattr(self.side_screen, "shown"):
            self.side_screen.shown()

    def refresh_banners(self) -> None:
        w.clear_layout(self.banners)
        if self.app.store.error:
            self.banners.addWidget(w.Banner(self.app.store.error, "Fichier illisible", error=True))

    # ---- the series next to the grid ----

    def wide(self) -> bool:
        return self.window.width() >= SIDE_MIN

    def show_side(self, screen) -> None:
        self.close_side()
        self.side_screen = screen
        self.side_layout.addWidget(screen)
        self.side.show()
        self.selection_changed()

    def close_side(self) -> bool:
        if self.side_screen is None:
            return False
        screen, self.side_screen = self.side_screen, None
        if hasattr(screen, "closing"):
            screen.closing()
        self.side_layout.removeWidget(screen)
        screen.deleteLater()
        self.side.hide()
        self._relayout()
        self.selection_changed()
        return True

    def _relayout(self) -> None:
        """Without the side pane the window may be narrow again: its minimum width is computed afresh."""
        widget = self
        while widget is not None:
            if widget.layout() is not None:
                widget.layout().invalidate()
            widget.updateGeometry()
            widget = widget.parentWidget()
        if self.window.layout() is not None:
            self.window.layout().activate()

    def rail_at_bottom(self) -> bool:
        return self.outer.direction() == QBoxLayout.Direction.TopToBottom

    def side_key(self) -> str | None:
        return getattr(self.side_screen, "key", None)

    def selection_changed(self) -> None:
        for page in (self.library, self.discover, self.search):
            page.mark_selected(self.side_key())

    def resizeEvent(self, e):
        super().resizeEvent(e)
        narrow = self.width() < NARROW
        self.outer.setDirection(QBoxLayout.Direction.TopToBottom if narrow else QBoxLayout.Direction.LeftToRight)
        # Narrow: the rail goes under the content, as a bar.
        self.outer.removeWidget(self.rail)
        self.outer.insertWidget(2 if narrow else 0, self.rail)
        self.rail_layout.setDirection(QBoxLayout.Direction.LeftToRight if narrow else QBoxLayout.Direction.TopToBottom)
        if narrow:
            self.rail_layout.setContentsMargins(6, 4, 6, 4)
        else:
            self.rail_layout.setContentsMargins(6, 12, 6, 12)
        if self.side_screen is not None and not self.wide() and self.window.stack.currentWidget() is self:
            # Too narrow for two panes: the series takes the whole window.
            screen, self.side_screen = self.side_screen, None
            self.side_layout.removeWidget(screen)
            self.side.hide()
            self.selection_changed()
            self.window.open(screen)


def _chips(options, current, on_pick, parent) -> tuple[QHBoxLayout, QButtonGroup]:
    row = QHBoxLayout()
    group = QButtonGroup(parent)
    for oid, text in options:
        c = w.chip(text)
        c.setChecked(oid == current)
        c.clicked.connect(lambda _=False, x=oid: on_pick(x))
        group.addButton(c)
        row.addWidget(c)
    row.addStretch()
    return row, group


class LibraryTab(QWidget):
    def __init__(self, window):
        super().__init__()
        self.window, self.app, self.ctrl = window, window.app, window.ctrl
        layout = QVBoxLayout(self)
        layout.setContentsMargins(0, 8, 0, 0)
        header = QHBoxLayout()
        header.addWidget(w.display("Bibliothèque"), 1)
        self.refresh = w.tool("refresh", "Chercher les nouveaux chapitres", lambda: self.ctrl.refresh_library(force=True))
        header.addWidget(self.refresh)
        self.add_button = w.tool("add", "Ajouter un livre", self._add_menu)
        header.addWidget(self.add_button)
        layout.addLayout(header)

        self.filter = "reading"
        row, _ = _chips(FILTERS, self.filter, self._filter, self)
        # Order: by last reading (not started last), or by title. Kept on this computer.
        self.sort_title = w.chip("A–Z")
        self.sort_title.setToolTip("Trier par titre")
        self.sort_title.setChecked(self.app.config.library_sort_title)
        self.sort_title.toggled.connect(self._sort)
        row.insertWidget(row.count() - 1, self.sort_title)
        layout.addLayout(row)

        self.resume = w.Card()
        self.resume.setCursor(Qt.CursorShape.PointingHandCursor)
        resume_row = QHBoxLayout()
        text = QVBoxLayout()
        text.setSpacing(2)
        text.addWidget(w.label("REPRENDRE", "overline"))
        self.resume_title = w.label("", wrap=False)
        self.resume_title.setStyleSheet("font-weight: 700;")
        text.addWidget(self.resume_title)
        bar_row = QHBoxLayout()
        self.resume_bar = QProgressBar()
        self.resume_bar.setTextVisible(False)
        self.resume_bar.setFixedHeight(4)
        bar_row.addWidget(self.resume_bar, 1)
        self.resume_page = w.label("", "hint", wrap=False)
        bar_row.addWidget(self.resume_page)
        text.addLayout(bar_row)
        resume_row.addLayout(text, 1)
        self.resume_button = w.button("Reprendre", "primary", self._resume)
        resume_row.addWidget(self.resume_button)
        self.resume.body.addLayout(resume_row)
        self.resume.mousePressEvent = lambda _e: self._resume()
        self._resume_target = None
        layout.addWidget(self.resume)

        self.empty = w.label("", "hint")
        self.empty.setAlignment(Qt.AlignmentFlag.AlignCenter)
        layout.addWidget(self.empty)
        self.grid = w.CoverGrid(self.app)
        self.grid.opened.connect(self._open)
        layout.addWidget(self.grid, 1)
        self._selected: str | None = None
        self.app.data_changed.connect(lambda *_: self.reload())
        self.app.books_changed.connect(lambda *_: self.reload())
        self.app.downloads.changed.connect(lambda *_: self.reload())
        self.ctrl.series_changed.connect(lambda _k: self.reload())
        self.ctrl.refreshing_changed.connect(lambda on: self.refresh.setEnabled(not on))
        self.reload()

    def shown(self) -> None:
        self.reload()

    def _add_menu(self) -> None:
        menu = QMenu(self)
        menu.addAction("Livre (EPUB)", self.window.pick_book)
        menu.addAction("Livre audio (fichier)", self.window.pick_audio)
        menu.addAction("Depuis Audible", self.window.show_audible)
        menu.exec(self.add_button.mapToGlobal(self.add_button.rect().bottomLeft()))

    def mark_selected(self, key: str | None) -> None:
        self._selected = key
        self.reload()

    def _filter(self, f: str) -> None:
        self.filter = f
        self.reload(keep_scroll=False)

    def _sort(self, by_title: bool) -> None:
        self.app.config.library_sort_title = by_title
        self.reload(keep_scroll=False)

    def entries(self):
        """Each library item with its unread count, started / finished, and reading progress (0–1 or None)."""
        data = self.app.data
        out = []
        for item in data.library:
            p = data.progress_of(item.key)
            if item.source == audio.SOURCE:
                read = audio.READ in p.read_ids
                progress = 1.0 if read else (audio.percent(p.last) / 100 if p.last else None)
                out.append((item, 0 if read else 1, read or p.last is not None, read, progress, p))
            elif item.source == books.SOURCE:
                read = books.READ in p.read_ids
                progress = 1.0 if read else (books.percent(p.last) / 100 if p.last else None)
                out.append((item, 0 if read else 1, read or p.last is not None, read, progress, p))
            else:
                unread = self.ctrl.unread(item)
                total = sum(1 for c in self.ctrl.cached_chapters(item.source, item.slug) if not c.locked)
                started = p.last is not None or bool(p.read)
                progress = (total - unread) / total if total and started else None
                out.append((item, unread, started, started and unread == 0, progress, p))
        return out

    def reload(self, keep_scroll: bool = True) -> None:
        """Coming back to the library, or a change of progress, keeps the list where it was."""
        data = self.app.data
        present = self.app.books.present()
        entries = self.entries()
        keep = {"reading": lambda e: not e[3], "all": lambda e: True,
                "done": lambda e: e[3]}[self.filter]
        rows = [e for e in entries if keep(e)]
        if self.sort_title.isChecked():
            rows.sort(key=lambda e: e[0].title.casefold())
        else:  # last reading first (or the last chapter marked read); never started at the end, newest added first
            rows.sort(key=lambda e: (max(e[5].last.at if e[5].last else 0, max((t for _, t in e[5].read), default=0)),
                                     e[0].added), reverse=True)

        reading = [e for e in entries if e[2] and not e[3] and e[5].last]  # the last thing read, whatever it is
        last = max(reading, key=lambda e: e[5].last.at, default=None) if self.filter in ("reading", "all") else None
        self._resume_target = last
        self.resume.setVisible(last is not None)
        if last:
            item, p = last[0], last[5]
            is_audio = item.source == audio.SOURCE
            is_book = item.source == books.SOURCE or is_audio
            nxt = None if is_book else self._next_after(item, p)
            self.resume_title.setText(item.title if is_book else f"{item.title} · {nxt.name if nxt else p.last.chapter_name}")
            if is_book:
                pct = audio.percent(p.last) if is_audio else books.percent(p.last)
                self.resume_bar.setValue(pct)
                self.resume_page.setText(f"{pct} %")
            elif nxt is not None:
                self.resume_bar.setValue(0)
                self.resume_page.setText("chapitre suivant")
            else:
                self.resume_bar.setValue(int((p.last.page + 1) / p.last.pages * 100) if p.last.pages else 0)
                self.resume_page.setText(f"page {p.last.page + 1} / {p.last.pages}" if p.last.pages else "")

        cells = []
        located = self.app.audio.located()
        for item, unread, started, finished, progress, p in rows:
            if item.source == audio.SOURCE:
                a = item.audio
                state = ("Écouté" if finished else f"{audio.percent(p.last)} %" if p.last
                         else audio.duration(a.duration) if a and a.duration else "Pas commencé")
                cells.append(w.Cell(item.key, item.title, item.cover or self.app.audio.local_cover(item.slug), item.source,
                                    state if item.slug in located else f"{state} · pas sur l'ordinateur", "🎧", payload=item,
                                    progress=progress, selected=item.key == self._selected, fresh=not started))
            elif item.source == books.SOURCE:
                state = "Lu" if finished else f"{books.percent(p.last)} %" if p.last else "Pas commencé"
                cells.append(w.Cell(item.key, item.title, item.cover or self.app.books.local_cover(item.slug), item.source,
                                    state if item.slug in present else f"{state} · fichier absent", payload=item,
                                    progress=progress, fresh=not started))
            else:
                if p.last:
                    subtitle = p.last.chapter_name + (f" · {unread} non lus" if unread else "")
                else:
                    subtitle = "Tout lu" if finished else "Pas commencé"
                cells.append(w.Cell(item.key, item.title, item.cover, item.source, subtitle,
                                    str(unread) if unread > 0 else None, payload=item, progress=progress,
                                    selected=item.key == self._selected, fresh=not started))
        self.grid.set_cells(cells, keep_scroll=keep_scroll)
        self.empty.setVisible(not cells)
        self.empty.setText("Ta bibliothèque est vide.\nTrouve une série dans Découvrir ou Recherche : elle arrive ici dès que tu la lis.\n"
                           "Pour un livre ou un livre audio, touche + (EPUB, fichier audio ou Audible)." if not data.library
                           else f"Rien dans « {dict(FILTERS)[self.filter]} ».")

    def _resume(self) -> None:
        e = self._resume_target
        if not e:
            return
        item, p = e[0], e[5]
        if item.source == audio.SOURCE:
            from .audio_screens import play
            play(self.window, item.slug)
            return
        if item.source == books.SOURCE:
            self.window.show_book_reader(item.slug)
            return
        details = self.ctrl.view(item.source, item.slug).details
        if details is not None:
            nxt = self._next_after(item, p)
            self.window.show_reader(item.source, details, nxt.id if nxt else p.last.chapter)
        else:
            self.window.show_series(item.source, item.slug, item.title, item.cover)

    def _next_after(self, item, p):
        """The last chapter read to its end: « Reprendre » goes on with the next one, not back to it."""
        if p.last is None or p.last.chapter not in p.read_ids:
            return None
        rest = [c for c in self.ctrl.cached_chapters(item.source, item.slug) if not c.locked and c.id not in p.read_ids]
        return min(rest, key=lambda c: c.number, default=None)

    def _open(self, cell: w.Cell) -> None:
        item = cell.payload
        if item.source == audio.SOURCE:
            self.window.show_audiobook(item.slug)
        elif item.source == books.SOURCE:
            self.window.show_book(item.slug)
        else:
            self.window.show_series(item.source, item.slug, item.title, item.cover)


class _ListingTab(QWidget):
    """A grid fed by a Lister, under a header."""

    def __init__(self, window, fetch):
        super().__init__()
        self.window, self.app, self.ctrl = window, window.app, window.ctrl
        self.lister = Lister(self.app.sources, fetch)
        self.source: str | None = None
        self.ranked = False
        self._selected: str | None = None
        self.layout_ = QVBoxLayout(self)
        self.layout_.setContentsMargins(0, 8, 0, 0)
        self.top = QVBoxLayout()
        self.layout_.addLayout(self.top)
        self.status = w.label("", "hint")
        self.status.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.grid = w.CoverGrid(self.app)
        self.grid.opened.connect(lambda c: window.show_series(c.source, c.payload.slug, c.payload.title, c.payload.cover))
        self.grid.near_end.connect(self.lister.more)
        self.layout_.addWidget(self.status)
        self.retry = w.button("Réessayer", on_click=self.lister.retry)
        self.layout_.addWidget(self.retry, 0, Qt.AlignmentFlag.AlignCenter)
        self.layout_.addWidget(self.grid, 1)
        self.lister.changed.connect(self.render)
        self.app.data_changed.connect(self._sources_changed)
        self._shown_count = 0
        self._enabled: tuple[str, ...] = ()

    def enabled(self) -> list:
        return list(self.app.data.readable)

    def source_picker(self) -> w.QPushButton:
        """"Toutes les sources" or one of them, in a menu (hidden with a single source)."""
        self.picker = w.chip("Toutes les sources ▾", checkable=False)
        self.picker.clicked.connect(self._pick_menu)
        return self.picker

    def _pick_menu(self) -> None:
        menu = QMenu(self)
        for sid, name in [(None, "Toutes les sources")] + [(s.id, s.name) for s in self.enabled()]:
            action = menu.addAction(name, lambda x=sid: self.pick_source(x))
            action.setCheckable(True)
            action.setChecked(sid == self.source)
        menu.exec(self.picker.mapToGlobal(self.picker.rect().bottomLeft()))

    def _sources_changed(self) -> None:
        ids = tuple(s.id for s in self.enabled())
        if ids == self._enabled:
            return
        self._enabled = ids
        if self.source not in ids:
            self.source = None
        if hasattr(self, "picker"):
            self.picker.setVisible(len(ids) >= 2)
            self._picker_text()
        self.sources_changed()
        self.lister.clear()
        self.render()

    def sources_changed(self) -> None:
        pass

    def _picker_text(self) -> None:
        if hasattr(self, "picker"):
            name = next((s.name for s in self.enabled() if s.id == self.source), "Toutes les sources")
            self.picker.setText(f"{name} ▾")

    def scope(self) -> list[str]:
        return [self.source] if self.source else [s.id for s in self.enabled()]

    def pick_source(self, sid: str | None) -> None:
        self.source = sid
        self._picker_text()
        self.restart()

    def restart(self) -> None:
        raise NotImplementedError

    def mark_selected(self, key: str | None) -> None:
        self._selected = key
        for i in range(self.grid.count()):
            item = self.grid.model_.item(i)
            cell = item.data(Qt.ItemDataRole.UserRole)
            if cell.selected != (cell.key == key):
                cell.selected = cell.key == key
                item.setData(cell, Qt.ItemDataRole.UserRole)

    def render(self) -> None:
        listing = self.lister.listing
        show_source = self.source is None and len(self.enabled()) > 1
        if len(listing.items) < self._shown_count or listing.generation != getattr(self, "_generation", None):
            self.grid.set_cells([])
            self._shown_count = 0
            self._generation = listing.generation
        names = {s.id: s.name for s in self.app.data.sources}
        new = listing.items[self._shown_count:]
        start = self._shown_count
        self.grid.append([w.Cell(f.key, f.series.title, f.series.cover, f.source, names.get(f.source) if show_source else None,
                                 badge=str(start + i + 1) if self.ranked else None, payload=f.series,
                                 selected=f.key == self._selected) for i, f in enumerate(new)])
        self._shown_count = len(listing.items)
        errors = [f"{names.get(sid, sid)} : {e}" for sid, e in listing.errors]
        text = "Chargement…" if listing.loading else "\n".join(errors) if errors else (
            self.empty_text() if not listing.items and not self.lister.has_next else "")
        self.status.setText(text)
        self.status.setObjectName("error" if errors and not listing.loading else "hint")
        self.status.setStyleSheet("")
        self.status.setVisible(bool(text))
        self.retry.setVisible(bool(errors) and not listing.loading)

    def empty_text(self) -> str:
        return "Rien pour l'instant." if self.enabled() else "Aucune source active : ajoute-en une dans Paramètres › Sources."


class DiscoverTab(_ListingTab):
    def __init__(self, window):
        self.feed = "popular"
        self.genre = None  # a Genre picked in the "Genres" tab: the feed is then that genre
        self.genres: dict[str, tuple] = {}  # source id → its genres, read once from the site
        super().__init__(window, self._fetch)
        header = QHBoxLayout()
        header.addWidget(w.display("Découvrir"), 1)
        header.addWidget(self.source_picker())
        self.top.addLayout(header)
        self.tabs = QTabBar()
        self.tabs.setExpanding(False)
        self.tabs.setDrawBase(False)
        for _, text in FEEDS:
            self.tabs.addTab(text)
        self.tabs.addTab("Genres ▾")
        self.tabs.setCurrentIndex(0)
        self.tabs.tabBarClicked.connect(self._tab_clicked)
        self.top.addWidget(self.tabs)
        self.ranked = True
        self._sources_changed()

    def _fetch(self, src, page):
        if self.genre is not None:
            return src.genre(self.genre.id, page)
        if self.feed == "added":
            return src.added(page) if has_added(src) else _empty_page()
        return src.latest(page) if self.feed == "latest" else src.popular(page)

    def _tab_clicked(self, index: int) -> None:
        if index < len(FEEDS):
            self._feed(FEEDS[index][0])
        else:
            self._pick_genre()

    def _feed(self, f: str) -> None:
        self.feed = f
        self.genre = None
        self.tabs.setTabText(len(FEEDS), "Genres ▾")
        self.ranked = f == "popular"
        self.restart()

    def _load_genres(self, then=None) -> None:
        """Genres of the enabled sources that have some (asked once per source)."""
        missing = [s for s in (self.app.sources.get(c.id) for c in self.enabled())
                   if s is not None and has_genres(s) and s.config.id not in self.genres]
        if not missing:
            if then:
                then()
            return

        def load():
            out = {}
            for s in missing:
                try:
                    out[s.config.id] = tuple(s.genres())
                except Exception:  # noqa: BLE001 - a site down only hides its genres
                    pass
            return out

        def done(found):
            self.genres.update(found)
            if then:
                then()
        run_async(load, done, lambda _e: then() if then else None)

    def _pick_genre(self) -> None:
        self._load_genres(self._genre_menu)

    def _genre_menu(self) -> None:
        names = {}
        for sid in self.scope_ids():
            for g in self.genres.get(sid, ()):
                names.setdefault(g.id, g)
        if not names:
            self.app.notice.emit("Aucun genre : les sources actives n'en proposent pas (ou le site ne répond pas)")
            self._restore_tab()
            return
        menu = QMenu(self)
        for g in sorted(names.values(), key=lambda g: g.name.lower()):
            action = menu.addAction(g.name, lambda g=g: self._genre(g))
            action.setCheckable(True)
            action.setChecked(self.genre is not None and self.genre.id == g.id)
        rect = self.tabs.tabRect(len(FEEDS))
        if menu.exec(self.tabs.mapToGlobal(rect.bottomLeft())) is None:
            self._restore_tab()

    def _restore_tab(self) -> None:
        self.tabs.setCurrentIndex(len(FEEDS) if self.genre else next(i for i, (f, _) in enumerate(FEEDS) if f == self.feed))

    def _genre(self, g) -> None:
        self.genre = g
        self.ranked = False
        self.tabs.setTabText(len(FEEDS), f"Genres : {g.name} ▾")
        self.tabs.setCurrentIndex(len(FEEDS))
        self.restart()

    def scope_ids(self) -> list[str]:
        return [self.source] if self.source else [s.id for s in self.enabled()]

    def scope(self) -> list[str]:
        ids = self.scope_ids()
        if self.genre is None:
            return ids
        return [i for i in ids if any(g.id == self.genre.id for g in self.genres.get(i, ()))]

    def restart(self) -> None:
        self.lister.reset(self.scope())

    def shown(self) -> None:
        if not self.lister.sources and self.enabled():
            self.restart()

    def empty_text(self) -> str:
        if self.feed == "added" and self.genre is None and self.enabled():
            return "Les sources actives ne disent pas leurs ajouts récents."
        return super().empty_text()


def _empty_page():
    from ..core.model import SeriesPage
    return SeriesPage((), False)


class SearchTab(_ListingTab):
    """Recherche: the text, and the filters of the sites' search (on the left; hidden with the button)."""

    def __init__(self, window):
        self.query = ""
        self.filters = SearchFilters()
        self.specs: dict[str, FilterSpec | None] = {}  # source id → what its search filters on, read once
        self._loading_specs = False
        super().__init__(window, self._fetch)
        body = QHBoxLayout()
        body.setContentsMargins(0, 0, 0, 0)
        self.panel = QFrame()
        self.panel.setObjectName("filters")
        self.panel.setFixedWidth(300)
        panel_layout = QVBoxLayout(self.panel)
        panel_layout.setContentsMargins(0, 0, 12, 0)
        scroll = QScrollArea()
        scroll.setWidgetResizable(True)
        scroll.setHorizontalScrollBarPolicy(Qt.ScrollBarPolicy.ScrollBarAlwaysOff)
        inner = QWidget()
        self.panel_body = QVBoxLayout(inner)
        self.panel_body.setContentsMargins(0, 0, 0, 0)
        scroll.setWidget(inner)
        panel_layout.addWidget(scroll)
        body.addWidget(self.panel)

        results = QVBoxLayout()
        results.setContentsMargins(12, 0, 0, 0)
        field_row = QHBoxLayout()
        self.field = QLineEdit()
        self.field.setPlaceholderText("Titre, auteur…")
        self.field.setClearButtonEnabled(True)
        self.field.returnPressed.connect(self.run)
        field_row.addWidget(self.field, 1)
        self.toggle = w.button("Filtres", "outlined", self._toggle_panel)
        field_row.addWidget(self.toggle)
        results.addLayout(field_row)
        self.scope_rows = QVBoxLayout()
        self.scope_rows.setSpacing(6)
        results.addLayout(self.scope_rows)
        # The grid, status and retry built by _ListingTab move under the field.
        for widget in (self.status, self.retry, self.grid):
            self.layout_.removeWidget(widget)
        results.addWidget(self.status)
        results.addWidget(self.retry, 0, Qt.AlignmentFlag.AlignCenter)
        results.addWidget(self.grid, 1)
        body.addLayout(results, 1)
        self.layout_.addLayout(body, 1)
        self._panel_auto = True  # follows the width until shown or hidden by hand
        self.app.data_changed.connect(self._build_scope)
        self._sources_changed()
        self._build_scope()
        self._build_filters()

    # ---- fetching ----

    def _fetch(self, src, page):
        if self.specs.get(src.config.id) is not None:
            return src.search(self.query, page, self.filters)
        return src.search(self.query, page)

    def searching(self) -> bool:
        return bool(self.query) or self.filters.active

    def restart(self) -> None:
        if not self.searching():
            self.lister.clear()
            return
        # Filters alone list a site's catalogue: only the sources that understand them.
        self.lister.reset([sid for sid in self.scope() if self.query or self.specs.get(sid) is not None])

    def run(self) -> None:
        self.query = self.field.text().strip()
        self.restart()

    def set_filters(self, f: SearchFilters) -> None:
        self.filters = f
        self.query = self.field.text().strip()
        self._build_filters()
        self.restart()

    def empty_text(self) -> str:
        return "Tape un titre puis Entrée, ou choisis des filtres." if not self.searching() else "Aucun résultat."

    def shown(self) -> None:
        self.field.setFocus()
        self._load_specs()

    def sources_changed(self) -> None:
        if hasattr(self, "panel_body"):
            self._load_specs()
            self._build_filters()

    # ---- filters ----

    def _load_specs(self) -> None:
        missing = [s for s in (self.app.sources.get(c.id) for c in self.enabled())
                   if s is not None and s.config.id not in self.specs]
        if not missing or self._loading_specs:
            return
        self._loading_specs = True

        def load():
            out = {}
            for s in missing:
                try:
                    out[s.config.id] = s.filters() if has_filters(s) else None
                except Exception:  # noqa: BLE001 - a site down offers no filters
                    out[s.config.id] = None
            return out

        def done(found):
            self._loading_specs = False
            self.specs.update(found)
            self._build_filters()

        def failed(_e):
            self._loading_specs = False
        run_async(load, done, failed)

    def spec(self) -> FilterSpec:
        specs = [self.specs[sid] for sid in self.scope() if self.specs.get(sid) is not None]

        def merged(attr):
            out = []
            for sp in specs:
                for o in getattr(sp, attr):
                    if o not in out:
                        out.append(o)
            return tuple(out)
        return FilterSpec(merged("types"), merged("sorts"), merged("statuses"), merged("genres"), any(sp.chapters for sp in specs))

    def _section(self, title: str, options, is_on, on_click) -> None:
        self.panel_body.addWidget(w.label(title.upper(), "overline"))
        box = QWidget()
        layout = w.FlowLayout(box)
        for oid, text in options:
            c = w.chip(text)
            c.setChecked(is_on(oid))
            c.clicked.connect(lambda _=False, x=oid: on_click(x))
            layout.addWidget(c)
        self.panel_body.addWidget(box)

    def _build_filters(self) -> None:
        w.clear_layout(self.panel_body)
        f = self.filters
        head = QHBoxLayout()
        head.addWidget(w.label("Filtres", "heading"), 1)
        if f.active:
            head.addWidget(w.button("Réinitialiser", on_click=lambda: self.set_filters(SearchFilters())))
        self.panel_body.addLayout(head)
        spec = self.spec()
        if spec.empty:
            self.panel_body.addWidget(w.label("Chargement des filtres…" if self._loading_specs else "Ces sources n'ont pas de filtres.", "hint"))
        else:
            if spec.types:
                self._section("Type", [(None, "Tout")] + [(o.id, o.label) for o in spec.types],
                              lambda x: (x is None and not f.types) or x in f.types,
                              lambda x: self.set_filters(_replace(f, types=frozenset() if x is None else _toggle(f.types, x))))
            if spec.sorts:
                self._section("Trier par", [(o.id, o.label) for o in spec.sorts], lambda x: x == f.sort,
                              lambda x: self.set_filters(_replace(f, sort=None if f.sort == x else x)))
            if spec.genres:
                self._section("Genres · au moins un", [(g, g) for g in spec.genres], lambda x: x in f.genres,
                              lambda x: self.set_filters(_replace(f, genres=_toggle(f.genres, x))))
            if spec.statuses:
                self._section("Statut", [(None, "Tous")] + [(o.id, o.label) for o in spec.statuses], lambda x: x == f.status,
                              lambda x: self.set_filters(_replace(f, status=None if x is None or f.status == x else x)))
            if spec.chapters:
                self._section("Chapitres", [(None, "Tous")] + [(r[0], r[1]) for r in CHAPTER_RANGES], lambda x: x == f.chapters,
                              lambda x: self.set_filters(_replace(f, chapters=None if x is None or f.chapters == x else x)))
        self.panel_body.addStretch()
        self.toggle.setText(f"Filtres · {f.count}" if f.count else "Filtres")

    def pick_source(self, sid: str | None) -> None:
        self.source = sid
        self.query = self.field.text().strip()
        self._build_scope()
        self._build_filters()
        self.restart()

    def _toggle_panel(self) -> None:
        self._panel_auto = False
        self.panel.setVisible(not self.panel.isVisible())

    def resizeEvent(self, e):
        super().resizeEvent(e)
        # Wide enough, the filters stay on the left; narrow, they wait for the button.
        if self._panel_auto:
            self.panel.setVisible(self.width() >= 760)

    # ---- where the search goes ----

    def _build_scope(self) -> None:
        """Always in sight under the field: the sources, whose results are shown together in the grid, then
        the web searches, which each open the text in the default browser."""
        w.clear_layout(self.scope_rows)
        enabled = self.enabled()
        options = [(s.id, s.name) for s in enabled]
        if len(enabled) > 1:
            options.insert(0, (None, "Toutes"))
        sources = []
        for sid, name in options:
            on = len(enabled) == 1 or sid == self.source
            c = w.chip(f"✓ {name}" if on else name)
            c.setChecked(on)
            c.clicked.connect(lambda _=False, x=sid: self.pick_source(x if len(self.enabled()) > 1 else None))
            sources.append(c)
        web = []
        for s in self.app.data.web_searches:
            c = w.chip(f"{s.name} ↗", checkable=False)
            c.setToolTip("Ouvre la recherche dans le navigateur")
            c.clicked.connect(lambda _=False, x=s: self._search_web(x))
            web.append(c)
        for title, chips in (("Mangas", sources), ("Sur le web", web)):
            if not chips:
                continue
            row = QHBoxLayout()
            name = w.label(title, "hint", wrap=False)
            name.setFixedSize(84, chips[0].sizeHint().height())
            row.addWidget(name, 0, Qt.AlignmentFlag.AlignTop)
            box = QWidget()
            flow = w.FlowLayout(box)
            for c in chips:
                flow.addWidget(c)
            row.addWidget(box, 1)
            self.scope_rows.addLayout(row)

    def _search_web(self, source) -> None:
        text = self.field.text().strip()
        if not text:
            self.app.notice.emit("Tape d'abord ce que tu cherches")
            self.field.setFocus()
            return
        self.window.open_in_browser(source.search_url(text))


def _toggle(values: frozenset, v: str) -> frozenset:
    return values - {v} if v in values else values | {v}


def _replace(f: SearchFilters, **changes) -> SearchFilters:
    from dataclasses import replace
    return replace(f, **changes)
