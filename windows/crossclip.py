# SPDX-License-Identifier: GPL-3.0-only
"""Cross Clipboard for Windows. Protocol is the same as SyncCore.java in the Android app."""
import hashlib, json, os, queue, socket, struct, sys, threading, time, uuid

from cryptography.hazmat.primitives.ciphers.aead import AESGCM

PORT = 47821
MAX_PACKET = 2 * 1024 * 1024
MAX_AGE_MS = 15 * 60 * 1000
PEER_TTL = 60
HELLO, CLIP = 1, 2


def derive_key(code):
    clean = "".join(c for c in code.upper() if c.isascii() and c.isalnum())
    return hashlib.pbkdf2_hmac("sha256", clean.encode(), b"crossclip-v1", 100_000, 32)


class SyncCore:
    def __init__(self, code, device_id, name, port=PORT, hosts=(), on_clip=print, on_status=print):
        self.aes = AESGCM(derive_key(code))
        self.id, self.name, self.port, self.hosts = device_id, name, port, list(hosts)
        self.on_clip, self.on_status = on_clip, on_status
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

    def peer_names(self):
        now = time.time()
        return sorted(f"{n} ({ip})" for n, ip, _, seen in list(self.peers.values()) if now - seen < PEER_TTL)

    def send(self, text):
        if not self.running or not text or len(text) > 500_000:
            return
        now = time.time()
        targets = {(ip, port) for _, ip, port, seen in list(self.peers.values()) if now - seen < PEER_TTL}
        targets |= {(h, self.port) for h in self.hosts if h not in {ip for ip, _ in targets}}
        for target in targets:
            threading.Thread(target=self._send_one, args=(target, text), daemon=True).start()

    def _send_one(self, target, text):
        try:
            with socket.create_connection(target, timeout=3) as s:
                packet = self._seal(CLIP, text)
                s.sendall(struct.pack(">I", len(packet)) + packet)
        except OSError as e:
            self.on_status(f"Send failed to {target[0]}: {e}")

    def _seal(self, kind, text):
        def field(s):
            b = s.encode("utf-8", "replace")
            return struct.pack(">I", len(b)) + b
        plain = (struct.pack(">Bq", kind, int(time.time() * 1000)) + field(uuid.uuid4().hex[:16])
                 + field(self.id) + field(self.name) + struct.pack(">H", self.port) + field(text))
        nonce = os.urandom(12)
        return nonce + self.aes.encrypt(nonce, plain, None)

    def _open(self, packet):
        try:
            plain = self.aes.decrypt(packet[:12], packet[12:], None)
            kind, stamp = struct.unpack_from(">Bq", plain)
            pos = 9

            def field():
                nonlocal pos
                (n,) = struct.unpack_from(">I", plain, pos)
                pos += 4 + n
                return plain[pos - n:pos].decode("utf-8", "replace")

            msg_id, device, name = field(), field(), field()
            (port,) = struct.unpack_from(">H", plain, pos)
            pos += 2
            text = field()
        except Exception:
            return None  # wrong pairing code or not our packet
        if device == self.id:
            return None
        if abs(time.time() * 1000 - stamp) > MAX_AGE_MS:
            self.on_status(f"Ignored {name}: check date and time on both devices")
            return None
        if msg_id in self.seen:
            return None
        self.seen[msg_id] = True
        if len(self.seen) > 500:
            self.seen.pop(next(iter(self.seen)))
        return kind, device, name, port, text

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
                chunk = conn.recv(min(65536, n - len(data)))
                if not chunk:
                    raise OSError("closed")
                data += chunk
            return bytes(data)
        try:
            with conn:
                conn.settimeout(5)
                (n,) = struct.unpack(">I", read(4))
                if not 12 < n <= MAX_PACKET:
                    return
                msg = self._open(read(n))
        except OSError:
            return
        if msg and msg[0] == CLIP:
            _, device, name, port, text = msg
            self.peers[device] = (name, ip, port, time.time())
            self.on_clip(name, text)

    def _udp_loop(self):
        while self.running:
            try:
                packet, addr = self.udp.recvfrom(2048)
            except ConnectionResetError:  # Windows reports unreachable unicast this way
                continue
            except OSError:
                return
            msg = self._open(packet)
            if not msg or msg[0] != HELLO:
                continue
            _, device, name, port, _ = msg
            is_new = device not in self.peers
            self.peers[device] = (name, addr[0], port, time.time())
            if is_new:
                self._hello(addr[0])
                self.on_status(f"Connected: {name}")

    def _hello(self, ip):
        try:
            self.udp.sendto(self._seal(HELLO, ""), (ip, self.port))
        except OSError:
            pass

    def _announce_loop(self):
        while self.running:
            targets = {"255.255.255.255", *self.hosts}
            try:  # one broadcast per network adapter (assumes the usual /24 home or hotspot network)
                for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
                    ip = info[4][0]
                    if not ip.startswith("127."):
                        targets.add(ip.rsplit(".", 1)[0] + ".255")
            except OSError:
                pass
            for ip in targets:
                self._hello(ip)
            time.sleep(8)


