# SPDX-License-Identifier: GPL-3.0-only
"""Cross Clipboard for Windows. Protocol v2 is the same as SyncCore.java in the Android app."""
import hashlib, hmac, io, json, os, queue, secrets, shutil, socket, struct, subprocess, sys, threading, time, uuid

from cryptography.hazmat.primitives.ciphers.aead import AESGCM

PORT, PAIR_PORT = 47821, 47822
MAX_PACKET = 32 * 1024 * 1024
MAX_DATA = 28 * 1024 * 1024
MAX_AGE_MS = 15 * 60 * 1000
PEER_TTL = 60
HELLO, CLIP, PAIR_REQ, PAIR_OK, IMAGE, FILE, QUEUE = 1, 2, 3, 4, 5, 6, 7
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
                 on_file_open=None, on_file_done=None, on_file_progress=None, on_queue=None):
        self.on_queue = on_queue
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

    def send_queue(self, ip, items):
        """Tells a device which files (name, size) are coming, before the first one is sent."""
        port = next((p[2] for p in self.peers.values() if p[1] == ip), self.port)
        text = "".join(f"{size}\t{name}\n" for name, size in items[:500])
        try:
            with socket.create_connection((ip, port), timeout=3) as s:
                packet = seal(self.key, QUEUE, self.id, self.name, self.port, text, b"")
                s.sendall(struct.pack(">I", len(packet)) + packet)
        except OSError:
            pass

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
        elif msg[0] == QUEUE and self.on_queue:
            items = []
            for line in msg[6].split("\n")[:500]:
                size, _, raw = line.partition("\t")
                if size.isdigit() and raw:
                    items.append((self.clean_name(raw), int(size)))
            self.on_queue(msg[4], items)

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


# ---------------------------------------------------------------- UI theme and widgets
BG, CARD, CARD2 = "#070d1a", "#0d1a2e", "#14284a"
BORDER, ACCENT, INDIGO = "#1f5384", "#38c8f5", "#5568f2"
GREEN, AMBER, RED = "#34d399", "#f5b53a", "#f05252"
FG, DIM, TRACK, NAVBG = "#f1f5fb", "#8da2bd", "#1a2b45", "#0a1426"
EMOJI = "Segoe UI Emoji"


def font(size, bold=False):
    return ("Segoe UI", size, "bold") if bold else ("Segoe UI", size)


