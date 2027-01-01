"""Small native Windows UI for Dictor."""

import ctypes
from ctypes import wintypes
import os
from pathlib import Path
from queue import Empty, SimpleQueue
import sys
from threading import Event, Thread
from time import monotonic
import tkinter as tk
from tkinter import ttk
from uuid import UUID

from hotkey import RecordingHotkey, SHORTCUT
from preferences import load_preferences, save_preferences
from recorder import record, WavPart
from settings_window import SettingsWindow
from theme import (
    ACCENT, BG, FONT, INSET, LIVE, MUTED, PANEL, TEXT,
    Surface, button, button_style, configure_theme, dark_title_bar,
)
from transcription import LANGUAGES, Transcript
from transcript_view import TranscriptView


def music_folder():
    try:
        shell = ctypes.windll.shell32
        shell.SHGetKnownFolderPath.argtypes = (
            ctypes.c_void_p, wintypes.DWORD, wintypes.HANDLE, ctypes.POINTER(ctypes.c_void_p)
        )
        folder_id = ctypes.create_string_buffer(UUID("4BD8D571-6D19-48D3-BE97-422220080E43").bytes_le)
        path = ctypes.c_void_p()
        result = shell.SHGetKnownFolderPath(folder_id, 0, None, ctypes.byref(path))
        if result == 0 and path.value:
            try:
                return Path(ctypes.wstring_at(path))
            finally:
                ctypes.windll.ole32.CoTaskMemFree(path)
    except OSError:
        pass
    return Path.home() / "Music"


