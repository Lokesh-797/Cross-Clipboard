# SPDX-License-Identifier: GPL-3.0-only
"""Cross Clipboard for Windows. Protocol v2 is the same as SyncCore.java in the Android app."""
import hashlib, hmac, io, json, os, queue, secrets, shutil, socket, struct, subprocess, sys, threading, time, uuid

from cryptography.hazmat.primitives.ciphers.aead import AESGCM

PORT, PAIR_PORT = 47821, 47822
MAX_PACKET = 32 * 1024 * 1024
MAX_DATA = 28 * 1024 * 1024
MAX_AGE_MS = 15 * 60 * 1000
PEER_TTL = 60
HELLO, CLIP, PAIR_REQ, PAIR_OK, IMAGE, FILE, QUEUE, CANCEL = 1, 2, 3, 4, 5, 6, 7, 8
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
                 on_file_open=None, on_file_done=None, on_file_progress=None, on_queue=None, on_cancel=None):
        self.on_queue = on_queue
        self.on_cancel = on_cancel
        self.on_file_open, self.on_file_done = on_file_open, on_file_done
        self.on_file_progress = on_file_progress
        self._lock = threading.Lock()
        self._active_send = None
        self._active_recvs = {}
        self.key, self.id, self.name, self.port, self.hosts = key, device_id, name, port, list(hosts)
        self.on_clip, self.on_image, self.on_peer, self.on_status = on_clip, on_image, on_peer, on_status
        self.peers = {}  # device id -> (name, ip, port, last seen)
        self.seen = {}
        self.running = False

    def peer_ip_by_name(self, name):
        if not name:
            return None
        for n, ip, _, _ in list(self.peers.values()):
            if n == name:
                return ip
        return None

    @staticmethod
    def _abort_tx(tx):
        tx["cancelled"] = True
        conn = tx.get("conn")
        if conn is not None:
            try:
                conn.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
            try:
                conn.close()
            except OSError:
                pass

    def cancel_all(self):
        with self._lock:
            targets = list(self._active_recvs.values())
            if self._active_send is not None:
                targets.append(self._active_send)
        for tx in targets:
            self._abort_tx(tx)

    def cancel_file_transfer(self, name):
        clean = self.clean_name(name)
        with self._lock:
            targets = [tx for tx in self._active_recvs.values() if tx["name"] == clean]
            if self._active_send is not None and self._active_send["name"] == clean:
                targets.append(self._active_send)
        for tx in targets:
            self._abort_tx(tx)

    def send_cancel(self, ip, name=None):
        """Tells the other device to cancel one file (name) or the whole transfer (None). Non-blocking."""
        if not self.running or not ip:
            return
        payload = "ALL" if name is None else f"FILE\t{self.clean_name(name)}"
        port = next((p[2] for p in list(self.peers.values()) if p[1] == ip), self.port)

        def work():
            try:
                with socket.create_connection((ip, port), timeout=3) as s:
                    s.settimeout(5)
                    packet = seal(self.key, CANCEL, self.id, self.name, self.port, payload, b"")
                    s.sendall(struct.pack(">I", len(packet)) + packet)
            except OSError:
                pass
        threading.Thread(target=work, daemon=True).start()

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
        tx = None
        try:
            with socket.create_connection((ip, port), timeout=4) as s:
                tx = {"name": self.clean_name(name), "conn": s, "cancelled": False}
                with self._lock:
                    self._active_send = tx
                s.setsockopt(socket.SOL_SOCKET, socket.SO_SNDBUF, 1 << 20)
                s.settimeout(60)
                msg_id = secrets.token_hex(8)
                header = seal(self.key, FILE, self.id, self.name, self.port, f"{size}\t{name}", b"", msg_id)
                s.sendall(struct.pack(">I", len(header)) + header)
                aes = AESGCM(self._file_key(msg_id))
                counter = sent = 0
                while True:
                    if tx["cancelled"]:
                        raise OSError("cancelled")
                    block = src.read(CHUNK)
                    if not block:
                        break
                    if tx["cancelled"]:
                        raise OSError("cancelled")
                    sealed = aes.encrypt(b"\0\0\0\0" + struct.pack(">Q", counter), block, None)
                    counter += 1
                    s.sendall(struct.pack(">I", len(sealed)) + sealed)
                    sent += len(block)
                    if progress and not tx["cancelled"]:
                        progress(sent, size)
                if tx["cancelled"]:
                    raise OSError("cancelled")
                s.sendall(struct.pack(">I", 0))
                return (not tx["cancelled"]) and s.recv(1) == b"\x01" and (not tx["cancelled"])
        except OSError as e:
            if not (tx and tx["cancelled"]):
                self.on_status(f"File send failed: {e}")
            return False
        finally:
            with self._lock:
                if self._active_send is tx:
                    self._active_send = None

    def _receive_file(self, conn, read, msg):
        size, _, raw = msg[6].partition("\t")
        name, sink, tx, ok = self.clean_name(raw), None, None, False
        try:
            size = int(size)
            sink = self.on_file_open(msg[4], name, size) if self.on_file_open else None
            if sink is None:
                return
            tx = {"name": name, "conn": conn, "cancelled": False}
            with self._lock:
                self._active_recvs[sink] = tx
            conn.settimeout(30)
            aes = AESGCM(self._file_key(msg[2]))
            counter = got = 0
            begin, shown = time.time(), 0.0
            while True:
                if tx["cancelled"]:
                    raise OSError("cancelled")
                (n,) = struct.unpack(">I", read(4))
                if n == 0:
                    break
                if not 16 <= n <= CHUNK + 16:
                    raise OSError("bad chunk")
                plain = aes.decrypt(b"\0\0\0\0" + struct.pack(">Q", counter), read(n), None)
                counter += 1
                if tx["cancelled"]:
                    raise OSError("cancelled")
                sink.write(plain)
                got += len(plain)
                if got > size:
                    raise OSError("too much data")
                if self.on_file_progress and not tx["cancelled"] and time.time() - shown > 0.25:
                    shown = time.time()
                    self.on_file_progress(msg[4], name, got, size, got / max(shown - begin, 0.1))
            if not tx["cancelled"] and got == size:
                if hasattr(sink, "flush"):
                    sink.flush()
                ok = not tx["cancelled"]
            conn.sendall(b"\x01" if ok else b"\x00")
        except Exception as e:
            if not (tx and tx["cancelled"]):
                self.on_status(f"File receive failed: {e}")
        finally:
            if sink is not None:
                with self._lock:
                    self._active_recvs.pop(sink, None)
                try:
                    sink.close()
                except OSError:
                    pass
                final_ok = ok and not (tx and tx["cancelled"])
                if self.on_file_done:
                    self.on_file_done(msg[4], name, size if isinstance(size, int) else 0, final_ok, sink)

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
        elif msg[0] == CANCEL and self.on_cancel:
            if msg[6] == "ALL":
                self.cancel_all()
                self.on_cancel(msg[4], None)
            elif msg[6].startswith("FILE\t"):
                name = self.clean_name(msg[6][5:])
                self.cancel_file_transfer(name)
                self.on_cancel(msg[4], name)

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
BG1, BG2 = "#0a0f24", "#0d1330"          # page gradient (top, bottom)
BG, CARD, CARD2 = "#0b1128", "#0f1a38", "#16264d"
BORDER, ACCENT, INDIGO = "#24508f", "#2dd4f0", "#6a63f5"
GREEN, AMBER, RED = "#34d399", "#f5b53a", "#f05252"
FG, DIM, TRACK, NAVBG = "#f3f6fc", "#8ea3c2", "#1b2c4e", "#0e1730"
EMOJI = "Segoe UI Emoji"


