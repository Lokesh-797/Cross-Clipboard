"""Remote control and camera share: what the PC does with a live session opened by the phone."""
import io
import os
import struct
import threading
import time

import pcactions

R_COMMAND, R_FRAME, R_PHOTO, R_PING, R_PASTE = 1, 2, 3, 4, 5

BUTTON_FLAGS = {"l": (0x0002, 0x0004), "r": (0x0008, 0x0010), "m": (0x0020, 0x0040)}  # down, up
# keys Windows expects with the "extended" flag (arrows, navigation block, right side modifiers, media)
EXTENDED_KEYS = {0x21, 0x22, 0x23, 0x24, 0x25, 0x26, 0x27, 0x28, 0x2C, 0x2D, 0x2E, 0x5B, 0x5C, 0x5D,
                 0xA3, 0xA5, *range(0xA6, 0xB8)}  # 0xA6-0xB7: browser, media, app keys
SHUTDOWN_ARGS = {"shutdown": ["/s", "/t", "0"], "restart": ["/r", "/t", "0"], "signout": ["/l"],
                 "hibernate": ["/h"]}
POWER_ACTIONS = {"sleep", "lock", "screenoff", *SHUTDOWN_ARGS}


class _Windows:
    """SendInput through ctypes."""

    def __init__(self):
        import ctypes
        from ctypes import wintypes
        ulong_ptr = ctypes.c_size_t

        class MOUSEINPUT(ctypes.Structure):
            _fields_ = [("dx", wintypes.LONG), ("dy", wintypes.LONG), ("mouseData", wintypes.DWORD),
                        ("dwFlags", wintypes.DWORD), ("time", wintypes.DWORD), ("dwExtraInfo", ulong_ptr)]

        class KEYBDINPUT(ctypes.Structure):
            _fields_ = [("wVk", wintypes.WORD), ("wScan", wintypes.WORD), ("dwFlags", wintypes.DWORD),
                        ("time", wintypes.DWORD), ("dwExtraInfo", ulong_ptr)]

        class _UNION(ctypes.Union):
            _fields_ = [("mi", MOUSEINPUT), ("ki", KEYBDINPUT)]

        class INPUT(ctypes.Structure):
            _fields_ = [("type", wintypes.DWORD), ("u", _UNION)]

        self.ctypes, self.INPUT, self.MOUSEINPUT, self.KEYBDINPUT = ctypes, INPUT, MOUSEINPUT, KEYBDINPUT
        self.user32 = ctypes.windll.user32

    def _send(self, item):
        self.user32.SendInput(1, self.ctypes.byref(item), self.ctypes.sizeof(item))

    def key(self, vk, down):
        item = self.INPUT(type=1)
        flags = (0 if down else 0x0002) | (0x0001 if vk in EXTENDED_KEYS else 0)
        item.u.ki = self.KEYBDINPUT(vk, self.user32.MapVirtualKeyW(vk, 0), flags, 0, 0)
        self._send(item)

    def char(self, code):
        for up in (0, 0x0002):
            item = self.INPUT(type=1)
            item.u.ki = self.KEYBDINPUT(0, code, 0x0004 | up, 0, 0)  # KEYEVENTF_UNICODE
            self._send(item)

    def mouse(self, flags, dx=0, dy=0, data=0):
        item = self.INPUT(type=0)
        item.u.mi = self.MOUSEINPUT(dx, dy, data & 0xFFFFFFFF, flags, 0, 0)
        self._send(item)

    def open(self, target):
        os.startfile(target)

    def caps_lock(self):
        return pcactions.caps_lock()

    def fn(self, name, report, osd=lambda title, value, percent=None: None):
        if name == "brightness-":
            pcactions.request_brightness(-10, report)
            return
        if name == "brightness+":
            pcactions.request_brightness(10, report)
            return
        action, problem = pcactions.FN_ACTIONS[name]

        def run():
            try:
                result = action()
                if isinstance(result, tuple) and len(result) == 3:
                    osd(*result)
            except Exception:
                report(problem)
        threading.Thread(target=run, daemon=True).start()

    def touchpad_enabled(self):
        return pcactions.touchpad_enabled()

    def volume(self, percent, report=lambda problem: None):
        pcactions.request_volume(percent, report)

    def read_volume(self):
        try:
            return pcactions.get_volume()
        except Exception:
            return None

    def app(self, target, report=lambda problem: None):
        def work():  # PowerShell takes a moment: the other keys must not wait for it
            try:
                if not pcactions.open_app(target):
                    report(f"Not found on the PC: {target}")
            except OSError as e:
                report(f"Could not open {target}: {e}")
        threading.Thread(target=work, daemon=True).start()

    def power(self, action):
        if action == "lock":  # Win+L cannot be injected
            self.user32.LockWorkStation()
        elif action == "screenoff":
            self.user32.PostMessageW(0xFFFF, 0x0112, 0xF170, 2)  # WM_SYSCOMMAND, SC_MONITORPOWER
        elif action == "sleep":  # returns only after the PC wakes, so it gets its own thread
            threading.Thread(target=self.ctypes.windll.powrprof.SetSuspendState, args=(0, 0, 0), daemon=True).start()
        else:
            import subprocess
            subprocess.Popen(["shutdown", *SHUTDOWN_ARGS[action]], creationflags=0x08000000)  # no console window