class Dictor:
    def __init__(self, window, default_folder, resources, settings_file):
        self.root = window
        self.settings_file = settings_file
        self.preferences = load_preferences(settings_file, default_folder)
        self.resources = resources
        self.model = resources / "models" / "silero_vad.onnx"
        self.settings = None
        self.messages = SimpleQueue()
        self.voice = False
        self.stop = None
        self.started_at = None
        self.closing = False

        window.title("Dictor")
        window.configure(bg=BG)
        window.protocol("WM_DELETE_WINDOW", self.close)
        configure_theme(window)

        self.page = tk.Frame(window, bg=BG)
        self.page.pack(expand=True, fill="both", padx=12, pady=(13, 12))
        window.bind("<Configure>", self.fit_page)
        header = tk.Frame(self.page, bg=BG)
        header.pack(fill="x", pady=(0, 12))
        logo = resources / "windows" / "assets" / "dictor-mark.png"
        self.logo = tk.PhotoImage(file=logo)
        tk.Label(header, image=self.logo, bg=BG, bd=0).pack(side="left", padx=(0, 8))
        tk.Label(header, text="Dictor", bg=BG, fg=TEXT,
                 font=(FONT, 21, "bold"), bd=0).pack(side="left")
        button(header, "Записи и настройки", self.open_settings).pack(side="right")

        controls_card = Surface(self.page)
        controls_card.pack(fill="x")
        controls = controls_card.content
        mode_bar = tk.Frame(controls, bg=PANEL)
        mode_bar.pack()
        mode_bar.columnconfigure((0, 1), weight=1, uniform="mode")
        self.modes = [
            button(mode_bar, "Вручную", lambda: self.mode(False), "Mode"),
            button(mode_bar, "По голосу", lambda: self.mode(True), "Mode"),
        ]
        for index, mode_button in enumerate(self.modes):
            mode_button.grid(row=0, column=index, sticky="ew", ipadx=8, padx=4)
        self.mode(False)

        self.timer = tk.Label(controls, text="00:00", bg=PANEL, fg=TEXT,
                              font=(FONT, 38), bd=0)
        self.timer.pack(pady=(4, 0))
        self.status = tk.Label(controls, text="Готов", bg=PANEL, fg=MUTED, width=1,
                               font=(FONT, 11), justify="center", bd=0)
        self.status.pack(fill="x")
        self.status.bind("<Configure>", self.wrap_status)
        self.action = button(controls, "●  Запись", self.toggle, "Record")
        self.action.configure(width=12)
        self.action.pack(pady=(9, 0), ipadx=20)
        self.shortcut_label = tk.Label(controls, text=SHORTCUT, bg=PANEL, fg=ACCENT,
                                       font=(FONT, 10), bd=0, wraplength=250)
        self.shortcut_label.pack(pady=(7, 0))

        transcript_card = Surface(self.page, fill=INSET)
        transcript_card.pack(fill="both", expand=True, pady=(10, 0))
        transcription = transcript_card.content
        line = tk.Frame(transcription, bg=INSET)
        line.pack(fill="x")
        tk.Label(line, text="Расшифровка", bg=INSET, fg=TEXT,
                 font=(FONT, 13, "bold"), bd=0).pack(side="left")
        self.language = ttk.Combobox(line, values=tuple(LANGUAGES), state="readonly",
                                     font=(FONT, 11), width=11, style="Dictor.TCombobox")
        self.language.current(0)
        self.language.pack(side="right")
        self.transcript = TranscriptView(transcription)
        self.transcript.pack(fill="both", expand=True, pady=(9, 0))
        window.update_idletasks()
        height = window.winfo_reqheight()
        window.minsize(max(350, window.winfo_reqwidth()), height)
        window.geometry(f"500x{height}")
        dark_title_bar(window)
        self.recover()
        window.after(60, self.poll)

    def fit_page(self, event):
        if event.widget is self.root:
            padding = max(12, (event.width - 960) // 2)
            if self.page.winfo_pixels(self.page.pack_info()["padx"]) != padding:
                self.page.pack_configure(padx=padding)

    def start_hotkey(self):
        return RecordingHotkey(
            lambda: self.messages.put(("hotkey", None)),
            lambda registered: self.messages.put(("hotkey_status", registered)),
        )

    def wrap_status(self, event):
        width = max(1, event.width - 4)
        if self.status.winfo_pixels(self.status.cget("wraplength")) != width:
            self.status.configure(wraplength=width)

    def open_settings(self):
        if self.settings is None:
            self.settings = SettingsWindow(self.root, self.preferences, self.apply_settings)
        self.settings.show()

    def apply_settings(self, preferences):
        save_preferences(self.settings_file, preferences)
        self.preferences = preferences

    def mode(self, voice):
        self.voice = voice
        for index, option in enumerate(self.modes):
            option.configure(style=button_style("Selected" if index == int(voice) else "Mode"))

    def toggle(self):
        if self.closing or (self.stop is not None and self.stop.is_set()):
            return
        if self.stop is not None:
            self.stop.set()
            self.action.configure(state="disabled")
            self.status.configure(text="Сохраняю…")
            return
        self.stop = Event()
        self.started_at = monotonic()
        self.status.configure(text="Включаю микрофон…", fg=MUTED)
        self.action.configure(text="■  Стоп", style=button_style("Stop"))
        language = LANGUAGES[self.language.get()]
        self.language.configure(state="disabled")
        self.transcript.reset("Подготовка TinyASR…" if language else "Распознавание выключено")
        for button in self.modes:
            button.configure(state="disabled")
        Thread(target=self.worker, args=(self.voice, self.stop, self.preferences, language), daemon=True).start()

    def recover(self):
        try:
            WavPart.recover(self.preferences.folder)
        except OSError as error:
            self.messages.put(("recovery_error", str(error)))

    def worker(self, voice, stop, preferences, language):
        transcript = Transcript(self.resources, language,
                                lambda update: self.messages.put(("transcript", update)),
                                lambda status: self.messages.put(("asr_status", status)),
                                lambda warning: self.messages.put(("asr_error", warning))) if language else None
        result = ("done", "Готов")
        try:
            record(preferences.folder, self.model, voice, stop,
                   lambda status: self.messages.put(("status", status)), preferences.silero,
                   transcript.accept if transcript else None)
        except Exception as error:
            result = ("error", str(error) or type(error).__name__)
        finally:
            if transcript:
                transcript.close()
            self.messages.put(result)

    def poll(self):
        while True:
            try:
                event, message = self.messages.get_nowait()
            except Empty:
                break
            if event == "hotkey":
                self.toggle()
            elif event == "hotkey_status":
                if not message:
                    self.shortcut_label.configure(text=f"{SHORTCUT} занято другой программой", fg=MUTED)
            elif event == "status":
                if self.stop is not None and not self.stop.is_set():
                    self.status.configure(text=message)
            elif event == "transcript":
                self.transcript.apply(message)
            elif event in ("asr_status", "asr_error"):
                self.transcript.set_hint(message, error=event == "asr_error")
            elif event == "recovery_error":
                if self.stop is None:
                    self.status.configure(text=f"Ошибка восстановления\n{message}", fg=LIVE)
            else:
                self.stop = None
                self.started_at = None
                if self.closing:
                    self.root.destroy()
                    return
                self.action.configure(text="●  Запись", style=button_style("Record"), state="normal")
                self.language.configure(state="readonly")
                for button in self.modes:
                    button.configure(state="normal")
                self.status.configure(text=message, fg=LIVE if event == "error" else MUTED)
                if self.transcript.snapshot() and self.transcript.hint_color != LIVE:
                    self.transcript.set_hint("")
                if self.settings is not None:
                    self.settings.refresh()
        if self.started_at is not None:
            minutes, seconds = divmod(int(monotonic() - self.started_at), 60)
            self.timer.configure(text=f"{minutes:02d}:{seconds:02d}")
        self.root.after(60, self.poll)

    def close(self):
        if self.settings is not None:
            self.settings.stop_audio()
        if self.stop is None:
            self.root.destroy()
        else:
            self.toggle()
            self.closing = True


def main():
    resources = Path(getattr(sys, "_MEIPASS", Path(__file__).resolve().parents[1]))
    icon = resources / "windows" / "assets" / "dictor.ico"
    settings_file = Path(os.environ.get("LOCALAPPDATA") or Path.home()) / "Dictor" / "settings.json"
    kernel = ctypes.WinDLL("kernel32", use_last_error=True)
    kernel.CreateMutexW.argtypes = (ctypes.c_void_p, wintypes.BOOL, wintypes.LPCWSTR)
    kernel.CreateMutexW.restype = wintypes.HANDLE
    kernel.CloseHandle.argtypes = (wintypes.HANDLE,)
    mutex = kernel.CreateMutexW(None, False, r"Local\DictorRecorder")
    if not mutex:
        raise ctypes.WinError(ctypes.get_last_error())
    exists = ctypes.get_last_error() == 183
    try:
        if not exists:
            root = tk.Tk()
            if icon.is_file():
                root.iconbitmap(default=str(icon))
            app = Dictor(root, music_folder() / "Dictor", resources, settings_file)
            hotkey = app.start_hotkey()
            try:
                root.mainloop()
            finally:
                hotkey.close()
    finally:
        kernel.CloseHandle(mutex)


if __name__ == "__main__":
    main()
