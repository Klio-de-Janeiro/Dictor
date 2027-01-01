import json
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from wave import open as open_wav

from library import export_recording, list_recordings
from preferences import Preferences, SileroSettings, load_preferences, save_preferences
from recorder import FRAME, RATE, Segments


class PreferencesTests(TestCase):
    def test_changing_folder_keeps_previous_recordings_after_restart(self):
        with TemporaryDirectory() as temp:
            root = Path(temp)
            settings = root / "data" / "settings.json"
            first = root / "Music"
            second = root / "Voice"
            for folder in (first, second):
                folder.mkdir()
                (folder / "recording.wav").write_bytes(b"WAV")
            (second / "writing.wav.part").write_bytes(b"partial")

            prefs = Preferences(first, silero=SileroSettings(0.67, 1.5, 0, 32))
            save_preferences(settings, prefs.with_folder(second))
            actual = load_preferences(settings, first)
            self.assertEqual(actual.folder, second)
            self.assertEqual(actual.silero, prefs.silero)
            self.assertEqual(actual.folders, (second, first))
            items, inaccessible = list_recordings(actual.folders)
            self.assertFalse(inaccessible)
            self.assertEqual({item for item, _ in items}, {first / "recording.wav", second / "recording.wav"})

    def test_invalid_silero_values_keep_valid_output_path(self):
        with TemporaryDirectory() as temp:
            root = Path(temp)
            config = root / "settings.json"
            config.write_text(json.dumps({"folder": str(root), "silero": {"threshold": 4}}), encoding="utf-8")
            prefs = load_preferences(config, root / "default")
            self.assertEqual(prefs.folder, root)
            self.assertEqual(prefs.silero, SileroSettings())

    def test_export_preserves_original_and_avoids_overwriting_another_file(self):
        with TemporaryDirectory() as temp:
            root = Path(temp)
            source = root / "source.wav"
            source.write_bytes(b"PCM audio")
            folder = root / "Exports"
            folder.mkdir()
            existing = folder / source.name
            existing.write_bytes(b"old audio")

            result = export_recording(source, folder)

            self.assertEqual(result.name, "source (2).wav")
            self.assertEqual(result.read_bytes(), source.read_bytes())
            self.assertEqual(existing.read_bytes(), b"old audio")

    def test_custom_voice_timings_change_start_and_end_at_sample_boundaries(self):
        with TemporaryDirectory() as temp:
            folder = Path(temp)
            detected = bytes([1, 0]) * FRAME
            silent = bytes(FRAME * 2)
            settings = SileroSettings(silence_seconds=0.2, buffer_ms=0, speech_ms=32)
            states = []
            segments = Segments(folder, lambda data: data == detected, states.append, silero=settings)
            segments.feed(silent * 6)
            segments.feed(detected)
            self.assertEqual(len(states), 1)
            segments.feed(silent * 7)
            self.assertEqual(len(states), 2)
            segments.finish()
            path, = folder.glob("*.wav")
            with open_wav(str(path), "rb") as wav:
                self.assertEqual(wav.getnframes(), FRAME + round(0.2 * RATE))
                self.assertEqual(wav.readframes(FRAME), detected)