class _Recorder:
    """Used where there is no SendInput (tests on other systems)."""

    def __init__(self):
        self.log = []
        self._caps = False
        self._touchpad = True

    def key(self, vk, down):
        self.log.append(("key", vk, down))
        if vk == 0x14 and down:
            self._caps = not self._caps

    def caps_lock(self):
        return self._caps

    def touchpad_enabled(self):
        return self._touchpad

    def char(self, code):
        self.log.append(("char", code))

    def mouse(self, flags, dx=0, dy=0, data=0):
        self.log.append(("mouse", flags, dx, dy, data))

    def open(self, target):
        self.log.append(("open", target))

    def app(self, target, report=lambda problem: None):
        self.log.append(("app", target))

    def power(self, action):
        self.log.append(("power", action))

    def fn(self, name, report, osd=lambda title, value, percent=None: None):
        self.log.append(("fn", name))
        if name == "camera":
            osd("Camera", "Disabled", None)

    def volume(self, percent, report=None):
        self.log.append(("volume", percent))

    def read_volume(self):
        sets = [entry[1] for entry in self.log if entry[0] == "volume"]
        return sets[-1] if sets else 40


MASK_KEY = 0xE8  # unassigned VK: suppresses lone Win/Alt release triggering Start/menu bar
MOD_MASK_KEYS = {0x12, 0x5B, 0x5C, 0xA4, 0xA5}  # Alt, LWin, RWin, LAlt, RAlt
_fn_lock_state = [False]


class Injector:
    """Runs the phone's input commands and remembers what is held, so nothing stays stuck."""

    def __init__(self, backend=None, report=lambda problem: None, osd=lambda title, value, percent=None: None):
        self.report = report
        self.osd = osd
        self.backend = backend or (_Windows() if os.name == "nt" else _Recorder())
        self.keys, self.buttons = set(), set()

    def _notify_touchpad(self):
        def check():
            time.sleep(0.06)
            state = self.backend.touchpad_enabled()
            text = "Enabled" if state is True else "Disabled" if state is False else "Toggled"
            self.osd("Touchpad", text, None)
        threading.Thread(target=check, daemon=True).start()

    def run(self, line):
        op, _, arg = line.partition(" ")
        try:
            if op in ("kd", "ku", "kuc"):
                vk = int(arg)
                if not 0 < vk < 256:
                    return
                if op == "kd":
                    touchpad_combo = vk == 135 and 17 in self.keys and 91 in self.keys
                    self.keys.add(vk)
                    self.backend.key(vk, True)
                    if touchpad_combo:
                        self._notify_touchpad()
                else:
                    self.keys.discard(vk)
                    if op == "kuc" and vk in MOD_MASK_KEYS:
                        # Tap an unassigned key before releasing Win/Alt so Windows does not fire a single-click
                        self.backend.key(MASK_KEY, True)
                        self.backend.key(MASK_KEY, False)
                    self.backend.key(vk, False)
            elif op == "mm":
                dx, dy = (max(-3000, min(3000, int(v))) for v in arg.split())
                self.backend.mouse(0x0001, dx, dy)
            elif op in ("bd", "bu") and arg in BUTTON_FLAGS:
                (self.buttons.add if op == "bd" else self.buttons.discard)(arg)
                self.backend.mouse(BUTTON_FLAGS[arg][0 if op == "bd" else 1])
            elif op in ("wh", "hw"):
                self.backend.mouse(0x0800 if op == "wh" else 0x1000, data=max(-1200, min(1200, int(arg))))
            elif op == "t":
                for unit in struct.iter_unpack("<H", arg[:2000].encode("utf-16-le")):
                    self.backend.char(unit[0])
            elif op == "nl":
                self.backend.key(0x0D, True)
                self.backend.key(0x0D, False)
            elif op == "power" and arg in POWER_ACTIONS:
                self.release_all()
                self.backend.power(arg)
            elif op == "fn" and arg in pcactions.FN_ACTIONS:
                self.backend.fn(arg, self.report, self.osd)
            elif op == "vol":
                try:
                    pct = max(0, min(100, int(arg.strip())))
                    self.backend.volume(pct, self.report)  # Windows shows its own flyout
                except OSError as e:
                    self.report(f"Volume could not be changed: {e}")
            elif op == "open" and arg.strip():
                self.backend.open(arg.strip())
            elif op == "app" and arg.strip():
                self.backend.app(arg.strip()[:500], self.report)
        except (ValueError, OSError):
            pass

    def release_all(self):
        for vk in list(self.keys):
            self.run(f"kuc {vk}" if vk in MOD_MASK_KEYS else f"ku {vk}")
        for button in list(self.buttons):
            self.run(f"bu {button}")


