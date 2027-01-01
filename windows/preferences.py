"""Persistent settings for the Windows recorder."""

from dataclasses import dataclass, field, asdict, replace
import json
import os
from pathlib import Path
from tempfile import NamedTemporaryFile


@dataclass(frozen=True)
class SileroSettings:
    threshold: float = 0.5
    silence_seconds: float = 5
    buffer_ms: int = 1024
    speech_ms: int = 256

    def __post_init__(self):
        if not 0.1 <= self.threshold <= 0.95:
            raise ValueError("Порог должен быть от 0,10 до 0,95.")
        if not 0.2 <= self.silence_seconds <= 30:
            raise ValueError("Пауза должна быть от 0,2 до 30 секунд.")
        if type(self.buffer_ms) is not int or not 0 <= self.buffer_ms <= 2000:
            raise ValueError("Буфер должен быть целым числом от 0 до 2000 мс.")
        if type(self.speech_ms) is not int or not 32 <= self.speech_ms <= 1000:
            raise ValueError("Минимум речи должен быть целым числом от 32 до 1000 мс.")


@dataclass(frozen=True)
class Preferences:
    folder: Path
    previous: tuple[Path, ...] = ()
    silero: SileroSettings = field(default_factory=SileroSettings)

    @property
    def folders(self):
        return tuple(dict.fromkeys((self.folder, *self.previous)))

    def with_folder(self, folder):
        history = tuple(old for old in self.folders if old != folder)
        return replace(self, folder=folder, previous=history)


def load_preferences(file, default_folder):
    defaults = Preferences(default_folder)
    try:
        with file.open(encoding="utf-8") as source:
            data = json.load(source)
        if not isinstance(data, dict):
            return defaults
    except (OSError, ValueError):
        return defaults

    def paths(values):
        return tuple(dict.fromkeys(Path(value) for value in values
                                   if isinstance(value, str) and Path(value).is_absolute()))

    raw_folder = paths([data.get("folder")])
    raw_previous = data.get("previous")
    previous = paths(raw_previous) if isinstance(raw_previous, list) else ()
    try:
        silero = SileroSettings(**data.get("silero", {}))
    except (TypeError, ValueError):
        silero = defaults.silero
    folder = raw_folder[0] if raw_folder else default_folder
    return Preferences(folder, (*previous, default_folder), silero)


def save_preferences(file, preferences):
    file.parent.mkdir(parents=True, exist_ok=True)
    temporary = None
    try:
        with NamedTemporaryFile("w", dir=file.parent, encoding="utf-8", delete=False) as stream:
            temporary = Path(stream.name)
            json.dump({
                "folder": str(preferences.folder),
                "previous": [str(folder) for folder in preferences.folders[1:]],
                "silero": asdict(preferences.silero),
            }, stream, ensure_ascii=False, indent=2)
            stream.write("\n")
        temporary.replace(file)
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)