def font(size, bold=False):
    return ("Segoe UI Semibold", size) if bold else ("Segoe UI", size)


def mix(c1, c2, t):
    t = max(0.0, min(1.0, t))
    a = [int(c1[i:i + 2], 16) for i in (1, 3, 5)]
    b = [int(c2[i:i + 2], 16) for i in (1, 3, 5)]
    return "#%02x%02x%02x" % tuple(int(a[i] + (b[i] - a[i]) * t) for i in range(3))


def make_widgets(tk, ttk):
    """Custom drawn widgets (rounded cards, gradient buttons, toggles, progress ring). tk is passed in so the module imports without tkinter."""
    import math
    from types import SimpleNamespace

    def round_rect(c, x1, y1, x2, y2, r, **kw):
        r = max(min(r, (x2 - x1) / 2, (y2 - y1) / 2), 1)
        pts = [x1 + r, y1, x2 - r, y1, x2, y1, x2, y1 + r, x2, y2 - r, x2, y2, x2 - r, y2,
               x1 + r, y2, x1, y2, x1, y2 - r, x1, y1 + r, x1, y1]
        return c.create_polygon(pts, smooth=True, **kw)

    def gradient_round(c, x1, y1, x2, y2, r, c1, c2, tags=""):
        """A rounded rectangle filled with a left-to-right colour gradient (drawn as thin vertical bands)."""
        width = max(x2 - x1, 1)
        r = max(min(r, width / 2, (y2 - y1) / 2), 1)
        steps = max(int(width / 3), 2)
        for i in range(steps):
            xa, xb = x1 + width * i / steps, x1 + width * (i + 1) / steps + 1
            xm = (xa + xb) / 2
            if xm < x1 + r:
                inset = r - math.sqrt(max(r * r - (x1 + r - xm) ** 2, 0))
            elif xm > x2 - r:
                inset = r - math.sqrt(max(r * r - (xm - (x2 - r)) ** 2, 0))
            else:
                inset = 0
            color = mix(c1, c2, (xm - x1) / width)
            c.create_rectangle(xa, y1 + inset, xb, y2 - inset, fill=color, outline=color, tags=tags)

    class Card(tk.Canvas):
        """A rounded card. Put the content into .body. fill_height cards take all the space they are given."""
        def __init__(self, parent, pad=14, fill=CARD, outline=BORDER, radius=18, fill_height=False):
            tk.Canvas.__init__(self, parent, bg=parent["bg"], highlightthickness=0, bd=0, height=20)
            self.pad, self.fill, self.outline, self.radius, self.fill_height = pad, fill, outline, radius, fill_height
            self.body = tk.Frame(self, bg=fill)
            self.win = self.create_window(pad, pad, window=self.body, anchor="nw")
            self.bind("<Configure>", self._on_size)
            self.body.bind("<Configure>", self._on_body)
            if fill_height:
                self.configure(height=110)

        def _on_size(self, e):
            opts = {"width": max(e.width - 2 * self.pad, 1)}
            if self.fill_height:
                opts["height"] = max(e.height - 2 * self.pad, 1)
            self.itemconfigure(self.win, **opts)
            self.delete("frame")
            round_rect(self, 1, 1, max(e.width - 2, 4), max(e.height - 2, 4), self.radius,
                       fill=self.fill, outline=self.outline, width=1, tags="frame")
            self.tag_lower("frame")

        def _on_body(self, e):
            if self.fill_height:
                return
            want = self.body.winfo_reqheight() + 2 * self.pad
            if want != self.winfo_reqheight():
                self.configure(height=want)

    class Btn(tk.Canvas):
        KINDS = {  # fill (or gradient start), text, hover (or gradient end), border
            "grad": (INDIGO, "#ffffff", ACCENT, None),
            "ghost": (CARD2, FG, "#1d3466", BORDER),
            "danger": ("#1d1019", "#ff7b7b", "#34141f", "#c53030"),
            "pill": ("#122244", DIM, "#1a3060", BORDER),
            "pill_on": ("#173b72", FG, "#1d4a8c", ACCENT),
        }

        def __init__(self, parent, text, command, kind="ghost", height=40, width=100, size=10, radius=14):
            tk.Canvas.__init__(self, parent, bg=parent["bg"], highlightthickness=0, bd=0, height=height, width=width, cursor="hand2")
            self.text, self.command, self.kind, self.size, self.radius = text, command, kind, size, radius
            self.w, self.h, self.hover, self.enabled = width, height, False, True
            self.bind("<Configure>", self._on_size)
            self.bind("<Enter>", lambda e: self._set_hover(True))
            self.bind("<Leave>", lambda e: self._set_hover(False))
            self.bind("<ButtonRelease-1>", self._release)
            self.draw()

        def _on_size(self, e):
            self.w, self.h = e.width, e.height
            self.draw()

        def _set_hover(self, value):
            self.hover = value and self.enabled
            self.draw()

        def _release(self, e):
            if self.enabled and 0 <= e.x <= self.w and 0 <= e.y <= self.h and self.command:
                self.command()

        def set_text(self, text):
            if text != self.text:
                self.text = text
                self.draw()

        def set_enabled(self, enabled):
            if enabled != self.enabled:
                self.enabled = enabled
                self.hover = False
                self.configure(cursor="hand2" if enabled else "arrow")
                self.draw()

        def draw(self):
            self.delete("all")
            fill, fg, hover, border = self.KINDS[self.kind]
            x2, y2 = max(self.w - 1, 4), max(self.h - 1, 4)
            if not self.enabled:
                round_rect(self, 1, 1, x2, y2, self.radius, fill="#101a31", outline="#1a2a49", width=1)
                fg = "#4b5d7e"
            elif self.kind == "grad":
                a, b = (mix(fill, hover, 0.15), mix(fill, hover, 1.0)) if self.hover else (fill, hover)
                gradient_round(self, 1, 1, x2, y2, self.radius, a, b)
            else:
                now = hover if self.hover else fill
                round_rect(self, 1, 1, x2, y2, self.radius, fill=now, outline=border or now, width=1)
            self.create_text(self.w // 2, self.h // 2, text=self.text, fill=fg, font=font(self.size, True))

    class Toggle(tk.Canvas):
        def __init__(self, parent, value, command):
            tk.Canvas.__init__(self, parent, width=50, height=28, bg=parent["bg"], highlightthickness=0, bd=0, cursor="hand2")
            self.value, self.command = bool(value), command
            self.bind("<Button-1>", self._click)
            self.draw()

        def draw(self):
            self.delete("all")
            if self.value:
                gradient_round(self, 2, 2, 48, 26, 12, INDIGO, ACCENT)
            else:
                round_rect(self, 2, 2, 48, 26, 12, fill="#27344d", outline="")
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
        def __init__(self, parent, height=6):
            tk.Canvas.__init__(self, parent, bg=parent["bg"], highlightthickness=0, bd=0, height=height)
            self.color, self.frac, self.w, self.h = None, 0.0, 100, height
            self.bind("<Configure>", self._on_size)

        def _on_size(self, e):
            self.w, self.h = e.width, e.height
            self.draw()

        def set(self, frac, color=None):
            frac = max(0.0, min(1.0, frac))
            if frac != self.frac or color != self.color:
                self.frac, self.color = frac, color
                self.draw()

        def draw(self):
            self.delete("all")
            round_rect(self, 0, 0, self.w, self.h, self.h / 2, fill=TRACK, outline="")
            if self.frac > 0:
                right = max(self.w * self.frac, self.h)
                if self.color:
                    round_rect(self, 0, 0, right, self.h, self.h / 2, fill=self.color, outline="")
                else:
                    gradient_round(self, 0, 0, right, self.h, self.h / 2, INDIGO, ACCENT)

    class Ring(tk.Canvas):
        def __init__(self, parent, size=230):
            tk.Canvas.__init__(self, parent, width=size, height=size, bg=parent["bg"], highlightthickness=0, bd=0)
            self.size, self.pct = size, -1.0
            self.set(0)

        def resize(self, size):
            size = int(size)
            if size != self.size:
                self.size, self.pct = size, -1.0
                self.configure(width=size, height=size)
                self.set(self.shown if hasattr(self, "shown") else 0)

        def set(self, pct):
            pct = max(0.0, min(100.0, pct))
            self.shown = pct
            if int(pct * 10) == int(self.pct * 10):
                return
            self.pct = pct
            self.delete("all")
            s = self.size
            thick = max(int(s * 0.06), 8)
            m = thick // 2 + 8
            box = (m, m, s - m, s - m)
            self.create_oval(m - 6, m - 6, s - m + 6, s - m + 6, outline="#10224a", width=1)
            self.create_oval(*box, outline=TRACK, width=thick)
            sweep = pct * 3.6
            a = 0.0
            while a < sweep:
                b = min(a + 4, sweep)
                self.create_arc(*box, start=90 - a, extent=-(b - a) - (0.6 if b < sweep else 0), style="arc",
                                outline=mix(INDIGO, ACCENT, a / 360 * 1.2), width=thick)
                a = b
            self.create_text(s // 2, s // 2, text=f"{int(pct)}%", fill=FG, font=("Segoe UI Semibold", max(int(s * 0.17), 14)))

    class Wave(tk.Canvas):
        def __init__(self, parent, width=360):
            tk.Canvas.__init__(self, parent, height=74, width=width, bg=parent["bg"], highlightthickness=0, bd=0)
            self.w, self.last = width, None
            self.bind("<Configure>", self._on_size)

        def _on_size(self, e):
            self.w = e.width
            if self.last:
                self.draw(*self.last)

        def draw(self, phase, sending, active):
            self.last = (phase, sending, active)
            self.delete("all")
            w, cy, r = self.w, 37, 27
            icons = ("🖥", "📱") if sending else ("📱", "🖥")
            for x, icon in ((r + 4, icons[0]), (w - r - 4, icons[1])):
                self.create_oval(x - r, cy - r, x + r, cy + r, fill=CARD, outline=ACCENT if active else BORDER, width=2)
                self.create_text(x, cy, text=icon, font=(EMOJI, 17), fill=FG)
            x0, x1, n = r * 2 + 18, w - r * 2 - 30, 64
            if x1 <= x0:
                return
            amp = 14 if active else 2
            prev = None
            for i in range(n + 1):
                x = x0 + (x1 - x0) * i / n
                y = cy + amp * math.sin(math.pi * i / n) * math.sin(i * 0.42 - phase)
                if prev:
                    self.create_line(prev[0], prev[1], x, y, fill=mix(INDIGO, ACCENT, i / n) if active else TRACK, width=2)
                prev = (x, y)
            tip = mix(INDIGO, ACCENT, 1) if active else TRACK
            self.create_polygon(x1 + 2, cy - 6, x1 + 15, cy, x1 + 2, cy + 6, fill=tip, outline="")

    class NavBar(tk.Canvas):
        """Rounded pill navigation with a gradient highlight on the active tab."""
        def __init__(self, parent, items, command):
            tk.Canvas.__init__(self, parent, height=72, bg=BG1, highlightthickness=0, bd=0)
            self.items, self.command, self.active, self.w = items, command, items[0][0], 600
            self.bind("<Configure>", self._on_size)
            self.bind("<ButtonRelease-1>", self._click)

        def _geometry(self):
            width = min(self.w - 24, 660)
            return (self.w - width) / 2, width

        def _on_size(self, e):
            self.w = e.width
            self.draw()

        def _click(self, e):
            left, width = self._geometry()
            if left <= e.x <= left + width:
                index = int((e.x - left) / (width / len(self.items)))
                self.command(self.items[min(index, len(self.items) - 1)][0])

        def set_active(self, key):
            self.active = key
            self.draw()

        def draw(self):
            self.delete("all")
            left, width = self._geometry()
            round_rect(self, left, 6, left + width, 66, 30, fill=NAVBG, outline="#1d3a68", width=1)
            seg = width / len(self.items)
            for i, (key, icon, label) in enumerate(self.items):
                x0 = left + seg * i
                cx = x0 + seg / 2
                on = key == self.active
                if on:
                    gradient_round(self, x0 + 8, 11, x0 + seg - 8, 61, 25, "#2c3fc4", "#2a86e0")
                self.create_text(cx, 27, text=icon, font=(EMOJI, 14), fill=FG if on else DIM)
                self.create_text(cx, 47, text=label, font=font(9, on), fill=FG if on else DIM)

    class DigitBoxes(tk.Canvas):
        def __init__(self, parent, focus):
            tk.Canvas.__init__(self, parent, height=46, bg=parent["bg"], highlightthickness=0, bd=0, cursor="xterm")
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
            size = max(min((self.w - gap * 5) / 6, 40), 18)
            x = (self.w - (size * 6 + gap * 5)) / 2
            for i in range(6):
                current = self.focused and i == min(len(self.text), 5)
                round_rect(self, x, 3, x + size, 3 + size, 10, fill="#0a1430", outline=ACCENT if current else BORDER, width=1)
                if i < len(self.text):
                    self.create_text(x + size / 2, 3 + size / 2, text=self.text[i], fill=FG, font=("Consolas", 15, "bold"))
                x += size + gap

    class Page(tk.Canvas):
        """A page on a navy gradient. The content (.body) always fits the window, so nothing scrolls."""
        def __init__(self, parent, maxw=1000):
            tk.Canvas.__init__(self, parent, bg=BG1, highlightthickness=0, bd=0)
            self.maxw, self.size, self.resized = maxw, (0, 0), None
            self.body = tk.Frame(self, bg=BG)
            self.win = self.create_window(0, 0, window=self.body, anchor="n")
            self.bind("<Configure>", self._fit)

        def _fit(self, e):
            w, h = min(max(e.width - 32, 200), self.maxw), max(e.height - 16, 100)
            self.delete("bg")
            steps = max(e.height // 6, 2)
            for i in range(steps):
                color = mix(BG1, BG2, i / steps)
                self.create_rectangle(0, e.height * i // steps, e.width, e.height * (i + 1) // steps + 1,
                                      fill=color, outline=color, tags="bg")
            self.tag_lower("bg")
            self.itemconfigure(self.win, width=w, height=h)
            self.coords(self.win, e.width // 2, 8)
            if (w, h) != self.size:
                self.size = (w, h)
                if self.resized:
                    self.resized(w, h)

    class Scroller(tk.Frame):
        """A list area that scrolls only when it has more rows than space (used inside cards)."""
        def __init__(self, parent):
            tk.Frame.__init__(self, parent, bg=parent["bg"])
            self.canvas = tk.Canvas(self, bg=parent["bg"], highlightthickness=0, bd=0, height=40)
            self.scroll = ttk.Scrollbar(self, orient="vertical", command=self.canvas.yview, style="Dark.Vertical.TScrollbar")
            self.canvas.configure(yscrollcommand=self.scroll.set)
            self.scroll.pack(side="right", fill="y")
            self.canvas.pack(side="left", fill="both", expand=True)
            self.inner = tk.Frame(self.canvas, bg=parent["bg"])
            self.win = self.canvas.create_window(0, 0, window=self.inner, anchor="nw")
            self.canvas.bind("<Configure>", self._fit)
            self.inner.bind("<Configure>", self._region)

        def _fit(self, e):
            self.canvas.itemconfigure(self.win, width=e.width)
            self._region(None)

        def _region(self, e):
            self.canvas.configure(scrollregion=(0, 0, max(self.canvas.winfo_width(), 1), self.inner.winfo_reqheight()))

        def wheel(self, delta):
            if self.inner.winfo_reqheight() > self.canvas.winfo_height():
                self.canvas.yview_scroll(int(-delta / 120) or (-1 if delta > 0 else 1), "units")

    return SimpleNamespace(Card=Card, Btn=Btn, Toggle=Toggle, Bar=Bar, Ring=Ring, Wave=Wave, NavBar=NavBar,
                           DigitBoxes=DigitBoxes, Page=Page, Scroller=Scroller, round_rect=round_rect)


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


def shorten(file_name, limit=30):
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
             "visible": True, "target": None, "cancel": False, "page": "sync", "skip": set(), "refuse_until": 0.0}
    refused = set()  # names of incoming files the user cancelled before they started
    host_name = socket.gethostname()
    W = make_widgets(tk, ttk)

    root = tk.Tk()
    root.title("Cross Clipboard")
    root.geometry("900x640")
    root.minsize(720, 560)
    root.configure(bg=BG1)
    style = ttk.Style()
    style.theme_use("clam")
    style.configure("Dark.Vertical.TScrollbar", background="#1c3160", troughcolor=BG, bordercolor=BG,
                    arrowcolor=BG, lightcolor="#1c3160", darkcolor="#1c3160", relief="flat", width=8)

    status = tk.StringVar(value="Starting...")
    hint = tk.StringVar(value="")  # messages for the File transfer page only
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
        return tk.Label(parent, text="", font=font(9, True), padx=12, pady=3, bd=0, highlightthickness=1)

    def set_chip(widget, text, kind):
        color, fill = {"ok": (GREEN, "#0d3a30"), "warn": (AMBER, "#3a2c0c"), "off": (DIM, "#13233c")}[kind]
        widget.configure(text=text, fg=color, bg=fill, highlightbackground=color)

    def entry_box(parent, var, **kw):
        return tk.Entry(parent, textvariable=var, bg="#0a1430", fg=FG, insertbackground=FG, relief="flat", font=font(11),
                        highlightthickness=1, highlightbackground=BORDER, highlightcolor=ACCENT, **kw)

    # ------------------------------------------------------------------ transfer model
    # xf["files"] entries: {name, size, done, state: queued|active|done|failed|cancelled, idx (send only), abort}
    xf = {"mode": None, "peer": "", "peer_ip": "", "files": [], "state": "idle", "speed": 0.0, "phase": 0.0, "paths": [], "end": 0.0, "touch": 0.0}
    layout = {"wide": None, "wave": True}
    row_sig = {"v": None}
    target_sig = {"v": None}
    saved_sig = {"v": None}
    rows = []
    tray = {"icon": None}

    def fmt_pin(pin):
        return f"{pin[:3]} {pin[3:]}"

    def toast(text):
        status.set(text)
        if tray["icon"] and not state["visible"]:
            try:
                tray["icon"].notify(text, "Cross Clipboard")
            except Exception:
                pass

    def file_toast(text):
        hint.set(text)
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

    def open_incoming(sender, file_name, size):
        clean = SyncCore.clean_name(file_name)
        if clean in refused or time.time() < state["refuse_until"]:
            refused.discard(clean)
            events.put(("rskip", clean))
            return None
        try:
            sink = FileSink(clean)
        except OSError as e:
            events.put(("status", f"Could not save {clean}: {e}"))
            return None
        events.put(("rstart", sender, clean, size))
        return sink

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
                        on_queue=lambda f, items: events.put(("rqueue", f, items)),
                        on_cancel=lambda f, n: events.put(("rcancel", f, n)),
                        on_file_open=open_incoming,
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

    # ------------------------------------------------------------------ files: choose, send, cancel
    def choose_files():
        from tkinter import filedialog
        if xf["state"] == "active":
            hint.set("A transfer is already running")
            return
        chosen = filedialog.askopenfilenames(title="Choose files to send")
        if not chosen:
            return
        xf.update(mode="send", state="ready", peer="", speed=0.0, paths=list(chosen), files=[])
        for i, p in enumerate(chosen):
            try:
                size = os.path.getsize(p)
            except OSError:
                size = 0
            xf["files"].append({"name": os.path.basename(p), "size": size, "done": 0, "state": "queued", "idx": i})
        hint.set(f"{len(chosen)} file(s) ready, press Send")

    def send_files():
        core = state["core"]
        if xf["state"] == "active":
            hint.set("A transfer is already running")
            return
        if xf["state"] != "ready" or not xf["paths"]:
            hint.set("Choose files first")
            return
        if not core:
            hint.set("Sync is not running")
            return
        target = state["target"]
        if not target:
            online = core.online()
            if len(online) == 1:
                target = online[0][2]
            else:
                hint.set("Pick the device to send to first")
                return
        paths = list(xf["paths"])
        items = [(f["name"], f["size"]) for f in xf["files"]]
        peer = next((n for _, n, ip in core.online() if ip == target), "")
        xf.update(mode="send", state="active", peer=peer, peer_ip=target, speed=0.0, touch=time.time())
        for f in xf["files"]:
            f["state"], f["done"], f["abort"] = "queued", 0, False
        state["cancel"] = False
        state["skip"] = set()
        refused.clear()
        state["refuse_until"] = 0.0
        hint.set(f"Sending {len(paths)} file(s)...")

        def work():
            sent = 0
            core.send_queue(target, items)  # the other device shows the whole list straight away
            for idx, p in enumerate(paths):
                if state["cancel"]:
                    break
                if idx in state["skip"]:
                    continue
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
                if state["cancel"] or idx in state["skip"]:
                    ok = False
                sent += 1 if ok else 0
                events.put(("send_end", idx, ok))
            events.put(("sent", sent, len(paths), state["cancel"]))
        threading.Thread(target=work, daemon=True).start()

    def current_peer_ip():
        if xf.get("peer_ip"):
            return xf["peer_ip"]
        core = state["core"]
        if core and xf.get("peer"):
            return core.peer_ip_by_name(xf["peer"])
        return state["target"]

    def cancel_all(notify=True):
        if xf["state"] != "active":
            return
        state["cancel"] = True
        for f in xf["files"]:
            if f["state"] == "queued":
                f["state"] = "cancelled"
                if xf["mode"] == "recv":
                    refused.add(SyncCore.clean_name(f["name"]))
            elif f["state"] == "active":
                f["abort"] = True
                f["state"] = "cancelled"
        if xf["mode"] == "recv":
            state["refuse_until"] = time.time() + 8.0
        core = state["core"]
        ip = current_peer_ip() if notify else None
        if core:
            core.cancel_all()
            if ip:
                core.send_cancel(ip, None)
        hint.set("Cancelling...")
        finalize_receive()

    def cancel_one(f, notify=True):
        clean = SyncCore.clean_name(f["name"])
        ip = current_peer_ip() if notify else None
        core = state["core"]
        if f["state"] == "queued":
            f["state"] = "cancelled"
            if xf["mode"] == "recv":
                refused.add(clean)      # refused when its header arrives
            else:
                state["skip"].add(f["idx"])
            if core and ip:
                core.send_cancel(ip, clean)
            finalize_receive()
        elif f["state"] == "active":
            f["abort"] = True
            f["state"] = "cancelled"
            if xf["mode"] == "send":
                state["skip"].add(f["idx"])
            if core:
                core.cancel_file_transfer(clean)   # only this file; the next one carries on
                if ip:
                    core.send_cancel(ip, clean)
            finalize_receive()
        if xf["mode"] == "send" and xf["state"] == "active" and not any(x["state"] in ("queued", "active") for x in xf["files"]):
            state["cancel"] = True

    def finalize_receive():
        """A receiving session is over when no file is waiting or running."""
        if xf["mode"] == "recv" and xf["state"] == "active" and not any(f["state"] in ("queued", "active") for f in xf["files"]):
            xf["state"] = "cancelled" if any(f["state"] == "cancelled" for f in xf["files"]) else "done"
            xf["end"] = time.time()
            xf["speed"] = 0.0

    def row_menu(event, f):
        menu = tk.Menu(root, tearoff=0, bg=CARD2, fg=FG, activebackground=INDIGO, activeforeground="#ffffff", bd=0, relief="flat")
        menu.add_command(label="Cancel", command=lambda f=f: cancel_one(f),
                         state="normal" if f["state"] in ("queued", "active") else "disabled")
        try:
            menu.tk_popup(event.x_root, event.y_root)
        finally:
            menu.grab_release()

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

    # ------------------------------------------------------------------ rendering of the transfer page
    def render_transfer():
        files = xf["files"]
        counted = [f for f in files if f["state"] != "cancelled"]
        total = sum(f["size"] for f in counted)
        got = sum(f["size"] if f["state"] == "done" else f["done"] for f in counted)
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
            stat_var.set(f"{format_size(got)} of {format_size(total)}" if counted else "All files cancelled")
            eta_var.set(xf["peer"] and f"{'to' if xf['mode'] == 'send' else 'from'} {xf['peer']}")
        else:
            stat_var.set("No transfer running")
            eta_var.set("Choose files to send, or wait for a phone to send some")
        ring.set(pct)
        if active:
            xf["phase"] += 0.7
        if layout["wave"]:
            wave.draw(xf["phase"], xf["mode"] != "recv", active)
        name = connected_name()
        set_chip(files_chip, f"●  Connected to {name}" if name else "●  No device connected", "ok" if name else "off")
        folder_var.set(save_folder())
        send_btn.set_enabled(st == "ready")
        show_cancel = active and not state["cancel"]   # hidden as soon as it was pressed, and when nothing runs
        if show_cancel != layout.get("cancel_shown"):
            layout["cancel_shown"] = show_cancel
            if show_cancel:
                cancel_btn.grid()
            else:
                cancel_btn.grid_remove()
        render_rows()
        render_targets()

    def render_rows():
        files = xf["files"][-60:]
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
                line.pack(fill="x", pady=4)
                tk.Label(line, text=file_icon(f["name"]), font=(EMOJI, 15), bg="#14284f", fg=FG, width=3, pady=3).pack(side="left", padx=(0, 10))
                menu_button = tk.Label(line, text="⋮", font=font(15, True), bg=CARD, fg=DIM, cursor="hand2", padx=6)
                menu_button.pack(side="right")
                menu_button.bind("<Button-1>", lambda e, f=f: row_menu(e, f))
                mid = tk.Frame(line, bg=CARD)
                mid.pack(side="left", fill="x", expand=True)
                top = tk.Frame(mid, bg=CARD)
                top.pack(fill="x")
                lab(top, shorten(f["name"]), 10, FG, True, bg=CARD).pack(side="left")
                pct_label = lab(top, "", 9, ACCENT, True, bg=CARD, anchor="e")
                pct_label.pack(side="right")
                bottom = tk.Frame(mid, bg=CARD)
                bottom.pack(fill="x", pady=(2, 0))
                sub = lab(bottom, "", 8, DIM, bg=CARD)
                sub.pack(side="left")
                bar = W.Bar(bottom)
                bar.pack(side="left", fill="x", expand=True, padx=(10, 0))
                rows.append({"file": f, "pct": pct_label, "sub": sub, "bar": bar})
        for r in rows:
            f = r["file"]
            frac = 1.0 if f["state"] == "done" else (f["done"] / f["size"] if f["size"] else 0)
            word = {"queued": "Queued", "active": "In progress", "done": "Completed", "failed": "Failed", "cancelled": "Cancelled"}[f["state"]]
            r["sub"].configure(text=f"{format_size(f['size'])}  ·  {word}")
            r["bar"].set(frac, RED if f["state"] in ("failed", "cancelled") else None)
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
            lab(targets_frame, "No saved devices yet. Pair one on the Clipboard sync page.", 9, DIM, bg=CARD).pack(fill="x")
        for d in devs:
            def pick(d=d):
                state["target"] = d["ip"]
                target_sig["v"] = None
            label = f"{'●' if d['ip'] in online else '○'}  {d['name']}"
            W.Btn(targets_frame, label, pick, kind="pill_on" if d["ip"] == state["target"] else "pill",
                  height=30, width=max(len(label) * 8 + 24, 90), size=9, radius=15).pack(side="left", padx=(0, 6))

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

    # ------------------------------------------------------------------ window: pages and the pill navigation
    root.rowconfigure(0, weight=1)
    root.columnconfigure(0, weight=1)
    holder = tk.Frame(root, bg=BG1)
    holder.grid(row=0, column=0, sticky="nsew")
    holder.rowconfigure(0, weight=1)
    holder.columnconfigure(0, weight=1)
    pages = {key: W.Page(holder) for key in ("files", "sync", "settings")}
    for page in pages.values():
        page.grid(row=0, column=0, sticky="nsew")
    nav = W.NavBar(root, [("files", "⇄", "File transfer"), ("sync", "📋", "Clipboard sync"), ("settings", "⚙", "Settings")],
                   lambda key: go(key))
    nav.grid(row=1, column=0, sticky="ew")

    def go(page_name):
        state["page"] = page_name
        # Page subclasses tk.Canvas, where .tkraise() is aliased to tag_raise()
        tk.Misc.tkraise(pages[page_name])
        nav.set_active(page_name)

    scrollers = []
    root.bind_all("<MouseWheel>", lambda e: [s.wheel(e.delta) for s in scrollers if s.winfo_ismapped() and state["page"] in s.pages])

    # ---------------------------------------------------------- page 1: File transfer (two columns when wide)
    b = pages["files"].body
    b.columnconfigure(0, weight=1, uniform="fc")
    b.columnconfigure(1, weight=1, uniform="fc")
    b.rowconfigure(0, weight=1)
    left = tk.Frame(b, bg=BG)
    right = tk.Frame(b, bg=BG)
    left.rowconfigure(0, weight=1)
    left.columnconfigure(0, weight=1)
    left_in = tk.Frame(left, bg=BG)
    left_in.grid(row=0, column=0)
    title_label = lab(left_in, size=28, bold=True, var=title_var, anchor="center", justify="center")
    title_label.pack(fill="x")
    files_chip = chip(left_in)
    files_chip.pack(pady=(6, 0))
    set_chip(files_chip, "●  No device connected", "off")
    ring = W.Ring(left_in, 230)
    ring.pack(pady=(10, 4))
    lab(left_in, size=12, bold=True, var=stat_var, anchor="center", justify="center").pack(fill="x")
    lab(left_in, size=9, color=DIM, var=eta_var, anchor="center", justify="center").pack(fill="x", pady=(2, 0))
    wave = W.Wave(left_in)
    wave.pack(fill="x", pady=(8, 0))

    right.columnconfigure(0, weight=1)
    right.rowconfigure(1, weight=1)
    send_card = W.Card(right, pad=10)
    send_card.grid(row=0, column=0, sticky="ew", pady=(0, 6))
    send_row = tk.Frame(send_card.body, bg=CARD)
    send_row.pack(fill="x")
    lab(send_row, "Send to", 10, ACCENT, True, bg=CARD).pack(side="left", padx=(0, 10))
    targets_frame = tk.Frame(send_row, bg=CARD)
    targets_frame.pack(side="left", fill="x", expand=True)

    list_card = W.Card(right, pad=12, fill_height=True)
    list_card.grid(row=1, column=0, sticky="nsew", pady=6)
    list_head = tk.Frame(list_card.body, bg=CARD)
    list_head.pack(fill="x")
    lab(list_head, "Transferring", 12, FG, True, bg=CARD).pack(side="left")
    count_chip = tk.Label(list_head, text="0 files", font=font(9, True), fg=ACCENT, bg="#123058", padx=10, pady=1)
    count_chip.pack(side="left", padx=10)
    list_scroller = W.Scroller(list_card.body)
    list_scroller.pages = ("files",)
    scrollers.append(list_scroller)
    list_scroller.pack(fill="both", expand=True, pady=(6, 0))
    rows_frame = list_scroller.inner

    save_card = W.Card(right, pad=10)
    save_card.grid(row=2, column=0, sticky="ew", pady=6)
    save_row = tk.Frame(save_card.body, bg=CARD)
    save_row.pack(fill="x")
    tk.Label(save_row, text="📁", font=(EMOJI, 16), bg=CARD, fg=ACCENT).pack(side="left", padx=(0, 10))
    W.Btn(save_row, "Change  ›", choose_folder, kind="ghost", height=30, width=88, size=9, radius=15).pack(side="right")
    save_text = tk.Frame(save_row, bg=CARD)
    save_text.pack(side="left", fill="x", expand=True)
    lab(save_text, "Save location", 8, DIM, bg=CARD).pack(fill="x")
    lab(save_text, size=9, color=FG, var=folder_var, bg=CARD, wraplength=260).pack(fill="x")

    buttons = tk.Frame(right, bg=BG)
    buttons.grid(row=3, column=0, sticky="ew", pady=6)
    buttons.columnconfigure(0, weight=1, uniform="b")
    buttons.columnconfigure(1, weight=1, uniform="b")
    W.Btn(buttons, "＋  Choose Files", choose_files, kind="grad", height=42, size=11, radius=21).grid(row=0, column=0, sticky="ew", padx=(0, 5))
    send_btn = W.Btn(buttons, "➤  Send", send_files, kind="grad", height=42, size=11, radius=21)
    send_btn.grid(row=0, column=1, sticky="ew", padx=(5, 0))
    send_btn.set_enabled(False)
    cancel_btn = W.Btn(right, "⊗  Cancel all", cancel_all, kind="danger", height=40, size=10, radius=20)
    cancel_btn.grid(row=4, column=0, sticky="ew", pady=(0, 4))
    cancel_btn.grid_remove()
    layout["cancel_shown"] = False
    lab(right, size=9, color=DIM, var=hint, anchor="center", justify="center", wraplength=360).grid(row=5, column=0, sticky="ew")

    def layout_files(w, h):
        wide = w >= 800
        if layout["wide"] != wide:
            layout["wide"] = wide
            if wide:
                b.rowconfigure(0, weight=1)
                b.rowconfigure(1, weight=0)
                left.grid(row=0, column=0, columnspan=1, sticky="nsew", padx=(0, 10))
                right.grid(row=0, column=1, columnspan=1, sticky="nsew", padx=(10, 0))
            else:
                b.rowconfigure(0, weight=0)
                b.rowconfigure(1, weight=1)
                left.grid(row=0, column=0, columnspan=2, sticky="ew", padx=0)
                right.grid(row=1, column=0, columnspan=2, sticky="nsew", padx=0)
        if wide:
            size = max(110, min(h - 250, 270, w // 2 - 50))
            title_label.configure(font=font(28, True))
            want_wave = h >= 430
        else:
            size = max(80, min(h - 520, 190))
            title_label.configure(font=font(22, True))
            want_wave = h >= 700
        ring.resize(size)
        if want_wave != layout["wave"]:
            layout["wave"] = want_wave
            if want_wave:
                wave.pack(fill="x", pady=(8, 0))
            else:
                wave.pack_forget()
    pages["files"].resized = layout_files

    # ---------------------------------------------------------- page 2: Clipboard sync
    b = pages["sync"].body
    b.columnconfigure(0, weight=1)
    b.rowconfigure(3, weight=1)
    head = tk.Frame(b, bg=BG)
    head.grid(row=0, column=0, sticky="ew", pady=(4, 6))
    lab(head, "Clipboard sync", 22, FG, True).pack(side="left")
    W.Btn(head, "⟳", retry, kind="ghost", height=34, width=38, size=13, radius=17).pack(side="right")

    master = W.Card(b, pad=12)
    master.grid(row=1, column=0, sticky="ew", pady=4)
    mrow = tk.Frame(master.body, bg=CARD)
    mrow.pack(fill="x")
    lab(mrow, "Clipboard Sync", 14, FG, True, bg=CARD).pack(side="left")

    def on_master(value):
        config["sync_on"] = value
        save()
        start_core() if value else stop_core()
    W.Toggle(mrow, config["sync_on"], on_master).pack(side="right")
    sync_chip = chip(master.body)
    sync_chip.pack(fill="x", pady=(8, 8))
    sync_chip.configure(cursor="hand2", anchor="w", justify="left", wraplength=640)
    sync_chip.bind("<Button-1>", lambda e: retry())
    opts = tk.Frame(master.body, bg=CARD)
    opts.pack(fill="x")
    opts.columnconfigure(0, weight=1, uniform="o")
    opts.columnconfigure(1, weight=1, uniform="o")

    def option(col, icon, title, sub, key):
        cell = tk.Frame(opts, bg=CARD)
        cell.grid(row=0, column=col, sticky="nsew", padx=(0, 8) if col == 0 else (8, 0))
        tk.Label(cell, text=icon, font=(EMOJI, 14), bg=CARD, fg=DIM).pack(side="left", padx=(0, 8))
        text = tk.Frame(cell, bg=CARD)
        text.pack(side="left", fill="x", expand=True)
        lab(text, title, 10, FG, True, bg=CARD, wraplength=170).pack(fill="x")
        if sub:
            lab(text, sub, 8, DIM, bg=CARD, wraplength=170).pack(fill="x")

        def changed(value, key=key):
            config[key] = value
            save()
        W.Toggle(cell, config[key], changed).pack(side="right")
    option(0, "🔗", "Sync Text & Links", "", "sync_text")
    option(1, "⛶", "Auto-Sync Screenshots", "Shares new screenshots instantly", "sync_images")

    pair_row = tk.Frame(b, bg=BG)
    pair_row.grid(row=2, column=0, sticky="ew", pady=4)
    pair_row.columnconfigure(0, weight=1, uniform="p")
    pair_row.columnconfigure(1, weight=1, uniform="p")

    pair_card = W.Card(pair_row, pad=12)
    pair_card.grid(row=0, column=0, sticky="nsew", padx=(0, 5))
    lab(pair_card.body, "Your Pairing Code", 11, ACCENT, True, bg=CARD).pack(fill="x")
    pin_box = W.Card(pair_card.body, pad=4, fill="#0a2042", outline=ACCENT, radius=12)
    pin_box.pack(fill="x", pady=8)
    tk.Label(pin_box.body, textvariable=pin_var, font=("Consolas", 22, "bold"), bg="#0a2042", fg=ACCENT).pack(fill="x")
    pin_btns = tk.Frame(pair_card.body, bg=CARD)
    pin_btns.pack(fill="x")
    pin_btns.columnconfigure(0, weight=1, uniform="q")
    pin_btns.columnconfigure(1, weight=1, uniform="q")
    W.Btn(pin_btns, "New code ⟳", new_pairing, kind="ghost", height=32, size=9, radius=16).grid(row=0, column=0, sticky="ew", padx=(0, 3))
    W.Btn(pin_btns, "Copy ⧉", copy_pin, kind="ghost", height=32, size=9, radius=16).grid(row=0, column=1, sticky="ew", padx=(3, 0))
    lab(pair_card.body, "Enter this code on another device to link instantly.", 8, DIM, bg=CARD, wraplength=250).pack(fill="x", pady=(8, 0))

    join_card = W.Card(pair_row, pad=12)
    join_card.grid(row=0, column=1, sticky="nsew", padx=(5, 0))
    lab(join_card.body, "Join Another Device", 11, FG, True, bg=CARD).pack(fill="x")
    lab(join_card.body, "6-digit code of the other device", 8, DIM, bg=CARD).pack(fill="x", pady=(2, 6))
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
    W.Btn(join_card.body, "Join Device  →", do_join, kind="grad", height=36, size=10, radius=18).pack(fill="x", pady=(8, 0))

    saved_card = W.Card(b, pad=12, fill_height=True)
    saved_card.grid(row=3, column=0, sticky="nsew", pady=4)
    lab(saved_card.body, size=12, color=FG, bold=True, var=saved_title, bg=CARD).pack(fill="x", pady=(0, 4))
    saved_scroller = W.Scroller(saved_card.body)
    saved_scroller.pages = ("sync",)
    scrollers.append(saved_scroller)
    saved_scroller.pack(fill="both", expand=True)
    saved_list = saved_scroller.inner

    trouble = W.Card(b, pad=10)
    trouble.grid(row=4, column=0, sticky="ew", pady=(4, 0))
    t_head = tk.Frame(trouble.body, bg=CARD, cursor="hand2")
    t_head.pack(fill="x")
    t_title = lab(t_head, "Troubleshoot / Connect via IP", 11, FG, True, bg=CARD)
    t_title.pack(side="left")
    arrow = tk.Label(t_head, text="⌄", font=font(13, True), bg=CARD, fg=DIM)
    arrow.pack(side="right")
    t_body = tk.Frame(trouble.body, bg=CARD)
    lab(t_body, f"This PC's IP: {my_ip()}", 9, FG, bg=CARD).pack(fill="x", pady=(8, 2))
    lab(t_body, "Other device's IP (separate several with spaces)", 8, DIM, bg=CARD).pack(fill="x", pady=(0, 4))
    entry_box(t_body, hosts_var).pack(fill="x", ipady=5)
    W.Btn(t_body, "Save IP & Connect", save_ip_and_connect, kind="ghost", height=34, size=10, radius=17).pack(fill="x", pady=(8, 0))
    t_open = {"on": False}

    def toggle_trouble(_e=None):
        t_open["on"] = not t_open["on"]
        if t_open["on"]:
            t_body.pack(fill="x")
        else:
            t_body.pack_forget()
        arrow.configure(text="⌃" if t_open["on"] else "⌄")
    for w in (t_head, arrow, t_title):
        w.bind("<Button-1>", toggle_trouble)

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
            line.pack(fill="x", pady=4)
            tk.Label(line, text="💻", font=(EMOJI, 15), bg="#14284f", fg=FG, width=3, pady=3).pack(side="left", padx=(0, 10))
            text = tk.Frame(line, bg=CARD)
            text.pack(side="left", fill="x", expand=True)
            lab(text, d["name"], 10, FG, True, bg=CARD).pack(fill="x")
            info = tk.Frame(text, bg=CARD)
            info.pack(fill="x")
            lab(info, d["ip"], 8, DIM, bg=CARD).pack(side="left")
            is_on = d["ip"] in online
            tk.Label(info, text="Online" if is_on else "Offline", font=font(8, True), padx=6,
                     fg=GREEN if is_on else "#ff8a8a", bg="#0d3a30" if is_on else "#3a1620").pack(side="left", padx=8)
            W.Btn(line, "Forget", lambda d=d: forget_device(d), kind="pill", height=30, width=70, size=9, radius=15).pack(side="right", padx=(6, 0))
            connect = W.Btn(line, "Connect", lambda d=d: connect_device(d), kind="pill", height=30, width=82, size=9, radius=15)
            connect.pack(side="right")
            connect.set_enabled(not is_on)  # already connected

    def render_chip():
        text = status.get()
        failed = any(text.startswith(w) for w in ("Could not", "No device", "Connection failed", "Too many")) or "offline" in text
        online = bool(state["core"] and state["core"].online())
        text = text if len(text) <= 80 else text[:77] + "..."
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
    b.columnconfigure(0, weight=1)
    lab(b, "Settings", 22, FG, True).pack(fill="x", pady=(4, 0))
    lab(b, "Cross Clipboard keeps running in the tray when you close this window.", 9, DIM).pack(fill="x", pady=(2, 6))

    def setting(card_body, title, sub, value, command):
        line = tk.Frame(card_body, bg=CARD)
        line.pack(fill="x", pady=4)
        toggle = W.Toggle(line, value, command)
        toggle.pack(side="right")
        text = tk.Frame(line, bg=CARD)
        text.pack(side="left", fill="x", expand=True)
        lab(text, title, 10, FG, True, bg=CARD).pack(fill="x")
        if sub:
            lab(text, sub, 8, DIM, bg=CARD, wraplength=520).pack(fill="x")
        return toggle

    startup_card = W.Card(b, pad=12)
    startup_card.pack(fill="x", pady=4)
    lab(startup_card.body, "Startup", 11, ACCENT, True, bg=CARD).pack(fill="x")
    setting(startup_card.body, "Start with Windows", "Opens in the tray and connects to your saved devices.",
            autostart_enabled(), lambda v: set_autostart(v))

    def watch_changed(value):
        config["watch_shots"] = value
        save()
    shot_card = W.Card(b, pad=12)
    shot_card.pack(fill="x", pady=4)
    lab(shot_card.body, "Screenshots", 11, ACCENT, True, bg=CARD).pack(fill="x")
    setting(shot_card.body, "Send Win+PrtSc screenshots",
            "Screenshots saved in Pictures\\Screenshots go to your phone. Win+Shift+S and copied pictures are covered by Auto-Sync Screenshots.",
            config["watch_shots"], watch_changed)

    recv_card = W.Card(b, pad=12)
    recv_card.pack(fill="x", pady=4)
    lab(recv_card.body, "Received files", 11, ACCENT, True, bg=CARD).pack(fill="x")
    lab(recv_card.body, size=9, color=FG, var=folder_var, bg=CARD, wraplength=600).pack(fill="x", pady=(4, 6))
    recv_btns = tk.Frame(recv_card.body, bg=CARD)
    recv_btns.pack(fill="x")
    recv_btns.columnconfigure(0, weight=1, uniform="r")
    recv_btns.columnconfigure(1, weight=1, uniform="r")
    W.Btn(recv_btns, "Choose folder...", choose_folder, kind="ghost", height=34, size=10, radius=17).grid(row=0, column=0, sticky="ew", padx=(0, 4))
    W.Btn(recv_btns, "Open folder", open_received, kind="ghost", height=34, size=10, radius=17).grid(row=0, column=1, sticky="ew", padx=(4, 0))

    about_card = W.Card(b, pad=12)
    about_card.pack(fill="x", pady=4)
    lab(about_card.body, "About", 11, ACCENT, True, bg=CARD).pack(fill="x")
    lab(about_card.body, f"Cross Clipboard for Windows  ·  This PC: {host_name}\nEverything is encrypted and stays on your WiFi.",
        9, FG, bg=CARD).pack(fill="x", pady=(4, 8))
    W.Btn(about_card.body, "Quit Cross Clipboard", lambda: events.put(("quit",)), kind="danger", height=34, size=10, radius=17).pack(fill="x")

    # ------------------------------------------------------------------ tray, show/hide, main loop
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
        for f in xf["files"]:
            if f["name"] == file_name and f["state"] in states:
                return f
        return None

    def begin_receiving(sender):
        """Starts a new receiving list, or keeps adding to the one that is still running."""
        if not (xf["mode"] == "recv" and xf["state"] == "active"):
            xf.update(mode="recv", state="active", files=[], paths=[], speed=0.0)
            refused.clear()
            state["refuse_until"] = 0.0
            state["cancel"] = False
        core = state["core"]
        ip = core.peer_ip_by_name(sender) if core else None
        xf.update(peer=sender, peer_ip=ip or xf.get("peer_ip", ""), touch=time.time())

    def handle(event):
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
        elif kind == "rqueue":   # the sender announced its whole list
            begin_receiving(event[1])
            for n, size in event[2]:
                n = SyncCore.clean_name(n)
                if not find_file(n, ("queued", "active")):
                    xf["files"].append({"name": n, "size": size, "done": 0, "state": "queued"})
        elif kind == "rstart":
            begin_receiving(event[1])
            f = find_file(event[2], ("queued",))
            if f:
                f["state"], f["size"] = "active", event[3]
            else:
                xf["files"].append({"name": event[2], "size": event[3], "done": 0, "state": "active"})
        elif kind == "rcancel":
            sender, name = event[1], event[2]
            if name is None:
                cancel_all(notify=False)
                file_toast(f"Transfer cancelled by {sender}")
            else:
                clean = SyncCore.clean_name(name)
                f = find_file(clean, ("queued", "active"))
                if f:
                    cancel_one(f, notify=False)
                elif xf["mode"] == "recv":
                    refused.add(clean)
                    finalize_receive()
        elif kind == "rskip":    # a file the user cancelled arrived and was refused
            f = find_file(event[1], ("queued",))
            if f:
                f["state"] = "cancelled"
            xf["touch"] = time.time()
            finalize_receive()
        elif kind == "rprog":
            f = find_file(event[2], ("active",))
            if f and not f.get("abort"):
                f["done"], f["size"] = event[3], event[4]
                xf["speed"] = event[5]
                xf["touch"] = time.time()
        elif kind == "filedone":
            f = find_file(event[2], ("active",)) or find_file(event[2], ("cancelled",))
            if event[4] and not (f and (f.get("abort") or f["state"] == "cancelled")):
                if f:
                    f["state"], f["done"] = "done", f["size"]
                file_toast(f"Received {event[2]} ({format_size(event[3])}) from {event[1]}")
            else:
                was_cancelled = bool(state["cancel"] or (f and (f.get("abort") or f["state"] == "cancelled")))
                if f:
                    f["state"] = "cancelled" if was_cancelled else "failed"
                file_toast(f"Receiving {event[2]} {'cancelled' if was_cancelled else 'failed'}")
                try:
                    os.remove(event[5])
                except OSError:
                    pass
            xf["touch"] = time.time()
            finalize_receive()
        elif kind == "sbegin":
            if event[1] < len(xf["files"]):
                f = xf["files"][event[1]]
                if not f.get("abort") and f["state"] != "cancelled":
                    f["state"] = "active"
        elif kind == "sprog":
            if event[1] < len(xf["files"]):
                f = xf["files"][event[1]]
                if not f.get("abort") and f["state"] != "cancelled":
                    f["done"] = event[2]
                    xf["speed"] = event[4]
        elif kind == "send_end":
            if event[1] < len(xf["files"]):
                f = xf["files"][event[1]]
                was_cancelled = bool(f.get("abort") or state["cancel"] or f["state"] == "cancelled")
                if event[2] and not was_cancelled:
                    f["state"] = "done"
                    f["done"] = f["size"]
                else:
                    f["state"] = "cancelled" if was_cancelled else "failed"
        elif kind == "sent":
            for f in xf["files"]:
                if f["state"] in ("queued", "active"):
                    f["state"] = "cancelled"
            any_cancelled = any(f["state"] == "cancelled" for f in xf["files"])
            xf.update(state="cancelled" if (event[3] or any_cancelled) else "done", paths=[], end=time.time(), speed=0.0)
            file_toast(f"Sent {event[1]} of {event[2]} file(s)" + (" (cancelled)" if (event[3] or any_cancelled) else ""))
        elif kind == "peer":
            save_device(event[1], event[2], event[3])
        elif kind == "status":
            if event[1].startswith(("File ", "Could not save ")):
                hint.set(event[1])
            else:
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
            return True
        return False

    def tick():
        core = state["core"]
        while not events.empty():
            if handle(events.get()):
                return
        # the sender went away: do not keep waiting for files that never come
        if (xf["mode"] == "recv" and xf["state"] == "active" and time.time() - xf["touch"] > 25
                and not any(f["state"] == "active" for f in xf["files"])):
            for f in xf["files"]:
                if f["state"] == "queued":
                    f["state"] = "cancelled"
            finalize_receive()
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
