# SPDX-License-Identifier: GPL-3.0-only
"""Cross Clipboard for Windows. Protocol v2 is the same as SyncCore.java in the Android app."""
import hashlib, hmac, io, json, os, queue, secrets, shutil, socket, struct, subprocess, sys, threading, time, uuid

from cryptography.hazmat.primitives.ciphers.aead import AESGCM

PORT, PAIR_PORT = 47821, 47822
MAX_PACKET = 32 * 1024 * 1024
MAX_DATA = 28 * 1024 * 1024
MAX_AGE_MS = 15 * 60 * 1000
PEER_TTL = 60
HELLO, CLIP, PAIR_REQ, PAIR_OK, IMAGE, FILE = 1, 2, 3, 4, 5, 6
CHUNK = 1024 * 1024


def new_pin():
    return f"{secrets.randbelow(1_000_000):06d}"


def pin_key(pin):
    clean = "".join(c for c in pin if c in "0123456789")
    return hashlib.pbkdf2_hmac("sha256", clean.encode(), b"crossclip-pair-v2", 100_000, 32)


def seal(key, kind, device, name, port, text="", data=b"", msg_id=None):
    def field(b):
        return struct.pack(">I", len(b)) + b
    plain = (struct.pack(">Bq", kind, int(time.time() * 1000)) + field((msg_id or secrets.token_hex(8)).encode())
             + field(device.encode()) + field(name.encode("utf-8", "replace")) + struct.pack(">H", port)
             + field(text.encode("utf-8", "replace")) + field(data))
    nonce = os.urandom(12)
    return nonce + AESGCM(key).encrypt(nonce, plain, None)


def unseal(key, packet):
    """Returns (kind, time, id, device, name, port, text, data) or None for a wrong key."""
    try:
        plain = AESGCM(key).decrypt(packet[:12], packet[12:], None)
        kind, stamp = struct.unpack_from(">Bq", plain)
        pos = 9
        fields = []
        for _ in range(3):
            (n,) = struct.unpack_from(">I", plain, pos)
            fields.append(plain[pos + 4:pos + 4 + n].decode("utf-8", "replace"))
            pos += 4 + n
        (port,) = struct.unpack_from(">H", plain, pos)
        pos += 2
        (n,) = struct.unpack_from(">I", plain, pos)
        text = plain[pos + 4:pos + 4 + n].decode("utf-8", "replace")
        pos += 4 + n
        (n,) = struct.unpack_from(">I", plain, pos)
        data = plain[pos + 4:pos + 4 + n]
        return kind, stamp, fields[0], fields[1], fields[2], port, text, data
    except Exception:
        return None


def fresh(stamp):
    return abs(time.time() * 1000 - stamp) <= MAX_AGE_MS


def broadcast_targets(hosts):
    targets = {"255.255.255.255", *hosts}
    try:  # one broadcast per network adapter (assumes the usual /24 home or hotspot network)
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ip = info[4][0]
            if not ip.startswith("127."):
                targets.add(ip.rsplit(".", 1)[0] + ".255")
    except OSError:
        pass
    return targets


class PairHost:
    """Answers pairing requests for one PIN, locks after 5 wrong tries."""
    def __init__(self, pin, group_key, device, name, sync_port=PORT, pair_port=PAIR_PORT, on_paired=print, on_locked=print):
        self.pin, self.group_key, self.device, self.name = pin_key(pin), group_key, device, name
        self.sync_port, self.pair_port, self.on_paired, self.on_locked = sync_port, pair_port, on_paired, on_locked
        self.running = False

    def start(self):
        self.sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        self.sock.bind(("", self.pair_port))
        self.running = True
        threading.Thread(target=self._loop, daemon=True).start()

    def stop(self):
        self.running = False
        self.sock.close()

    def _loop(self):
        failures = 0
        while self.running:
            try:
                packet, addr = self.sock.recvfrom(2048)
            except ConnectionResetError:
                continue
            except OSError:
                return
            msg = unseal(self.pin, packet)
            if not msg or msg[0] != PAIR_REQ or not fresh(msg[1]):
                failures += 1
                if failures >= 5:
                    self.stop()
                    self.on_locked()
                continue
            try:
                self.sock.sendto(seal(self.pin, PAIR_OK, self.device, self.name, self.sync_port, "", self.group_key), addr)
            except OSError:
                continue
            self.on_paired(msg[4], addr[0])


