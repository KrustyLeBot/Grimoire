"""Building blocks shared by the screens: cover grid, chips, cards, banners, top bar."""
from __future__ import annotations

from dataclasses import dataclass
from typing import Callable

from PySide6.QtCore import QModelIndex, QRect, QRectF, QSize, Qt, Signal
from PySide6.QtGui import QColor, QFont, QPainter, QPainterPath, QPen, QStandardItem, QStandardItemModel
from PySide6.QtWidgets import (QAbstractItemView, QFrame, QHBoxLayout, QLabel, QLayout, QListView, QPushButton, QStyle,
                               QStyledItemDelegate, QToolButton, QVBoxLayout, QWidget)

from . import icons, theme

CELL_W, COVER_H, TEXT_H = 140, 200, 50


@dataclass
class Cell:
    key: str
    title: str
    cover: str | None
    source: str
    subtitle: str | None = None
    badge: str | None = None
    enabled: bool = True
    payload: object = None
    progress: float | None = None  # reading progress, 0–1, as a thin bar under the text
    selected: bool = False  # the series shown next to the grid
    fresh: bool = False  # tagged « Nouveau » (in the library: not started yet)


class _Delegate(QStyledItemDelegate):
    def __init__(self, grid: "CoverGrid"):
        super().__init__(grid)
        self.grid = grid

    def sizeHint(self, option, index) -> QSize:
        return QSize(CELL_W + 12, COVER_H + TEXT_H + 14)

    def paint(self, painter: QPainter, option, index: QModelIndex) -> None:
        cell: Cell = index.data(Qt.ItemDataRole.UserRole)
        s = theme.scheme()
        painter.save()
        painter.setRenderHint(QPainter.RenderHint.Antialiasing)
        if not cell.enabled:
            painter.setOpacity(0.38)
        r = QRect(option.rect.x() + 6, option.rect.y() + 6, CELL_W, COVER_H)
        path = QPainterPath()
        path.addRoundedRect(QRectF(r), 12, 12)
        painter.setClipPath(path)
        painter.fillRect(r, QColor(s.surface_highest))
        image = self.grid.image(cell)
        if image is not None:
            scaled = image.scaled(r.size() * 2, Qt.AspectRatioMode.KeepAspectRatioByExpanding, Qt.TransformationMode.SmoothTransformation)
            sx, sy = (scaled.width() - r.width() * 2) // 2, (scaled.height() - r.height() * 2) // 2
            painter.drawImage(r, scaled, QRect(sx, sy, r.width() * 2, r.height() * 2))
        else:
            icons.icon("book", s.outline, 40).paint(painter, QRect(r.center().x() - 20, r.center().y() - 20, 40, 40))
        if option.state & QStyle.StateFlag.State_MouseOver and cell.enabled:
            painter.fillRect(r, QColor(255, 255, 255, 28))
        font = QFont(painter.font())
        if cell.fresh:
            bold = QFont(font)
            bold.setBold(True)
            painter.setFont(bold)
            tag = QRect(r.x() + 6, r.y() + 6, painter.fontMetrics().horizontalAdvance("Nouveau") + 14, 20)
            painter.setPen(Qt.PenStyle.NoPen)
            painter.setBrush(QColor(s.secondary_container))
            painter.drawRoundedRect(tag, 6, 6)
            painter.setPen(QColor(s.on_secondary_container))
            painter.drawText(tag, Qt.AlignmentFlag.AlignCenter, "Nouveau")
            painter.setFont(font)
        if cell.badge:
            font.setBold(True)
            painter.setFont(font)
            bw = max(28, painter.fontMetrics().horizontalAdvance(cell.badge) + 12)
            badge = QRect(r.right() - bw - 6, r.y() + 6, bw, 20)
            painter.setPen(Qt.PenStyle.NoPen)
            painter.setBrush(QColor(s.primary))
            painter.drawRoundedRect(badge, 6, 6)
            painter.setPen(QColor(s.on_primary))
            painter.drawText(badge, Qt.AlignmentFlag.AlignCenter, cell.badge)
        painter.setClipping(False)
        if cell.selected:
            painter.setPen(QPen(QColor(s.primary), 3))
            painter.setBrush(Qt.BrushStyle.NoBrush)
            painter.drawRoundedRect(QRectF(r).adjusted(-2, -2, 2, 2), 13, 13)
        # Title, subtitle and progress under the cover (readable on any cover).
        y = r.bottom() + 5
        font.setBold(True)
        painter.setFont(font)
        painter.setPen(QColor(s.on_surface))
        title = painter.fontMetrics().elidedText(cell.title, Qt.TextElideMode.ElideRight, CELL_W - 4)
        painter.drawText(QRect(r.x() + 2, y, CELL_W - 4, 18), Qt.AlignmentFlag.AlignLeft, title)
        y += 19
        if cell.subtitle:
            font.setBold(False)
            font.setPointSizeF(font.pointSizeF() * 0.9)
            painter.setFont(font)
            painter.setPen(QColor(s.on_surface_variant))
            text = painter.fontMetrics().elidedText(cell.subtitle, Qt.TextElideMode.ElideRight, CELL_W - 4)
            painter.drawText(QRect(r.x() + 2, y, CELL_W - 4, 16), Qt.AlignmentFlag.AlignLeft, text)
        y += 18  # the subtitle's line is kept even without one: the progress bars line up
        if cell.progress is not None:
            track = QRectF(r.x() + 2, y + 3, CELL_W - 4, 3)
            painter.setPen(Qt.PenStyle.NoPen)
            painter.setBrush(QColor(s.outline_variant))
            painter.drawRoundedRect(track, 1.5, 1.5)
            painter.setBrush(QColor(s.primary))
            painter.drawRoundedRect(QRectF(track.x(), track.y(), track.width() * max(0.0, min(1.0, cell.progress)), 3), 1.5, 1.5)
        painter.restore()


