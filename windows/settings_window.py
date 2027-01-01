"""Recordings, output location and voice detection preferences."""

from dataclasses import replace
from datetime import datetime
import os
from pathlib import Path
from queue import Empty, Queue
from threading import Thread
import tkinter as tk
from tkinter import filedialog, ttk
from wave import Error as WaveError, open as open_wav
import winsound

from library import export_recording, list_recordings
from preferences import SileroSettings
from theme import BG, FONT, INSET, LIVE, MUTED, PANEL, RING, TEXT, button, dark_title_bar
from transcription import transcript_path


class SettingsWindow:
    def __init__(self, root, preferences, apply):
        self.preferences = preferences
        self.apply = apply
        self.win = tk.Toplevel(root)
        self.win.title("Записи и настройки · Dictor")
        self.win.configure(bg=BG)
        self.win.geometry("770x485")
        self.win.minsize(610, 435)
        self.win.protocol("WM_DELETE_WINDOW", self.hide)
        self.win.bind("<Escape>", lambda _: self.hide())
        self.items = {}
        self.play_job = None
        self.export_results = Queue()

        style = ttk.Style(self.win)
        style.configure("Dictor.TNotebook", background=BG, borderwidth=0,
                        bordercolor=RING, lightcolor=RING, darkcolor=RING)
        style.configure("Dictor.TNotebook.Tab", background=PANEL, foreground=TEXT,
                        padding=(17, 12), bordercolor=RING, lightcolor=RING, darkcolor=RING,
                        font=(FONT, 10, "bold"))
        style.map("Dictor.TNotebook.Tab", background=[("selected", RING)])
        style.configure("Dictor.Treeview", background=INSET, fieldbackground=INSET,
                        foreground=TEXT, rowheight=34, borderwidth=1,
                        bordercolor=RING, lightcolor=RING, darkcolor=RING,
                        font=(FONT, 10))
        style.map("Dictor.Treeview", background=[("selected", RING)])
        style.configure("Dictor.Treeview.Heading", background=PANEL,
                        foreground=TEXT, bordercolor=RING, lightcolor=RING, darkcolor=RING,
                        font=(FONT, 10, "bold"))
        tabs = ttk.Notebook(self.win, style="Dictor.TNotebook")
        tabs.pack(fill="both", expand=True, padx=17, pady=17)
        self.build_library(tabs)
        self.build_preferences(tabs)
        dark_title_bar(self.win)
        self.refresh()

    @staticmethod
    def label(parent, text="", **options):
        return tk.Label(parent, text=text, bg=BG, fg=MUTED, anchor="w",
                        justify="left", font=(FONT, 10), **options)

    def build_library(self, tabs):
        page = tk.Frame(tabs, bg=BG, padx=12, pady=12)
        tabs.add(page, text="Записи")
        page.columnconfigure(0, weight=1)
        page.rowconfigure(1, weight=1)
        self.library_folder = self.label(page, wraplength=600)
        self.library_folder.grid(row=0, column=0, sticky="ew", pady=(0, 10))
        body = tk.Frame(page, bg=BG)
        body.grid(row=1, column=0, sticky="nsew")
        self.tree = ttk.Treeview(body, columns=("name", "date"), show="headings",
                                 selectmode="extended", style="Dictor.Treeview")
        self.tree.heading("name", text="Файл", anchor="w")
        self.tree.heading("date", text="Сохранён", anchor="w")
        self.tree.column("name", width=440, minwidth=285, anchor="w", stretch=True)
        self.tree.column("date", width=135, minwidth=125, anchor="w", stretch=False)
        self.tree.pack(side="left", fill="both", expand=True)
        scrollbar = ttk.Scrollbar(body, orient="vertical", command=self.tree.yview,
                                  style="Dictor.Vertical.TScrollbar")
        scrollbar.pack(side="right", fill="y")
        self.tree.configure(yscrollcommand=scrollbar.set)
        self.tree.bind("<<TreeviewSelect>>", self.show_selection)
        self.tree.bind("<Double-1>", lambda event: self.play() if self.tree.identify_row(event.y) else None)
        self.tree.bind("<Return>", lambda _: self.play())
        self.tree.bind("<Control-a>", self.select_all)

        controls = tk.Frame(page, bg=BG)
        controls.grid(row=2, column=0, sticky="ew", pady=(10, 0))
        self.play_button = button(controls, "▶  Слушать", self.play)
        self.play_button.pack(side="left", padx=(0, 6))
        self.stop_button = button(controls, "■  Стоп", self.stop_audio)
        self.stop_button.configure(state="disabled")
        self.stop_button.pack(side="left", padx=(0, 6))
        self.export_button = button(controls, "Экспорт WAV…", self.export)
        self.export_button.pack(side="left", padx=(0, 6))
        self.transcript_button = button(controls, "Текст", self.open_transcript)
        self.transcript_button.pack(side="left", padx=(0, 6))
        button(controls, "Обновить", self.refresh).pack(side="right")
        self.library_status = self.label(page, wraplength=590)
        self.library_status.grid(row=3, column=0, sticky="ew", pady=(8, 0))
        self.export_running = False

    def build_preferences(self, tabs):
        page = tk.Frame(tabs, bg=BG, padx=12, pady=12)
        tabs.add(page, text="Папка и Silero")
        self.label(page, "Папка сохранения").pack(fill="x")
        self.folder_path = self.label(page, wraplength=590)
        self.folder_path.pack(fill="x", pady=(2, 7))
        folder_actions = tk.Frame(page, bg=BG)
        folder_actions.pack(fill="x")
        button(folder_actions, "Выбрать папку…", self.choose_folder).pack(side="left", padx=(0, 6))
        button(folder_actions, "Открыть папку", self.open_folder).pack(side="left")

        tk.Label(page, text="Silero VAD", bg=BG, fg=TEXT, anchor="w",
                 font=(FONT, 13, "bold")).pack(fill="x", pady=(15, 3))
        fields = tk.Frame(page, bg=BG)
        fields.pack(fill="x")
        self.values = {}
        for row, (key, caption, hint) in enumerate((
            ("threshold", "Порог речи", "0,10–0,95"),
            ("silence_seconds", "Пауза до закрытия файла", "0,2–30 с"),
            ("buffer_ms", "Буфер начала фразы", "0–2000 мс"),
            ("speech_ms", "Минимум речи для старта", "32–1000 мс"),
        )):
            self.label(fields, caption).grid(row=row, column=0, sticky="w", padx=(0, 18), pady=4)
            value = tk.StringVar(master=self.win)
            self.values[key] = value
            tk.Entry(fields, textvariable=value, width=9, bg=PANEL, fg=TEXT, insertbackground=TEXT,
                     relief="flat", highlightthickness=1, highlightbackground=RING,
                     font=(FONT, 10)).grid(row=row, column=1, sticky="w")
            self.label(fields, hint).grid(row=row, column=2, sticky="w", padx=9)

        options = tk.Frame(page, bg=BG)
        options.pack(fill="x", pady=(9, 0))
        button(options, "Сохранить Silero", self.save_silero).pack(side="left", padx=(0, 6))
        button(options, "По умолчанию", lambda: self.fill_silero(SileroSettings())).pack(side="left")
        self.settings_status = self.label(page, "Изменения применяются со следующего запуска записи.")
        self.settings_status.pack(fill="x", pady=(8, 0))
        self.fill_silero(self.preferences.silero)
        self.show_folder()

    def fill_silero(self, settings):
        for key, value in self.values.items():
            value.set(f"{getattr(settings, key):g}".replace(".", ","))

    def show_folder(self):
        path = str(self.preferences.folder)
        self.folder_path.configure(text=path, fg=TEXT)
        self.library_folder.configure(text=f"Папка сохранения\n{path}")

    def choose_folder(self):
        selected = filedialog.askdirectory(parent=self.win, initialdir=str(self.preferences.folder),
                                           title="Папка для новых записей", mustexist=True)
        if selected:
            self.save(self.preferences.with_folder(Path(selected)))
            self.refresh()

    def open_folder(self):
        try:
            folder = self.preferences.folder
            folder.mkdir(parents=True, exist_ok=True)
            os.startfile(folder)
        except OSError as error:
            self.settings_status.configure(text=str(error), fg=LIVE)

    def save_silero(self):
        try:
            values = {key: value.get().strip().replace(",", ".") for key, value in self.values.items()}
            threshold = float(values["threshold"])
            silence = float(values["silence_seconds"])
            buffer = int(values["buffer_ms"])
            speech = int(values["speech_ms"])
        except ValueError:
            self.settings_status.configure(text="Проверь числовые значения Silero.", fg=LIVE)
            return
        try:
            settings = SileroSettings(threshold, silence, buffer, speech)
        except ValueError as error:
            self.settings_status.configure(text=str(error), fg=LIVE)
            return
        self.save(replace(self.preferences, silero=settings))

    def save(self, preferences):
        try:
            self.apply(preferences)
        except OSError as error:
            self.settings_status.configure(text=f"Не удалось сохранить настройки · {error}", fg=LIVE)
            return
        self.preferences = preferences
        self.show_folder()
        self.settings_status.configure(text="Сохранено. Изменения действуют со следующей записи.", fg=MUTED)

    def refresh(self):
        if self.win.state() == "withdrawn":
            return
        previous = set(self.selection())
        rows, self.inaccessible = list_recordings(self.preferences.folders)
        self.tree.delete(*self.tree.get_children())
        self.items.clear()
        for file, timestamp in rows:
            date = datetime.fromtimestamp(timestamp).strftime("%d.%m.%Y  %H:%M")
            item = self.tree.insert("", "end", values=(file.name, date))
            self.items[item] = file
            if file in previous:
                self.tree.selection_add(item)
        self.show_selection()

    def select_all(self, _):
        self.tree.selection_set(self.tree.get_children())
        return "break"

    def selection(self):
        return [self.items[item] for item in self.tree.selection() if item in self.items]

    def show_selection(self, _=None):
        selected = self.selection()
        self.play_button.configure(state="normal" if len(selected) == 1 else "disabled")
        self.export_button.configure(state="normal" if selected and not self.export_running else "disabled")
        self.transcript_button.configure(state="normal" if len(selected) == 1
                                         and transcript_path(selected[0]).is_file() else "disabled")
        if self.export_running:
            return
        if len(selected) == 1:
            message = str(selected[0].parent)
        elif len(selected) > 1:
            message = f"Выбрано файлов: {len(selected)}"
        elif self.inaccessible:
            message = f"Папка недоступна · {self.inaccessible[0]}"
        else:
            message = "Выбери запись для прослушивания или экспорта." if self.items else "Сохранённых записей пока нет."
        self.library_status.configure(text=message, fg=MUTED)

    def open_transcript(self):
        selected = self.selection()
        if len(selected) == 1:
            try:
                os.startfile(transcript_path(selected[0]))
            except OSError as error:
                self.library_status.configure(text=f"Не удалось открыть TXT · {error}", fg=LIVE)

    def play(self):
        selected = self.selection()
        if len(selected) != 1:
            return
        self.stop_audio()
        file = selected[0]
        try:
            with open_wav(str(file), "rb") as stream:
                duration = stream.getnframes() / stream.getframerate()
            winsound.PlaySound(str(file), winsound.SND_FILENAME | winsound.SND_ASYNC | winsound.SND_NODEFAULT)
        except (OSError, RuntimeError, WaveError, EOFError) as error:
            self.library_status.configure(text=f"Не удалось воспроизвести WAV · {error}", fg=LIVE)
            return
        self.play_job = self.win.after(max(100, int(duration * 1000)), self.play_finished)
        self.stop_button.configure(state="normal")
        minutes, seconds = divmod(round(duration), 60)
        self.library_status.configure(text=f"▶  {file.name}  ·  {minutes:02d}:{seconds:02d}", fg=TEXT)

    def play_finished(self):
        self.play_job = None
        self.stop_button.configure(state="disabled")
        self.show_selection()

    def stop_audio(self):
        if self.play_job is not None:
            self.win.after_cancel(self.play_job)
            winsound.PlaySound(None, 0)
            self.play_finished()

    def export(self):
        selected = self.selection()
        if not selected or self.export_running:
            return
        target = filedialog.askdirectory(parent=self.win, title="Куда экспортировать WAV", mustexist=True)
        if not target:
            return
        self.export_running = True
        self.show_selection()
        self.library_status.configure(text="Экспортирую WAV…", fg=MUTED)
        Thread(target=self.copy_files, args=(selected, Path(target)), name="Dictor export").start()
        self.win.after(100, self.poll_export)

    def copy_files(self, selected, folder):
        copied = 0
        try:
            for file in selected:
                export_recording(file, folder)
                copied += 1
        except OSError as error:
            self.export_results.put((copied, folder, str(error)))
        else:
            self.export_results.put((copied, folder, None))

    def poll_export(self):
        try:
            copied, folder, error = self.export_results.get_nowait()
        except Empty:
            self.win.after(100, self.poll_export)
            return
        self.export_running = False
        self.show_selection()
        text = f"Экспортировано: {copied} · {folder}"
        if error:
            text += f"\nОшибка · {error}"
        self.library_status.configure(text=text, fg=LIVE if error else TEXT)

    def show(self):
        self.win.deiconify()
        self.win.lift()
        self.win.focus_set()
        self.refresh()

    def hide(self):
        self.stop_audio()
        self.win.withdraw()