def press_paste():
    """Ctrl+V into whatever has the cursor."""
    injector = Injector()
    for command in ("kd 17", "kd 86", "ku 86", "ku 17"):
        injector.run(command)


def serve_input(channel, notify=lambda tool: None, osd=lambda title, value, percent=None: None, paste=None):
    """Handles one remote control session until the phone leaves."""
    def tell(text):
        try:
            channel.command(text)
        except OSError:
            pass

    injector = Injector(report=lambda problem: tell("note " + problem), osd=osd)
    left = threading.Event()
    known = [None]  # the volume the phone already shows
    known_caps = [None]
    known_fn = [None]

    def send_caps(force=False):
        caps = bool(injector.backend.caps_lock())
        if force or caps != known_caps[0]:
            known_caps[0] = caps
            tell(f"caps {1 if caps else 0}")

    def send_fn(force=False):
        fn = bool(_fn_lock_state[0])
        if force or fn != known_fn[0]:
            known_fn[0] = fn
            tell(f"fn {1 if fn else 0}")

    def watch_volume():
        """Keeps the phone's slider at the PC's volume, however that was changed."""
        while not left.is_set():
            level = injector.backend.read_volume()
            if level is not None and level != known[0]:
                known[0] = level
                tell(f"volume {level}")
            left.wait(0.7)

    def watch_keys():
        """Keeps the phone's Caps Lock and Fn Lock state synced with the PC."""
        while not left.is_set():
            send_caps()
            send_fn()
            left.wait(0.25)

    watcher = None
    key_watcher = None
    pcactions.warm_apps()
    try:
        while True:
            kind, body = channel.receive()
            if kind == R_PING:
                try:
                    channel.send(R_PING, b"")
                except OSError:
                    pass
                continue
            if kind == R_PASTE:
                if paste and body:
                    paste(body)
                continue
            if kind == R_COMMAND:
                line = body.decode("utf-8", "replace")
                if line.startswith("notify "):
                    notify(line[7:80])
                elif line == "apps?":
                    def send_apps():
                        try:
                            tell("apps " + pcactions.installed_apps())
                        except OSError:
                            tell("apps []")
                    threading.Thread(target=send_apps, daemon=True).start()
                elif line == "vol?":
                    known[0] = None
                    if watcher is None:
                        watcher = threading.Thread(target=watch_volume, daemon=True)
                        watcher.start()
                elif line == "keys?":
                    pcactions.warm_up()
                    if paste:
                        tell("paste 1")  # the phone may send pictures to be pasted
                    known_caps[0] = None
                    known_fn[0] = None
                    send_caps(force=True)
                    send_fn(force=True)
                    if key_watcher is None:
                        key_watcher = threading.Thread(target=watch_keys, daemon=True)
                        key_watcher.start()
                elif line.startswith("fnlock "):
                    _fn_lock_state[0] = line[7:].strip() == "1"
                    send_fn(force=True)
                else:
                    vol_arg = line[4:].strip() if line.startswith("vol ") else ""
                    if vol_arg.isdigit():
                        known[0] = max(0, min(100, int(vol_arg)))
                    injector.run(line)
                    if line in ("kd 20", "ku 20") and key_watcher is not None:
                        send_caps()
    except OSError:
        pass
    finally:
        left.set()
        injector.release_all()


