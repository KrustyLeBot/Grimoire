import json
import time

import pytest
from PySide6.QtCore import QEvent
from PySide6.QtWidgets import QApplication, QLabel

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
    titles = lambda: {lib.grid.model_.item(i).data(0x0100).title for i in range(lib.grid.count())}  # noqa: E731
    assert titles() == {"Solo Leveling", "Le Petit Prince"}  # "En cours": every kind, started or not
    assert lib.resume.isVisibleTo(lib)
    assert lib.resume_title.text() == "Solo Leveling · Chapitre 2"  # chapter 1 was read to its end
    cells = lambda: [lib.grid.model_.item(i).data(0x0100) for i in range(lib.grid.count())]  # noqa: E731
    # Last reading first, never started at the end (though added later), tagged « Nouveau ».
    assert [(c.title, c.fresh) for c in cells()] == [("Solo Leveling", False), ("Le Petit Prince", True)]
    lib.sort_title.setChecked(True)
    assert [c.title for c in cells()] == ["Le Petit Prince", "Solo Leveling"]
    lib.sort_title.setChecked(False)
    lib._filter("done")
    assert titles() == set()
    lib._filter("all")
    assert titles() == {"Solo Leveling", "Le Petit Prince"}


def test_series_opens_beside_the_home_on_a_wide_window(qapp, window):
    window.resize(1500, 900)
    window.show()
    qapp.processEvents()
    window.show_series("poseidon-scans", "solo", "Solo Leveling", None)
    assert window.stack.currentWidget() is window.home and window.home.side_key() == "poseidon-scans:solo"
    window.back()
    assert window.home.side_key() is None
    window.show_series("poseidon-scans", "solo", "Solo Leveling", None)
    window.home._tab(1)  # another tab closes the pane
    assert window.home.side_key() is None
    window.home._tab(0)
    window.resize(500, 800)
    qapp.processEvents()
    assert window.home.rail_at_bottom(), (window.width(), window.home.width())


def test_screens_open_and_close(window):
    window.show_series("poseidon-scans", "solo", "Solo Leveling", None)
    series = window.stack.currentWidget()
    assert series.list.count() == 2
    # Started: « Continuer » is on the chapter in progress, not by the details.
    assert series.read_button.isHidden() and series.continue_button is not None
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
    assert not series.read_button.isVisible()  # chapter 1 is read: the button is on chapter 2
    current = series.list.item(0).text()
    assert current.startswith("Chapitre 2") and "En cours" in current
    row = series.list.itemWidget(series.list.item(0))
    assert row is not None and series.continue_button.isVisible() and series.continue_button.text() == "Continuer"
    assert series.list.itemWidget(series.list.item(1)) is None
    series._filter("unread")
    assert series.list.count() == 1 and series.list.item(0).text().startswith("Chapitre 2")
    series._filter("downloaded")
    assert series.list.count() == 0
    window.resize(560, 800)
    qapp.processEvents()
    assert not series.divider.isVisible()
    window.back()


def test_every_screen_at_every_width(qapp, window):
    """Phone-narrow, side pane, two columns…: opening and closing the screens never raises."""
    import sys
    import traceback
    errors = []
    old = sys.excepthook
    sys.excepthook = lambda *a: errors.append("".join(traceback.format_exception(*a)))
    try:
        window.show()
        for size in ((1500, 900), (480, 860), (1000, 700), (1300, 800), (700, 900)):
            window.resize(*size)
            qapp.processEvents()
            for t in range(3):
                window.home._tab(t)
                qapp.processEvents()
            window.home._tab(0)
            window.show_series("poseidon-scans", "solo", "Solo Leveling", None)
            for other in ((480, 860), (1500, 900), (900, 700)):
                window.resize(*other)
                qapp.processEvents()
            screen = window.stack.currentWidget()
            if hasattr(screen, "_filter"):
                screen._filter("unread")
                screen._filter("all")
            window.back()
            window.back()
            for show in (lambda: window.show_book("isbn-9782070612758"), window.show_settings, window.show_history,
                         window.home.library._resume):
                show()
                window.resize(480, 860)
                qapp.processEvents()
                window.back()
                qapp.processEvents()
    finally:
        sys.excepthook = old
    assert not errors, errors[0]
    assert window.stack.count() == 1


