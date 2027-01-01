"""Selectable live transcript and export controls."""

from datetime import datetime
from pathlib import Path
import tkinter as tk
from tkinter import filedialog, ttk

from theme import BLUE, FONT, INK, PAPER, PAPER_ERROR, PAPER_LINE, PAPER_MUTED, TEXT, button


class TranscriptView(tk.Frame):
    def __init__(self, parent):
        super().__init__(parent, bg=PAPER)
        self.part = None
        self.part_text = ""
        self.draft = ""
        self.hint = "Текст появится во время записи"
        self.hint_color = PAPER_MUTED

        tk.Frame(self, bg=PAPER_LINE, height=1).pack(fill="x")
        pane = tk.Frame(self, bg=PAPER)
        pane.pack(fill="both", expand=True)
        self.text = tk.Text(pane, height=6, width=1, wrap="word", bg=PAPER, fg=INK,
                            relief="flat", highlightthickness=1, highlightbackground=PAPER,
                            highlightcolor=BLUE, bd=0, padx=3, pady=7, font=(FONT, 11),
                            spacing1=1, spacing3=3, selectbackground=BLUE, selectforeground=TEXT,
                            inactiveselectbackground="#a6bfe8", state="disabled", exportselection=False)
        self.text.pack(side="left", fill="both", expand=True)
        self.scrollbar = ttk.Scrollbar(pane, orient="vertical", command=self.text.yview,
                                       style="Paper.Vertical.TScrollbar")
        self.text.configure(yscrollcommand=self.scroll)
        self.scrollbar.pack(side="right", fill="y", padx=(3, 0))
        self.text.bind("<Control-a>", self.select_all)
        self.text.bind("<Control-A>", self.select_all)
        self.text.mark_set("part_start", "1.0")
        self.text.mark_gravity("part_start", "left")

        self.caption = tk.Label(self, text=self.hint, bg="#e8eef8", fg=PAPER_MUTED, height=2, width=1,
                                anchor="nw", justify="left", padx=7, pady=5, font=(FONT, 10))
        self.caption.pack(fill="x")
        self.caption.bind("<Configure>", self.wrap_caption)

        actions = tk.Frame(self, bg=PAPER)
        actions.pack(fill="x", pady=(8, 0))
        self.copy_button = button(actions, "Копировать", self.copy, "Paper")
        self.copy_button.pack(side="left", padx=(0, 5))
        self.save_button = button(actions, "Сохранить TXT", self.save, "Paper")
        self.save_button.pack(side="right")
        self.refresh_actions()

    def reset(self, hint):
        self.part = None
        self.part_text = ""
        self.draft = ""
        self.text.configure(state="normal")
        self.text.delete("1.0", "end")
        self.text.configure(state="disabled")
        self.set_hint(hint)
        self.refresh_actions()

    def set_hint(self, hint, error=False):
        self.hint = hint
        self.hint_color = PAPER_ERROR if error else PAPER_MUTED
        self.render_caption()

    def select_all(self, _):
        self.text.tag_add("sel", "1.0", "end-1c")
        return "break"

    def wrap_caption(self, event):
        width = max(1, event.width - 18)
        if self.caption.winfo_pixels(self.caption.cget("wraplength")) != width:
            self.caption.configure(wraplength=width)

    def scroll(self, first, last):
        self.scrollbar.set(first, last)
        complete = float(first) <= 0.0 and float(last) >= 1.0
        self.scrollbar.state(("disabled",) if complete else ("!disabled",))

    def apply(self, update):
        if self.part != update.part:
            self.part = update.part
            self.part_text = ""
            self.text.mark_set("part_start", "end-1c")
        if update.confirmed is not None:
            at_bottom = self.text.compare("end-1c", "==", "1.0") or self.text.yview()[1] >= 0.999
            follow = at_bottom and not self.text.tag_ranges("sel")
            self.text.configure(state="normal")
            if update.confirmed.startswith(self.part_text):
                self.text.insert("end-1c", update.confirmed[len(self.part_text):])
            else:
                self.text.delete("part_start", "end-1c")
                self.text.insert("end-1c", update.confirmed)
            self.text.configure(state="disabled")
            self.part_text = update.confirmed
            if follow:
                self.text.update_idletasks()
                self.text.see("end")
                self.text.yview_moveto(1.0)
        self.draft = update.draft
        self.render_caption()
        self.refresh_actions()

    def render_caption(self):
        self.caption.configure(text=self.draft or self.hint, fg=PAPER_MUTED if self.draft else self.hint_color)

    def snapshot(self):
        return (self.text.get("1.0", "end-1c") + self.draft).strip()

    def refresh_actions(self):
        state = "normal" if self.draft or self.text.compare("end-1c", ">", "1.0") else "disabled"
        self.copy_button.configure(state=state)
        self.save_button.configure(state=state)

    def copy(self):
        selection = self.text.tag_ranges("sel")
        text = self.text.get(*selection) if selection else self.snapshot()
        if text:
            self.clipboard_clear()
            self.clipboard_append(text)

    def save(self):
        text = self.snapshot()
        if not text:
            return
        stamp = datetime.now().strftime("%Y-%m-%d_%H-%M-%S")
        file = filedialog.asksaveasfilename(parent=self, title="Сохранить расшифровку",
                                            filetypes=[("Текст", "*.txt")], defaultextension=".txt",
                                            initialfile=f"Dictor_{stamp}.txt")
        if file:
            try:
                Path(file).write_text(text + "\n", encoding="utf-8")
            except OSError as error:
                self.set_hint(f"Не удалось сохранить TXT: {error}", error=True)
            else:
                self.set_hint("TXT сохранён")