class CoverGrid(QListView):
    """Covers in a grid. `opened(cell)` on click; `near_end` when scrolled close to the bottom."""
    opened = Signal(object)
    near_end = Signal()

    def __init__(self, app, parent=None):
        super().__init__(parent)
        self.app = app
        self.setViewMode(QListView.ViewMode.IconMode)
        self.setResizeMode(QListView.ResizeMode.Adjust)
        self.setMovement(QListView.Movement.Static)
        self.setUniformItemSizes(True)
        self.setSpacing(4)
        self.setMouseTracking(True)
        self.setSelectionMode(QAbstractItemView.SelectionMode.NoSelection)
        self.setVerticalScrollMode(QAbstractItemView.ScrollMode.ScrollPerPixel)
        self.verticalScrollBar().setSingleStep(24)
        self.setCursor(Qt.CursorShape.PointingHandCursor)
        self.model_ = QStandardItemModel(self)
        self.setModel(self.model_)
        self.setItemDelegate(_Delegate(self))
        self.clicked.connect(self._clicked)
        self.verticalScrollBar().valueChanged.connect(self._scrolled)
        self.app.images.loaded.connect(lambda _url: self.viewport().update())

    def image(self, cell: Cell):
        if not cell.cover:
            return None
        image = self.app.images.cached(cell.cover)
        if image is None:
            src = self.app.sources.get(cell.source)
            self.app.images.get(cell.cover, src.image_headers() if src else None, lambda _i: None)
        return image

    def set_cells(self, cells: list[Cell], keep_scroll: bool = False) -> None:
        """With keep_scroll the list stays where it was (a refresh on coming back, a progress change)."""
        bar = self.verticalScrollBar()
        position = bar.value()
        self.model_.clear()
        self.append(cells)
        if keep_scroll and position:
            self.doItemsLayout()  # the icon layout is otherwise delayed, and the bar's range with it
            bar.setValue(min(position, bar.maximum()))

    def append(self, cells: list[Cell]) -> None:
        for cell in cells:
            item = QStandardItem()
            item.setData(cell, Qt.ItemDataRole.UserRole)
            item.setEditable(False)
            self.model_.appendRow(item)

    def count(self) -> int:
        return self.model_.rowCount()

    def _clicked(self, index: QModelIndex) -> None:
        cell: Cell = index.data(Qt.ItemDataRole.UserRole)
        if cell.enabled:
            self.opened.emit(cell)

    def _scrolled(self, value: int) -> None:
        bar = self.verticalScrollBar()
        if bar.maximum() - value < 400:
            self.near_end.emit()

    def resizeEvent(self, e):
        super().resizeEvent(e)
        if self.verticalScrollBar().maximum() == 0:
            self.near_end.emit()


def chip(text: str, checkable: bool = True) -> QPushButton:
    b = QPushButton(text)
    b.setObjectName("chip")
    b.setCheckable(checkable)
    b.setCursor(Qt.CursorShape.PointingHandCursor)
    return b


def button(text: str, kind: str = "", on_click: Callable | None = None) -> QPushButton:
    b = QPushButton(text)
    if kind:
        b.setObjectName(kind)
    b.setCursor(Qt.CursorShape.PointingHandCursor)
    if on_click:
        b.clicked.connect(on_click)
    return b


def label(text: str = "", kind: str = "", wrap: bool = True) -> QLabel:
    lab = QLabel(text)
    if kind:
        lab.setObjectName(kind)
    lab.setWordWrap(wrap)
    return lab


def tool(name: str, tip: str, on_click: Callable | None = None, size: int = 22) -> QToolButton:
    b = QToolButton()
    b.setToolTip(tip)
    b.setProperty("icon_name", name)
    b.setIcon(icons.icon(name, theme.scheme().on_surface, size))
    b.setIconSize(QSize(size, size))
    b.setCursor(Qt.CursorShape.PointingHandCursor)
    if on_click:
        b.clicked.connect(on_click)
    return b


