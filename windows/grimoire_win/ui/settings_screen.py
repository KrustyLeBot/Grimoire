"""Paramètres, laid out like the phone's: folder, sources, history, display, reading, downloads,
books, sync and updates."""
from __future__ import annotations

from PySide6.QtCore import Qt
from PySide6.QtWidgets import (QButtonGroup, QCheckBox, QHBoxLayout, QMessageBox,
                               QScrollArea, QSpinBox, QVBoxLayout, QWidget)

from ..services import updater
from . import widgets as w
from .book_reader import THEMES


def megabytes(n: int) -> str:
    """A size the French way: "350 Ko", "1,4 Mo", "12 Mo", "1,2 Go" (a few books are well under 1 Mo)."""
    if n <= 0:
        return "0 Mo"
    if n < 1_000_000:
        return f"{max(1, round(n / 1000))} Ko"
    if n < 1_000_000_000:
        mb = n / 1_000_000
        return (f"{mb:.1f}".replace(".", ",") if mb < 10 else f"{mb:.0f}") + " Mo"
    return f"{n / 1_000_000_000:.1f}".replace(".", ",") + " Go"


class SettingsScreen(QWidget):
    def __init__(self, window):
        super().__init__()
        self.window, self.app, self.ctrl = window, window.app, window.ctrl
        outer = QVBoxLayout(self)
        outer.setContentsMargins(8, 8, 8, 0)
        outer.addWidget(w.TopBar("Paramètres", window.back))
        scroll = QScrollArea()
        scroll.setWidgetResizable(True)
        host = QWidget()
        row = QHBoxLayout(host)
        column = QWidget()
        column.setMaximumWidth(760)
        self.body = QVBoxLayout(column)
        self.body.setContentsMargins(16, 0, 16, 24)
        self.body.setSpacing(6)
        row.addStretch(1)
        row.addWidget(column, 100)
        row.addStretch(1)
        scroll.setWidget(host)
        outer.addWidget(scroll, 1)
        self.app.data_changed.connect(self._refresh_dynamic)
        self.build()

    def section(self, text: str) -> w.Card:
        self.body.addSpacing(12)
        self.body.addWidget(w.label(text, "section"))
        card = w.Card()
        self.body.addWidget(card)
        return card

    def chips(self, card: w.Card, options, current: str, on_pick) -> None:
        row = QHBoxLayout()
        group = QButtonGroup(card)
        for value, text in options:
            c = w.chip(text)
            c.setChecked(value == current)
            c.clicked.connect(lambda _=False, v=value: on_pick(v))
            group.addButton(c)
            row.addWidget(c)
        row.addStretch()
        card.body.addLayout(row)

    def build(self) -> None:
        cfg = self.app.config
        card = self.section("Dossier Grimoire")
        self.folder = w.label(str(self.app.store.root))
        self.folder.setTextInteractionFlags(Qt.TextInteractionFlag.TextSelectableByMouse)
        card.body.addWidget(self.folder)
        card.body.addWidget(w.label("Le dossier synchronisé avec Documents/Grimoire du téléphone : bibliothèque, "
                                    "lectures, sources et recherches web y sont partagées.", "hint"))
        card.body.addWidget(w.button("Choisir un autre dossier", "outlined", self.window.choose_workdir), 0, Qt.AlignmentFlag.AlignLeft)

        card = self.section("Sources")
        self.sources_count = w.label("")
        card.body.addWidget(self.sources_count)
        card.body.addWidget(w.label("Ajouter, activer ou désactiver, régler l'adresse d'un site, se connecter, activer les chapitres "
                                    "premium… Les recherches web (sites où chercher un livre, ouverts dans le navigateur) sont des "
                                    "sources aussi.", "hint"))
        card.body.addWidget(w.button("Gérer les sources", "outlined", self.window.show_sources), 0, Qt.AlignmentFlag.AlignLeft)

        card = self.section("Historique")
        self.history_count = w.label("")
        card.body.addWidget(self.history_count)
        card.body.addWidget(w.label("Les derniers chapitres et livres lus, par jour : reprends-en un où tu l'avais laissé.", "hint"))
        card.body.addWidget(w.button("Voir l'historique", "outlined", self.window.show_history), 0, Qt.AlignmentFlag.AlignLeft)

        card = self.section("Affichage")
        card.body.addWidget(w.label("Thème de l'application"))
        self.chips(card, (("system", "Système"), ("light", "Clair"), ("dark", "Sombre")), cfg.theme, self.window.set_theme)

        card = self.section("Lecture")
        rtl = QCheckBox("Mode Pages de droite à gauche (mangas japonais)")
        rtl.setChecked(cfg.right_to_left)
        rtl.toggled.connect(lambda v: setattr(cfg, "right_to_left", v))
        card.body.addWidget(rtl)
        size_row = QHBoxLayout()
        size_row.addWidget(w.label("Taille du texte des livres", wrap=False))
        size = QSpinBox()
        size.setRange(12, 32)
        size.setValue(cfg.text_size)
        size.valueChanged.connect(lambda v: setattr(cfg, "text_size", v))
        size_row.addWidget(size)
        size_row.addStretch()
        card.body.addLayout(size_row)
        card.body.addWidget(w.label("Couleurs de lecture des livres"))
        self.chips(card, THEMES, cfg.book_theme, lambda v: setattr(cfg, "book_theme", v))
        card.body.addWidget(w.label("Le mode (Défilement ou Pages) se choisit dans le lecteur et est retenu pour chaque série. "
                                    "Flèches, Espace et molette tournent les pages.", "hint"))

        card = self.section("Téléchargements")
        self.downloads_size = w.label("")
        card.body.addWidget(self.downloads_size)
        card.body.addWidget(w.label("Chapitres gardés sur cet ordinateur seulement : ils ne sont pas synchronisés.", "hint"))
        card.body.addWidget(w.button("Tout supprimer", "outlined", self._delete_downloads), 0, Qt.AlignmentFlag.AlignLeft)

        card = self.section("Livres")
        self.books_size = w.label("")
        card.body.addWidget(self.books_size)
        card.body.addWidget(w.label("Rangés dans le dossier Grimoire (books), au nom de chaque livre, et synchronisés avec tes autres "
                                    "appareils comme ta lecture ; le lien de téléchargement est gardé aussi. Les infos (couverture, "
                                    "auteurs, résumé) viennent d'Open Library et de la BnF, d'après l'ISBN : un livre non reconnu se "
                                    "retrouve en saisissant son ISBN sur sa page.", "hint"))

        card = self.section("Livres audio")
        self.audio_folder = w.label(f"Dossier : {self.app.audio.folder}", wrap=False)
        card.body.addWidget(self.audio_folder)
        card.body.addWidget(w.label("Sur cet ordinateur seulement : les livres d'Audible y sont téléchargés, et Grimoire y cherche le "
                                    "fichier d'un livre avant de te le demander. Les fichiers audio ne sont jamais synchronisés ; ta "
                                    "progression l'est.", "hint"))
        row = QHBoxLayout()
        row.addWidget(w.button("Changer de dossier", "outlined", self._audio_folder))
        row.addWidget(w.button("Audible", "outlined", self.window.show_audible))
        row.addStretch()
        card.body.addLayout(row)

        card = self.section("Synchronisation")
        card.body.addWidget(w.label("Par le client Proton Drive ou le serveur Synchrotron", wrap=False))
        card.body.addWidget(w.label("Sur l'ordinateur, le dossier Grimoire est celui du client Proton Drive, ou celui du serveur "
                                    "Synchrotron ouvert en réseau (SMB). Grimoire relit les fichiers dès qu'un autre appareil les modifie.", "hint"))

        card = self.section("Mise à jour")
        card.body.addWidget(w.label(f"Build {updater.current_build()}"))
        self.update_status = w.label("", "hint")
        card.body.addWidget(self.update_status)
        card.body.addWidget(w.button("Rechercher une mise à jour", "outlined", lambda: self.window.check_updates(manual=True)),
                            0, Qt.AlignmentFlag.AlignLeft)

        card = self.section("À propos")
        card.body.addWidget(w.label("Grimoire"))
        card.body.addWidget(w.label("Lecture de mangas, webtoons, livres et livres audio (Audible). Bibliothèque et lectures synchronisées avec le téléphone, "
                                    "téléchargements hors ligne.", "hint"))
        card.body.addWidget(w.label("Fait partie de la suite Synchrotron · Griffonote · Ecoutify · Météorite.", "hint"))
        self.body.addStretch()
        self._refresh_dynamic()

    def _refresh_dynamic(self) -> None:
        data = self.app.data
        self.folder.setText(str(self.app.store.root))
        self.sources_count.setText(f"{len(data.sources)} source(s)")
        self.history_count.setText(f"{sum(1 for _, p in data.progress if p.last)} série(s) ou livre(s) commencé(s)")
        self.downloads_size.setText(f"Espace utilisé : {megabytes(self.app.downloads.size_bytes())}")
        self.books_size.setText(f"Fichiers EPUB : {megabytes(self.app.books.size_bytes())}")

    def _audio_folder(self) -> None:
        from pathlib import Path
        from PySide6.QtWidgets import QFileDialog
        chosen = QFileDialog.getExistingDirectory(self, "Dossier des livres audio", str(self.app.audio.folder))
        if chosen:
            self.app.audio.folder = Path(chosen)
            self.audio_folder.setText(f"Dossier : {chosen}")

    def set_update_status(self, text: str) -> None:
        self.update_status.setText(text)

    def _delete_downloads(self) -> None:
        if QMessageBox.question(self, "Supprimer tous les téléchargements ?", "Tes lectures sont gardées.") == QMessageBox.StandardButton.Yes:
            self.app.downloads.delete_all()
            self._refresh_dynamic()