def join(pin, device, name, hosts=(), pair_port=PAIR_PORT, timeout=12):
    """Looks for a host showing this PIN. Returns (key, name, ip) or None."""
    pk = pin_key(pin)
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    s.settimeout(0.3)
    end, next_send = time.time() + timeout, 0
    try:
        while time.time() < end:
            if time.time() >= next_send:
                next_send = time.time() + 0.7
                packet = seal(pk, PAIR_REQ, device, name, PORT)
                for target in broadcast_targets(hosts):
                    try:
                        s.sendto(packet, (target, pair_port))
                    except OSError:
                        pass
            try:
                packet, addr = s.recvfrom(2048)
            except (socket.timeout, ConnectionResetError):
                continue
            msg = unseal(pk, packet)
            if msg and msg[0] == PAIR_OK and len(msg[7]) == 32:
                return msg[7], msg[4], addr[0]
    finally:
        s.close()
    return None


class SyncCore:
    def __init__(self, key, device_id, name, port=PORT, hosts=(), on_clip=print, on_image=print, on_peer=None, on_status=print,
                 on_file_open=None, on_file_done=None, on_file_progress=None):
        self.on_file_open, self.on_file_done = on_file_open, on_file_done
        self.on_file_progress = on_file_progress
        self.cancel_file = False
        self.key, self.id, self.name, self.port, self.hosts = key, device_id, name, port, list(hosts)
        self.on_clip, self.on_image, self.on_peer, self.on_status = on_clip, on_image, on_peer, on_status
        self.peers = {}  # device id -> (name, ip, port, last seen)
        self.seen = {}
        self.running = False

    def start(self):
        self.tcp = socket.socket()
        self.tcp.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR if os.name != "nt" else socket.SO_EXCLUSIVEADDRUSE, 1)
        self.tcp.bind(("", self.port))
        self.tcp.listen()
        self.udp = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.udp.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        self.udp.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
        self.udp.bind(("", self.port))
        self.running = True
        for target in (self._accept_loop, self._udp_loop, self._announce_loop):
            threading.Thread(target=target, daemon=True).start()

    def stop(self):
        self.running = False
        self.tcp.close()
        self.udp.close()
        self.peers.clear()

    def online(self):
        now = time.time()
        return [(i, n, ip) for i, (n, ip, _, seen) in list(self.peers.items()) if now - seen < PEER_TTL]

    def peer_names(self):
        return sorted(f"{n} ({ip})" for _, n, ip in self.online())

    def probe(self, ip, timeout=3.0):
        """Says hello to one address and waits for the answer."""
        end = time.time() + timeout
        while self.running and time.time() < end:
            if any(p[2] == ip for p in self.online()):
                return True
            self._hello(ip)
            time.sleep(0.4)
        return any(p[2] == ip for p in self.online())

    def send(self, text):
        if text and len(text) <= 500_000:
            self._broadcast(CLIP, text, b"")

    def send_image(self, mime, data):
        if data and len(data) <= MAX_DATA:
            self._broadcast(IMAGE, mime, data)

    def _broadcast(self, kind, text, data):
        if not self.running:
            return
        targets = {(ip, port) for _, ip, port, seen in list(self.peers.values()) if time.time() - seen < PEER_TTL}
        known = {ip for ip, _ in targets}
        targets |= {(h, self.port) for h in self.hosts if h not in known}
        for target in targets:
            threading.Thread(target=self._send_one, args=(target, kind, text, data), daemon=True).start()

    def _send_one(self, target, kind, text, data):
        try:
            with socket.create_connection(target, timeout=3) as s:
                packet = seal(self.key, kind, self.id, self.name, self.port, text, data)
                s.settimeout(20)
                s.sendall(struct.pack(">I", len(packet)) + packet)
        except OSError as e:
            self.on_status(f"Send failed to {target[0]}: {e}")

    def _file_key(self, msg_id):
        return hmac.new(self.key, b"crossclip-file-v2" + msg_id.encode(), hashlib.sha256).digest()

    @staticmethod
    def clean_name(name):
        name = name.replace("\\", "/").rsplit("/", 1)[-1]
        name = "".join("_" if (ord(c) < 32 or c in ':*?"<>|') else c for c in name).strip()[-120:]
        return name if name not in ("", ".", "..") else "file"

    def send_file(self, ip, name, size, src, progress=None):
        """Sends one file (any object with read) and waits for the confirmation. Blocking."""
        port = next((p[2] for p in self.peers.values() if p[1] == ip), self.port)
        try:
            with socket.create_connection((ip, port), timeout=4) as s:
                s.setsockopt(socket.SOL_SOCKET, socket.SO_SNDBUF, 1 << 20)
                s.settimeout(60)
                msg_id = secrets.token_hex(8)
                header = seal(self.key, FILE, self.id, self.name, self.port, f"{size}\t{name}", b"", msg_id)
                s.sendall(struct.pack(">I", len(header)) + header)
                aes = AESGCM(self._file_key(msg_id))
                counter = sent = 0
                self.cancel_file = False
                while True:
                    if self.cancel_file:
                        raise OSError("cancelled")
                    block = src.read(CHUNK)
                    if not block:
                        break
                    sealed = aes.encrypt(b"\0\0\0\0" + struct.pack(">Q", counter), block, None)
                    counter += 1
                    s.sendall(struct.pack(">I", len(sealed)) + sealed)
                    sent += len(block)
                    if progress:
                        progress(sent, size)
                s.sendall(struct.pack(">I", 0))
                return s.recv(1) == b"\x01"
        except OSError as e:
            self.on_status(f"File send failed: {e}")
            return False

    def _receive_file(self, conn, read, msg):
        size, _, raw = msg[6].partition("\t")
        name, sink, ok = self.clean_name(raw), None, False
        try:
            size = int(size)
            sink = self.on_file_open(msg[4], name, size) if self.on_file_open else None
            if sink is None:
                return
            conn.settimeout(30)
            aes = AESGCM(self._file_key(msg[2]))
            counter = got = 0
            begin, shown = time.time(), 0.0
            self.cancel_file = False
            while True:
                if self.cancel_file:
                    raise OSError("cancelled")
                (n,) = struct.unpack(">I", read(4))
                if n == 0:
                    break
                if not 16 <= n <= CHUNK + 16:
                    raise OSError("bad chunk")
                plain = aes.decrypt(b"\0\0\0\0" + struct.pack(">Q", counter), read(n), None)
                counter += 1
                sink.write(plain)
                got += len(plain)
                if got > size:
                    raise OSError("too much data")
                if self.on_file_progress and time.time() - shown > 0.25:
                    shown = time.time()
                    self.on_file_progress(msg[4], name, got, size, got / max(shown - begin, 0.1))
            ok = got == size
            conn.sendall(b"\x01" if ok else b"\x00")
        except Exception as e:
            self.on_status(f"File receive failed: {e}")
        finally:
            if sink is not None:
                try:
                    sink.close()
                except OSError:
                    pass
                if self.on_file_done:
                    self.on_file_done(msg[4], name, size if isinstance(size, int) else 0, ok, sink)

    def _check(self, msg):
        if not msg or msg[3] == self.id:
            return None
        if not fresh(msg[1]):
            self.on_status(f"Ignored {msg[4]}: check date and time on both devices")
            return None
        if msg[2] in self.seen:
            return None
        self.seen[msg[2]] = True
        if len(self.seen) > 500:
            self.seen.pop(next(iter(self.seen)))
        return msg

    def _remember(self, msg, ip):
        old = self.peers.get(msg[3])
        self.peers[msg[3]] = (msg[4], ip, msg[5], time.time())
        if self.on_peer and (not old or old[1] != ip or old[0] != msg[4]):
            self.on_peer(msg[3], msg[4], ip)

    def _accept_loop(self):
        while self.running:
            try:
                conn, addr = self.tcp.accept()
            except OSError:
                return
            threading.Thread(target=self._receive, args=(conn, addr[0]), daemon=True).start()

    def _receive(self, conn, ip):
        def read(n):
            data = bytearray()
            while len(data) < n:
                chunk = conn.recv(min(1 << 20, n - len(data)))
                if not chunk:
                    raise OSError("closed")
                data += chunk
            return bytes(data)
        try:
            with conn:
                conn.settimeout(15)
                (n,) = struct.unpack(">I", read(4))
                if not 12 < n <= MAX_PACKET:
                    return
                msg = self._check(unseal(self.key, read(n)))
                if msg and msg[0] == FILE:
                    self._remember(msg, ip)
                    self._receive_file(conn, read, msg)
                    return
        except OSError:
            return
        if not msg:
            return
        self._remember(msg, ip)
        if msg[0] == CLIP:
            self.on_clip(msg[4], msg[6])
        elif msg[0] == IMAGE:
            self.on_image(msg[4], msg[6], msg[7])

    def _udp_loop(self):
        while self.running:
            try:
                packet, addr = self.udp.recvfrom(2048)
            except ConnectionResetError:  # Windows reports unreachable unicast this way
                continue
            except OSError:
                return
            msg = unseal(self.key, packet)
            if not msg or msg[0] != HELLO or msg[3] == self.id or not fresh(msg[1]):
                continue
            old = self.peers.get(msg[3])
            self._remember(msg, addr[0])
            if not old or time.time() - old[3] > PEER_TTL:
                self._hello(addr[0])
                self.on_status(f"Connected: {msg[4]}")

    def _hello(self, ip):
        try:
            self.udp.sendto(seal(self.key, HELLO, self.id, self.name, self.port), (ip, self.port))
        except OSError:
            pass

    def _announce_loop(self):
        while self.running:
            for ip in broadcast_targets(self.hosts):
                self._hello(ip)
            time.sleep(8)