def test_audiobook_import_page_player_and_audible(qapp, window, tmp_path):
    import shutil

    from conftest import FIXTURES
    from grimoire_win.ui import audio_screens

    src = tmp_path / "Le Livre Test.m4b"
    shutil.copy(FIXTURES / "audio" / "test.m4b", src)
    window.app.config.audio_folder = str(tmp_path / "audiobooks")
    book_id = audio_screens.import_file(window, src)
    assert book_id and window.app.audio.path_of(book_id) == src
    item = window.app.data.item(f"audio:{book_id}")
    assert item.kind is Kind.AUDIOBOOK and len(item.audio.chapters) == 2
    lib = window.home.library
    lib._filter("all")
    titles = {lib.grid.model_.item(i).data(0x0100).title for i in range(lib.grid.count())}
    assert "Le Livre Test" in titles
    window.show_audiobook(book_id)
    qapp.processEvents()
    # Playing: the position goes to the synced progress, the bar shows the book.
    window.app.player.play(book_id, src)
    for _ in range(40):
        qapp.processEvents()
        time.sleep(0.05)
    window.app.player.seek(1600)
    window.app.player.save(persist=True)
    last = window.app.data.progress_of(f"audio:{book_id}").last
    assert last is not None and last.chapter == "1" and last.chapter_name == "Chapitre 1"
    assert not window.player_bar.isHidden()
    window.player_bar.render()
    window.app.player.stop()
    assert window.player_bar.isHidden()
    window.show_audible()
    qapp.processEvents()
    assert isinstance(window.stack.currentWidget(), audio_screens.AudibleScreen)
    # Signed in: each book says whether it is bought or borrowed (Audible Plus), and the chips sort them.
    from grimoire_win.audio import audible as audible_api
    screen = window.stack.currentWidget()
    screen.app.audible_account = lambda: audible_api.Account("fr", "t", "k", "a", "r", "s", "d", "c", "Jo")
    screen.books = [audible_api.AudibleBook("B1", "Acheté"), audible_api.AudibleBook("B2", "Emprunté", temporary=True, until="2027-03-01")]
    screen.loading = True  # no network
    screen.render()
    tags = [lab.text() for lab in screen.findChildren(QLabel) if lab.objectName() in ("owned", "borrowed")]
    assert tags == ["Acheté · définitif", "Audible Plus · temporaire, jusqu'au 01/03/2027"]
    screen._kind("plus")
    qapp.sendPostedEvents(None, QEvent.Type.DeferredDelete)
    tags = [lab.text() for lab in screen.findChildren(QLabel) if lab.objectName() in ("owned", "borrowed")]
    assert tags == ["Audible Plus · temporaire, jusqu'au 01/03/2027"]
    del screen.app.audible_account
    window.back()


def test_web_searches_are_in_sight_and_sources_in_the_filters(qapp, window, monkeypatch):
    from PySide6.QtWidgets import QPushButton
    from grimoire_win.core import ops
    from grimoire_win.core.model import WEB_DEFAULT, SourceConfig
    tab = window.home.search
    web = lambda: tab.web_row.itemAt(1).widget().findChildren(QPushButton) if tab.web_row.count() else []  # noqa: E731

    def sources():
        qapp.sendPostedEvents(None, QEvent.Type.DeferredDelete)
        boxes = [tab.panel_body.itemAt(i).widget() for i in range(tab.panel_body.count())]
        title = next(i for i, x in enumerate(boxes) if isinstance(x, QLabel) and x.text() == "SOURCES")
        return boxes[title + 1].findChildren(QPushButton)
    only = window.app.data.readable[0]
    assert [(c.text(), c.isChecked()) for c in sources()] == [(only.name, True)]
    assert [c.text() for c in web()] == ["Z-Library ↗"]  # a fresh install has it

    opened, told = [], []
    monkeypatch.setattr(window, "open_in_browser", opened.append)
    window.app.notice.connect(told.append)
    web()[0].click()
    assert not opened and told  # nothing typed yet
    tab.field.setText("le petit")
    web()[0].click()
    assert opened == [WEB_DEFAULT.search_url("le petit")]

    asked = []
    monkeypatch.setattr(tab.lister, "reset", asked.append)
    window.app.store.update(ops.save_source(SourceConfig("other", only.type, "Autre", "https://o")))
    assert [(c.text(), c.isChecked()) for c in sources()] == [("Toutes", True), (only.name, False), ("Autre", False)]
    sources()[2].click()
    assert tab.source == "other" and asked == [["other"]] and "Autre" in tab.field.placeholderText()
    window.app.store.update(ops.remove_source(WEB_DEFAULT.id))
    assert not web()