def retint(root: QWidget) -> None:
    """Gives every icon button the theme's colour again (after a theme change)."""
    for b in root.findChildren(QToolButton):
        name = b.property("icon_name")
        if name:
            b.setIcon(icons.icon(name, theme.scheme().on_surface, b.iconSize().width()))


class Card(QFrame):
    def __init__(self, parent=None):
        super().__init__(parent)
        self.setObjectName("card")
        self.body = QVBoxLayout(self)
        self.body.setContentsMargins(16, 14, 16, 14)
        self.body.setSpacing(8)


class Banner(QFrame):
    def __init__(self, text: str, title: str | None = None, error: bool = False, parent=None):
        super().__init__(parent)
        self.setObjectName("errorBanner" if error else "banner")
        row = QHBoxLayout(self)
        row.setContentsMargins(16, 10, 10, 10)
        col = QVBoxLayout()
        if title:
            t = QLabel(title)
            t.setStyleSheet("font-weight: 700;")
            col.addWidget(t)
        self.text = label(text)
        col.addWidget(self.text)
        row.addLayout(col, 1)
        self.actions = QHBoxLayout()
        row.addLayout(self.actions)

    def action(self, text: str, on_click: Callable) -> QPushButton:
        b = button(text, on_click=on_click)
        self.actions.addWidget(b)
        return b


class TopBar(QWidget):
    """Title with an optional back arrow, and actions on the right."""

    def __init__(self, title: str, on_back: Callable | None = None):
        super().__init__()
        self.row = QHBoxLayout(self)
        self.row.setContentsMargins(4, 4, 8, 4)
        if on_back:
            self.row.addWidget(tool("back", "Retour (Échap)", on_back))
        self.title = QLabel(title)
        self.title.setObjectName("title")
        self.row.addWidget(self.title, 1)

    def add(self, widget: QWidget) -> QWidget:
        self.row.addWidget(widget)
        return widget


class FlowLayout(QLayout):
    """Lays its widgets out in rows, wrapping to the next row when one is full (chips of a filter)."""

    def __init__(self, parent=None, spacing: int = 6):
        super().__init__(parent)
        self._items = []
        self._spacing = spacing
        self.setContentsMargins(0, 0, 0, 0)

    def addItem(self, item) -> None:
        self._items.append(item)

    def count(self) -> int:
        return len(self._items)

    def itemAt(self, index):
        return self._items[index] if 0 <= index < len(self._items) else None

    def takeAt(self, index):
        return self._items.pop(index) if 0 <= index < len(self._items) else None

    def expandingDirections(self):
        return Qt.Orientation(0)

    def hasHeightForWidth(self) -> bool:
        return True

    def heightForWidth(self, width: int) -> int:
        return self._layout(QRect(0, 0, width, 0), apply=False)

    def setGeometry(self, rect) -> None:
        super().setGeometry(rect)
        self._layout(rect, apply=True)

    def sizeHint(self) -> QSize:
        return self.minimumSize()

    def minimumSize(self) -> QSize:
        size = QSize()
        for item in self._items:
            size = size.expandedTo(item.minimumSize())
        return size

    def _layout(self, rect, apply: bool) -> int:
        x, y, line = rect.x(), rect.y(), 0
        for item in self._items:
            hint = item.sizeHint()
            if x + hint.width() > rect.right() + 1 and line > 0:
                x, y, line = rect.x(), y + line + self._spacing, 0
            if apply:
                item.setGeometry(QRect(x, y, hint.width(), hint.height()))
            x += hint.width() + self._spacing
            line = max(line, hint.height())
        return y + line - rect.y()


def nav_item(name: str, text: str, on_click: Callable) -> QToolButton:
    """A destination of the navigation rail (or bar): icon above its name."""
    b = QToolButton()
    b.setObjectName("navItem")
    b.setText(text)
    b.setProperty("icon_name", name)
    b.setIcon(icons.icon(name, theme.scheme().on_surface, 24))
    b.setIconSize(QSize(24, 24))
    b.setToolButtonStyle(Qt.ToolButtonStyle.ToolButtonTextUnderIcon)
    b.setCheckable(True)
    b.setCursor(Qt.CursorShape.PointingHandCursor)
    b.clicked.connect(on_click)
    return b


def segment(text: str) -> QPushButton:
    """One button of a segmented choice (the library's shelves)."""
    b = QPushButton(text)
    b.setObjectName("segment")
    b.setCheckable(True)
    b.setCursor(Qt.CursorShape.PointingHandCursor)
    return b


def display(text: str) -> QLabel:
    """A screen's big serif title."""
    return label(text, "display", wrap=False)


def clear_layout(layout) -> None:
    while layout.count():
        item = layout.takeAt(0)
        if item.widget():
            item.widget().hide()  # gone at once, even before it is deleted
            item.widget().deleteLater()
        elif item.layout():
            clear_layout(item.layout())