SAVE_DIR = {"path": ""}


def save_folder():
    return SAVE_DIR["path"] or os.path.join(os.path.expanduser("~"), "Downloads", "CrossClipboard")


class FileSink:
    """A file being received; written to the chosen folder (default Downloads\\CrossClipboard)."""
    def __init__(self, name):
        folder = save_folder()
        os.makedirs(folder, exist_ok=True)
        base, ext = os.path.splitext(name)
        path, n = os.path.join(folder, name), 1
        while os.path.exists(path):
            path, n = os.path.join(folder, f"{base} ({n}){ext}"), n + 1
        self.path = path
        self.file = open(path, "wb", buffering=1 << 20)

    def write(self, data):
        self.file.write(data)

    def close(self):
        self.file.close()


def format_size(n):
    return f"{n / 1073741824:.1f} GB" if n >= 1 << 30 else f"{n / 1048576:.1f} MB" if n >= 1 << 20 else f"{n // 1024} KB"


class WindowsClipboard:
    """Text and image clipboard through the Win32 API."""
    def __init__(self):
        import ctypes
        from ctypes import wintypes as w
        self.c = ctypes
        u, k = ctypes.WinDLL("user32", use_last_error=True), ctypes.WinDLL("kernel32", use_last_error=True)
        u.OpenClipboard.argtypes, u.GetClipboardData.restype = [w.HWND], w.HANDLE
        u.SetClipboardData.argtypes, u.SetClipboardData.restype = [w.UINT, w.HANDLE], w.HANDLE
        k.GlobalAlloc.argtypes, k.GlobalAlloc.restype = [w.UINT, ctypes.c_size_t], w.HGLOBAL
        k.GlobalLock.argtypes, k.GlobalLock.restype = [w.HGLOBAL], ctypes.c_void_p
        k.GlobalUnlock.argtypes = [w.HGLOBAL]
        self.u, self.k = u, k
        # password managers mark secrets with this format
        self.last_error = ""
        self.private_format = u.RegisterClipboardFormatW("ExcludeClipboardContentFromMonitorProcessing")

    def sequence(self):
        return self.u.GetClipboardSequenceNumber()

    def _open(self):
        for _ in range(20):
            if self.u.OpenClipboard(None):
                return True
            time.sleep(0.05)
        return False

    def private(self):
        return bool(self.u.IsClipboardFormatAvailable(self.private_format))

    def get(self):
        if not self._open():
            return None
        try:
            if self.private():
                return None
            handle = self.u.GetClipboardData(13)  # CF_UNICODETEXT
            if not handle:
                return None
            pointer = self.k.GlobalLock(handle)
            try:
                return self.c.wstring_at(pointer).replace("\r\n", "\n")
            finally:
                self.k.GlobalUnlock(handle)
        finally:
            self.u.CloseClipboard()

    def get_image(self):
        """PNG bytes of a copied picture or screenshot, or None."""
        try:
            from PIL import ImageGrab
            if self.private():
                return None
            image = ImageGrab.grabclipboard()
            if image is None or isinstance(image, list):
                return None
            out = io.BytesIO()
            image.save(out, "PNG")
            return out.getvalue()
        except Exception as e:
            self.last_error = str(e)
            return None

    def _put(self, fmt, data):
        if not self._open():
            return False
        try:
            self.u.EmptyClipboard()
            handle = self.k.GlobalAlloc(2, len(data))
            self.c.memmove(self.k.GlobalLock(handle), data, len(data))
            self.k.GlobalUnlock(handle)
            return bool(self.u.SetClipboardData(fmt, handle))
        finally:
            self.u.CloseClipboard()

    def set(self, text):
        return self._put(13, (text.replace("\r\n", "\n").replace("\n", "\r\n") + "\0").encode("utf-16-le", "replace"))

    def set_image(self, data):
        from PIL import Image
        out = io.BytesIO()
        Image.open(io.BytesIO(data)).convert("RGB").save(out, "BMP")
        return self._put(8, out.getvalue()[14:])  # CF_DIB is a BMP without its file header


