from array import array
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from wave import open as open_wav

from recorder import FRAME, MAX_SAMPLES, SILENCE_SAMPLES, Segments, WavPart
from transcription import transcript_path


def samples(value, count=FRAME):
    return array("h", [value] * count).tobytes()


def read(path):
    with open_wav(str(path)) as wav:
        return wav.readframes(wav.getnframes())


class RecorderTests(TestCase):
    def test_two_gapless_ten_minute_rotations_in_both_modes(self):
        for voice in (False, True):
            with self.subTest(voice=voice), TemporaryDirectory() as temp:
                folder = Path(temp)
                segments = Segments(folder, (lambda _: True) if voice else None)
                data = array("h", ((i * 2791 % 64001) - 32000 for i in range(509))).tobytes()
                total = MAX_SAMPLES * 2 + 3_219
                for count in range(0, total, 509):
                    segments.feed(data[:min(509, total - count) * 2])
                segments.finish()

                files = sorted(folder.glob("*.wav"))
                self.assertEqual(len(files), 3)
                self.assertEqual(len({transcript_path(file) for file in files}), 1)
                position = 0
                for index, file in enumerate(files):
                    with open_wav(str(file)) as wav:
                        self.assertEqual(wav.getparams()[:3], (1, 2, 16000))
                        self.assertEqual(wav.getnframes(), MAX_SAMPLES if index < 2 else 3219)
                        while pcm := wav.readframes(4096):
                            offset = position % len(data)
                            self.assertEqual(pcm, (data * 10)[offset:offset + len(pcm)])
                            position += len(pcm)
                self.assertEqual(position, 2 * total)

    def test_exact_split_does_not_leave_an_empty_file(self):
        with TemporaryDirectory() as temp:
            folder = Path(temp)
            segments = Segments(folder, limit=FRAME)
            segments.feed(samples(10))
            segments.finish()
            self.assertEqual([read(file) for file in folder.iterdir()], [samples(10)])

    def test_transcript_input_matches_each_saved_wav(self):
        with TemporaryDirectory() as temp:
            parts = {}
            closed = []

            def receive(file, pcm):
                if pcm is None:
                    self.assertEqual(read(file), parts[file])
                    closed.append(file)
                else:
                    self.assertNotIn(file, closed)
                    parts.setdefault(file, bytearray()).extend(pcm)

            segments = Segments(Path(temp), lambda frame: frame[0] == 5,
                                limit=2 * FRAME + 17, transcript=receive)
            for value in [2] * 4 + [5] * 8 + [3] * 2:
                segments.feed(samples(value))
            segments.feed(samples(7, 31))
            segments.finish()
            self.assertEqual(set(closed), set(parts))
            self.assertGreater(len(closed), 1)

    def test_voice_split_during_trailing_silence_retains_audio_once(self):
        with TemporaryDirectory() as temp:
            folder = Path(temp)
            states = []
            segments = Segments(folder, lambda frame: frame[0] == 5, states.append, limit=FRAME * 32)
            for _ in range(40):
                segments.feed(samples(2))
            self.assertEqual(list(folder.iterdir()), [])
            for _ in range(8):
                segments.feed(samples(5))
            for _ in range(170):
                segments.feed(samples(2))
            self.assertEqual(states, ["Идёт запись", "Жду речь"])
            for _ in range(8):
                segments.feed(samples(5))
            segments.feed(samples(7, 31))
            segments.finish()

            files = sorted(folder.iterdir(), key=lambda file: file.name[-8:])
            # UUIDs separate conversations, so classify the group's final part by its last samples.
            groups = {}
            for file in files:
                groups.setdefault(file.stem.rsplit("_p", 1)[0], []).append(file)
            self.assertEqual(len(groups), 2)
            waveforms = [b"".join(map(read, files)) for files in groups.values()]
            first = samples(2, FRAME * 24) + samples(5, FRAME * 8) + samples(2, SILENCE_SAMPLES)
            remaining_silence = FRAME * 170 - SILENCE_SAMPLES
            second = samples(2, remaining_silence) + samples(5, FRAME * 8) + samples(7, 31)
            self.assertTrue(first in waveforms, "The first file group lost or duplicated audio")
            self.assertTrue(second in waveforms, "The second file group lost or duplicated audio")
            self.assertEqual(len({transcript_path(file) for file in files}), 1)

    def test_new_start_has_a_fresh_transcript_and_old_names_still_resolve(self):
        with TemporaryDirectory() as temp:
            folder = Path(temp)
            for value in (1, 2):
                writer = Segments(folder)
                writer.feed(samples(value))
                writer.finish()
                path = next(file for file in folder.glob("*.wav") if read(file) == samples(value))
                transcript_path(path).write_text(str(value), encoding="utf-8")
            self.assertEqual({file.read_text(encoding="utf-8") for file in folder.glob("*.txt")}, {"1", "2"})
            self.assertEqual(transcript_path(folder / "legacy_p001.wav"), folder / "legacy_p001.txt")

    def test_recovery_corrects_header_and_discards_incomplete_sample(self):
        with TemporaryDirectory() as temp:
            folder = Path(temp)
            path = folder / "interrupted.wav"
            part = WavPart(path)
            part.write(samples(3))
            part.file.write(b"\x01")
            part.file.close()
            WavPart.recover(folder)
            self.assertEqual(read(path), samples(3))
            self.assertFalse(part.pending.exists())