class CameraFeed:
    """Receives the camera session on a network thread; the window picks up the newest frame."""

    def __init__(self, channel, folder, on_saved, notify=lambda tool: None):
        self.channel, self.folder, self.on_saved, self.notify = channel, folder, on_saved, notify
        self.frame = None  # (rotation, jpeg)
        self.lock = threading.Lock()
        self.alive = True

    def run(self):
        try:
            while True:
                kind, body = self.channel.receive()
                if kind == R_PING:
                    try:
                        self.channel.send(R_PING, b"")
                    except OSError:
                        pass
                elif kind == R_FRAME and len(body) > 2:
                    with self.lock:
                        self.frame = (struct.unpack(">H", body[:2])[0], body[2:])
                elif kind == R_PHOTO and body:
                    self._save(body)
                elif kind == R_COMMAND and body.startswith(b"notify "):
                    self.notify(body[7:80].decode("utf-8", "replace"))
        except OSError:
            pass
        finally:
            self.alive = False

    def _save(self, data):
        try:
            os.makedirs(self.folder(), exist_ok=True)
            stem = os.path.join(self.folder(), time.strftime("Camera_%Y%m%d_%H%M%S"))
            path, n = stem + ".jpg", 1
            while os.path.exists(path):
                n += 1
                path = f"{stem}_{n}.jpg"
            with open(path, "wb") as f:
                f.write(data)
        except OSError as e:
            self.on_saved(None, str(e))
            return
        self.on_saved(path, "")
        try:
            self.channel.command("saved " + os.path.basename(path))
        except OSError:
            pass

    def take_frame(self):
        with self.lock:
            frame, self.frame = self.frame, None
        return frame

    def control(self, name):
        def send():
            try:
                self.channel.command(name)
            except OSError:
                pass
        threading.Thread(target=send, daemon=True).start()


def decode_frame(frame, width, height):
    """The frame as an upright PIL image that fits into width x height."""
    from PIL import Image
    rotation, jpeg = frame
    image = Image.open(io.BytesIO(jpeg))
    if image.width > 4096 or image.height > 4096:
        raise ValueError("frame too large")
    if rotation in (90, 180, 270):
        image = image.rotate(-rotation, expand=True)
    scale = min(width / image.width, height / image.height)
    return image.convert("RGB").resize((max(1, int(image.width * scale)), max(1, int(image.height * scale))))


def bring_to_front(win):
    """Shows a window above what the person is using, even while this app sits in the background."""
    win.deiconify()
    win.attributes("-topmost", True)  # Windows lets a background app raise a window only this way
    win.lift()
    if os.name == "nt":
        try:
            import ctypes
            win.update_idletasks()
            user32 = ctypes.windll.user32
            hwnd = user32.GetParent(win.winfo_id()) or win.winfo_id()
            # Sharing the input queue of the window in front lifts Windows' foreground lock. (A faked Alt
            # tap did too, but left the window in menu mode, which froze it until the next click.)
            mine = ctypes.windll.kernel32.GetCurrentThreadId()
            other = user32.GetWindowThreadProcessId(user32.GetForegroundWindow(), None)
            attached = other and other != mine and user32.AttachThreadInput(mine, other, True)
            user32.SetForegroundWindow(hwnd)
            if attached:
                user32.AttachThreadInput(mine, other, False)
        except Exception:
            pass
    win.focus_force()
    win.after(1500, lambda: win.winfo_exists() and win.attributes("-topmost", False))


def camera_window(tk, root, feed, name, scale, colors, make_button):
    """A window with the live picture of the phone's camera and its controls."""
    from PIL import ImageTk
    bg, fg = colors
    win = tk.Toplevel(root)
    win.title(f"Camera - {name}")
    win.configure(bg=bg)
    win.geometry(f"{int(560 * scale)}x{int(720 * scale)}")
    win.minsize(int(420 * scale), int(360 * scale))
    bar = tk.Frame(win, bg=bg)
    bar.pack(side="bottom", fill="x", padx=int(8 * scale), pady=int(8 * scale))
    status = tk.Label(win, text="Waiting for the camera...", bg=bg, fg=fg)
    status.pack(side="bottom", fill="x")
    view = tk.Label(win, bg="black")
    view.pack(fill="both", expand=True)
    controls = [("Zoom -", "zoom-"), ("Zoom +", "zoom+"), ("Flash", "flash"), ("Switch camera", "switch"),
                ("Capture", "capture")]
    for column, (text, command) in enumerate(controls):
        bar.columnconfigure(column, weight=1, uniform="cam")
        button = make_button(bar, text, lambda c=command: feed.control(c), command == "capture")
        button.grid(row=0, column=column, sticky="ew", padx=int(2 * scale))
    shown = {"photo": None}

    def close():
        feed.channel.close()
        if win.winfo_exists():
            win.destroy()

    def tick():
        if not win.winfo_exists():
            return
        if not feed.alive:
            close()
            return
        frame = feed.take_frame()
        if frame:
            try:
                image = decode_frame(frame, max(64, view.winfo_width()), max(64, view.winfo_height()))
                shown["photo"] = ImageTk.PhotoImage(image)
                view.configure(image=shown["photo"])
                if status.cget("text").startswith("Waiting"):
                    status.configure(text="Live")
            except Exception:
                pass
        win.after(30, tick)

    win.protocol("WM_DELETE_WINDOW", close)
    bring_to_front(win)
    tick()
    return win, status
