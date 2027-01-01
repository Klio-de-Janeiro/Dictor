import ctypes
from ctypes import wintypes
import tkinter as tk
from tkinter import ttk

BG = "#070b13"
PANEL = "#0e1728"
INSET = "#0b1322"
RING = "#293f60"
TEXT = "#eef5ff"
MUTED = "#a8bedc"
BLUE = "#1958d8"
ACCENT = "#7ecaff"
LIVE = "#ff91a9"
DRAFT = "#111f36"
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
        ("Quiet", INSET, RING, "#162948", "#0f203a", BG, 9, 11, (12, 10)),
        ("Panel", PANEL, RING, "#182e50", "#112341", INSET, 9, 11, (12, 10)),
        ("Mode", PANEL, RING, "#172843", "#132440", PANEL, 8, 12, (10, 9)),
        ("Selected", "#183c70", "#5798e7", "#204e8c", "#193665", PANEL, 8, 12, (10, 9)),
        ("Record", BLUE, ACCENT, "#2364e1", "#1645ab", PANEL, 13, 20, (24, 15)),
        ("Stop", "#943551", LIVE, "#a73859", "#782841", PANEL, 13, 20, (24, 15)),
    ):
        disabled = (fill, edge) if name == "Selected" else (INSET, RING)
        border_name = f"Dictor.{name}.border"
        element(border_name, radius, fill, edge, outer, (
            ("disabled", *disabled),
            ("pressed", pressed, edge),
            ("focus", fill, "#b8e4ff"),
            ("active", hover, edge),
        ))
        style_name = button_style(name)
        style.layout(style_name, [(border_name, {"sticky": "nsew", "children": [
            ("Button.padding", {"sticky": "nsew", "children": [
                ("Button.label", {"sticky": "nsew"})
            ]})
        ]})])
        style.configure(style_name, background=outer, foreground=TEXT,
                        font=(FONT, size), padding=padding, anchor="center")
        style.map(style_name, foreground=[("disabled", MUTED)])

    style.configure("Dictor.TCombobox", foreground=TEXT, fieldbackground=INSET,
                    background=INSET, bordercolor=RING, lightcolor=INSET, darkcolor=INSET,
                    arrowcolor=ACCENT, insertcolor=TEXT, padding=6)
    style.map("Dictor.TCombobox", fieldbackground=[("readonly", INSET)],
              foreground=[("disabled", MUTED), ("readonly", TEXT)],
              bordercolor=[("focus", ACCENT)],
              selectbackground=[("readonly", INSET)], selectforeground=[("readonly", TEXT)])
    root.option_add("*TCombobox*Listbox.background", INSET)
    root.option_add("*TCombobox*Listbox.foreground", TEXT)
    root.option_add("*TCombobox*Listbox.selectBackground", BLUE)
    root.option_add("*TCombobox*Listbox.selectForeground", TEXT)
    element("Dictor.scroll.trough", 3, INSET, INSET, INSET)
    element("Dictor.scroll.thumb", 3, "#42638c", "#42638c", INSET, (
        ("disabled", INSET, INSET),
        ("active", ACCENT, ACCENT),
    ))
    style.layout("Dictor.Vertical.TScrollbar", [
        ("Dictor.scroll.trough", {"sticky": "ns", "children": [
            ("Dictor.scroll.thumb", {"sticky": "nswe", "expand": True})
        ]})
    ])


def dark_title_bar(window):
    window.update_idletasks()
    get_ancestor = ctypes.windll.user32.GetAncestor
    get_ancestor.argtypes = (wintypes.HWND, wintypes.UINT)
    get_ancestor.restype = wintypes.HWND
    handle = get_ancestor(window.winfo_id(), 2)  # GA_ROOT
    enabled = wintypes.BOOL(True)
    attribute = ctypes.windll.dwmapi.DwmSetWindowAttribute
    attribute.argtypes = (wintypes.HWND, wintypes.DWORD, ctypes.c_void_p, wintypes.DWORD)
    attribute(handle, 20, ctypes.byref(enabled), ctypes.sizeof(enabled))  # DWMWA_USE_IMMERSIVE_DARK_MODE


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
