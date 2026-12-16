"""The audiobook player (Qt Multimedia), kept while the screens come and go. The position is saved in the synced
progress as it plays: in memory every few seconds, on disk every minute and on pause (as on Android)."""
from __future__ import annotations

import time
from dataclasses import dataclass, replace
from pathlib import Path

from PySide6.QtCore import QObject, QTimer, QUrl, Signal

from ..core import ops
from ..core.model import AudioInfo, series_key
from . import store as audio

BACK_MS, FORWARD_MS = 10_000, 30_000
SPEEDS = (0.75, 0.9, 1.0, 1.1, 1.25, 1.5, 1.75, 2.0, 2.5)


@dataclass(frozen=True)
class PlayerState:
    id: str | None = None
    playing: bool = False
    position: int = 0
    duration: int = 0
    speed: float = 1.0
    sleep_at: float | None = None  # time.time() to stop at, or -1 for the end of the chapter
    error: str | None = None


class AudioPlayer(QObject):
    changed = Signal()

    def __init__(self, app):
        super().__init__()
        self.app = app
        self.state = PlayerState(speed=app.config.audio_speed)
        self._player = None
        self._output = None
        self._last_saved = 0.0
        self._last_written = 0.0
        self.timer = QTimer(self, interval=500)
        self.timer.timeout.connect(self._tick)

    @property
    def player(self):
        if self._player is None:
            from PySide6.QtMultimedia import QAudioOutput, QMediaPlayer
            self._player = QMediaPlayer(self)
            self._output = QAudioOutput(self)
            self._player.setAudioOutput(self._output)
            self._player.playbackStateChanged.connect(self._state_changed)
            self._player.mediaStatusChanged.connect(self._status_changed)
            self._player.errorOccurred.connect(lambda _e, text: self._set(error=f"Lecture impossible : {text}"))
            self._player.durationChanged.connect(self._duration_changed)
        return self._player

    def _set(self, **changes) -> None:
        self.state = replace(self.state, **changes)
        self.changed.emit()

    def _chapters(self):
        item = self.app.audio.item(self.state.id) if self.state.id else None
        return item.audio.chapters if item and item.audio else ()

    @property
    def playing(self) -> bool:
        from PySide6.QtMultimedia import QMediaPlayer
        return self._player is not None and self._player.playbackState() == QMediaPlayer.PlaybackState.PlayingState

    def play(self, book_id: str, path: Path, start: int | None = None) -> None:
        """Plays the book from its file, where it was left (or from start, in ms)."""
        key = series_key(audio.SOURCE, book_id)
        p = self.app.data.progress_of(key)
        finished = audio.READ in p.read_ids
        begin = start if start is not None else (0 if finished else (p.last.page * 1000 if p.last else 0))
        if self.state.id == book_id and self._player is not None:
            if start is not None:
                self.player.setPosition(start)
            self.player.play()
            return
        self.save(persist=True)
        if finished and start is None:
            self.app.store.update(ops.mark_unread(key, [audio.READ]))
        item = self.app.audio.item(book_id)
        self.player.setSource(QUrl.fromLocalFile(str(path)))
        self.player.setPlaybackRate(self.app.config.audio_speed)
        self._pending_start = begin
        self.state = PlayerState(id=book_id, position=begin, duration=item.audio.duration if item and item.audio else 0,
                                 speed=self.app.config.audio_speed)
        self.player.setPosition(begin)
        self.player.play()
        self.timer.start()
        self.changed.emit()

    def toggle(self) -> None:
        if self._player is None or self.state.id is None:
            return
        if self.playing:
            self.player.pause()
        else:
            self.player.play()

    def pause(self) -> None:
        if self._player is not None:
            self._player.pause()

    def _loaded(self) -> bool:
        from PySide6.QtMultimedia import QMediaPlayer
        return self._player is not None and self._player.mediaStatus() in (
            QMediaPlayer.MediaStatus.LoadedMedia, QMediaPlayer.MediaStatus.BufferingMedia, QMediaPlayer.MediaStatus.BufferedMedia,
            QMediaPlayer.MediaStatus.EndOfMedia)

    def _position(self) -> int:
        """The player's position once the file is open; until then, where it was asked to go."""
        return max(0, self.player.position()) if self._loaded() else self.state.position

    def seek(self, ms: int) -> None:
        if self._player is None:
            return
        target = max(0, min(ms, self._duration() or ms))
        self.player.setPosition(target)
        if not self._loaded():
            self._pending_start = target
        self._set(position=target)
        self.save(persist=False)

    def back(self) -> None:
        self.seek(self.state.position - BACK_MS)

    def forward(self) -> None:
        self.seek(self.state.position + FORWARD_MS)

    def chapter(self, index: int) -> None:
        chapters = self._chapters()
        if 0 <= index < len(chapters):
            self.seek(chapters[index].start)

    def previous_chapter(self) -> None:
        chapters = self._chapters()
        i = audio.chapter_at(chapters, self.state.position)
        start = chapters[i].start if chapters else 0
        if self.state.position - start > 4000:
            self.seek(start)
        else:
            self.chapter(i - 1)

    def next_chapter(self) -> None:
        self.chapter(audio.chapter_at(self._chapters(), self.state.position) + 1)

    def set_speed(self, speed: float) -> None:
        self.app.config.audio_speed = speed
        if self._player is not None:
            self._player.setPlaybackRate(speed)
        self._set(speed=speed)

    def sleep(self, minutes: int | None) -> None:
        """Stops in minutes, at the end of the chapter (-1), or never (None)."""
        self._set(sleep_at=None if minutes is None else -1 if minutes == -1 else time.time() + minutes * 60)

    def stop(self) -> None:
        self.save(persist=True)
        if self._player is not None:
            self._player.stop()
            self._player.setSource(QUrl())
        self.timer.stop()
        self.state = PlayerState(speed=self.app.config.audio_speed)
        self.changed.emit()

    def _duration(self) -> int:
        d = self._player.duration() if self._player is not None else 0
        return d if d > 0 else self.state.duration

    def _state_changed(self, _state) -> None:
        self._set(playing=self.playing)
        if not self.playing:
            self.save(persist=True)

    def _status_changed(self, status) -> None:
        from PySide6.QtMultimedia import QMediaPlayer
        if status == QMediaPlayer.MediaStatus.LoadedMedia and getattr(self, "_pending_start", 0):
            self.player.setPosition(self._pending_start)
            self._pending_start = 0
        if status == QMediaPlayer.MediaStatus.EndOfMedia and self.state.id:
            self.save(persist=False)
            self.app.store.update(ops.mark_read(series_key(audio.SOURCE, self.state.id), [audio.READ]))

    def _duration_changed(self, d: int) -> None:
        """The real length, once known, goes to the library (every device shows it)."""
        item = self.app.audio.item(self.state.id) if self.state.id else None
        if item is None or d <= 0:
            return
        a = item.audio or AudioInfo()
        if abs(a.duration - d) > 2000:
            self.app.store.update(ops.add_audiobook(replace(item, cover=None, audio=replace(a, duration=d))))
        self._set(duration=d)

    def _tick(self) -> None:
        if self.state.id is None or self._player is None:
            return
        before = self.state.position
        self._set(position=self._position(), duration=self._duration(), playing=self.playing)
        if not self.state.playing:
            return
        s = self.state
        if s.sleep_at == -1:
            chapters = self._chapters()
            i = audio.chapter_at(chapters, before)
            if i + 1 < len(chapters) and before < chapters[i + 1].start <= s.position + 400:
                self.player.pause()
                self.sleep(None)
        elif s.sleep_at is not None and time.time() >= s.sleep_at:
            self.player.pause()
            self.sleep(None)
        now = time.time()
        if now - self._last_saved > 10:
            self.save(persist=now - self._last_written > 60)

    def save(self, persist: bool) -> None:
        """The position goes to the synced progress: in memory, and to the file when persist."""
        if self.state.id is None or self._player is None:
            return
        position = self._position()
        chapters = self._chapters()
        index = audio.chapter_at(chapters, position)
        title = (chapters[index].title if chapters else "") or f"Chapitre {index + 1}"
        now = time.time()
        self._last_saved = now
        if persist:
            self._last_written = now
        self.app.store.update(ops.audio_position(series_key(audio.SOURCE, self.state.id), index, title, position // 1000,
                                                 self._duration() // 1000), persist=persist)