class WindowsClipboard:
    """Plain text clipboard through the Win32 API."""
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
        self.private_format = u.RegisterClipboardFormatW("ExcludeClipboardContentFromMonitorProcessing")

    def sequence(self):
        return self.u.GetClipboardSequenceNumber()

    def _open(self):
        for _ in range(20):
            if self.u.OpenClipboard(None):
                return True
            time.sleep(0.05)
        return False

    def get(self):
        if not self._open():
            return None
        try:
            if self.u.IsClipboardFormatAvailable(self.private_format):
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

    def set(self, text):
        data = (text.replace("\r\n", "\n").replace("\n", "\r\n") + "\0").encode("utf-16-le", "replace")
        if not self._open():
            return False
        try:
            self.u.EmptyClipboard()
            handle = self.k.GlobalAlloc(2, len(data))
            self.c.memmove(self.k.GlobalLock(handle), data, len(data))
            self.k.GlobalUnlock(handle)
            return bool(self.u.SetClipboardData(13, handle))
        finally:
            self.u.CloseClipboard()


def main():
    import tkinter as tk
    folder = os.path.join(os.environ.get("APPDATA", os.path.expanduser("~")), "CrossClipboard")
    os.makedirs(folder, exist_ok=True)
    path = os.path.join(folder, "config.json")
    try:
        with open(path, encoding="utf-8") as f:
            config = json.load(f)
    except (OSError, ValueError):
        config = {}
    config.setdefault("id", uuid.uuid4().hex)

    clipboard = WindowsClipboard()
    events = queue.Queue()
    state = {"core": None, "sequence": clipboard.sequence(), "last": None}

    root = tk.Tk()
    root.title("Cross Clipboard")
    root.geometry("440x420")
    code, hosts, startup = tk.StringVar(value=config.get("code", "")), tk.StringVar(value=config.get("hosts", "")), tk.BooleanVar()
    run_key = r"Software\Microsoft\Windows\CurrentVersion\Run"
    import winreg
    try:
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, run_key) as k:
            winreg.QueryValueEx(k, "CrossClipboard")
            startup.set(True)
    except OSError:
        pass

    def toggle_startup():
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, run_key, 0, winreg.KEY_SET_VALUE) as k:
            if startup.get():
                exe = sys.executable if getattr(sys, "frozen", False) else f'{sys.executable}" "{os.path.abspath(__file__)}'
                winreg.SetValueEx(k, "CrossClipboard", 0, winreg.REG_SZ, f'"{exe}" --minimized')
            else:
                winreg.DeleteValue(k, "CrossClipboard")

    tk.Label(root, text="Pairing code (same as on the phone)").pack(anchor="w", padx=12, pady=(12, 0))
    tk.Entry(root, textvariable=code, font=("Consolas", 14)).pack(fill="x", padx=12)
    tk.Label(root, text="Phone IP address (only if it is not found automatically)").pack(anchor="w", padx=12, pady=(8, 0))
    tk.Entry(root, textvariable=hosts).pack(fill="x", padx=12)
    status = tk.StringVar(value="Enter the code and press Connect")

    def connect():
        if state["core"]:
            state["core"].stop()
            state["core"] = None
        if len([c for c in code.get() if c.isalnum()]) < 8:
            status.set("The code needs at least 8 letters or digits")
            return
        config.update(code=code.get(), hosts=hosts.get())
        with open(path, "w", encoding="utf-8") as f:
            json.dump(config, f)
        core = SyncCore(code.get(), config["id"], socket.gethostname(),
                        hosts=hosts.get().replace(",", " ").split(),
                        on_clip=lambda n, t: events.put(("clip", n, t)), on_status=lambda s: events.put(("status", s)))
        try:
            core.start()
        except OSError as e:
            status.set(f"Could not start (already running?): {e}")
            return
        state["core"] = core
        status.set("Searching for devices...")

    tk.Button(root, text="Connect", command=connect).pack(padx=12, pady=8, anchor="w")
    tk.Checkbutton(root, text="Start with Windows", variable=startup, command=toggle_startup).pack(anchor="w", padx=12)
    tk.Label(root, textvariable=status, wraplength=410, justify="left").pack(anchor="w", padx=12, pady=8)
    devices = tk.Listbox(root)
    devices.pack(fill="both", expand=True, padx=12, pady=(0, 12))

    def tick():
        core = state["core"]
        while not events.empty():
            event = events.get()
            if event[0] == "clip":
                state["last"] = event[2].replace("\r\n", "\n")
                clipboard.set(event[2])
                status.set(f"Copied from {event[1]} ({len(event[2])} characters)")
            else:
                status.set(event[1])
        sequence = clipboard.sequence()
        if sequence != state["sequence"]:
            state["sequence"] = sequence
            text = clipboard.get()
            if core and text and text != state["last"]:
                state["last"] = text
                core.send(text)
        if core:
            names = core.peer_names()
            if names != list(devices.get(0, "end")):
                devices.delete(0, "end")
                devices.insert("end", *names)
        root.after(400, tick)

    if code.get():
        connect()
    if "--minimized" in sys.argv:
        root.iconify()
    tick()
    root.mainloop()


if __name__ == "__main__":
    main()
