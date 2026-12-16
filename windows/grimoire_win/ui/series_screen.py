"""A series: cover, details, the read / continue button and its chapters, with read marks and
downloads; several chapters can be selected (Ctrl/Shift+click) and marked or downloaded at once."""
from __future__ import annotations

from datetime import datetime

from PySide6.QtCore import QSize, Qt, QTimer, QUrl
from PySide6.QtGui import QColor, QDesktopServices, QPixmap
from PySide6.QtWidgets import (QAbstractItemView, QBoxLayout, QButtonGroup, QFrame, QHBoxLayout, QLabel, QListWidget,
                               QListWidgetItem, QMenu, QMessageBox, QScrollArea, QVBoxLayout, QWidget)

from ..core.model import ChapterInfo, series_key
from . import icons, theme
from . import widgets as w


QWIDGETSIZE_MAX = (1 << 24) - 1
CHAPTER_FILTERS = (("all", "Tous"), ("unread", "Non lus"), ("downloaded", "Téléchargés"))
WIDE = 820  # from this width, the details stay on the left and the chapters fill the right


def relative_day(at_ms: int) -> str:
    if not at_ms:
        return ""
    days = (datetime.now() - datetime.fromtimestamp(at_ms / 1000)).days
    if days <= 0:
        return "Aujourd'hui"
    if days == 1:
        return "Hier"
    if days < 7:
        return f"Il y a {days} jours"
    return datetime.fromtimestamp(at_ms / 1000).strftime("%d/%m/%Y")