# ---------------------------------------------------------------- app

APP = "CrossClipboard"
RUN_KEY = r"Software\Microsoft\Windows\CurrentVersion\Run"


def install_dir():
    return os.path.join(os.environ.get("LOCALAPPDATA", os.path.expanduser("~")), APP)


def set_autostart(on):
    import winreg
    with winreg.CreateKey(winreg.HKEY_CURRENT_USER, RUN_KEY) as k:
        if on:
            exe = sys.executable
            extra = "" if getattr(sys, "frozen", False) else f' "{os.path.abspath(__file__)}"'
            winreg.SetValueEx(k, APP, 0, winreg.REG_SZ, f'"{exe}"{extra} --minimized')
        else:
            try:
                winreg.DeleteValue(k, APP)
            except OSError:
                pass


def autostart_enabled():
    import winreg
    try:
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, RUN_KEY) as k:
            winreg.QueryValueEx(k, APP)
            return True
    except OSError:
        return False


def single_instance():
    import ctypes
    handle = ctypes.windll.kernel32.CreateMutexW(None, False, "CrossClipboardSingleInstance")
    return ctypes.windll.kernel32.GetLastError() != 183, handle  # 183 = already exists


def tray_image():
    from PIL import Image, ImageDraw
    img = Image.new("RGBA", (64, 64), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    d.rounded_rectangle((4, 4, 60, 60), 14, fill=(58, 130, 247, 255))
    d.rounded_rectangle((20, 14, 44, 50), 4, fill=(255, 255, 255, 255))
    d.rectangle((26, 10, 38, 18), fill=(255, 255, 255, 255))
    return img


def main():
    import tkinter as tk
    from tkinter import ttk
    first, _mutex = single_instance()
    if not first:
        return

    folder = install_dir()
    os.makedirs(folder, exist_ok=True)
    path = os.path.join(folder, "config.json")
    try:
        with open(path, encoding="utf-8") as f:
            config = json.load(f)
    except (OSError, ValueError):
        config = {}
    config.setdefault("id", uuid.uuid4().hex)
    config.setdefault("hosts", "")
    config.setdefault("devices", [])  # saved devices: {id, name, ip, seen}
    config.setdefault("save_dir", "")
    config.setdefault("watch_shots", True)
    SAVE_DIR["path"] = config["save_dir"]
    if "key" not in config:
        config["key"] = secrets.token_hex(32)

    def save():
        with open(path, "w", encoding="utf-8") as f:
            json.dump(config, f)
    save()

    clipboard = WindowsClipboard()
    events = queue.Queue()
    state = {"core": None, "host": None, "pin": new_pin(), "sequence": clipboard.sequence(), "last": None, "visible": True}
    name = socket.gethostname()

    root = tk.Tk()
    root.title("Cross Clipboard")
    root.geometry("900x640")
    root.minsize(780, 600)
    BG, CARD, FG, DIM, ACCENT = "#0f0f11", "#1d1d21", "#f5f5f7", "#a2a2ab", "#3a82f7"
    root.configure(bg=BG)
    style = ttk.Style()
    style.theme_use("clam")
    style.configure("TButton", background="#33333a", foreground=FG, borderwidth=0, padding=8)
    style.map("TButton", background=[("active", "#44444c")])
    style.configure("Accent.TButton", background=ACCENT)
    style.map("Accent.TButton", background=[("active", "#5a9bff")])
    style.configure("TCheckbutton", background=BG, foreground=FG)
    style.configure("Bar.Horizontal.TProgressbar", troughcolor="#33333a", background=ACCENT, borderwidth=0, thickness=10)

    # two columns that share the width; the window can grow without stretching oddly
    root.columnconfigure(0, weight=1, uniform="col")
    root.columnconfigure(1, weight=1, uniform="col")
    root.rowconfigure(1, weight=1)
    left = tk.Frame(root, bg=BG)
    right = tk.Frame(root, bg=BG)
    left.grid(row=1, column=0, sticky="nsew", padx=(14, 7))
    right.grid(row=1, column=1, sticky="nsew", padx=(7, 14))

    def label(parent, text="", size=10, color=FG, **kw):
        return tk.Label(parent, text=text, bg=parent["bg"], fg=color, font=("Segoe UI", size), anchor="w", **kw)

    def card(title, parent=None, grow=False):
        parent = parent or left
        label(parent, title, 10, ACCENT).pack(fill="x", padx=4, pady=(10, 2))
        c = tk.Frame(parent, bg=CARD, padx=12, pady=10)
        c.pack(fill="both" if grow else "x", expand=grow)
        return c

    status = tk.StringVar(value="Starting...")
    top = tk.Frame(root, bg=CARD, padx=14, pady=10)
    top.grid(row=0, column=0, columnspan=2, sticky="ew", padx=14, pady=(12, 0))
    tk.Label(top, textvariable=status, bg=CARD, fg=FG, font=("Segoe UI", 11), anchor="w", wraplength=820, justify="left").pack(fill="x")
    top.bind("<Configure>", lambda e: [w.configure(wraplength=max(e.width - 30, 200)) for w in top.winfo_children() if isinstance(w, tk.Label)])

    pair = card("Pair a new device")
    pin_var = tk.StringVar(value=state["pin"])
    tk.Label(pair, textvariable=pin_var, bg=CARD, fg=FG, font=("Consolas", 30)).pack()
    label(pair, "On the other device choose \"Join\" and enter this code.", 9, DIM).pack(fill="x")

    join_card = card("Join another device")
    join_var = tk.StringVar()
    entry = tk.Entry(join_card, textvariable=join_var, font=("Consolas", 16), bg="#33333a", fg=FG,
                     insertbackground=FG, relief="flat", justify="center")
    entry.pack(fill="x", pady=(0, 6), ipady=4)

    saved_card = card("Saved devices (click to connect)", right, grow=True)
    listbox = tk.Listbox(saved_card, height=5, bg="#2a2a30", fg=FG, selectbackground=ACCENT, relief="flat",
                         font=("Segoe UI", 10), activestyle="none", exportselection=False)
    listbox.pack(fill="both", expand=True)
    ip_card = card("If a device is not found")
    hosts_var = tk.StringVar(value=config["hosts"])
    tk.Entry(ip_card, textvariable=hosts_var, bg="#33333a", fg=FG, insertbackground=FG, relief="flat").pack(fill="x", ipady=4)
    label(ip_card, "Other device's IP, separate several with spaces", 9, DIM).pack(fill="x")

    files_card = card("Send files", right)
    file_row = tk.Frame(files_card, bg=CARD)
    file_row.pack(fill="x")
    bar = ttk.Progressbar(files_card, style="Bar.Horizontal.TProgressbar", maximum=100)
    bar.pack(fill="x", pady=(10, 2))
    bar_text = tk.StringVar(value="No transfer running")
    tk.Label(files_card, textvariable=bar_text, bg=CARD, fg=DIM, font=("Segoe UI", 10), anchor="w", justify="left", wraplength=380).pack(fill="x")

    def send_files():
        from tkinter import filedialog
        core = state["core"]
        target = state.get("target")
        if not core:
            status.set("Sync is not running")
            return
        if not target:
            online = core.online()
            if len(online) == 1:
                target = online[0][2]
            else:
                status.set("Click a device in the saved list first")
                return
        paths = filedialog.askopenfilenames(title="Choose files to send")
        if not paths:
            return

        def work():
            sent = 0
            state["cancel"] = False
            for path in paths:
                if state["cancel"]:
                    break
                size, begin = os.path.getsize(path), time.time()

                def progress(done, total, path=path, begin=begin):
                    speed = done / max(time.time() - begin, 0.1)
                    events.put(("progress", f"Sending {os.path.basename(path)}", done * 100 // max(total, 1), f"{format_size(done)} of {format_size(total)}  ·  {format_size(int(speed))}/s"))
                with open(path, "rb", buffering=1 << 20) as src:
                    if core.send_file(target, os.path.basename(path), size, src, progress):
                        sent += 1
            events.put(("sent", f"Sent {sent} of {len(paths)} file(s)" + (" (cancelled)" if state["cancel"] else "")))
        threading.Thread(target=work, daemon=True).start()

    def open_received():
        folder = save_folder()
        os.makedirs(folder, exist_ok=True)
        os.startfile(folder)

    folder_var = tk.StringVar()

    def show_folder():
        folder_var.set(f"Saved in: {save_folder()}")

    def choose_folder():
        from tkinter import filedialog
        chosen = filedialog.askdirectory(title="Folder for received files")
        if chosen:
            config["save_dir"] = chosen
            SAVE_DIR["path"] = chosen
            save()
            show_folder()

    def cancel_transfer():
        state["cancel"] = True
        if state["core"]:
            state["core"].cancel_file = True

    ttk.Button(file_row, text="Send files...", style="Accent.TButton", command=send_files).pack(side="left", expand=True, fill="x", padx=(0, 4))
    ttk.Button(file_row, text="Received files", command=open_received).pack(side="left", expand=True, fill="x")

    show_folder()
    tk.Label(files_card, textvariable=folder_var, bg=CARD, fg=DIM, font=("Segoe UI", 9), anchor="w", justify="left",
             wraplength=380).pack(fill="x", pady=(6, 0))
    row2 = tk.Frame(files_card, bg=CARD)
    row2.pack(fill="x", pady=(6, 0))
    ttk.Button(row2, text="Choose folder...", command=choose_folder).pack(side="left", expand=True, fill="x", padx=(0, 4))
    ttk.Button(row2, text="Cancel transfer", command=cancel_transfer).pack(side="left", expand=True, fill="x")

    startup = tk.BooleanVar(value=autostart_enabled())

    def toggle_startup():
        set_autostart(startup.get())
    ttk.Checkbutton(root, text="Start with Windows (in the tray)", variable=startup, command=toggle_startup).grid(
        row=2, column=0, columnspan=2, sticky="w", padx=18, pady=8)

    watch = tk.BooleanVar(value=config["watch_shots"])

    def toggle_watch():
        config["watch_shots"] = watch.get()
        save()
    ttk.Checkbutton(root, text="Send screenshots saved by Win+PrtSc to the phone", variable=watch, command=toggle_watch).grid(
        row=3, column=0, columnspan=2, sticky="w", padx=18, pady=(0, 8))

    shot_dirs = [os.path.join(os.path.expanduser("~"), "Pictures", "Screenshots"),
                 os.path.join(os.environ.get("OneDrive", ""), "Pictures", "Screenshots")]
    shots = {"mark": time.time(), "tick": 0}

    def look_for_screenshots(core):
        shots["tick"] += 1
        if shots["tick"] % 4 or not core or not watch.get():
            return
        for folder in shot_dirs:
            try:
                names = [n for n in os.listdir(folder) if n.lower().endswith((".png", ".jpg", ".jpeg"))]
            except OSError:
                continue
            for n in names:
                full = os.path.join(folder, n)
                try:
                    modified = os.path.getmtime(full)
                    if modified <= shots["mark"] or time.time() - modified < 0.8:
                        continue
                    shots["mark"] = max(shots["mark"], modified)
                    with open(full, "rb") as f:
                        data = f.read()
                except OSError:
                    continue
                if 0 < len(data) <= 25 * 1024 * 1024:
                    core.send_image("image/jpeg" if n.lower().endswith((".jpg", ".jpeg")) else "image/png", data)
                    status.set(f"Screenshot sent ({format_size(len(data))})")

    tray = {"icon": None}

    def toast(text):
        status.set(text)
        if tray["icon"] and not state["visible"]:
            try:
                tray["icon"].notify(text, "Cross Clipboard")
            except Exception:
                pass

    def known_ips():
        return [d["ip"] for d in config["devices"] if d.get("ip")]

    def hosts():
        return hosts_var.get().replace(",", " ").split() + [ip for ip in known_ips() if ip not in hosts_var.get()]

    def save_device(dev_id, dev_name, ip):
        for d in config["devices"]:
            if d["id"] == dev_id or d["ip"] == ip:
                d.update(id=dev_id, name=dev_name, ip=ip, seen=time.time())
                break
        else:
            config["devices"].append({"id": dev_id, "name": dev_name, "ip": ip, "seen": time.time()})
        save()

    def start_core():
        if state["core"]:
            state["core"].stop()
        core = SyncCore(bytes.fromhex(config["key"]), config["id"], name, hosts=hosts(),
                        on_clip=lambda n, t: events.put(("clip", n, t)),
                        on_image=lambda n, m, d: events.put(("image", n, d)),
                        on_peer=lambda i, n, ip: events.put(("peer", i, n, ip)),
                        on_status=lambda s: events.put(("status", s)),
                        on_file_open=lambda f, n, size: FileSink(n),
                        on_file_progress=lambda f, n, got, size, speed: events.put(
                            ("progress", f"Receiving {n} from {f}", got * 100 // max(size, 1), f"{format_size(got)} of {format_size(size)}  ·  {format_size(int(speed))}/s")),
                        on_file_done=lambda f, n, size, ok, sink: events.put(("filedone", f, n, size, ok, sink.path)))
        try:
            core.start()
        except OSError as e:
            state["core"] = None
            status.set(f"Could not start: {e}")
            return
        state["core"] = core
        status.set("Searching for devices...")

    def new_pairing():
        if state["host"]:
            try:
                state["host"].stop()
            except OSError:
                pass
        state["pin"] = new_pin()
        pin_var.set(state["pin"])
        try:
            host = PairHost(state["pin"], bytes.fromhex(config["key"]), config["id"], name,
                            on_paired=lambda n, ip: events.put(("paired", n, ip)),
                            on_locked=lambda: events.put(("locked",)))
            host.start()
            state["host"] = host
        except OSError:
            state["host"] = None

    def do_join():
        pin = "".join(c for c in join_var.get() if c.isdigit())
        if len(pin) != 6:
            status.set("Enter the 6 digit code")
            return
        status.set("Looking for the device...")

        def work():
            result = join(pin, config["id"], name, hosts_var.get().replace(",", " ").split())
            events.put(("joined", result))
        threading.Thread(target=work, daemon=True).start()

    ttk.Button(join_card, text="Join", style="Accent.TButton", command=do_join).pack(fill="x")

    def pick(_event=None):
        selection = listbox.curselection()
        if not selection or selection[0] >= len(config["devices"]):
            return
        device = sorted(config["devices"], key=lambda d: d["name"])[selection[0]]
        state["target"] = device["ip"]
        status.set(f"Connecting to {device['name']}...")

        def work():
            core = state["core"]
            ok = bool(core and core.probe(device["ip"], 3.5))
            events.put(("probe", device["name"], ok))
        threading.Thread(target=work, daemon=True).start()
    listbox.bind("<<ListboxSelect>>", pick)

    def show():
        root.deiconify()
        root.lift()
        state["visible"] = True
        new_pairing()

    def hide():
        root.withdraw()
        state["visible"] = False
        if state["host"]:  # the pairing code is only active while the window is open
            try:
                state["host"].stop()
            except OSError:
                pass
            state["host"] = None

    def quit_app():
        if tray["icon"]:
            tray["icon"].stop()
        if state["core"]:
            state["core"].stop()
        root.destroy()

    root.protocol("WM_DELETE_WINDOW", hide)
    try:
        import pystray
        menu = pystray.Menu(pystray.MenuItem("Open", lambda: events.put(("show",)), default=True),
                            pystray.MenuItem("Quit", lambda: events.put(("quit",))))
        tray["icon"] = pystray.Icon(APP, tray_image(), "Cross Clipboard", menu)
        tray["icon"].run_detached()
    except Exception:
        tray["icon"] = None
        root.protocol("WM_DELETE_WINDOW", root.iconify)

    def refresh_devices():
        online = {ip for _, _, ip in state["core"].online()} if state["core"] else set()
        rows = [f"{'●' if d['ip'] in online else '○'}  {d['name']}  ({d['ip']})  {'online' if d['ip'] in online else 'offline'}"
                for d in sorted(config["devices"], key=lambda d: d["name"])]
        if rows != list(listbox.get(0, "end")):
            listbox.delete(0, "end")
            listbox.insert("end", *rows)

    def tick():
        core = state["core"]
        while not events.empty():
            event = events.get()
            kind = event[0]
            if kind == "clip":
                state["last"] = event[2].replace("\r\n", "\n")
                clipboard.set(event[2])
                state["sequence"] = clipboard.sequence()
                status.set(f"Copied from {event[1]} ({len(event[2])} characters)")
            elif kind == "image":
                try:
                    if clipboard.set_image(event[2]):
                        state["sequence"] = clipboard.sequence()
                        status.set(f"Screenshot from {event[1]} copied")
                except Exception as e:
                    status.set(f"Could not copy the picture: {e}")
            elif kind == "progress":
                bar["value"] = event[2]
                bar_text.set(f"{event[1]}\n{event[2]}%  ·  {event[3]}")
            elif kind == "filedone":
                if event[4]:
                    bar["value"] = 100
                    bar_text.set(f"Received {event[2]}\n{format_size(event[3])} from {event[1]}")
                    toast(f"Received {event[2]} ({format_size(event[3])}) from {event[1]}")
                else:
                    toast(f"Receiving {event[2]} failed")
                    try:
                        os.remove(event[5])
                    except OSError:
                        pass
            elif kind == "sent":
                bar["value"] = 100 if "Sent 0" not in event[1] else 0
                bar_text.set(event[1])
                toast(event[1])
            elif kind == "peer":
                save_device(event[1], event[2], event[3])
            elif kind == "status":
                status.set(event[1])
            elif kind == "paired":
                save_device("pair:" + event[2], event[1], event[2])
                toast(f"{event[1]} joined")
                new_pairing()
            elif kind == "locked":
                toast("Too many wrong codes, new code created")
                new_pairing()
            elif kind == "joined":
                if event[1]:
                    config["key"] = event[1][0].hex()
                    save_device("pair:" + event[1][2], event[1][1], event[1][2])
                    save()
                    start_core()
                    new_pairing()
                    join_var.set("")
                    toast(f"Connected with {event[1][1]}")
                else:
                    toast("No device found with this code")
            elif kind == "probe":
                toast(f"{event[1]} connected" if event[2] else f"{event[1]} is offline")
            elif kind == "show":
                show()
            elif kind == "quit":
                quit_app()
                return
        sequence = clipboard.sequence()
        if sequence != state["sequence"]:
            state["sequence"] = sequence
            text = clipboard.get()
            if core and text:
                if text != state["last"]:
                    state["last"] = text
                    core.send(text)
            elif core and not clipboard.private():
                image = clipboard.get_image()
                if image:
                    state["last"] = None
                    core.send_image("image/png", image)
                    status.set(f"Picture sent ({format_size(len(image))})")
        look_for_screenshots(core)
        refresh_devices()
        root.after(400, tick)

    def save_hosts(*_):
        config["hosts"] = hosts_var.get()
        save()
        if state["core"]:
            state["core"].hosts = hosts()
    hosts_var.trace_add("write", save_hosts)

    start_core()
    new_pairing()
    if "--minimized" in sys.argv and tray["icon"]:
        hide()
    tick()
    root.mainloop()


if __name__ == "__main__":
    main()
