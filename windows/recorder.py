"""Streaming PCM capture, Silero gating and gapless WAV rotation."""

from collections import deque
from datetime import datetime
from math import ceil
from queue import Empty, Full, Queue
import struct
from uuid import uuid4

from preferences import SileroSettings


RATE = 16_000
FRAME = 512
FRAME_BYTES = FRAME * 2
MAX_SAMPLES = RATE * 600
SILENCE_SAMPLES = RATE * 5
FRAME_MS = FRAME * 1000 / RATE
HEADER = struct.Struct("<4sI8sIHHIIHH4sI")


def wav_header(size):
    return HEADER.pack(b"RIFF", 36 + size, b"WAVEfmt ", 16, 1, 1,
                       RATE, RATE * 2, 2, 16, b"data", size)


class WavPart:
    def __init__(self, path):
        self.path = path
        self.pending = path.with_suffix(".wav.part")
        self.samples = 0
        self.file = self.pending.open("xb")
        try:
            self.file.write(wav_header(0))
        except BaseException:
            self.file.close()
            raise

    def write(self, pcm):
        self.file.write(pcm)
        self.samples += len(pcm) // 2

    def close(self):
        with self.file:
            self.file.seek(0)
            self.file.write(wav_header(self.samples * 2))
        self.pending.rename(self.path)

    @staticmethod
    def recover(folder):
        for pending in folder.glob("*.wav.part"):
            target = pending.with_suffix("")
            if target.exists():
                continue
            with pending.open("r+b") as stream:
                header = stream.read(HEADER.size)
                expected = wav_header(0)
                if len(header) != HEADER.size or (
                    header[:4] != expected[:4] or header[8:40] != expected[8:40]
                ):
                    continue
                data = stream.seek(0, 2) - HEADER.size
                data -= data % 2
                if not 0 < data <= MAX_SAMPLES * 2:
                    continue
                stream.truncate(HEADER.size + data)
                stream.seek(0)
                stream.write(wav_header(data))
            pending.rename(target)


class Segments:
    """Own the current conversation and feed successive samples to numbered files."""

    def __init__(self, folder, vad=None, report=lambda _: None, limit=MAX_SAMPLES, silero=SileroSettings(),
                 transcript=None):
        self.folder = folder
        self.vad = vad
        self.report = report
        self.limit = limit
        self.transcript = transcript
        self.speech_frames = ceil(silero.speech_ms / FRAME_MS)
        self.silence_samples = round(silero.silence_seconds * RATE)
        self.pre_roll = deque(maxlen=max(self.speech_frames, ceil(silero.buffer_ms / FRAME_MS)))
        self.pending = bytearray()
        self.part = None
        self.prefix = None
        stamp = datetime.now().strftime("%Y-%m-%d_%H-%M-%S")
        self.session = f"{stamp}_{uuid4().hex[:12]}"
        self.chapter = 0
        self.index = 0
        self.silent = 0
        self.speech = 0
        if vad is None:
            self._begin()

    def _begin(self):
        self.chapter += 1
        self.prefix = f"{self.session}_s{self.chapter:03d}"
        self.index = 0
        self.silent = 0
        self.report("Идёт запись")

    def _close_part(self):
        if self.part is not None:
            part, self.part = self.part, None
            part.close()
            if self.transcript:
                self.transcript(part.path, None)

    def _write(self, pcm):
        while pcm:
            if self.part is None:
                self.index += 1
                file = self.folder / f"{self.prefix}_p{self.index:03d}.wav"
                self.part = WavPart(file)
            count = min(len(pcm), 2 * (self.limit - self.part.samples))
            chunk = pcm[:count]
            self.part.write(chunk)
            if self.transcript:
                self.transcript(self.part.path, chunk)
            pcm = pcm[count:]
            if self.part.samples == self.limit:
                self._close_part()

    def feed(self, pcm):
        if self.vad is None:
            self._write(pcm)
            return
        self.pending.extend(pcm)
        consumed = 0
        while len(self.pending) - consumed >= FRAME_BYTES:
            frame = bytes(self.pending[consumed:consumed + FRAME_BYTES])
            self._frame(frame)
            consumed += FRAME_BYTES
        del self.pending[:consumed]

    def _frame(self, frame):
        speech = self.vad(frame)
        if self.prefix is None:
            self.pre_roll.append(frame)
            self.speech = self.speech + 1 if speech else 0
            if self.speech >= self.speech_frames:
                self._begin()
                for buffered in self.pre_roll:
                    self._write(buffered)
                self.pre_roll.clear()
            return
        if speech:
            self.silent = 0
        count = len(frame) if speech else min(len(frame), (self.silence_samples - self.silent) * 2)
        self._write(frame[:count])
        if not speech:
            self.silent += count // 2
            if self.silent == self.silence_samples:
                self._close_part()
                self.prefix = None
                self.speech = 0
                if count < len(frame):
                    self.pre_roll.append(frame[count:])
                self.report("Жду речь")

    def finish(self):
        try:
            if self.prefix is not None and self.pending:
                self._write(bytes(self.pending))
        finally:
            self._close_part()


def open_vad(model_path, threshold=0.5):
    import numpy as np
    import sherpa_onnx

    config = sherpa_onnx.VadModelConfig()
    config.sample_rate = RATE
    config.num_threads = 1
    config.provider = "cpu"
    config.silero_vad.model = str(model_path)
    config.silero_vad.threshold = threshold
    config.silero_vad.window_size = FRAME
    config.silero_vad.min_speech_duration = FRAME / RATE
    config.silero_vad.min_silence_duration = FRAME / RATE
    if not config.validate():
        raise RuntimeError("Модель Silero не прошла проверку")
    model = sherpa_onnx.VadModel.create(config)
    if model.window_size() != FRAME + 64:
        raise RuntimeError("Неожиданный размер окна Silero")
    context = np.zeros(64, dtype=np.float32)

    def classify(pcm):
        samples = np.frombuffer(pcm, dtype="<i2").astype(np.float32) / 32768.0
        audio = np.concatenate((context, samples))
        result = model.is_speech(audio)
        context[:] = samples[-64:]
        return result

    return classify


def record(folder, model_path, voice, stop, report, silero=SileroSettings(), transcript=None):
    import sounddevice as sd

    frames = Queue(maxsize=128)
    capture_error = None

    def receive(data, count, timing, status):
        nonlocal capture_error
        try:
            if status:
                raise RuntimeError(f"Пропуск звука при захвате: {status}")
            frames.put_nowait(bytes(data))
        except (Full, RuntimeError) as error:
            capture_error = str(error) or "Переполнение очереди записи"
            raise sd.CallbackAbort from error

    folder.mkdir(parents=True, exist_ok=True)
    WavPart.recover(folder)
    vad = open_vad(model_path, silero.threshold) if voice else None
    segments = None
    try:
        if stop.is_set():
            return
        with sd.RawInputStream(samplerate=RATE, channels=1, dtype="int16",
                               blocksize=FRAME, callback=receive):
            segments = Segments(folder, vad, report, silero=silero, transcript=transcript)
            if voice:
                report("Жду речь")
            while not stop.is_set() and capture_error is None:
                try:
                    frame = frames.get(timeout=0.05)
                except Empty:
                    continue
                segments.feed(frame)
        while not frames.empty():
            segments.feed(frames.get_nowait())
        if capture_error is not None:
            raise RuntimeError(capture_error)
    finally:
        if segments is not None:
            segments.finish()