class SeriesScreen(QWidget):
    def __init__(self, window, source: str, slug: str, title: str, cover: str | None):
        super().__init__()
        self.window, self.app, self.ctrl = window, window.app, window.ctrl
        self.source, self.slug, self.key = source, slug, series_key(source, slug)
        root = QVBoxLayout(self)
        root.setContentsMargins(8, 8, 8, 8)
        self.bar = w.TopBar(title, window.back)
        self.bookmark = self.bar.add(w.tool("bookmark_border", "Ajouter à la bibliothèque", self._toggle_library))
        self.bar.add(w.tool("refresh", "Actualiser", lambda: self.ctrl.load_series(source, slug, force=True)))
        self.bar.add(w.tool("more", "Plus", self._menu))
        root.addWidget(self.bar)

        # Narrow: cover beside the details, chapters below. Wide: cover and details in a column
        # on the left, chapters on the right (each scrolls on its own).
        self.body = QBoxLayout(QBoxLayout.Direction.TopToBottom)
        self.body.setSpacing(12)
        self.left = QWidget()
        left_layout = QVBoxLayout(self.left)
        left_layout.setContentsMargins(0, 0, 0, 0)
        header = QBoxLayout(QBoxLayout.Direction.LeftToRight)
        self.header = header
        self.cover = QLabel()
        self.cover.setFixedSize(150, 214)
        self.cover.setStyleSheet(f"background: {theme.scheme().surface_highest}; border-radius: 12px;")
        header.addWidget(self.cover, 0, Qt.AlignmentFlag.AlignTop)
        info = QVBoxLayout()
        self.title = w.label(title, "heading")
        self.meta = w.label("", "hint")
        self.description = w.label("")
        self.description.setTextInteractionFlags(Qt.TextInteractionFlag.TextSelectableByMouse)
        self.status = w.label("", "hint")
        info.addWidget(self.title)
        info.addWidget(self.meta)
        info.addWidget(self.description)
        info.addStretch(1)
        info.addWidget(self.status)
        self.read_button = w.button("Lire", "primary", self._read_next)
        info.addWidget(self.read_button, 0, Qt.AlignmentFlag.AlignLeft)
        header.addLayout(info, 1)
        left_layout.addLayout(header)
        left_layout.addStretch(1)  # wide: the details stay together at the top of the column
        self.left_scroll = QScrollArea()  # a long description scrolls rather than stretching the window
        self.left_scroll.setWidgetResizable(True)
        self.left_scroll.setFrameShape(QFrame.Shape.NoFrame)
        self.left_scroll.setHorizontalScrollBarPolicy(Qt.ScrollBarPolicy.ScrollBarAlwaysOff)
        self.left_scroll.setWidget(self.left)
        self.body.addWidget(self.left_scroll)
        self.divider = QFrame()
        self.divider.setFrameShape(QFrame.Shape.VLine)
        self.divider.setObjectName("divider")
        self.divider.hide()
        self.body.addWidget(self.divider)
        right = QVBoxLayout()
        right.setContentsMargins(0, 0, 0, 0)

        # Always in sight above the list: how many chapters, and the newest one, with a jump to
        # either end of the reading (the list opens on the chapter in progress).
        count_row = QHBoxLayout()
        self.count = w.label("", "section")
        count_row.addWidget(self.count, 1)
        self.to_current = w.button("Chapitre en cours", "outlined", lambda: self._scroll_to_current(center=True))
        self.to_latest = w.button("Dernier chapitre", "outlined", lambda: self.list.scrollToTop())
        count_row.addWidget(self.to_current)
        count_row.addWidget(self.to_latest)
        right.addLayout(count_row)
        chips = QHBoxLayout()
        self.chapter_filter = "all"
        self.filter_group = QButtonGroup(self)
        self.filter_chips = {}
        for fid, text in CHAPTER_FILTERS:
            c = w.chip(text)
            c.setChecked(fid == self.chapter_filter)
            c.clicked.connect(lambda _=False, x=fid: self._filter(x))
            self.filter_group.addButton(c)
            self.filter_chips[fid] = c
            chips.addWidget(c)
        chips.addStretch()
        right.addLayout(chips)
        self._centered = False
        self.list = QListWidget()
        self.list.setSelectionMode(QAbstractItemView.SelectionMode.ExtendedSelection)
        self.list.itemDoubleClicked.connect(self._open_item)
        self.list.itemSelectionChanged.connect(self._selection)
        self.list.setIconSize(QSize(18, 18))
        right.addWidget(self.list, 1)

        # What to do with the selection: names next to the icons, so the two "read" marks are clear.
        self.actions = w.Card()
        row = QHBoxLayout()
        self.selected_label = w.label("", wrap=False)
        row.addWidget(self.selected_label)
        row.addStretch()
        for name, text, fn in (("check", "Lu", self._mark_selected), ("done_all", "Lus jusqu'ici", self._mark_up_to),
                               ("remove_done", "Non lu", self._unmark_selected), ("download", "Télécharger", self._download_selected)):
            b = w.button(text, "action", fn)
            b.setIcon(icons.icon(name, theme.scheme().on_secondary_container, 18))
            row.addWidget(b)
        self.actions.body.addLayout(row)
        self.actions.hide()
        right.addWidget(self.actions)
        self.body.addLayout(right, 1)
        root.addLayout(self.body, 1)
        self._wide = None

        self.continue_button = None  # on the chapter in progress, once there is one
        self.ctrl.series_changed.connect(self._changed)
        self.app.data_changed.connect(self.render)
        self.app.downloads.changed.connect(self.render)
        if cover:
            self._cover(cover)
        self.ctrl.load_series(source, slug)
        self.render()

    @property
    def details(self):
        return self.ctrl.view(self.source, self.slug).details

    def _cover(self, url: str) -> None:
        src = self.app.sources.get(self.source)

        def show(image):
            try:
                if image is not None and not self.cover.isHidden():
                    pix = QPixmap.fromImage(image).scaled(self.cover.size() * 2, Qt.AspectRatioMode.KeepAspectRatioByExpanding,
                                                          Qt.TransformationMode.SmoothTransformation)
                    pix.setDevicePixelRatio(2)
                    self.cover.setPixmap(pix)
            except RuntimeError:
                pass  # the screen was closed while the cover loaded
        self.app.images.get(url, src.image_headers() if src else None, show)

    def _changed(self, key: str) -> None:
        if key == self.key:
            if self.details and self.details.cover:
                self._cover(self.details.cover)
            self.render()

    def render(self) -> None:
        view = self.ctrl.view(self.source, self.slug)
        d = view.details
        in_library = self.ctrl.in_library(self.source, self.slug)
        self.bookmark.setProperty("icon_name", "bookmark" if in_library else "bookmark_border")
        self.bookmark.setIcon(icons.icon("bookmark" if in_library else "bookmark_border", theme.scheme().on_surface, 22))
        self.bookmark.setToolTip("Retirer de la bibliothèque" if in_library else "Ajouter à la bibliothèque")
        self.status.setText("Chargement…" if view.loading else (f"Mise à jour impossible : {view.error}" if view.error else ""))
        if d is None:
            self.read_button.setEnabled(False)
            self.count.setText("")
            return
        self.title.setText(d.title)
        self.bar.title.setText(d.title)
        source_name = next((s.name for s in self.app.data.sources if s.id == self.source), self.source)
        people = " · ".join(dict.fromkeys(x for x in (d.author, d.artist) if x))
        self.meta.setText(" · ".join(x for x in (people, d.status, ", ".join(d.genres), source_name) if x))
        self.description.setText(d.description or "")
        p = self.ctrl.progress(self.key)
        read = p.read_ids
        nxt = self.ctrl.next_to_read(self.source, d)
        self.read_button.setEnabled(nxt is not None)
        if nxt:
            resume = p.last is not None and p.last.chapter == nxt.id
            page = f" · p. {p.last.page + 1}" if resume and p.last.pages else ""
            self.read_button.setText(f"{'Continuer' if resume else 'Lire' if not read else 'Lire la suite'} · {nxt.name}{page}")
        latest = max(d.chapters, key=lambda c: c.number, default=None)
        n_read = sum(1 for c in d.chapters if c.id in read)
        self.count.setText(f"{len(d.chapters)} chapitres · {n_read} lus"
                           + (f" · dernier : {latest.name}" if latest else ""))
        downloaded = {c.id for c in d.chapters if self.app.downloads.is_done(self.source, self.slug, c.id)}
        for fid, text in CHAPTER_FILTERS:
            n = {"all": len(d.chapters), "unread": len(d.chapters) - n_read, "downloaded": len(downloaded)}[fid]
            self.filter_chips[fid].setText(f"{text} · {n}")
        started = bool(read) or p.last is not None
        self.to_current.setVisible(started and nxt is not None)
        # Once a series is started, « Continuer » sits on the chapter in progress, in the list;
        # the button by the details is only for the first reading.
        self.read_button.setVisible(nxt is not None and not started)
        self.continue_button = None
        selected = {i.data(Qt.ItemDataRole.UserRole).id for i in self.list.selectedItems()}
        scroll = self.list.verticalScrollBar().value()
        self.list.blockSignals(True)
        self.list.clear()
        s = theme.scheme()
        keep = {"all": lambda c: True, "unread": lambda c: c.id not in read,
                "downloaded": lambda c: c.id in downloaded}[self.chapter_filter]
        current = nxt.id if nxt is not None and started else None
        for c in (c for c in d.chapters if keep(c)):
            done = c.id in downloaded
            running = self.app.downloads.running.get(f"{self.source}:{self.slug.replace('/', '_')}:{c.id}")
            parts = [relative_day(c.date)]
            page = p.page_of.get(c.id)
            if c.id == current:
                pages = p.last.pages if p.last is not None and p.last.chapter == c.id else 0
                at = page if page is not None else (p.last.page if pages else None)
                parts.insert(0, "En cours" + (f" · page {at + 1} / {pages}" if at is not None and pages
                                              else f" · page {at + 1}" if at is not None else ""))
            elif page is not None and c.id not in read:
                parts.append(f"page {page + 1}")
            if running is not None:
                parts.append("en attente" if running < 0 else f"téléchargement {int(running * 100)} %")
            elif done:
                parts.append("téléchargé")
            text = c.name + ("   —   " + " · ".join(x for x in parts if x) if any(parts) else "")
            item = QListWidgetItem(text)
            item.setSizeHint(QSize(0, 44 if c.id == current else 34))
            item.setData(Qt.ItemDataRole.UserRole, c)
            icon = "check" if c.id in read else "download_done" if done else None
            if icon:
                item.setIcon(icons.icon(icon, s.outline if c.id in read else s.primary, 18))
            if c.id in read or c.locked:
                item.setForeground(Qt.GlobalColor.gray)
            else:  # unread: in bold, as the dot of the mobile app
                font = item.font()
                font.setBold(True)
                item.setFont(font)
            if c.id == current:
                tint = QColor(s.primary_container)
                tint.setAlpha(140)
                item.setBackground(tint)
            if c.locked:
                item.setFlags(item.flags() & ~Qt.ItemFlag.ItemIsEnabled)
            self.list.addItem(item)
            if c.id == current and not c.locked:
                self.list.setItemWidget(item, self._continue_row(c))
            if c.id in selected:
                item.setSelected(True)
        self.list.blockSignals(False)
        self.list.verticalScrollBar().setValue(scroll)
        if not self._centered and d.chapters:
            # A series being read opens on its current chapter rather than on the newest.
            self._centered = True
            if started:  # once the list has its size (the screen is being opened)
                QTimer.singleShot(0, lambda: self._scroll_to_current(center=True))
        self._selection()
        if self._wide is not None:
            self._fit()  # the description may have arrived

    def _continue_row(self, c: ChapterInfo) -> QWidget:
        """« Continuer » at the right end of the chapter in progress; the rest of the row lets the
        clicks through to the list, which still draws the chapter's text."""
        row = QWidget()
        row.setAttribute(Qt.WidgetAttribute.WA_TranslucentBackground)
        lay = QHBoxLayout(row)
        lay.setContentsMargins(0, 0, 8, 0)
        lay.addStretch(1)
        b = w.button("Continuer", "primary", lambda: self._read(c))
        b.setIcon(icons.icon("play", theme.scheme().on_primary, 16))
        b.setFixedHeight(32)
        lay.addWidget(b)
        self.continue_button = b
        return row

    def _filter(self, f: str) -> None:
        self.chapter_filter = f
        self.list.clearSelection()
        self.render()
        self.list.scrollToTop()

    def resizeEvent(self, e):
        super().resizeEvent(e)
        self._fit()

    def _fit(self) -> None:
        wide = self.width() >= WIDE
        if wide != self._wide:
            self._wide = wide
            self.body.setDirection(QBoxLayout.Direction.LeftToRight if wide else QBoxLayout.Direction.TopToBottom)
            self.header.setDirection(QBoxLayout.Direction.TopToBottom if wide else QBoxLayout.Direction.LeftToRight)
            self.divider.setVisible(wide)
            if wide:
                self.cover.setFixedSize(200, 285)
                self.header.setAlignment(self.cover, Qt.AlignmentFlag.AlignLeft)
                self.left_scroll.setMinimumHeight(0)
                self.left_scroll.setMaximumHeight(QWIDGETSIZE_MAX)
            else:
                self.cover.setFixedSize(150, 214)
                self.header.setAlignment(self.cover, Qt.AlignmentFlag.AlignTop)
                self.left_scroll.setMinimumWidth(0)
                self.left_scroll.setMaximumWidth(QWIDGETSIZE_MAX)
            if self.details and self.details.cover:
                self._cover(self.details.cover)
        if wide:
            self.left_scroll.setFixedWidth(min(380, max(300, self.width() // 3)))
        else:  # the details as tall as they need, up to half the height (then they scroll)
            self.left_scroll.setFixedHeight(min(self.left.sizeHint().height(), max(230, self.height() // 2)))

    def _scroll_to_current(self, center: bool) -> None:
        try:
            d = self.details
            nxt = self.ctrl.next_to_read(self.source, d) if d else None
            for i in range(self.list.count()):
                item = self.list.item(i)
                if nxt is not None and item.data(Qt.ItemDataRole.UserRole).id == nxt.id:
                    self.list.scrollToItem(item, QAbstractItemView.ScrollHint.PositionAtCenter if center
                                           else QAbstractItemView.ScrollHint.EnsureVisible)
                    return
        except RuntimeError:
            pass  # the screen was closed meanwhile

    # ---- actions ----

    def _toggle_library(self) -> None:
        if self.details:
            self.ctrl.toggle_library(self.source, self.details)

    def _read_next(self) -> None:
        if self.details:
            nxt = self.ctrl.next_to_read(self.source, self.details)
            if nxt:
                self._read(nxt)

    def _read(self, c: ChapterInfo) -> None:
        self.ctrl.add_to_library(self.source, self.details)
        self.window.show_reader(self.source, self.details, c.id)

    def _open_item(self, item: QListWidgetItem) -> None:
        c = item.data(Qt.ItemDataRole.UserRole)
        if not c.locked:
            self._read(c)

    def _selected(self) -> list[ChapterInfo]:
        return [i.data(Qt.ItemDataRole.UserRole) for i in self.list.selectedItems()]

    def _selection(self) -> None:
        n = len(self.list.selectedItems())
        self.actions.setVisible(n > 0)
        self.selected_label.setText("1 chapitre" if n == 1 else f"{n} chapitres")

    def _mark_selected(self) -> None:
        self.ctrl.mark_read(self.source, self.slug, [c.id for c in self._selected()])
        self.list.clearSelection()

    def _mark_up_to(self) -> None:
        """Every chapter up to the newest one selected."""
        sel = self._selected()
        if sel and self.details:
            top = max(c.number for c in sel)
            self.ctrl.mark_read(self.source, self.slug, [c.id for c in self.details.chapters if c.number <= top])
        self.list.clearSelection()

    def _unmark_selected(self) -> None:
        self.ctrl.mark_unread(self.source, self.slug, [c.id for c in self._selected()])
        self.list.clearSelection()

    def _download_selected(self) -> None:
        self.app.downloads.enqueue(self.source, self.slug, sorted(self._selected(), key=lambda c: c.number))
        self.list.clearSelection()

    def _menu(self) -> None:
        d = self.details
        menu = QMenu(self)
        if d:
            read = self.ctrl.progress(self.key).read_ids
            menu.addAction("Tout marquer comme lu", lambda: self.ctrl.mark_read(self.source, self.slug, [c.id for c in d.chapters]))
            menu.addAction("Réinitialiser la lecture", self._reset_reading)
            menu.addAction("Télécharger les non lus", lambda: self.app.downloads.enqueue(
                self.source, self.slug, sorted((c for c in d.chapters if c.id not in read), key=lambda c: c.number)))
        menu.addAction("Supprimer les téléchargements", self._delete_downloads)
        src = self.app.sources.get(self.source)
        if src:
            menu.addAction("Ouvrir sur le site", lambda: QDesktopServices.openUrl(QUrl(src.series_url(self.slug))))
        menu.exec(self.cursor().pos())

    def _reset_reading(self) -> None:
        if QMessageBox.question(self, "Réinitialiser la lecture ?",
                                "Tous les chapitres redeviennent non lus et la position de lecture est oubliée.") == QMessageBox.StandardButton.Yes:
            self.ctrl.reset_reading(self.source, self.slug)

    def _delete_downloads(self) -> None:
        if QMessageBox.question(self, "Supprimer les téléchargements ?",
                                "Les chapitres téléchargés de cette série sont effacés de cet ordinateur.") == QMessageBox.StandardButton.Yes:
            self.app.downloads.delete_series(self.source, self.slug)
