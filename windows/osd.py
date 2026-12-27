"""Windows 11 / ASUS-style bottom-center OSD popups for Volume, Brightness, Touchpad, Keyboard Light, and Camera."""
import math
import os


def system_accent_color():
    """Returns the user's Windows accent color as #RRGGBB, falling back to soft lavender."""
    if os.name == "nt":
        try:
            import winreg
            with winreg.OpenKey(winreg.HKEY_CURRENT_USER, r"Software\Microsoft\Windows\DWM") as key:
                val, _ = winreg.QueryValueEx(key, "AccentColor")
                # DWM AccentColor is 0xAABBGGRR
                r = val & 0xFF
                g = (val >> 8) & 0xFF
                b = (val >> 16) & 0xFF
                return f"#{r:02x}{g:02x}{b:02x}"
        except Exception:
            pass
    return "#dda0e8"


def _work_area_bottom(screen_h, scale):
    """Returns the bottom Y coordinate above the Windows taskbar."""
    if os.name == "nt":
        try:
            import ctypes
            from ctypes import wintypes
            rect = wintypes.RECT()
            if ctypes.windll.user32.SystemParametersInfoW(0x0030, 0, ctypes.byref(rect), 0):
                return rect.bottom
        except Exception:
            pass
    return screen_h - int(48 * scale)


def _apply_window_style(win):
    """Rounded corners + no focus stealing on Windows 11."""
    if os.name != "nt":
        return
    try:
        import ctypes
        win.update_idletasks()
        hwnd = ctypes.windll.user32.GetParent(win.winfo_id()) or win.winfo_id()
        # Rounded corners (DWMWCP_ROUND = 2)
        val = ctypes.c_int(2)
        ctypes.windll.dwmapi.DwmSetWindowAttribute(hwnd, 33, ctypes.byref(val), ctypes.sizeof(val))
        # Do not steal focus / hide from Alt+Tab
        GWL_EXSTYLE = -20
        WS_EX_NOACTIVATE = 0x08000000
        WS_EX_TOOLWINDOW = 0x00000080
        WS_EX_TOPMOST = 0x00000008
        ex = ctypes.windll.user32.GetWindowLongW(hwnd, GWL_EXSTYLE)
        ctypes.windll.user32.SetWindowLongW(hwnd, GWL_EXSTYLE, ex | WS_EX_NOACTIVATE | WS_EX_TOOLWINDOW | WS_EX_TOPMOST)
    except Exception:
        pass


def _draw_disabled_badge(draw, S, bg_rgba, fg_rgba):
    """Draws the circular slash (⊘) badge in the bottom-right corner of a disabled icon."""
    cx, cy, r = int(S * 0.72), int(S * 0.72), int(S * 0.21)
    pad = int(S * 0.045)
    # Cutout ring so the badge separates cleanly from the icon behind it
    draw.ellipse((cx - r - pad, cy - r - pad, cx + r + pad, cy + r + pad), fill=bg_rgba)
    stroke = max(2, int(S * 0.068))
    draw.ellipse((cx - r, cy - r, cx + r, cy + r), outline=fg_rgba, width=stroke)
    d = int(r * 0.68)
    draw.line((cx - d, cy - d, cx + d, cy + d), fill=fg_rgba, width=stroke)


