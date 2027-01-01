import tkinter as tk
from tkinter import ttk

BG = "#1a1e27"
PANEL = "#242a36"
INSET = "#1d222d"
RING = "#414c5f"
TEXT = "#f4f8ff"
MUTED = "#b5bfd0"
BLUE = "#2558c9"
LIVE = "#ff91a9"
PAPER = "#f3f6fb"
PAPER_LINE = "#d5deec"
INK = "#162641"
PAPER_MUTED = "#465a78"
PAPER_ERROR = "#88304a"
FONT = "Bahnschrift"


def rounded_tile(root, fill, border, radius, outer):
    """A small tile for a nine-slice Ttk background."""
    size = 2 * radius + 1
    corners = tk.PhotoImage(master=root, width=size, height=size)
    colors = {value: tuple(bytes.fromhex(value[1:])) for value in (fill, border, outer)}
    for y in range(size):
        for x in range(size):
            distance = (abs(radius - x) ** 2 + abs(radius - y) ** 2) ** 0.5
            edge = min(1.0, max(0.0, distance - radius + 1.4))
            mask = min(1.0, max(0.0, radius + 0.6 - distance))
            rgb = tuple(round(bg + ((a + (b - a) * edge) - bg) * mask)
                        for a, b, bg in zip(colors[fill], colors[border], colors[outer]))
            corners.put("#%02x%02x%02x" % rgb, (x, y))
    return corners


def configure_theme(root):
    style = ttk.Style(root)
    style.theme_use("clam")
    root.theme_images = []

    def element(name, radius, fill, border, outer, states=()):
        normal = rounded_tile(root, fill, border, radius, outer)
        root.theme_images.append(normal)
        images = []
        for state, face, edge in states:
            tile = rounded_tile(root, face, edge, radius, outer)
            root.theme_images.append(tile)
            images.append((state, tile))
        style.element_create(name, "image", normal, *images, border=radius,
                             padding=0, sticky="nsew")

    for name, fill, edge, hover, pressed, outer, radius, size, padding in (
        ("Quiet", BG, RING, "#303949", "#242a36", BG, 7, 10, (10, 7)),
        ("Paper", PAPER, "#a9b9cf", "#e5ecf7", "#d9e3f3", PAPER, 7, 10, (10, 7)),
        ("Mode", PANEL, PANEL, "#303949", "#222937", PANEL, 6, 11, (7, 6)),
        ("Selected", "#e5edfc", "#e5edfc", "#d5e4ff", "#c5d8fa", PANEL, 6, 11, (7, 6)),
        ("Record", BLUE, "#537ee3", "#3267d7", "#1a46a8", PANEL, 8, 14, (13, 10)),
        ("Stop", "#9d3150", "#ca647f", "#b13e5d", "#812642", PANEL, 8, 14, (13, 10)),
    ):
        on_paper = name == "Paper"
        disabled = (PAPER, PAPER_LINE) if on_paper else (fill, edge) if name == "Selected" else (INSET, RING)
        border_name = f"Dictor.{name}.border"
        element(border_name, radius, fill, edge, outer, (
            ("disabled", *disabled),
            ("pressed", pressed, edge),
            ("focus", fill, BLUE if on_paper or name == "Selected" else "#a5c5ff"),
            ("active", hover, edge),
        ))
        style_name = button_style(name)
        style.layout(style_name, [(border_name, {"sticky": "nsew", "children": [
            ("Button.padding", {"sticky": "nsew", "children": [
                ("Button.label", {"sticky": "nsew"})
            ]})
        ]})])
        foreground = INK if on_paper or name == "Selected" else TEXT
        style.configure(style_name, background=outer, foreground=foreground,
                        font=(FONT, size), padding=padding, anchor="center")
        style.map(style_name, foreground=[
            ("disabled", PAPER_MUTED if on_paper or name == "Selected" else MUTED)
        ])

    style.configure("Dictor.TCombobox", foreground=INK, fieldbackground=PAPER,
                    background=PAPER, bordercolor="#a9b9cf", lightcolor=PAPER, darkcolor=PAPER,
                    arrowcolor=INK, insertcolor=INK, padding=3)
    style.map("Dictor.TCombobox", fieldbackground=[("readonly", PAPER)],
              foreground=[("disabled", PAPER_MUTED), ("readonly", INK)],
              selectbackground=[("readonly", PAPER)], selectforeground=[("readonly", INK)])
    root.option_add("*TCombobox*Listbox.background", PAPER)
    root.option_add("*TCombobox*Listbox.foreground", INK)
    root.option_add("*TCombobox*Listbox.selectBackground", BLUE)
    root.option_add("*TCombobox*Listbox.selectForeground", TEXT)
    for name, track, thumb, hover in (
        ("Dictor", INSET, RING, "#6b7c98"),
        ("Paper", PAPER, "#b2bfd2", "#7187a8"),
    ):
        trough = f"{name}.scroll.trough"
        slider = f"{name}.scroll.thumb"
        element(trough, 3, track, track, track)
        element(slider, 3, thumb, thumb, track, (
            ("disabled", track, track),
            ("active", hover, hover),
        ))
        style.layout(f"{name}.Vertical.TScrollbar", [
            (trough, {"sticky": "ns", "children": [
                (slider, {"sticky": "nswe", "expand": True})
            ]})
        ])


def button_style(appearance):
    return f"Dictor.{appearance}.TButton"


def button(parent, caption, action, appearance="Quiet"):
    return ttk.Button(parent, text=caption, command=action, style=button_style(appearance),
                      cursor="hand2")


class Surface(tk.Frame):
    def __init__(self, parent, *, outer=BG, fill=PANEL, border=RING, radius=10, inset=14):
        super().__init__(parent, bg=outer)
        canvas = tk.Canvas(self, bg=outer, bd=0, highlightthickness=0)
        canvas.place(relwidth=1, relheight=1)
        self.content = tk.Frame(self, bg=fill, bd=0)
        self.content.pack(fill="both", expand=True, padx=inset, pady=inset)

        def draw(event):
            canvas.delete("surface")
            r = min(radius, event.width // 2, event.height // 2)
            for offset, color in ((0, border), (1, fill)):
                x, y = event.width - offset, event.height - offset
                canvas.create_polygon(
                    offset + r, offset, x - r, offset, x, offset, x, offset + r,
                    x, y - r, x, y, x - r, y, offset + r, y,
                    offset, y, offset, y - r, offset, offset + r, offset, offset,
                    fill=color, smooth=True, splinesteps=16, tags="surface",
                )

        canvas.bind("<Configure>", draw)
