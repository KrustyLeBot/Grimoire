import json
import time

import pytest
from PySide6.QtWidgets import QApplication

from grimoire_win.config import Config
from grimoire_win.context import App
from grimoire_win.core.model import ChapterInfo, Kind, SeriesDetails


@pytest.fixture(scope="module")
def qapp():
    return QApplication.instance() or QApplication([])


@pytest.fixture
def window(qapp, tmp_path):
    from grimoire_win.ui.main_window import MainWindow
    work, private = tmp_path / "work", tmp_path / "private"
    work.mkdir()
    (work / "library.json").write_text(json.dumps({"format_version": 1, "items": [
        {"source": "poseidon-scans", "slug": "solo", "title": "Solo Leveling", "kind": "webtoon", "added": 5},
        {"source": "files", "slug": "isbn-9782070612758", "title": "Le Petit Prince", "kind": "novel", "added": 6}]}))
    (work / "progress.json").write_text(json.dumps({"format_version": 1, "series": {
        "poseidon-scans:solo": {"read": {"1": 1}, "pages": {}, "last": {"chapter": "1", "name": "Chapitre 1", "page": 3, "pages": 4,
                                                                     "at": int(time.time() * 1000)}}}}))
    config = Config("GrimoireWindowsTest")
    app = App(config, work, private)
    app.cache.save("poseidon-scans", SeriesDetails("solo", "Solo Leveling", kind=Kind.WEBTOON, chapters=(
        ChapterInfo("2", "Chapitre 2", 2, 0), ChapterInfo("1", "Chapitre 1", 1, 0))))
    w = MainWindow(app)
    yield w
    w.close()


def test_library_shows_series_and_books(window):
    lib = window.home.library
    titles = lambda: [lib.grid.model_.item(i).data(0x0100).title for i in range(lib.grid.count())]  # noqa: E731
    assert titles() == ["Solo Leveling"]  # first shelf with something: Webtoons, "En cours"
    assert lib.resume.isVisibleTo(lib)
    lib._shelf(Kind.NOVEL)
    assert titles() == []  # the book is not started
    lib._filter("unread")
    assert titles() == ["Le Petit Prince"]
    lib._filter("all")
    lib._shelf(Kind.MANGA)
    assert titles() == []


def test_series_opens_beside_the_home_on_a_wide_window(qapp, window):
    window.resize(1500, 900)
    window.show()
    qapp.processEvents()
    window.show_series("poseidon-scans", "solo", "Solo Leveling", None)
    assert window.stack.currentWidget() is window.home and window.home.side_key() == "poseidon-scans:solo"
    window.back()
    assert window.home.side_key() is None
    window.resize(500, 800)
    qapp.processEvents()
    assert window.home.rail_at_bottom(), (window.width(), window.home.width())


def test_screens_open_and_close(window):
    window.show_series("poseidon-scans", "solo", "Solo Leveling", None)
    series = window.stack.currentWidget()
    assert series.list.count() == 2 and "Lire la suite" in series.read_button.text()
    series.list.item(0).setSelected(True)
    series._mark_selected()
    assert window.app.data.progress_of("poseidon-scans:solo").read_ids.keys() == {"1", "2"}
    window.back()
    window.show_book("isbn-9782070612758")
    window.back()
    window.show_settings()
    window.back()
    window.show_history()
    window.back()
    window.show_sources()
    window.show_source("poseidon-scans")
    window.back()
    from grimoire_win.core import ops
    from grimoire_win.core.model import SourceConfig
    window.app.store.update(ops.save_source(SourceConfig("web", "web", "Site", "https://s/{q}")))
    window.show_source("web")
    window.back()
    window.back()
    assert window.stack.currentWidget() is window.home
    assert [s.id for s in window.home.search.enabled()] == ["poseidon-scans"]


def test_marks_reach_the_file(window):
    from grimoire_win.core import ops
    window.app.store.update(ops.mark_read("poseidon-scans:solo", ["2"]))
    saved = json.loads((window.app.store.root / "progress.json").read_text())
    assert "2" in saved["series"]["poseidon-scans:solo"]["read"]


def _wait(qapp, condition, seconds=5.0):
    end = time.time() + seconds
    while not condition() and time.time() < end:
        qapp.processEvents()
        time.sleep(0.01)
    assert condition()


def test_an_opened_book_moves_into_the_folder(qapp, window, tmp_path):
    from tests.test_books import CONTAINER, NAV, OPF3, make_epub
    outside = tmp_path / "Téléchargements"
    outside.mkdir()
    epub = make_epub(outside, {"META-INF/container.xml": CONTAINER, "OEBPS/content.opf": OPF3, "OEBPS/nav.xhtml": NAV,
                               "OEBPS/Text/chap 1.xhtml": "<html/>", "OEBPS/Text/chap2.xhtml": "<html/>"})
    window.ctrl.import_book(epub, move=True)
    item = lambda: window.app.data.item("files:isbn-9782070612758")  # noqa: E731
    _wait(qapp, lambda: item() is not None and item().file is not None)
    assert not epub.exists()
    assert (window.app.store.root / "books" / item().file).exists()
    assert "isbn-9782070612758" in window.app.books.present()
    saved = json.loads((window.app.store.root / "library.json").read_text(encoding="utf-8"))
    assert window.app.store.error is None, window.app.store.error
    assert any(i.get("file") == item().file for i in saved["items"]), (item(), saved["items"])


def test_a_typed_isbn_is_kept_and_checked(window):
    window.show_book("isbn-9782070612758")
    assert not window.ctrl.set_book_isbn("isbn-9782070612758", "123")
    assert window.ctrl.set_book_isbn("isbn-9782070612758", "0-306-40615-2")
    assert window.app.data.item("files:isbn-9782070612758").isbn == "9780306406157"
    window.stack.currentWidget().render()
    assert window.ctrl.set_book_isbn("isbn-9782070612758", " ")
    assert window.app.data.item("files:isbn-9782070612758").isbn is None
    window.back()


def test_discover_by_genre(window):
    from grimoire_win.core.model import Genre
    tab = window.home.discover
    tab.genres["poseidon-scans"] = (Genre("action", "Action"),)
    tab._genre(Genre("action", "Action"))
    assert tab.scope() == ["poseidon-scans"] and tab.tabs.tabText(tab.tabs.count() - 1) == "Genres : Action ▾"
    tab._genre(Genre("autre", "Autre"))
    assert tab.scope() == []
    tab._feed("latest")
    assert tab.genre is None and tab.scope() == ["poseidon-scans"]
    tab.lister.clear()


def test_series_in_two_columns_and_chapter_filters(qapp, window):
    window.resize(1000, 800)
    window.show()
    window.show_series("poseidon-scans", "solo", "Solo Leveling", None)
    qapp.processEvents()
    series = window.stack.currentWidget()
    assert series.divider.isVisible()  # wide: details on the left, chapters on the right
    assert series.read_button.text() == "Lire la suite · Chapitre 2"  # chapter 1 is read
    current = series.list.item(0).text()
    assert current.startswith("Chapitre 2") and "En cours" in current
    series._filter("unread")
    assert series.list.count() == 1 and series.list.item(0).text().startswith("Chapitre 2")
    series._filter("downloaded")
    assert series.list.count() == 0
    window.resize(560, 800)
    qapp.processEvents()
    assert not series.divider.isVisible()
    window.back()