def render_icon(kind, size, color="#FFFFFF", disabled=False, muted=False, bg="#0A0A0A"):
    """Draws a crisp 4x supersampled PIL RGBA icon matching Windows 11 / ASUS OSD artwork."""
    from PIL import Image, ImageDraw
    S = max(32, int(size) * 4)
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    draw = ImageDraw.Draw(img)

    def hex_rgba(h, a=255):
        h = h.lstrip("#")
        return (int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16), a)

    fg = hex_rgba("#8A8A8A" if disabled else color)
    bg_c = hex_rgba(bg, 255)
    sw = max(2, int(S * 0.068))

    if kind == "volume":
        # Speaker silhouette (crisp outline matching native Windows 11 flyout)
        s = max(2, int(S * 0.075))
        body = [
            (S * 0.10, S * 0.36),
            (S * 0.28, S * 0.36),
            (S * 0.50, S * 0.15),
            (S * 0.50, S * 0.85),
            (S * 0.28, S * 0.64),
            (S * 0.10, S * 0.64),
        ]
        draw.polygon(body, outline=fg, width=s)
        if muted:
            x1, x2, y1, y2 = S * 0.64, S * 0.88, S * 0.37, S * 0.63
            draw.line((x1, y1, x2, y2), fill=fg, width=s)
            draw.line((x2, y1, x1, y2), fill=fg, width=s)
        else:
            for r, a in ((0.18, 48), (0.34, 52)):
                cx, cy = S * 0.52, S * 0.50
                rad = S * r
                draw.arc((cx - rad, cy - rad, cx + rad, cy + rad), start=-a, end=a, fill=fg, width=s)

    elif kind == "brightness":
        # Sun circle + 8 circular dots placed closer to the circle
        s = max(2, int(S * 0.078))
        cx, cy = S * 0.5, S * 0.5
        r_in = S * 0.20
        draw.ellipse((cx - r_in, cy - r_in, cx + r_in, cy + r_in), outline=fg, width=s)
        dot_dist = S * 0.33
        dot_r = max(2, S * 0.048)
        for i in range(8):
            ang = math.radians(i * 45)
            dx = cx + math.cos(ang) * dot_dist
            dy = cy + math.sin(ang) * dot_dist
            draw.ellipse((dx - dot_r, dy - dot_r, dx + dot_r, dy + dot_r), fill=fg)

    elif kind == "touchpad":
        # Touchpad outline with bottom split buttons (matching Images 3 & 4)
        l, t, r, b = int(S * 0.16), int(S * 0.14), int(S * 0.84), int(S * 0.86)
        rad = int(S * 0.06)
        draw.rounded_rectangle((l, t, r, b), radius=rad, outline=fg, width=sw)
        mid_y = int(S * 0.64)
        draw.line((l, mid_y, r, mid_y), fill=fg, width=sw)
        draw.line((int(S * 0.5), mid_y, int(S * 0.5), b), fill=fg, width=sw)
        if disabled:
            _draw_disabled_badge(draw, S, bg_c, fg)

    elif kind == "kblight":
        # Keyboard outline with dome backlight + 5 rays (matching Images 5-8)
        cx = S * 0.5
        # Rays above dome
        ray_angles = (-155, -125, -90, -55, -25)
        for deg in ray_angles:
            ang = math.radians(deg)
            x1 = cx + math.cos(ang) * S * 0.23
            y1 = S * 0.40 + math.sin(ang) * S * 0.23
            x2 = cx + math.cos(ang) * S * 0.33
            y2 = S * 0.40 + math.sin(ang) * S * 0.33
            draw.line((x1, y1, x2, y2), fill=fg, width=sw)
        # Half dome
        dr = S * 0.16
        draw.arc((cx - dr, S * 0.40 - dr, cx + dr, S * 0.40 + dr), start=180, end=360, fill=fg, width=sw)
        # Keyboard rectangle
        l, t, r, b = int(S * 0.12), int(S * 0.41), int(S * 0.88), int(S * 0.83)
        draw.rounded_rectangle((l, t, r, b), radius=int(S * 0.06), outline=fg, width=sw)
        if not disabled:
            # Key dots (top row + bottom spacebar)
            ks = int(S * 0.075)
            for kx in (0.25, 0.46, 0.67):
                draw.rounded_rectangle((int(S * kx), int(S * 0.53), int(S * kx) + ks, int(S * 0.53) + ks),
                                       radius=max(1, int(S * 0.015)), fill=fg)
            draw.rounded_rectangle((int(S * 0.25), int(S * 0.67), int(S * 0.325), int(S * 0.745)),
                                   radius=max(1, int(S * 0.015)), fill=fg)
            draw.rounded_rectangle((int(S * 0.39), int(S * 0.67), int(S * 0.61), int(S * 0.745)),
                                   radius=max(1, int(S * 0.015)), fill=fg)
            draw.rounded_rectangle((int(S * 0.67), int(S * 0.67), int(S * 0.745), int(S * 0.745)),
                                   radius=max(1, int(S * 0.015)), fill=fg)
        else:
            # Minimal dashes inside keyboard when disabled (matches Image 5)
            dh = max(2, int(S * 0.055))
            draw.rounded_rectangle((int(S * 0.24), int(S * 0.55), int(S * 0.34), int(S * 0.55) + dh), radius=dh // 2, fill=fg)
            draw.rounded_rectangle((int(S * 0.43), int(S * 0.55), int(S * 0.57), int(S * 0.55) + dh), radius=dh // 2, fill=fg)
            draw.rounded_rectangle((int(S * 0.33), int(S * 0.68), int(S * 0.50), int(S * 0.68) + dh), radius=dh // 2, fill=fg)
            _draw_disabled_badge(draw, S, bg_c, fg)

    elif kind == "camera":
        # Camera outline with top bump and lens ring (matching Image 9)
        pts = [
            (S * 0.14, S * 0.30),
            (S * 0.33, S * 0.30),
            (S * 0.39, S * 0.20),
            (S * 0.61, S * 0.20),
            (S * 0.67, S * 0.30),
            (S * 0.86, S * 0.30),
            (S * 0.86, S * 0.78),
            (S * 0.14, S * 0.78),
        ]
        draw.line(pts + [pts[0]], fill=fg, width=sw, joint="curve")
        lr = S * 0.14
        cx, cy = S * 0.50, S * 0.54
        draw.ellipse((cx - lr, cy - lr, cx + lr, cy + lr), outline=fg, width=sw)
        if disabled:
            _draw_disabled_badge(draw, S, bg_c, fg)

    return img.resize((size, size), Image.LANCZOS)


class OsdPopup:
    """Shows native-looking bottom-center OSD popups on Windows."""

    def __init__(self, tk, root, scale_fn):
        self.tk = tk
        self.root = root
        self.S = scale_fn
        self.win = None
        self.job = None
        self.mode = None
        self._photo = None
        self._icon_cache = {}
        self._pill_fill = None
        self._pill_muted = None
        self._pill_geo = None

    def _get_icon(self, kind, size, disabled=False, muted=False, bg="#0A0A0A"):
        from PIL import ImageTk
        key = (kind, size, disabled, muted, bg)
        photo = self._icon_cache.get(key)
        if photo is None:
            photo = ImageTk.PhotoImage(render_icon(kind, size, color="#FFFFFF", disabled=disabled, muted=muted, bg=bg))
            self._icon_cache[key] = photo
        return photo

    def _destroy(self):
        if self.job is not None:
            try:
                self.root.after_cancel(self.job)
            except Exception:
                pass
            self.job = None
        if self.win is not None and self.win.winfo_exists():
            self.win.destroy()
        self.win = None
        self.mode = None
        self._pill_muted = None
        self._pill_geo = None

    def _make_window(self, bg, alpha):
        win = self.tk.Toplevel(self.root)
        win.overrideredirect(True)
        win.attributes("-topmost", True)
        try:
            win.attributes("-alpha", alpha)
        except Exception:
            pass
        win.configure(bg=bg)
        return win

    def _place_bottom_center(self, win, w, h, margin, x_offset=0):
        sw = win.winfo_screenwidth()
        sh = win.winfo_screenheight()
        work_bottom = _work_area_bottom(sh, self.S(100) / 100.0)
        x = (sw - w) // 2 + x_offset
        y = max(0, work_bottom - h - margin)
        win.geometry(f"{w}x{h}+{x}+{y}")
        win.deiconify()
        win.lift()
        _apply_window_style(win)

    def _schedule_hide(self, ms=1800):
        if self.job is not None:
            try:
                self.root.after_cancel(self.job)
            except Exception:
                pass
        self.job = self.root.after(ms, self._destroy)

    def show(self, title, value, percent=None):
        """Displays a pill OSD (Volume/Brightness) or square card OSD (Touchpad/Keyboard Light/Camera)."""
        t_low = str(title).strip().lower()
        v_low = str(value).strip().lower()
        if "volume" in t_low:
            self._show_pill("volume", percent if percent is not None else 0, show_number=True)
        elif "bright" in t_low:
            self._show_pill("brightness", percent if percent is not None else 0, show_number=False)
        elif "touchpad" in t_low:
            disabled = "disabl" in v_low or "off" in v_low
            self._show_card("touchpad", f"Touchpad {value}", disabled=disabled, bar_pct=None)
        elif "keyboard" in t_low:
            disabled = "off" in v_low or percent == 0
            label = "Keyboard Light Off" if disabled else f"Keyboard Light {value}"
            self._show_card("kblight", label, disabled=disabled, bar_pct=None if disabled else percent)
        elif "camera" in t_low:
            disabled = "off" in v_low or "disabl" in v_low
            self._show_card("camera", "Camera Off" if disabled else "Camera On", disabled=disabled, bar_pct=None)
        else:
            self._show_card("touchpad", f"{title}: {value}", disabled=False, bar_pct=percent)

    def _show_pill(self, kind, percent, show_number):
        S = self.S
        pct = max(0, min(100, int(percent)))
        bg = "#2C2C2C"
        border = "#3E3E3E"
        accent = "#E8B7D8"  # soft pale pink
        track_bg = "#9E9E9E"
        muted = (kind == "volume" and pct == 0)

        # +5% height (43 -> 45); brightness icon 30% smaller (20 -> 14)
        w = S(194 if show_number else 165)
        h = S(45)
        bw = S(106)
        bh = S(14)
        th = max(4, S(4))
        y1 = (bh - th) // 2
        y2 = y1 + th
        r = th // 2
        icon_size = S(14 if kind == "brightness" else 20)

        created = self.win is None or not self.win.winfo_exists() or self.mode != ("pill", kind, show_number)
        if created:
            self._destroy()
            win = self._make_window(bg, 0.95)
            frame = self.tk.Frame(win, bg=bg, highlightthickness=1, highlightbackground=border, padx=S(12))
            frame.pack(fill="both", expand=True)
            icon_lbl = self.tk.Label(frame, bg=bg, bd=0, width=S(20))
            icon_lbl.pack(side="left", padx=(0, S(9)))
            bar = self.tk.Canvas(frame, width=bw, height=bh, bg=bg, highlightthickness=0, bd=0)
            bar.pack(side="left", fill="x", expand=True)
            # Draw static track once
            bar.create_oval(0, y1, th, y2, fill=track_bg, outline="")
            bar.create_oval(bw - th, y1, bw, y2, fill=track_bg, outline="")
            bar.create_rectangle(r, y1, bw - r, y2, fill=track_bg, outline="")
            # Reusable fill shapes for smooth dragging
            f_left = bar.create_oval(0, y1, th, y2, fill=accent, outline="", state="hidden")
            f_right = bar.create_oval(0, y1, th, y2, fill=accent, outline="", state="hidden")
            f_mid = bar.create_rectangle(r, y1, r, y2, fill=accent, outline="", state="hidden")
            num_lbl = None
            if show_number:
                num_lbl = self.tk.Label(frame, text="", bg=bg, fg="#FFFFFF", font=("Segoe UI", 10), width=3, anchor="e")
                num_lbl.pack(side="right", padx=(S(6), 0))
            self.win = win
            self.mode = ("pill", kind, show_number)
            self._icon_lbl = icon_lbl
            self._bar = bar
            self._num_lbl = num_lbl
            self._pill_fill = (f_left, f_mid, f_right)
            self._pill_muted = None
            # Down by 8 (24 -> 16) and right by 2x that (12 -> 28)
            self._place_bottom_center(self.win, w, h, S(16), x_offset=S(28))

        if created or self._pill_muted != muted:
            self._photo = self._get_icon(kind, icon_size, muted=muted, bg=bg)
            self._icon_lbl.configure(image=self._photo)
            self._pill_muted = muted

        bar = self._bar
        f_left, f_mid, f_right = self._pill_fill
        if pct > 0:
            fw = max(th, int(bw * pct / 100))
            bar.itemconfigure(f_left, state="normal")
            bar.itemconfigure(f_mid, state="normal")
            bar.itemconfigure(f_right, state="normal")
            bar.coords(f_left, 0, y1, th, y2)
            bar.coords(f_mid, r, y1, max(r, fw - r), y2)
            bar.coords(f_right, fw - th, y1, fw, y2)
        else:
            bar.itemconfigure(f_left, state="hidden")
            bar.itemconfigure(f_mid, state="hidden")
            bar.itemconfigure(f_right, state="hidden")

        if self._num_lbl is not None:
            self._num_lbl.configure(text=str(pct))

        self._schedule_hide(1800)

    def _show_card(self, kind, label, disabled, bar_pct):
        S = self.S
        bg = "#0A0A0A"
        border = "#282828"
        w = S(184)
        h = S(184)
        if self.win is None or not self.win.winfo_exists() or self.mode != "card":
            self._destroy()
            win = self._make_window(bg, 0.90)
            frame = self.tk.Frame(win, bg=bg, highlightthickness=1, highlightbackground=border, padx=S(14), pady=S(14))
            frame.pack(fill="both", expand=True)
            icon_lbl = self.tk.Label(frame, bg=bg, bd=0)
            icon_lbl.pack(expand=True, pady=(S(6), S(2)))
            txt_lbl = self.tk.Label(frame, text="", bg=bg, fg="#FFFFFF", font=("Segoe UI", 11))
            txt_lbl.pack(pady=(S(2), S(6)))
            bar = self.tk.Canvas(frame, width=S(154), height=max(3, S(3)), bg="#1C1C1C", highlightthickness=0, bd=0)
            self.win = win
            self.mode = "card"
            self._icon_lbl = icon_lbl
            self._txt_lbl = txt_lbl
            self._bar = bar

        self._photo = self._get_icon(kind, S(86), disabled=disabled, bg=bg)
        self._icon_lbl.configure(image=self._photo)
        self._txt_lbl.configure(text=label)

        bar = self._bar
        if bar_pct is not None:
            pct = max(0, min(100, int(bar_pct)))
            bar.pack(fill="x", pady=(S(4), 0))
            bar.delete("all")
            bw, bh = S(154), max(3, S(3))
            bar.create_rectangle(0, 0, bw, bh, fill="#1E1E1E", outline="")
            bar.create_rectangle(0, 0, int(bw * pct / 100), bh, fill="#FFFFFF", outline="")
        else:
            bar.pack_forget()

        self._place_bottom_center(self.win, w, h, S(24))
        self._schedule_hide(1800)
