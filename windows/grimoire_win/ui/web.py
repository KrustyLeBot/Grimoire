"""A website inside Grimoire: a source's login (web searches and download pages open in the default browser).
One persistent profile: logins survive restarts, and its cookies feed the app's HTTP client (an
anti-bot page or a premium login passed here works for the sources too). The windows a site opens (a
login with Google or Apple, a "connect" button, a link for a new tab) open as windows of their own, in
the same profile, and close when the site closes them. A file the site offers is downloaded by the web
engine itself (with the site's session), then imported with its link and page."""
from __future__ import annotations

import tempfile
from pathlib import Path

from PySide6.QtCore import Qt, QUrl
from PySide6.QtGui import QDesktopServices
from PySide6.QtWebEngineCore import QWebEngineDownloadRequest, QWebEnginePage, QWebEngineProfile
from PySide6.QtWebEngineWidgets import QWebEngineView
from PySide6.QtWidgets import QProgressBar, QVBoxLayout, QWidget

from ..sources.http import USER_AGENT
from . import widgets as w

_profile: QWebEngineProfile | None = None


def profile(app) -> QWebEngineProfile:
    global _profile
    if _profile is None:
        _profile = QWebEngineProfile("grimoire", app)
        _profile.setPersistentStoragePath(str(app.private / "web"))
        _profile.setPersistentCookiesPolicy(QWebEngineProfile.PersistentCookiesPolicy.ForcePersistentCookies)
        _profile.setHttpUserAgent(USER_AGENT)
        store = _profile.cookieStore()
        store.cookieAdded.connect(lambda c: app.http.add_cookie(
            bytes(c.name()).decode(), bytes(c.value()).decode(), c.domain(), c.path()))
        store.loadAllCookies()
    return _profile


class _Page(QWebEnginePage):
    """A page whose new windows are allowed: each opens in a popup window (see WebScreen.popup)."""

    def __init__(self, prof: QWebEngineProfile, parent, screen: "WebScreen"):
        super().__init__(prof, parent)
        self.screen = screen

    def createWindow(self, kind):  # noqa: N802 - Qt's name
        return self.screen.popup(kind)


class WebScreen(QWidget):
    def __init__(self, window, url: str, title: str):
        super().__init__()
        self.window, self.app, self.ctrl = window, window.app, window.ctrl
        root = QVBoxLayout(self)
        root.setContentsMargins(8, 8, 8, 0)
        self.bar = w.TopBar(title, window.back)
        self.bar.add(w.tool("chevron_left", "Page précédente", lambda: self.view.back()))
        self.bar.add(w.tool("refresh", "Recharger", lambda: self.view.reload()))
        self.bar.add(w.tool("open_in_new", "Ouvrir dans le navigateur", lambda: QDesktopServices.openUrl(self.view.url())))
        root.addWidget(self.bar)
        self.progress = QProgressBar()
        self.progress.setTextVisible(False)
        self.progress.setFixedHeight(3)
        root.addWidget(self.progress)
        self.view = QWebEngineView()
        self.view.setPage(_Page(profile(self.app), self.view, self))
        self.view.titleChanged.connect(lambda t: self.bar.title.setText(t or title))
        self.view.loadProgress.connect(lambda p: (self.progress.setValue(p), self.progress.setVisible(p < 100)))
        root.addWidget(self.view, 1)
        self._downloads = []
        self._popups: list[QWebEngineView] = []
        profile(self.app).downloadRequested.connect(self._download)
        self.view.setUrl(QUrl(url))

    def popup(self, kind) -> QWebEnginePage:
        """A window the site opened: it keeps its link to the page (window.opener), so a login popup can
        hand its result back, then close itself."""
        view = QWebEngineView()
        view.setAttribute(Qt.WidgetAttribute.WA_DeleteOnClose)
        view.setWindowFlag(Qt.WindowType.Window)
        view.setWindowIcon(self.window.windowIcon())
        page = _Page(profile(self.app), view, self)
        view.setPage(page)
        page.windowCloseRequested.connect(view.close)
        view.titleChanged.connect(lambda t: view.setWindowTitle(t or "Grimoire"))
        if kind == QWebEnginePage.WebWindowType.WebDialog:
            view.resize(520, 720)
        else:
            view.resize(1000, 760)
        self._popups.append(view)
        view.destroyed.connect(lambda *_: self._popups.remove(view) if view in self._popups else None)
        view.show()
        return page

    def _download(self, d: QWebEngineDownloadRequest) -> None:
        if not self.isVisible():
            return
        name = d.downloadFileName() or "livre.epub"
        if not (name.lower().endswith(".epub") or d.mimeType() == "application/epub+zip"):
            self.app.notice.emit("Ce site propose un autre format qu'un EPUB : Grimoire ne lit que les EPUB")
            d.cancel()
            return
        page = self.view.url().toString()
        d.setDownloadDirectory(tempfile.mkdtemp(prefix="grimoire-"))
        d.setDownloadFileName(name if name.lower().endswith(".epub") else name + ".epub")
        self._downloads.append(d)
        self.app.notice.emit("Téléchargement du livre…")

        def changed():
            if d.state() == QWebEngineDownloadRequest.DownloadState.DownloadCompleted:
                self.ctrl.import_book(Path(d.downloadDirectory()) / d.downloadFileName(), link=d.url().toString(),
                                      page=page, delete_after=True)
            elif d.state() in (QWebEngineDownloadRequest.DownloadState.DownloadCancelled,
                               QWebEngineDownloadRequest.DownloadState.DownloadInterrupted):
                self.app.notice.emit(f"Téléchargement interrompu : {d.interruptReasonString()}")
        d.stateChanged.connect(lambda _s: changed())
        d.accept()

    def closing(self) -> None:
        for view in list(self._popups):
            view.close()
        try:
            profile(self.app).downloadRequested.disconnect(self._download)
        except (RuntimeError, TypeError):
            pass
        self.view.setUrl(QUrl("about:blank"))
