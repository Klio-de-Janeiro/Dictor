"""TinyASR streaming on a worker that cannot block WAV capture."""

from contextlib import contextmanager
from dataclasses import dataclass
import gzip
import json
from pathlib import Path
from queue import Full, Queue
import re
from threading import Event, Thread
from time import monotonic

import numpy as np


LANGUAGES = {"Русский": "ru", "English": "en", "Українська": "uk", "Выключено": ""}
BATCH_BYTES = 16_000 * 2 * 320 // 1000
SESSION_PART = re.compile(r"(.+)_s\d+_p\d+$")


def transcript_path(wav):
    match = SESSION_PART.fullmatch(wav.stem)
    return wav.with_name(match[1] + ".txt") if match else wav.with_suffix(".txt")


class TinyASR:
    def __init__(self, resources):
        import wasmtime as wasm

        self.store = wasm.Store()
        module = wasm.Module.from_file(self.store.engine, resources / "windows/assets/tinyasr/tinyasr-relaxed.wasm")
        clock = wasm.Func(self.store, wasm.FuncType([], [wasm.ValType.f64()]), lambda: monotonic() * 1000)
        self.exports = wasm.Instance(self.store, module, [clock]).exports(self.store)
        self.memory = self.exports["memory"]
        model = resources / "models/tinyasr/en-ru-uk.tzf.gz"
        vad = resources / "models/silero_vad.onnx"
        with self.buffer(gzip.decompress(model.read_bytes())) as weights, self.buffer(vad.read_bytes()) as detector:
            self.model = self.checked("load", *weights, *detector)

    def call(self, name, *args):
        return self.exports[f"tinyasr_{name}"](self.store, *args)

    @contextmanager
    def buffer(self, data):
        pointer = self.call("alloc", len(data))
        if not pointer:
            raise RuntimeError("TinyASR не смог выделить память")
        try:
            self.memory.write(self.store, data, pointer)
            yield pointer, len(data)
        finally:
            self.call("dealloc", pointer, len(data))

    def string(self, pointer, limit=None):
        data = bytearray()
        while pointer and (limit is None or len(data) < limit):
            size = min(512, limit - len(data)) if limit is not None else 512
            block = self.memory.read(self.store, pointer, pointer + size)
            end = block.find(0)
            if end >= 0:
                data.extend(block[:end])
                break
            if not block:
                raise RuntimeError("TinyASR вернул некорректный результат")
            data.extend(block)
            pointer += len(block)
        return data.decode("utf-8")

    def checked(self, name, *args):
        with self.buffer(bytes(512)) as error:
            pointer = self.call(name, *args, *error)
            if not pointer:
                raise RuntimeError(self.string(*error) or "Ошибка TinyASR")
            return pointer

    @contextmanager
    def session(self, language):
        with self.buffer(language.encode("ascii") + b"\0") as (code, _):
            session = self.checked("session_new", self.model, code, self.call("clock"), 4, 0)
        try:
            yield session
        finally:
            self.call("session_free", session)

    def push(self, session, pcm):
        audio = np.frombuffer(pcm, dtype="<i2").astype("<f4") / 32768.0
        with self.buffer(audio.tobytes()) as (pointer, _):
            return json.loads(self.string(self.call("session_push", session, pointer, len(audio))))

    def finish(self, session):
        return json.loads(self.string(self.call("session_finish", session)))

    def close(self):
        self.call("free", self.model)


def words_text(words):
    return "".join(("" if i == 0 or word.get("join") else " ") + word["text"]
                   for i, word in enumerate(words)).strip()


def timestamp(value):
    minutes, seconds = divmod(int(max(0, value)), 60)
    return f"{minutes:02d}:{seconds:02d}"


@dataclass(frozen=True)
class TranscriptUpdate:
    part: Path
    confirmed: str | None
    draft: str


class Transcript:
    def __init__(self, resources, language, update, status, warning):
        self.resources = resources
        self.language = language
        self.update = update
        self.status = status
        self.warning = warning
        self.queue = Queue(maxsize=512)
        self.failed = Event()
        self.thread = Thread(target=self.run, name="Dictor TinyASR", daemon=True)
        self.thread.start()

    def accept(self, path, pcm):
        if not self.failed.is_set():
            try:
                self.queue.put_nowait((path, pcm))
            except Full:
                self.failed.set()

    def close(self):
        # The writer has already closed WAV. No more capture input can be blocked here.
        while self.thread.is_alive() and not self.failed.is_set():
            try:
                self.queue.put(None, timeout=0.1)
                break
            except Full:
                continue
        self.thread.join()

    def run(self):
        engine = None
        file = None
        offset = 0
        try:
            self.status("Загружаю TinyASR…")
            engine = TinyASR(self.resources)
            self.status("Жду речь для расшифровки…")
            while not self.failed.is_set():
                item = self.queue.get()
                if item is None:
                    return
                path, pcm = item
                if file is None:
                    file = transcript_path(path).open("xb")
                offset += self.decode_part(engine, path, pcm, file, offset)
            self.warning("TinyASR не успевает за записью. WAV сохранён.")
        except Exception as error:
            self.failed.set()
            self.warning(f"Ошибка TinyASR: {error}")
        finally:
            if file is not None:
                file.close()
            if engine is not None:
                engine.close()

    def decode_part(self, engine, path, pcm, file, offset):
        phrases = []
        draft = ""
        buffer = bytearray()
        received = 0
        part_start = file.tell()
        start_seconds = offset / 16_000

        def apply(events, finished=False):
            nonlocal draft
            previous = draft
            changed = False
            replace = False
            lines = []
            for event in events:
                kind = event["type"]
                if kind in {"commit", "replace"}:
                    words = event["words"]
                    if kind == "replace":
                        phrases.clear()
                        lines.clear()
                        replace = True
                        changed = True
                    draft = ""
                    if words:
                        phrase = words_text(words)
                        phrases.append(phrase + "\n")
                        start = timestamp(start_seconds + words[0]["start"])
                        end = timestamp(start_seconds + words[-1]["end"])
                        lines.append(f"[{start} - {end}] {phrase}\n")
                        changed = True
                elif kind == "partial":
                    draft = words_text(event["open"] + event["tail"])
            if finished:
                draft = ""
            if changed or previous != draft:
                self.update(TranscriptUpdate(path, "".join(phrases) if changed else None, draft))
            if replace:
                file.seek(part_start)
            if lines:
                file.write("".join(lines).encode("utf-8"))
            if replace:
                file.truncate()
            if changed:
                file.flush()

        with engine.session(self.language) as session:
            while not self.failed.is_set():
                if pcm is None:
                    if buffer:
                        apply(engine.push(session, buffer))
                    apply(engine.finish(session), finished=True)
                    if not phrases:
                        self.status("Речь не распознана")
                    return received
                received += len(pcm) // 2
                buffer.extend(pcm)
                if len(buffer) >= BATCH_BYTES:
                    apply(engine.push(session, buffer))
                    buffer.clear()
                item = self.queue.get()
                if item is None:
                    raise RuntimeError("Расшифровка завершилась до закрытия WAV")
                if item[0] != path:
                    raise RuntimeError("Нарушена последовательность частей WAV")
                pcm = item[1]
        return received