def make_widgets(tk, ttk):
    """Custom drawn widgets (rounded cards, buttons, toggles, progress ring). tk is passed in so that the module imports without tkinter."""
    from types import SimpleNamespace

    def round_rect(c, x1, y1, x2, y2, r, **kw):
        r = max(min(r, (x2 - x1) / 2, (y2 - y1) / 2), 1)
        pts = [x1 + r, y1, x2 - r, y1, x2, y1, x2, y1 + r, x2, y2 - r, x2, y2, x2 - r, y2,
               x1 + r, y2, x1, y2, x1, y2 - r, x1, y1 + r, x1, y1]
        return c.create_polygon(pts, smooth=True, **kw)

    class Card(tk.Canvas):
        """A rounded 'glass' card. Put the content into .body."""
        def __init__(self, parent, pad=14, fill=CARD, outline=BORDER, radius=16):
            tk.Canvas.__init__(self, parent, bg=parent["bg"], highlightthickness=0, bd=0, height=20)
            self.pad, self.fill, self.outline, self.radius = pad, fill, outline, radius
            self.body = tk.Frame(self, bg=fill)
            self.win = self.create_window(pad, pad, window=self.body, anchor="nw")
            self.bind("<Configure>", self._on_size)
            self.body.bind("<Configure>", self._on_body)

        def _on_size(self, e):
            self.itemconfigure(self.win, width=max(e.width - 2 * self.pad, 1))
            self.delete("frame")
            round_rect(self, 1, 1, max(e.width - 2, 4), max(e.height - 2, 4), self.radius,
                       fill=self.fill, outline=self.outline, width=1, tags="frame")
            self.tag_lower("frame")

        def _on_body(self, e):
            want = self.body.winfo_reqheight() + 2 * self.pad
            if want != self.winfo_reqheight():
                self.configure(height=want)

    class Btn(tk.Canvas):
        KINDS = {  # fill, text, hover, border
            "primary": ("#27b5e8", "#04202c", "#52cdf5", None),
            "indigo": (INDIGO, "#ffffff", "#6b7cf6", None),
            "ghost": (CARD2, FG, "#1c3560", BORDER),
            "danger": ("#25101a", "#ff7b7b", "#34141f", "#7f1d2b"),
            "pill": ("#0f2038", DIM, "#162c4b", BORDER),
            "pill_on": ("#12406b", FG, "#17517f", ACCENT),
        }

        def __init__(self, parent, text, command, kind="ghost", height=40, width=100, size=10, radius=12):
            tk.Canvas.__init__(self, parent, bg=parent["bg"], highlightthickness=0, bd=0, height=height, width=width, cursor="hand2")
            self.text, self.command, self.kind, self.size, self.radius = text, command, kind, size, radius
            self.w, self.h, self.hover = width, height, False
            self.bind("<Configure>", self._on_size)
            self.bind("<Enter>", lambda e: self._set_hover(True))
            self.bind("<Leave>", lambda e: self._set_hover(False))
            self.bind("<ButtonRelease-1>", self._release)
            self.draw()

        def _on_size(self, e):
            self.w, self.h = e.width, e.height
            self.draw()

        def _set_hover(self, value):
            self.hover = value
            self.draw()

        def _release(self, e):
            if 0 <= e.x <= self.w and 0 <= e.y <= self.h and self.command:
                self.command()

        def set_text(self, text):
            if text != self.text:
                self.text = text
                self.draw()

        def draw(self):
            self.delete("all")
            fill, fg, hover, border = self.KINDS[self.kind]
            now = hover if self.hover else fill
            round_rect(self, 1, 1, max(self.w - 1, 4), max(self.h - 1, 4), self.radius,
                       fill=now, outline=border or now, width=1)
            self.create_text(self.w // 2, self.h // 2, text=self.text, fill=fg, font=font(self.size, True))

    class Toggle(tk.Canvas):
        def __init__(self, parent, value, command):
            tk.Canvas.__init__(self, parent, width=50, height=28, bg=parent["bg"], highlightthickness=0, bd=0, cursor="hand2")
            self.value, self.command = bool(value), command
            self.bind("<Button-1>", self._click)
            self.draw()

        def draw(self):
            self.delete("all")
            round_rect(self, 2, 2, 48, 26, 12, fill=ACCENT if self.value else "#27344d", outline="")
            x = 36 if self.value else 14
            self.create_oval(x - 10, 4, x + 10, 24, fill="#ffffff", outline="")

        def set(self, value):
            if bool(value) != self.value:
                self.value = bool(value)
                self.draw()

        def _click(self, e):
            self.value = not self.value
            self.draw()
            self.command(self.value)

    class Bar(tk.Canvas):
        def __init__(self, parent, color=ACCENT, height=6):
            tk.Canvas.__init__(self, parent, bg=parent["bg"], highlightthickness=0, bd=0, height=height)
            self.color, self.frac, self.w, self.h = color, 0.0, 100, height
            self.bind("<Configure>", self._on_size)

        def _on_size(self, e):
            self.w, self.h = e.width, e.height
            self.draw()

        def set(self, frac, color=None):
            frac = max(0.0, min(1.0, frac))
            if frac != self.frac or (color and color != self.color):
                self.frac = frac
                self.color = color or self.color
                self.draw()

        def draw(self):
            self.delete("all")
            round_rect(self, 0, 0, self.w, self.h, self.h / 2, fill=TRACK, outline="")
            if self.frac > 0:
                round_rect(self, 0, 0, max(self.w * self.frac, self.h), self.h, self.h / 2, fill=self.color, outline="")

    class Ring(tk.Canvas):
        def __init__(self, parent, size=230):
            tk.Canvas.__init__(self, parent, width=size, height=size, bg=parent["bg"], highlightthickness=0, bd=0)
            self.size, self.pct = size, -1.0
            self.set(0)

        def set(self, pct):
            pct = max(0.0, min(100.0, pct))
            if int(pct * 10) == int(self.pct * 10):
                return
            self.pct = pct
            self.delete("all")
            s, m = self.size, 18
            box = (m, m, s - m, s - m)
            self.create_oval(m - 8, m - 8, s - m + 8, s - m + 8, outline="#0f2542", width=1)
            self.create_oval(*box, outline=TRACK, width=14)
            if pct >= 99.95:
                self.create_oval(*box, outline=ACCENT, width=14)
            elif pct > 0:
                self.create_arc(*box, start=90, extent=-pct * 3.6, style="arc", outline=ACCENT, width=14)
            self.create_text(s // 2, s // 2, text=f"{int(pct)}%", fill=FG, font=("Segoe UI", 38, "bold"))

    class Wave(tk.Canvas):
        def __init__(self, parent):
            tk.Canvas.__init__(self, parent, height=84, bg=parent["bg"], highlightthickness=0, bd=0)
            self.w, self.last = 600, None
            self.bind("<Configure>", self._on_size)

        def _on_size(self, e):
            self.w = e.width
            if self.last:
                self.draw(*self.last)

        def draw(self, phase, sending, active):
            import math
            self.last = (phase, sending, active)
            self.delete("all")
            w, cy, r = self.w, 42, 30
            icons = ("🖥", "📱") if sending else ("📱", "🖥")
            for x, icon in ((r + 8, icons[0]), (w - r - 8, icons[1])):
                self.create_oval(x - r, cy - r, x + r, cy + r, fill=CARD, outline=BORDER)
                self.create_text(x, cy, text=icon, font=(EMOJI, 18), fill=FG)
            x0, x1, n = r * 2 + 28, w - r * 2 - 40, 60
            amp = 15 if active else 2
            pts = []
            for i in range(n + 1):
                x = x0 + (x1 - x0) * i / n
                pts += [x, cy + amp * math.sin(math.pi * i / n) * math.sin(i * 0.45 - phase)]
            if x1 > x0:
                self.create_line(*pts, fill=ACCENT if active else TRACK, width=2, smooth=True)
                self.create_polygon(x1 + 2, cy - 7, x1 + 16, cy, x1 + 2, cy + 7, fill=ACCENT if active else TRACK, outline="")

    class NavItem(tk.Canvas):
        def __init__(self, parent, icon, label, command):
            tk.Canvas.__init__(self, parent, height=66, bg=NAVBG, highlightthickness=0, bd=0, cursor="hand2")
            self.icon, self.label, self.command, self.active, self.w = icon, label, command, False, 200
            self.bind("<Configure>", self._on_size)
            self.bind("<ButtonRelease-1>", lambda e: self.command())

        def _on_size(self, e):
            self.w = e.width
            self.draw()

        def set_active(self, active):
            self.active = active
            self.draw()

        def draw(self):
            self.delete("all")
            cx = self.w // 2
            if self.active:
                round_rect(self, cx - 46, 5, cx + 46, 41, 18, fill="#1b3fa0", outline=ACCENT)
                self.create_rectangle(cx - 12, 61, cx + 12, 64, fill=ACCENT, outline="")
            self.create_text(cx, 23, text=self.icon, font=(EMOJI, 15), fill=FG if self.active else DIM)
            self.create_text(cx, 52, text=self.label, font=font(9, self.active), fill=FG if self.active else DIM)

    class DigitBoxes(tk.Canvas):
        def __init__(self, parent, focus):
            tk.Canvas.__init__(self, parent, height=50, bg=parent["bg"], highlightthickness=0, bd=0, cursor="xterm")
            self.text, self.focused, self.w = "", False, 300
            self.bind("<Configure>", self._on_size)
            self.bind("<Button-1>", lambda e: focus())

        def _on_size(self, e):
            self.w = e.width
            self.draw()

        def set(self, text, focused):
            self.text, self.focused = text, focused
            self.draw()

        def draw(self):
            self.delete("all")
            gap = 6
            size = max(min((self.w - gap * 5) / 6, 44), 20)
            x = (self.w - (size * 6 + gap * 5)) / 2
            for i in range(6):
                current = self.focused and i == min(len(self.text), 5)
                round_rect(self, x, 3, x + size, 3 + size, 9, fill="#0a1627", outline=ACCENT if current else BORDER, width=1)
                if i < len(self.text):
                    self.create_text(x + size / 2, 3 + size / 2, text=self.text[i], fill=FG, font=("Consolas", 16, "bold"))
                x += size + gap

    class Page(tk.Frame):
        """A scrollable page whose content column is centred and at most 720 px wide."""
        def __init__(self, parent):
            tk.Frame.__init__(self, parent, bg=BG)
            self.canvas = tk.Canvas(self, bg=BG, highlightthickness=0, bd=0)
            self.scroll = ttk.Scrollbar(self, orient="vertical", command=self.canvas.yview, style="Dark.Vertical.TScrollbar")
            self.canvas.configure(yscrollcommand=self.scroll.set)
            self.scroll.pack(side="right", fill="y")
            self.canvas.pack(side="left", fill="both", expand=True)
            self.body = tk.Frame(self.canvas, bg=BG)
            self.win = self.canvas.create_window(0, 0, window=self.body, anchor="n")
            self.canvas.bind("<Configure>", self._fit)
            self.body.bind("<Configure>", self._region)

        def _fit(self, e):
            self.canvas.itemconfigure(self.win, width=min(max(e.width - 32, 200), 720))
            self.canvas.coords(self.win, e.width // 2, 0)
            self._region(None)

        def _region(self, e):
            self.canvas.configure(scrollregion=(0, 0, max(self.canvas.winfo_width(), 1), self.body.winfo_reqheight() + 16))

        def wheel(self, delta):
            if self.body.winfo_reqheight() + 16 > self.canvas.winfo_height():
                self.canvas.yview_scroll(int(-delta / 120) or (-1 if delta > 0 else 1), "units")

    return SimpleNamespace(Card=Card, Btn=Btn, Toggle=Toggle, Bar=Bar, Ring=Ring, Wave=Wave, NavItem=NavItem,
                           DigitBoxes=DigitBoxes, Page=Page, round_rect=round_rect)


def file_icon(file_name):
    ext = os.path.splitext(file_name)[1].lower()
    if ext in (".mp4", ".mkv", ".avi", ".mov", ".webm"):
        return "🎬"
    if ext in (".png", ".jpg", ".jpeg", ".gif", ".webp", ".bmp"):
        return "🖼"
    if ext in (".zip", ".rar", ".7z", ".tar", ".gz"):
        return "🗜"
    if ext in (".pdf", ".doc", ".docx", ".txt", ".xls", ".xlsx", ".ppt", ".pptx"):
        return "📄"
    if ext in (".mp3", ".wav", ".flac", ".m4a"):
        return "🎵"
    return "📎"


def shorten(file_name, limit=34):
    if len(file_name) <= limit:
        return file_name
    base, ext = os.path.splitext(file_name)
    return base[:max(limit - len(ext) - 1, 8)] + "…" + ext


def my_ip():
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("10.255.255.255", 1))
            return s.getsockname()[0]
    except OSError:
        return "unknown"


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
    config.setdefault("watch_shots", True)   # Win+PrtSc screenshots from Pictures\Screenshots
    config.setdefault("sync_on", True)       # master switch
    config.setdefault("sync_text", True)     # text and links
    config.setdefault("sync_images", True)   # clipboard pictures and screenshots
    SAVE_DIR["path"] = config["save_dir"]
    if "key" not in config:
        config["key"] = secrets.token_hex(32)

    def save():
        with open(path, "w", encoding="utf-8") as f:
            json.dump(config, f)
    save()

    clipboard = WindowsClipboard()
    events = queue.Queue()
    state = {"core": None, "host": None, "pin": new_pin(), "sequence": clipboard.sequence(), "last": None,
             "visible": True, "target": None, "cancel": False, "page": "sync"}
    host_name = socket.gethostname()
    W = make_widgets(tk, ttk)

    root = tk.Tk()
    root.title("Cross Clipboard")
    root.geometry("760x880")
    root.minsize(560, 620)
    root.configure(bg=BG)
    style = ttk.Style()
    style.theme_use("clam")
    style.configure("Dark.Vertical.TScrollbar", background="#16294a", troughcolor=BG, bordercolor=BG,
                    arrowcolor=BG, lightcolor="#16294a", darkcolor="#16294a", relief="flat")

    status = tk.StringVar(value="Starting...")
    pin_var = tk.StringVar(value="")
    join_var = tk.StringVar()
    hosts_var = tk.StringVar(value=config["hosts"])
    title_var = tk.StringVar(value="File transfer")
    stat_var = tk.StringVar(value="")
    eta_var = tk.StringVar(value="")
    folder_var = tk.StringVar(value="")
    saved_title = tk.StringVar(value="Saved Devices (0)")

    def lab(parent, text="", size=10, color=FG, bold=False, var=None, **kw):
        opts = dict(bg=parent["bg"], fg=color, font=font(size, bold), anchor="w", justify="left")
        if var is not None:
            opts["textvariable"] = var
        else:
            opts["text"] = text
        opts.update(kw)
        return tk.Label(parent, **opts)

    def chip(parent):
        return tk.Label(parent, text="", font=font(9, True), padx=10, pady=3, bd=0, highlightthickness=1)

    def set_chip(widget, text, kind):
        color, fill = {"ok": (GREEN, "#0d3a30"), "warn": (AMBER, "#3a2c0c"), "off": (DIM, "#13233c")}[kind]
        widget.configure(text=text, fg=color, bg=fill, highlightbackground=color)

    def entry_box(parent, var, **kw):
        return tk.Entry(parent, textvariable=var, bg="#0a1627", fg=FG, insertbackground=FG, relief="flat", font=font(11),
                        highlightthickness=1, highlightbackground=BORDER, highlightcolor=ACCENT, **kw)

    def space(parent, h=10):
        tk.Frame(parent, bg=parent["bg"], height=h).pack(fill="x")

    # ------------------------------------------------------------------ transfer model
    xf = {"mode": None, "peer": "", "files": [], "state": "idle", "speed": 0.0, "phase": 0.0, "paths": [], "end": 0.0}
    row_sig = {"v": None}
    target_sig = {"v": None}
    saved_sig = {"v": None}
    rows = []

    def fmt_pin(pin):
        return f"{pin[:3]} {pin[3:]}"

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
            state["core"] = None
        if not config["sync_on"]:
            status.set("Sync is off")
            return
        core = SyncCore(bytes.fromhex(config["key"]), config["id"], host_name, hosts=hosts(),
                        on_clip=lambda n, t: events.put(("clip", n, t)),
                        on_image=lambda n, m, d: events.put(("image", n, d)),
                        on_peer=lambda i, n, ip: events.put(("peer", i, n, ip)),
                        on_status=lambda s: events.put(("status", s)),
                        on_file_open=lambda f, n, size: (events.put(("rstart", f, n, size)), FileSink(n))[1],
                        on_file_progress=lambda f, n, got, size, speed: events.put(("rprog", f, n, got, size, speed)),
                        on_file_done=lambda f, n, size, ok, sink: events.put(("filedone", f, n, size, ok, sink.path)))
        try:
            core.start()
        except OSError as e:
            state["core"] = None
            status.set(f"Could not start: {e}")
            return
        state["core"] = core
        status.set("Searching for devices...")

    def stop_core():
        if state["core"]:
            state["core"].stop()
            state["core"] = None
        status.set("Sync is off")

    def new_pairing():
        if state["host"]:
            try:
                state["host"].stop()
            except OSError:
                pass
        state["pin"] = new_pin()
        pin_var.set(fmt_pin(state["pin"]))
        try:
            host = PairHost(state["pin"], bytes.fromhex(config["key"]), config["id"], host_name,
                            on_paired=lambda n, ip: events.put(("paired", n, ip)),
                            on_locked=lambda: events.put(("locked",)))
            host.start()
            state["host"] = host
        except OSError:
            state["host"] = None

    def copy_pin():
        pin = state["pin"]
        root.clipboard_clear()
        root.clipboard_append(pin)
        root.update()
        state["last"] = pin  # do not send our own pairing code to the other devices
        toast("Code copied")

    def do_join():
        pin = "".join(c for c in join_var.get() if c.isdigit())
        if len(pin) != 6:
            status.set("Enter the 6 digit code")
            return
        status.set("Looking for the device...")

        def work():
            result = join(pin, config["id"], host_name, hosts_var.get().replace(",", " ").split())
            events.put(("joined", result))
        threading.Thread(target=work, daemon=True).start()

    def connect_device(device):
        state["target"] = device["ip"]
        target_sig["v"] = None
        status.set(f"Connecting to {device['name']}...")

        def work():
            core = state["core"]
            ok = bool(core and core.probe(device["ip"], 3.5))
            events.put(("probe", device["name"], ok))
        threading.Thread(target=work, daemon=True).start()

    def forget_device(device):
        # a device that is still on the network and has our key shows up again by itself
        config["devices"] = [d for d in config["devices"] if d is not device]
        if state["target"] == device["ip"]:
            state["target"] = None
        save()
        saved_sig["v"] = target_sig["v"] = None
        toast(f"{device['name']} forgotten")

    def retry():
        start_core()
        for d in list(config["devices"]):
            if state["core"]:
                threading.Thread(target=lambda d=d: events.put(("probe", d["name"], bool(state["core"] and state["core"].probe(d["ip"], 3.5)))),
                                 daemon=True).start()

    def save_hosts(*_):
        config["hosts"] = hosts_var.get()
        save()
        if state["core"]:
            state["core"].hosts = hosts()
    hosts_var.trace_add("write", save_hosts)

    def save_ip_and_connect():
        save_hosts()
        start_core()
        toast("Looking for the device...")

    # ------------------------------------------------------------------ files
    def choose_files():
        from tkinter import filedialog
        if xf["state"] == "active":
            status.set("A transfer is already running")
            return
        chosen = filedialog.askopenfilenames(title="Choose files to send")
        if not chosen:
            return
        xf.update(mode="send", state="ready", peer="", speed=0.0, paths=list(chosen), files=[])
        for p in chosen:
            try:
                size = os.path.getsize(p)
            except OSError:
                size = 0
            xf["files"].append({"name": os.path.basename(p), "size": size, "done": 0, "state": "queued"})
        status.set(f"{len(chosen)} file(s) ready, press Send")

    def send_files():
        core = state["core"]
        if xf["state"] == "active":
            status.set("A transfer is already running")
            return
        if xf["state"] != "ready" or not xf["paths"]:
            status.set("Choose files first")
            return
        if not core:
            status.set("Sync is not running")
            return
        target = state["target"]
        if not target:
            online = core.online()
            if len(online) == 1:
                target = online[0][2]
            else:
                status.set("Pick the device to send to first")
                return
        paths = list(xf["paths"])
        peer = next((n for _, n, ip in core.online() if ip == target), "")
        xf.update(mode="send", state="active", peer=peer, speed=0.0)
        for f in xf["files"]:
            f["state"], f["done"] = "queued", 0
        state["cancel"] = False

        def work():
            sent = 0
            for idx, p in enumerate(paths):
                if state["cancel"]:
                    break
                events.put(("sbegin", idx))
                begin = time.time()

                def progress(done, total, idx=idx, begin=begin):
                    events.put(("sprog", idx, done, total, done / max(time.time() - begin, 0.1)))
                ok = False
                try:
                    with open(p, "rb", buffering=1 << 20) as src:
                        ok = core.send_file(target, os.path.basename(p), os.path.getsize(p), src, progress)
                except OSError as e:
                    events.put(("status", f"Could not read {os.path.basename(p)}: {e}"))
                sent += 1 if ok else 0
                events.put(("send_end", idx, ok))
            events.put(("sent", sent, len(paths), state["cancel"]))
        threading.Thread(target=work, daemon=True).start()

    def cancel_transfer():
        if xf["state"] != "active":
            status.set("No transfer is running")
            return
        state["cancel"] = True
        if state["core"]:
            state["core"].cancel_file = True
        status.set("Cancelling...")

    def open_received():
        target = save_folder()
        os.makedirs(target, exist_ok=True)
        os.startfile(target)

    def choose_folder():
        from tkinter import filedialog
        chosen = filedialog.askdirectory(title="Folder for received files")
        if chosen:
            config["save_dir"] = chosen
            SAVE_DIR["path"] = chosen
            save()
            folder_var.set(save_folder())

    def connected_name():
        core = state["core"]
        if not core:
            return None
        online = core.online()
        for _, n, ip in online:
            if ip == state["target"]:
                return n
        return online[0][1] if online else None

    def render_transfer():
        files = xf["files"]
        total = sum(f["size"] for f in files)
        got = sum(f["size"] if f["state"] == "done" else f["done"] for f in files)
        pct = got * 100 / total if total else 0
        active, st = xf["state"] == "active", xf["state"]
        verb = "Sending" if xf["mode"] == "send" else "Receiving"
        title_var.set({"active": f"{verb} files", "done": "Transfer finished", "cancelled": "Transfer cancelled",
                       "ready": "Ready to send"}.get(st, "File transfer"))
        if active:
            stat_var.set(f"{format_size(got)} of {format_size(total)}  ·  {format_size(int(xf['speed']))}/s")
            if xf["speed"] > 1 and total > got:
                secs = int((total - got) / xf["speed"])
                eta_var.set(f"Approx. {secs} seconds remaining" if secs < 90 else f"Approx. {secs // 60} minutes remaining")
            else:
                eta_var.set("")
        elif st == "ready":
            stat_var.set(f"{len(files)} file(s)  ·  {format_size(total)}")
            eta_var.set("Pick a device and press Send")
        elif st in ("done", "cancelled"):
            stat_var.set(f"{format_size(got)} of {format_size(total)}")
            eta_var.set(xf["peer"] and f"{'to' if xf['mode'] == 'send' else 'from'} {xf['peer']}")
        else:
            stat_var.set("No transfer running")
            eta_var.set("Choose files to send, or wait for a phone to send some")
        ring.set(pct)
        if active:
            xf["phase"] += 0.7
        wave.draw(xf["phase"], xf["mode"] != "recv", active)
        name = connected_name()
        set_chip(files_chip, f"●  Connected to {name}" if name else "●  No device connected", "ok" if name else "off")
        folder_var.set(save_folder())
        render_rows()
        render_targets()

    def render_rows():
        files = xf["files"][-30:]
        sig = tuple((f["name"], f["state"]) for f in files)
        if sig != row_sig["v"]:
            row_sig["v"] = sig
            for child in rows_frame.winfo_children():
                child.destroy()
            del rows[:]
            count_chip.configure(text=f"{len(files)} file{'s' if len(files) != 1 else ''}")
            if not files:
                lab(rows_frame, "Nothing here yet.", 10, DIM, bg=CARD).pack(fill="x", pady=6)
            for f in files:
                line = tk.Frame(rows_frame, bg=CARD)
                line.pack(fill="x", pady=6)
                tk.Label(line, text=file_icon(f["name"]), font=(EMOJI, 17), bg=CARD, fg=FG, width=3).pack(side="left")
                mid = tk.Frame(line, bg=CARD)
                mid.pack(side="left", fill="x", expand=True)
                top = tk.Frame(mid, bg=CARD)
                top.pack(fill="x")
                lab(top, shorten(f["name"]), 11, FG, True, bg=CARD).pack(side="left")
                pct_label = lab(top, "", 10, ACCENT, True, bg=CARD, anchor="e")
                pct_label.pack(side="right")
                bottom = tk.Frame(mid, bg=CARD)
                bottom.pack(fill="x", pady=(2, 0))
                sub = lab(bottom, "", 9, DIM, bg=CARD)
                sub.pack(side="left")
                bar = W.Bar(bottom)
                bar.pack(side="left", fill="x", expand=True, padx=(10, 0))
                rows.append({"file": f, "pct": pct_label, "sub": sub, "bar": bar})
        for r in rows:
            f = r["file"]
            frac = 1.0 if f["state"] == "done" else (f["done"] / f["size"] if f["size"] else 0)
            word = {"queued": "Queued", "active": "In progress", "done": "Completed", "failed": "Failed", "cancelled": "Cancelled"}[f["state"]]
            r["sub"].configure(text=f"{format_size(f['size'])}  ·  {word}")
            r["bar"].set(frac, RED if f["state"] in ("failed", "cancelled") else ACCENT)
            r["pct"].configure(
                text="✔ 100%" if f["state"] == "done" else f"{int(frac * 100)}%" if f["state"] == "active" else "",
                fg=GREEN if f["state"] == "done" else ACCENT)

    def render_targets():
        core = state["core"]
        online = {ip for _, _, ip in core.online()} if core else set()
        devs = sorted(config["devices"], key=lambda d: d["name"].lower())
        if state["target"] not in [d["ip"] for d in devs]:
            state["target"] = None
        if state["target"] is None and len(online) == 1:
            state["target"] = next(iter(online))
        sig = (tuple((d["ip"], d["name"], d["ip"] in online) for d in devs), state["target"])
        if sig == target_sig["v"]:
            return
        target_sig["v"] = sig
        for child in targets_frame.winfo_children():
            child.destroy()
        if not devs:
            lab(targets_frame, "No saved devices yet. Pair one on the Clipboard sync page.", 10, DIM, bg=CARD).pack(fill="x")
        for d in devs:
            def pick(d=d):
                state["target"] = d["ip"]
                target_sig["v"] = None
            dot = "●" if d["ip"] in online else "○"
            label = f"{dot}  {d['name']}"
            W.Btn(targets_frame, label, pick, kind="pill_on" if d["ip"] == state["target"] else "pill",
                  height=34, width=max(len(label) * 8 + 28, 90), size=9, radius=17).pack(side="left", padx=(0, 6), pady=2)

    # ------------------------------------------------------------------ screenshots from Pictures\Screenshots
    shot_dirs = [os.path.join(os.path.expanduser("~"), "Pictures", "Screenshots"),
                 os.path.join(os.environ.get("OneDrive", ""), "Pictures", "Screenshots")]
    shots = {"mark": time.time(), "tick": 0}

    def look_for_screenshots(core):
        shots["tick"] += 1
        if shots["tick"] % 4 or not core or not config["watch_shots"] or not config["sync_images"]:
            return
        for shot_dir in shot_dirs:
            try:
                names = [n for n in os.listdir(shot_dir) if n.lower().endswith((".png", ".jpg", ".jpeg"))]
            except OSError:
                continue
            for n in names:
                full = os.path.join(shot_dir, n)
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

    # ------------------------------------------------------------------ pages: layout of the window
    root.rowconfigure(0, weight=1)
    root.columnconfigure(0, weight=1)
    holder = tk.Frame(root, bg=BG)
    holder.grid(row=0, column=0, sticky="nsew")
    holder.rowconfigure(0, weight=1)
    holder.columnconfigure(0, weight=1)
    nav = tk.Frame(root, bg=NAVBG, highlightthickness=1, highlightbackground="#12294a")
    nav.grid(row=1, column=0, sticky="ew")
    pages, nav_items = {}, {}

    def go(page_name):
        state["page"] = page_name
        pages[page_name].tkraise()
        for key, item in nav_items.items():
            item.set_active(key == page_name)

    for key, icon, text in (("files", "⇄", "File transfer"), ("sync", "📋", "Clipboard sync"), ("settings", "⚙", "Settings")):
        pages[key] = W.Page(holder)
        pages[key].grid(row=0, column=0, sticky="nsew")
        nav.columnconfigure(len(nav_items), weight=1, uniform="nav")
        nav_items[key] = W.NavItem(nav, icon, text, lambda k=key: go(k))
        nav_items[key].grid(row=0, column=len(nav_items) - 1, sticky="ew", padx=6, pady=(4, 2))
    root.bind_all("<MouseWheel>", lambda e: pages[state["page"]].wheel(e.delta))

    # ---------------------------------------------------------- page 1: File transfer
    b = pages["files"].body
    space(b, 18)
    head = tk.Frame(b, bg=BG)
    head.pack(fill="x")
    lab(head, size=24, bold=True, var=title_var).pack(anchor="w")
    files_chip = chip(head)
    files_chip.pack(anchor="w", pady=(6, 0))
    set_chip(files_chip, "●  No device connected", "off")
    ring = W.Ring(b, 230)
    ring.pack(pady=(14, 6))
    lab(b, size=13, bold=True, var=stat_var, anchor="center", justify="center").pack(fill="x")
    lab(b, size=10, color=DIM, var=eta_var, anchor="center", justify="center").pack(fill="x", pady=(2, 0))
    wave = W.Wave(b)
    wave.pack(fill="x", pady=10)

    send_card = W.Card(b)
    send_card.pack(fill="x", pady=5)
    lab(send_card.body, "Send to", 11, ACCENT, True, bg=CARD).pack(fill="x", pady=(0, 6))
    targets_frame = tk.Frame(send_card.body, bg=CARD)
    targets_frame.pack(fill="x")

    list_card = W.Card(b)
    list_card.pack(fill="x", pady=5)
    list_head = tk.Frame(list_card.body, bg=CARD)
    list_head.pack(fill="x")
    lab(list_head, "Transferring", 13, FG, True, bg=CARD).pack(side="left")
    count_chip = tk.Label(list_head, text="0 files", font=font(9, True), fg=ACCENT, bg="#12304f", padx=10, pady=2)
    count_chip.pack(side="left", padx=10)
    rows_frame = tk.Frame(list_card.body, bg=CARD)
    rows_frame.pack(fill="x", pady=(6, 0))

    save_card = W.Card(b)
    save_card.pack(fill="x", pady=5)
    save_row = tk.Frame(save_card.body, bg=CARD)
    save_row.pack(fill="x")
    tk.Label(save_row, text="📁", font=(EMOJI, 18), bg=CARD, fg=ACCENT).pack(side="left", padx=(0, 10))
    save_text = tk.Frame(save_row, bg=CARD)
    save_text.pack(side="left", fill="x", expand=True)
    lab(save_text, "Save location", 9, DIM, bg=CARD).pack(fill="x")
    lab(save_text, size=10, color=FG, var=folder_var, bg=CARD, wraplength=380).pack(fill="x")
    W.Btn(save_row, "Change  ›", choose_folder, kind="ghost", height=34, width=96, size=9).pack(side="right")

    buttons = tk.Frame(b, bg=BG)
    buttons.pack(fill="x", pady=(8, 4))
    buttons.columnconfigure(0, weight=1, uniform="b")
    buttons.columnconfigure(1, weight=1, uniform="b")
    W.Btn(buttons, "＋  Choose Files", choose_files, kind="indigo", height=46, size=11, radius=14).grid(row=0, column=0, sticky="ew", padx=(0, 5))
    W.Btn(buttons, "➤  Send", send_files, kind="primary", height=46, size=11, radius=14).grid(row=0, column=1, sticky="ew", padx=(5, 0))
    W.Btn(b, "⊗  Cancel Transfer", cancel_transfer, kind="danger", height=44, size=11, radius=14).pack(fill="x", pady=4)
    lab(b, size=10, color=DIM, var=status, anchor="center", justify="center", wraplength=640).pack(fill="x", pady=(6, 0))
    W.Btn(b, "Open received files", open_received, kind="ghost", height=36, size=9).pack(pady=(10, 20))

    # ---------------------------------------------------------- page 2: Clipboard sync
    b = pages["sync"].body
    space(b, 18)
    head = tk.Frame(b, bg=BG)
    head.pack(fill="x")
    lab(head, "Clipboard sync", 24, FG, True).pack(side="left")
    W.Btn(head, "⟳", retry, kind="ghost", height=36, width=40, size=13, radius=18).pack(side="right")

    master = W.Card(b)
    master.pack(fill="x", pady=(12, 6))
    mrow = tk.Frame(master.body, bg=CARD)
    mrow.pack(fill="x")
    lab(mrow, "Clipboard Sync", 15, FG, True, bg=CARD).pack(side="left")

    def on_master(value):
        config["sync_on"] = value
        save()
        start_core() if value else stop_core()
    master_toggle = W.Toggle(mrow, config["sync_on"], on_master)
    master_toggle.pack(side="right")
    sync_chip = chip(master.body)
    sync_chip.pack(fill="x", pady=(10, 8))
    sync_chip.configure(cursor="hand2", anchor="w", justify="left", wraplength=620)
    sync_chip.bind("<Button-1>", lambda e: retry())
    tk.Frame(master.body, bg="#173052", height=1).pack(fill="x", pady=6)
    opts = tk.Frame(master.body, bg=CARD)
    opts.pack(fill="x")
    opts.columnconfigure(0, weight=1, uniform="o")
    opts.columnconfigure(1, weight=1, uniform="o")

    def option(col, icon, title, sub, key):
        cell = tk.Frame(opts, bg=CARD)
        cell.grid(row=0, column=col, sticky="nsew", padx=(0, 8) if col == 0 else (8, 0))
        tk.Label(cell, text=icon, font=(EMOJI, 15), bg=CARD, fg=DIM).pack(side="left", padx=(0, 8))
        text = tk.Frame(cell, bg=CARD)
        text.pack(side="left", fill="x", expand=True)
        lab(text, title, 10, FG, True, bg=CARD, wraplength=140).pack(fill="x")
        if sub:
            lab(text, sub, 8, DIM, bg=CARD, wraplength=140).pack(fill="x")

        def changed(value, key=key):
            config[key] = value
            save()
        W.Toggle(cell, config[key], changed).pack(side="right")
    option(0, "🔗", "Sync Text & Links", "", "sync_text")
    option(1, "⛶", "Auto-Sync Screenshots", "Shares new screenshots instantly", "sync_images")

    pair_row = tk.Frame(b, bg=BG)
    pair_row.pack(fill="x", pady=6)
    pair_row.columnconfigure(0, weight=1, uniform="p")
    pair_row.columnconfigure(1, weight=1, uniform="p")

    pair_card = W.Card(pair_row)
    pair_card.grid(row=0, column=0, sticky="nsew", padx=(0, 6))
    lab(pair_card.body, "Your Pairing Code", 12, ACCENT, True, bg=CARD).pack(fill="x")
    pin_box = W.Card(pair_card.body, pad=6, fill="#0a2036", outline=ACCENT, radius=12)
    pin_box.pack(fill="x", pady=10)
    tk.Label(pin_box.body, textvariable=pin_var, font=("Consolas", 26, "bold"), bg="#0a2036", fg=ACCENT).pack(fill="x")
    pin_btns = tk.Frame(pair_card.body, bg=CARD)
    pin_btns.pack(fill="x")
    pin_btns.columnconfigure(0, weight=1, uniform="q")
    pin_btns.columnconfigure(1, weight=1, uniform="q")
    W.Btn(pin_btns, "New code ⟳", new_pairing, kind="ghost", height=34, size=9).grid(row=0, column=0, sticky="ew", padx=(0, 3))
    W.Btn(pin_btns, "Copy ⧉", copy_pin, kind="ghost", height=34, size=9).grid(row=0, column=1, sticky="ew", padx=(3, 0))
    lab(pair_card.body, "Enter this code on another device to link instantly.", 9, DIM, bg=CARD, wraplength=230).pack(fill="x", pady=(10, 0))

    join_card = W.Card(pair_row)
    join_card.grid(row=0, column=1, sticky="nsew", padx=(6, 0))
    lab(join_card.body, "Join Another Device", 12, FG, True, bg=CARD).pack(fill="x")
    lab(join_card.body, "6-digit code of the other device", 9, DIM, bg=CARD).pack(fill="x", pady=(4, 8))
    focus = {"on": False}
    digits = W.DigitBoxes(join_card.body, lambda: join_entry.focus_set())
    digits.pack(fill="x")
    join_entry = tk.Entry(join_card.body, textvariable=join_var, width=1, bg=CARD, fg=CARD, insertbackground=CARD,
                          relief="flat", bd=0, highlightthickness=0)
    join_entry.place(x=0, y=0, width=1, height=1)

    def draw_digits(*_):
        text = "".join(c for c in join_var.get() if c.isdigit())[:6]
        if text != join_var.get():
            join_var.set(text)
        digits.set(text, focus["on"])
    join_var.trace_add("write", draw_digits)
    join_entry.bind("<FocusIn>", lambda e: (focus.update(on=True), draw_digits()))
    join_entry.bind("<FocusOut>", lambda e: (focus.update(on=False), draw_digits()))
    join_entry.bind("<Return>", lambda e: do_join())
    draw_digits()
    space(join_card.body, 10)
    W.Btn(join_card.body, "Join Device  →", do_join, kind="primary", height=40, size=10).pack(fill="x", side="bottom")

    saved_card = W.Card(b)
    saved_card.pack(fill="x", pady=6)
    lab(saved_card.body, size=13, color=FG, bold=True, var=saved_title, bg=CARD).pack(fill="x", pady=(0, 6))
    saved_list = tk.Frame(saved_card.body, bg=CARD)
    saved_list.pack(fill="x")

    trouble = W.Card(b)
    trouble.pack(fill="x", pady=6)
    t_head = tk.Frame(trouble.body, bg=CARD, cursor="hand2")
    t_head.pack(fill="x")
    lab(t_head, "Troubleshoot / Connect via IP", 12, FG, True, bg=CARD).pack(side="left")
    arrow = tk.Label(t_head, text="⌄", font=font(13, True), bg=CARD, fg=DIM)
    arrow.pack(side="right")
    t_body = tk.Frame(trouble.body, bg=CARD)
    lab(t_body, f"This PC's IP: {my_ip()}", 10, FG, bg=CARD).pack(fill="x", pady=(10, 2))
    lab(t_body, "Other device's IP (separate several with spaces)", 9, DIM, bg=CARD).pack(fill="x", pady=(0, 4))
    entry_box(t_body, hosts_var).pack(fill="x", ipady=6)
    W.Btn(t_body, "Save IP & Connect", save_ip_and_connect, kind="ghost", height=38, size=10).pack(fill="x", pady=(8, 0))
    t_open = {"on": False}

    def toggle_trouble(_e=None):
        t_open["on"] = not t_open["on"]
        if t_open["on"]:
            t_body.pack(fill="x")
        else:
            t_body.pack_forget()
        arrow.configure(text="⌃" if t_open["on"] else "⌄")
    for w in (t_head, arrow, t_head.winfo_children()[0]):
        w.bind("<Button-1>", toggle_trouble)
    space(b, 20)

    def render_saved(online):
        devs = sorted(config["devices"], key=lambda d: d["name"].lower())
        sig = tuple((d["id"], d["ip"], d["name"], d["ip"] in online) for d in devs)
        if sig == saved_sig["v"]:
            return
        saved_sig["v"] = sig
        saved_title.set(f"Saved Devices ({len(devs)})")
        for child in saved_list.winfo_children():
            child.destroy()
        if not devs:
            lab(saved_list, "No saved devices yet. Pair a device with a code above.", 10, DIM, bg=CARD).pack(fill="x", pady=6)
        for d in devs:
            line = tk.Frame(saved_list, bg=CARD)
            line.pack(fill="x", pady=6)
            tk.Label(line, text="💻", font=(EMOJI, 17), bg="#14284a", fg=FG, width=3, pady=4).pack(side="left", padx=(0, 10))
            text = tk.Frame(line, bg=CARD)
            text.pack(side="left", fill="x", expand=True)
            lab(text, d["name"], 11, FG, True, bg=CARD).pack(fill="x")
            info = tk.Frame(text, bg=CARD)
            info.pack(fill="x")
            lab(info, d["ip"], 9, DIM, bg=CARD).pack(side="left")
            is_on = d["ip"] in online
            tk.Label(info, text="Online" if is_on else "Offline", font=font(8, True), padx=6,
                     fg=GREEN if is_on else "#ff8a8a", bg="#0d3a30" if is_on else "#3a1620").pack(side="left", padx=8)
            W.Btn(line, "Forget", lambda d=d: forget_device(d), kind="pill", height=32, width=70, size=9, radius=16).pack(side="right", padx=(6, 0))
            W.Btn(line, "Connect", lambda d=d: connect_device(d), kind="pill", height=32, width=80, size=9, radius=16).pack(side="right")

    def render_chip():
        text = status.get()
        failed = any(text.startswith(w) for w in ("Could not", "No device", "Connection failed", "Too many", "File", "Sync is off")) or "offline" in text
        online = bool(state["core"] and state["core"].online())
        text = text if len(text) <= 70 else text[:67] + "..."
        if not config["sync_on"]:
            set_chip(sync_chip, "○  Sync is off", "off")
        elif failed or not state["core"]:
            set_chip(sync_chip, f"⚠  {text}  ·  Tap to retry ⟳", "warn")
        elif online:
            set_chip(sync_chip, f"●  {text}", "ok")
        else:
            set_chip(sync_chip, f"●  {text}", "off")

    # ---------------------------------------------------------- page 3: Settings
    b = pages["settings"].body
    space(b, 18)
    lab(b, "Settings", 24, FG, True).pack(fill="x")
    lab(b, "Cross Clipboard keeps running in the tray when you close this window.", 10, DIM).pack(fill="x", pady=(2, 8))

    def setting(card_body, title, sub, value, command):
        line = tk.Frame(card_body, bg=CARD)
        line.pack(fill="x", pady=6)
        text = tk.Frame(line, bg=CARD)
        text.pack(side="left", fill="x", expand=True)
        lab(text, title, 11, FG, True, bg=CARD).pack(fill="x")
        if sub:
            lab(text, sub, 9, DIM, bg=CARD, wraplength=440).pack(fill="x")
        return W.Toggle(line, value, command)

    startup_card = W.Card(b)
    startup_card.pack(fill="x", pady=6)
    lab(startup_card.body, "Startup", 12, ACCENT, True, bg=CARD).pack(fill="x")
    setting(startup_card.body, "Start with Windows", "Opens in the tray and connects to your saved devices.",
            autostart_enabled(), lambda v: set_autostart(v)).pack(side="right")

    def watch_changed(value):
        config["watch_shots"] = value
        save()
    shot_card = W.Card(b)
    shot_card.pack(fill="x", pady=6)
    lab(shot_card.body, "Screenshots", 12, ACCENT, True, bg=CARD).pack(fill="x")
    setting(shot_card.body, "Send Win+PrtSc screenshots", "Screenshots saved in Pictures\\Screenshots go to your phone.\n"
            "Win+Shift+S and copied pictures are covered by Auto-Sync Screenshots.", config["watch_shots"], watch_changed).pack(side="right")

    recv_card = W.Card(b)
    recv_card.pack(fill="x", pady=6)
    lab(recv_card.body, "Received files", 12, ACCENT, True, bg=CARD).pack(fill="x")
    lab(recv_card.body, size=10, color=FG, var=folder_var, bg=CARD, wraplength=600).pack(fill="x", pady=(6, 8))
    recv_btns = tk.Frame(recv_card.body, bg=CARD)
    recv_btns.pack(fill="x")
    recv_btns.columnconfigure(0, weight=1, uniform="r")
    recv_btns.columnconfigure(1, weight=1, uniform="r")
    W.Btn(recv_btns, "Choose folder...", choose_folder, kind="ghost", height=38, size=10).grid(row=0, column=0, sticky="ew", padx=(0, 4))
    W.Btn(recv_btns, "Open folder", open_received, kind="ghost", height=38, size=10).grid(row=0, column=1, sticky="ew", padx=(4, 0))

    about_card = W.Card(b)
    about_card.pack(fill="x", pady=6)
    lab(about_card.body, "About", 12, ACCENT, True, bg=CARD).pack(fill="x")
    lab(about_card.body, f"Cross Clipboard for Windows\nThis PC: {host_name}\nEverything is encrypted and stays on your WiFi.",
        10, FG, bg=CARD).pack(fill="x", pady=(6, 10))
    W.Btn(about_card.body, "Quit Cross Clipboard", lambda: events.put(("quit",)), kind="danger", height=38, size=10).pack(fill="x")
    space(b, 20)

    # ------------------------------------------------------------------ tray, show/hide, main loop
    tray = {"icon": None}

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

    def find_file(file_name, states):
        for f in reversed(xf["files"]):
            if f["name"] == file_name and f["state"] in states:
                return f
        return None

    def tick():
        core = state["core"]
        while not events.empty():
            event = events.get()
            kind = event[0]
            if kind == "clip":
                if config["sync_text"]:
                    state["last"] = event[2].replace("\r\n", "\n")
                    clipboard.set(event[2])
                    state["sequence"] = clipboard.sequence()
                    status.set(f"Copied from {event[1]} ({len(event[2])} characters)")
            elif kind == "image":
                if config["sync_images"]:
                    try:
                        if clipboard.set_image(event[2]):
                            state["sequence"] = clipboard.sequence()
                            status.set(f"Screenshot from {event[1]} copied")
                    except Exception as e:
                        status.set(f"Could not copy the picture: {e}")
            elif kind == "rstart":
                if not (xf["mode"] == "recv" and xf["state"] in ("active", "done") and time.time() - xf["end"] < 15):
                    xf.update(mode="recv", files=[], paths=[], speed=0.0)
                xf.update(state="active", peer=event[1])
                state["cancel"] = False
                xf["files"].append({"name": event[2], "size": event[3], "done": 0, "state": "active"})
            elif kind == "rprog":
                f = find_file(event[2], ("active",))
                if f:
                    f["done"], f["size"] = event[3], event[4]
                    xf["speed"] = event[5]
            elif kind == "filedone":
                f = find_file(event[2], ("active",))
                if event[4]:
                    if f:
                        f["state"], f["done"] = "done", f["size"]
                    toast(f"Received {event[2]} ({format_size(event[3])}) from {event[1]}")
                else:
                    if f:
                        f["state"] = "cancelled" if state["cancel"] else "failed"
                    toast(f"Receiving {event[2]} failed")
                    try:
                        os.remove(event[5])
                    except OSError:
                        pass
                xf["end"] = time.time()
                if xf["mode"] == "recv" and not any(x["state"] == "active" for x in xf["files"]):
                    xf["state"] = "cancelled" if state["cancel"] else "done"
            elif kind == "sbegin":
                if event[1] < len(xf["files"]):
                    xf["files"][event[1]]["state"] = "active"
            elif kind == "sprog":
                if event[1] < len(xf["files"]):
                    xf["files"][event[1]]["done"] = event[2]
                    xf["speed"] = event[4]
            elif kind == "send_end":
                if event[1] < len(xf["files"]):
                    f = xf["files"][event[1]]
                    f["state"] = "done" if event[2] else ("cancelled" if state["cancel"] else "failed")
                    if event[2]:
                        f["done"] = f["size"]
            elif kind == "sent":
                for f in xf["files"]:
                    if f["state"] in ("queued", "active"):
                        f["state"] = "cancelled"
                xf.update(state="cancelled" if event[3] else "done", paths=[], end=time.time())
                toast(f"Sent {event[1]} of {event[2]} file(s)" + (" (cancelled)" if event[3] else ""))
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
                    if config["sync_text"]:
                        core.send(text)
            elif core and config["sync_images"] and not clipboard.private():
                image = clipboard.get_image()
                if image:
                    state["last"] = None
                    core.send_image("image/png", image)
                    status.set(f"Picture sent ({format_size(len(image))})")
        look_for_screenshots(core)
        online = {ip for _, _, ip in core.online()} if core else set()
        render_saved(online)
        render_chip()
        render_transfer()
        root.after(400, tick)

    new_pairing()
    folder_var.set(save_folder())
    go("sync")
    start_core()
    if "--minimized" in sys.argv and tray["icon"]:
        hide()
    tick()
    root.mainloop()


if __name__ == "__main__":
    main()
