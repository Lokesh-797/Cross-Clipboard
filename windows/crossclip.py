# SPDX-License-Identifier: GPL-3.0-only
"""Cross Clipboard for Windows. Protocol v2 is the same as SyncCore.java in the Android app."""
import hashlib, hmac, io, json, os, queue, secrets, shutil, socket, struct, subprocess, sys, threading, time, uuid

from cryptography.hazmat.primitives.ciphers.aead import AESGCM
import osd
import remote

PORT, PAIR_PORT = 47821, 47822
MAX_PACKET = 32 * 1024 * 1024
MAX_DATA = 28 * 1024 * 1024
MAX_AGE_MS = 15 * 60 * 1000
PEER_TTL = 60
HELLO, CLIP, PAIR_REQ, PAIR_OK, IMAGE, FILE, QUEUE, CANCEL, FILE_RESUME = 1, 2, 3, 4, 5, 6, 7, 8, 9
SPAKE_A, SPAKE_B, SPAKE_FIN, SPAKE_OK, FORGET, CLIP_SYNC, BYE = 10, 11, 12, 13, 14, 15, 16
SESSION = 17
# records inside a live session (remote control, camera)
R_COMMAND, R_FRAME, R_PHOTO, R_PING = 1, 2, 3, 4
CHUNK = 1024 * 1024


# ---- Pure-Python RFC 9382 SPAKE2 over NIST P-256 (matches Spake2.java) ----
_SP_P = 0xFFFFFFFF00000001000000000000000000000000FFFFFFFFFFFFFFFFFFFFFFFF
_SP_A = _SP_P - 3
_SP_B = 0x5AC635D8AA3A93E7B3EBBD55769886BC651D06B0CC53B0F63BCE3C3E27D2604B
_SP_N = 0xFFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551
_SP_G = (0x6B17D1F2E12C4247F8BCE6E563A440F277037D812DEB33A0F4A13945D898C296,
         0x4FE342E2FE1A7F9B8EE7EB4A7C0F9E162BCE33576B315ECECBB6406837BF51F5)
_SP_M = (0x886e2f97ace46e55ba9dd7242579f2993b64e16ef3dcab95afd497333d8fa12f,
         0x5ff355163e43ce224e0b0e65ff02ac8e5c7be09419c785e0ca547d55a12e2d20)
_SP_NP = (0xd8bbd6c639c62937b04d997f38c3770719c629d7014d49a24b4f98baa1292949,
          0x71820c05636a089525cf8ebd7c96bdf95921d6b7c8ad2ab2a8c32db99f32a6b9)
_SP_IDA, _SP_IDB, _SP_SALT = b"crossclip-client", b"crossclip-host", b"crossclip-spake2-v1"


def _ec_add(p, q):
    if p is None:
        return q
    if q is None:
        return p
    px, py = p
    qx, qy = q
    if px == qx:
        if py != qy or py == 0:
            return None
        lam = ((3 * px * px + _SP_A) * pow(2 * py, -1, _SP_P)) % _SP_P
    else:
        lam = ((qy - py) * pow((qx - px) % _SP_P, -1, _SP_P)) % _SP_P
    rx = (lam * lam - px - qx) % _SP_P
    ry = (lam * (px - rx) - py) % _SP_P
    return rx, ry


def _ec_mul(k, p):
    k %= _SP_N
    res, cur = None, p
    while k:
        if k & 1:
            res = _ec_add(res, cur)
        cur = _ec_add(cur, cur)
        k >>= 1
    return res


def _ec_neg(p):
    return None if p is None else (p[0], (-p[1]) % _SP_P)


def _ec_enc(p):
    return b"\x04" + p[0].to_bytes(32, "big") + p[1].to_bytes(32, "big")


def _ec_dec(data):
    if not data or len(data) < 65 or data[0] != 0x04:
        return None
    x = int.from_bytes(data[1:33], "big")
    y = int.from_bytes(data[33:65], "big")
    if not (0 <= x < _SP_P and 0 <= y < _SP_P):
        return None
    if (y * y) % _SP_P != (pow(x, 3, _SP_P) + _SP_A * x + _SP_B) % _SP_P:
        return None
    return x, y


def _sp_scalar(pin):
    digits = "".join(c for c in str(pin) if c.isdigit()).encode("utf-8")
    w = int.from_bytes(hashlib.sha256(_SP_SALT + digits).digest(), "big") % _SP_N
    return w or 1


def _sp_derive(pa, pb, z, w_bytes):
    def field(b):
        return struct.pack("<Q", len(b)) + b
    tt = field(_SP_IDA) + field(_SP_IDB) + field(pa) + field(pb) + field(z) + field(w_bytes)
    prk = hmac.new(_SP_SALT, hashlib.sha256(tt).digest(), hashlib.sha256).digest()
    ke = hmac.new(prk, b"Ke\x01", hashlib.sha256).digest()
    kc = hmac.new(prk, b"Kc\x01", hashlib.sha256).digest()
    return _Spake2Keys(ke, kc)


class _Spake2Keys:
    def __init__(self, ke, kc):
        self.ke, self.kc = ke, kc

    def mac(self, label, sid):
        return hmac.new(self.kc, label.encode("utf-8") + sid, hashlib.sha256).digest()

    def seal_key(self, peer_key):
        nonce = os.urandom(12)
        return nonce + AESGCM(self.ke).encrypt(nonce, peer_key, None)

    def open_key(self, blob):
        if len(blob) < 28:
            return None
        try:
            pt = AESGCM(self.ke).decrypt(blob[:12], blob[12:], None)
            return pt if len(pt) == 32 else None
        except Exception:
            return None


class Spake2Client:
    def __init__(self, pin):
        self.w = _sp_scalar(pin)
        self.x = 1 + secrets.randbelow(_SP_N - 1)
        self.pA = _ec_enc(_ec_add(_ec_mul(self.x, _SP_G), _ec_mul(self.w, _SP_M)))

    def finish(self, pb_bytes):
        pb = _ec_dec(pb_bytes)
        if pb is None:
            return None
        z = _ec_mul(self.x, _ec_add(pb, _ec_neg(_ec_mul(self.w, _SP_NP))))
        if z is None:
            return None
        return _sp_derive(self.pA, pb_bytes, _ec_enc(z), self.w.to_bytes(32, "big"))


class Spake2Host:
    def __init__(self, pin):
        self.w = _sp_scalar(pin)

    def respond(self, pa_bytes):
        pa = _ec_dec(pa_bytes)
        if pa is None:
            return None
        y = 1 + secrets.randbelow(_SP_N - 1)
        pb = _ec_enc(_ec_add(_ec_mul(y, _SP_G), _ec_mul(self.w, _SP_NP)))
        z = _ec_mul(y, _ec_add(pa, _ec_neg(_ec_mul(self.w, _SP_M))))
        if z is None:
            return None
        return pb, _sp_derive(pa_bytes, pb, _ec_enc(z), self.w.to_bytes(32, "big"))


# ---- Zero-dependency QR Code generator (Byte mode, ECC L, V1-V6; matches QrCode.kt) ----
_QR_EXP = [0] * 512
_QR_LOG = [0] * 256
_qx = 1
for _qi in range(255):
    _QR_EXP[_qi] = _qx
    _QR_LOG[_qx] = _qi
    _qx <<= 1
    if _qx >= 256:
        _qx ^= 0x11d
for _qi in range(255, 512):
    _QR_EXP[_qi] = _QR_EXP[_qi - 255]

_QR_SPECS = [
    (1, 19, 7, 1, -1),
    (2, 34, 10, 1, 18),
    (3, 55, 15, 1, 22),
    (4, 80, 20, 1, 26),
    (5, 108, 26, 1, 30),
    (6, 136, 18, 2, 34),
]


def _qr_mul(a, b):
    return 0 if (a == 0 or b == 0) else _QR_EXP[_QR_LOG[a] + _QR_LOG[b]]


def _qr_rs(data, ec_len):
    poly = [1]
    for i in range(ec_len):
        nxt = [0] * (len(poly) + 1)
        for j, pv in enumerate(poly):
            nxt[j] ^= pv
            nxt[j + 1] ^= _qr_mul(pv, _QR_EXP[i])
        poly = nxt
    res = [0] * ec_len
    for b in data:
        f = b ^ res[0]
        res = res[1:] + [0]
        for j in range(ec_len):
            res[j] ^= _qr_mul(poly[j + 1], f)
    return res


def qr_matrix(text):
    raw = str(text).encode("utf-8")
    spec = next((sp for sp in _QR_SPECS if len(raw) <= sp[1] - 2), None)
    if spec is None:
        return None
    ver, data_cw, ec_cw, blocks, align = spec
    bits = []
    def push(v, n):
        for i in range(n - 1, -1, -1):
            bits.append((v >> i) & 1)
    push(0b0100, 4)
    push(len(raw), 8)
    for b in raw:
        push(b, 8)
    push(0, min(4, data_cw * 8 - len(bits)))
    while len(bits) % 8:
        bits.append(0)
    cw = [int("".join(str(x) for x in bits[i:i + 8]), 2) for i in range(0, len(bits), 8)]
    pads, pi = (0xEC, 0x11), 0
    while len(cw) < data_cw:
        cw.append(pads[pi & 1])
        pi += 1
    bsz = data_cw // blocks
    dblocks = [cw[i * bsz:(i + 1) * bsz] for i in range(blocks)]
    eblocks = [_qr_rs(db, ec_cw) for db in dblocks]
    stream = [db[c] for c in range(bsz) for db in dblocks] + [eb[c] for c in range(ec_cw) for eb in eblocks]

    size = 17 + 4 * ver
    grid = [[False] * size for _ in range(size)]
    used = [[False] * size for _ in range(size)]

    def setm(r, c, d):
        if 0 <= r < size and 0 <= c < size:
            grid[r][c] = bool(d)
            used[r][c] = True

    def finder(top, left):
        for r in range(-1, 8):
            for c in range(-1, 8):
                dark = 0 <= r <= 6 and 0 <= c <= 6 and (r in (0, 6) or c in (0, 6) or (2 <= r <= 4 and 2 <= c <= 4))
                setm(top + r, left + c, dark)
    finder(0, 0)
    finder(0, size - 7)
    finder(size - 7, 0)
    if align > 0:
        for r in range(-2, 3):
            for c in range(-2, 3):
                setm(align + r, align + c, r in (-2, 2) or c in (-2, 2) or (r == 0 and c == 0))
    for i in range(8, size - 8):
        setm(6, i, i % 2 == 0)
        setm(i, 6, i % 2 == 0)
    setm(4 * ver + 9, 8, True)
    for i in range(9):
        if not used[8][i]:
            setm(8, i, False)
        if not used[i][8]:
            setm(i, 8, False)
    for i in range(8):
        setm(8, size - 1 - i, False)
        if i < 7:
            setm(size - 1 - i, 8, False)

    bit_idx, col, up = 0, size - 1, True
    while col > 0:
        if col == 6:
            col -= 1
        rows = range(size - 1, -1, -1) if up else range(size)
        for r in rows:
            for dx in (0, 1):
                c = col - dx
                if used[r][c]:
                    continue
                bit = ((stream[bit_idx >> 3] >> (7 - (bit_idx & 7))) & 1) == 1 if bit_idx < len(stream) * 8 else False
                bit_idx += 1
                grid[r][c] = (not bit) if ((r + c) % 2 == 0) else bit
        col -= 2
        up = not up

    fmt = 0x77C4
    for i in range(6):
        grid[8][i] = bool((fmt >> (14 - i)) & 1)
    grid[8][7] = bool((fmt >> 8) & 1)
    grid[8][8] = bool((fmt >> 7) & 1)
    grid[7][8] = bool((fmt >> 6) & 1)
    for i in range(6):
        grid[5 - i][8] = bool((fmt >> (5 - i)) & 1)
    for i in range(7):
        grid[size - 1 - i][8] = bool((fmt >> (14 - i)) & 1)
    for i in range(8):
        grid[8][size - 8 + i] = bool((fmt >> (7 - i)) & 1)
    return grid


def qr_image(text, size=240):
    from PIL import Image, ImageDraw
    m = qr_matrix(text)
    if m is None:
        return None
    n = len(m)
    quiet = 4
    total = n + quiet * 2
    scale = max(1, size // total)
    dim = total * scale
    img = Image.new("RGB", (dim, dim), (255, 255, 255))
    d = ImageDraw.Draw(img)
    for r in range(n):
        for c in range(n):
            if m[r][c]:
                x0, y0 = (c + quiet) * scale, (r + quiet) * scale
                d.rectangle((x0, y0, x0 + scale - 1, y0 + scale - 1), fill=(0, 0, 0))
    return img
SMALL_FILE_THRESHOLD = 25 * 1024 * 1024
MAX_PARALLEL_SMALL = 3


def file_fingerprint(path, size):
    """Fast 16-hex-char SHA-256 fingerprint of file size + first 64 KB for safe resume."""
    try:
        h = hashlib.sha256()
        h.update(str(int(size)).encode("ascii"))
        with open(path, "rb") as f:
            chunk = f.read(65536)
            if chunk:
                h.update(chunk)
        return h.hexdigest()[:16]
    except OSError:
        return ""


def new_pin():
    return f"{secrets.randbelow(1_000_000):06d}"


def pin_key(pin):
    clean = "".join(c for c in pin if c in "0123456789")
    return hashlib.pbkdf2_hmac("sha256", clean.encode(), b"crossclip-pair-v2", 300_000, 32)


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
        if len(plain) < 9:
            return None
        kind, stamp = struct.unpack_from(">Bq", plain)
        pos = 9
        fields = []
        for _ in range(3):
            if pos + 4 > len(plain):
                return None
            (n,) = struct.unpack_from(">I", plain, pos)
            if pos + 4 + n > len(plain):
                return None
            fields.append(plain[pos + 4:pos + 4 + n].decode("utf-8", "replace"))
            pos += 4 + n
        if pos + 6 > len(plain):
            return None
        (port,) = struct.unpack_from(">H", plain, pos)
        pos += 2
        (n,) = struct.unpack_from(">I", plain, pos)
        if pos + 4 + n > len(plain):
            return None
        text = plain[pos + 4:pos + 4 + n].decode("utf-8", "replace")
        pos += 4 + n
        if pos + 4 > len(plain):
            return None
        (n,) = struct.unpack_from(">I", plain, pos)
        if pos + 4 + n > len(plain):
            return None
        data = plain[pos + 4:pos + 4 + n]
        return kind, stamp, fields[0], fields[1], fields[2], port, text, data
    except Exception:
        return None


def fresh(stamp):
    return abs(time.time() * 1000 - stamp) <= MAX_AGE_MS


def _is_lan_ipv4(ip):
    if not ip or ip.startswith(("127.", "169.254.", "0.")):
        return False
    parts = ip.split(".")
    if len(parts) != 4:
        return False
    try:
        a, b = int(parts[0]), int(parts[1])
    except ValueError:
        return False
    return a == 10 or (a == 192 and b == 168) or (a == 172 and 16 <= b <= 31)


def broadcast_targets(hosts):
    targets = {"255.255.255.255", *hosts}
    try:  # one broadcast per real private LAN adapter (skip loopback/link-local)
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ip = info[4][0]
            if _is_lan_ipv4(ip):
                targets.add(ip.rsplit(".", 1)[0] + ".255")
    except OSError:
        pass
    return targets


class MdnsFallback:
    """Zero-dependency mDNS discovery fallback on 224.0.0.251:5353 for _crossclip._tcp.local."""
    MCAST_GROUP = "224.0.0.251"
    MCAST_PORT = 5353
    SERVICE_NAME = "_crossclip._tcp.local."

    def __init__(self, instance_name, sync_port, on_found):
        self.instance_name = "".join(c for c in str(instance_name) if c.isalnum() or c == "-")[:20] or "PC"
        self.sync_port = sync_port
        self.on_found = on_found
        self.running = False
        self.sock = None

    @staticmethod
    def _encode_name(name):
        out = b""
        for label in name.strip(".").split("."):
            b = label.encode("ascii", "ignore")[:63]
            out += bytes([len(b)]) + b
        return out + b"\x00"

    def _build_query(self):
        return struct.pack(">HHHHHH", 0, 0, 1, 0, 0, 0) + self._encode_name(self.SERVICE_NAME) + struct.pack(">HH", 12, 1)

    def _build_announce(self, ip):
        srv_fqdn = f"CrossClip-{self.instance_name}.{self.SERVICE_NAME}"
        q_ptr = self._encode_name(self.SERVICE_NAME)
        q_srv = self._encode_name(srv_fqdn)
        ptr_rr = q_ptr + struct.pack(">HHIH", 12, 1, 120, len(q_srv)) + q_srv
        srv_rdata = struct.pack(">HHH", 0, 0, self.sync_port) + q_srv
        srv_rr = q_srv + struct.pack(">HHIH", 33, 1, 120, len(srv_rdata)) + srv_rdata
        try:
            ip_bytes = socket.inet_aton(ip)
        except OSError:
            return None
        a_rr = q_srv + struct.pack(">HHIH", 1, 1, 120, 4) + ip_bytes
        return struct.pack(">HHHHHH", 0, 0x8400, 0, 3, 0, 0) + ptr_rr + srv_rr + a_rr

    def start(self):
        try:
            s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
            s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            s.bind(("", self.MCAST_PORT))
            mreq = struct.pack("4s4s", socket.inet_aton(self.MCAST_GROUP), socket.inet_aton("0.0.0.0"))
            s.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, mreq)
            s.settimeout(1.0)
            self.sock = s
        except OSError:
            self.sock = None
            return
        self.running = True
        threading.Thread(target=self._recv_loop, daemon=True).start()
        threading.Thread(target=self._announce_loop, daemon=True).start()

    def stop(self):
        self.running = False
        s = self.sock
        self.sock = None
        if s is not None:
            try:
                s.close()
            except OSError:
                pass

    def _recv_loop(self):
        marker = b"\x0a_crossclip\x04_tcp\x05local\x00"
        local_ips = {my_ip()}
        while self.running and self.sock is not None:
            try:
                data, addr = self.sock.recvfrom(2048)
            except socket.timeout:
                continue
            except OSError:
                return
            ip = addr[0]
            if marker in data and ip not in local_ips and _is_lan_ipv4(ip):
                try:
                    self.on_found(ip)
                except Exception:
                    pass

    def _announce_loop(self):
        q = self._build_query()
        while self.running and self.sock is not None:
            try:
                self.sock.sendto(q, (self.MCAST_GROUP, self.MCAST_PORT))
                ip = my_ip()
                if _is_lan_ipv4(ip):
                    ann = self._build_announce(ip)
                    if ann:
                        self.sock.sendto(ann, (self.MCAST_GROUP, self.MCAST_PORT))
            except OSError:
                pass
            for _ in range(20):
                if not self.running:
                    return
                time.sleep(1.0)


class PairHost:
    """Answers pairing requests for one 6-digit PIN (SPAKE2 PAKE preferred, legacy UDP fallback)."""
    def __init__(self, pin, group_key, device, name, sync_port=PORT, pair_port=PAIR_PORT, on_paired=print, on_locked=print, on_paired_key=None, on_paired_id=None):
        self.raw_pin = pin
        self.pin, self.group_key, self.device, self.name = pin_key(pin), group_key, device, name
        self.sync_port, self.pair_port, self.on_paired, self.on_locked = sync_port, pair_port, on_paired, on_locked
        self.on_paired_key = on_paired_key
        self.on_paired_id = on_paired_id  # legacy pairing: tells the app which device id was just (re)paired
        self.running = False

    def start(self):
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        try:
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR if os.name != "nt" else socket.SO_EXCLUSIVEADDRUSE, 1)
            sock.bind(("", self.pair_port))
        except OSError:
            try:
                sock.close()
            except OSError:
                pass
            raise
        self.sock = sock
        self.running = True
        threading.Thread(target=self._loop, daemon=True).start()

    def stop(self):
        self.running = False
        sock = getattr(self, "sock", None)
        if sock is not None:
            try:
                sock.close()
            except OSError:
                pass

    def _loop(self):
        last_fail_by_ip = {}
        fails_by_ip = {}
        fail_times = []
        spake_sessions = {}

        def record_fail(ip, now):
            nonlocal last_fail_by_ip, fails_by_ip, fail_times
            if len(last_fail_by_ip) > 256:
                last_fail_by_ip = {k: v for k, v in last_fail_by_ip.items() if now - v <= 60.0}
            last_fail_by_ip[ip] = now
            if len(fails_by_ip) > 256:
                fails_by_ip = {k: [t for t in v if now - t <= 60.0] for k, v in fails_by_ip.items()}
                fails_by_ip = {k: v for k, v in fails_by_ip.items() if v}
            fails_by_ip.setdefault(ip, []).append(now)
            fail_times = [t for t in fail_times if now - t <= 60.0]
            fail_times.append(now)
            if len(fail_times) >= 120:
                self.stop()
                self.on_locked()

        while self.running:
            try:
                packet, addr = self.sock.recvfrom(2048)
            except ConnectionResetError:
                continue
            except OSError:
                return
            if len(packet) <= 20:  # ignore tiny stray UDP noise
                continue
            now = time.time()
            ip = addr[0]
            mine = fails_by_ip.get(ip)
            if mine:
                mine = [t for t in mine if now - t <= 60.0]
                if mine:
                    fails_by_ip[ip] = mine
                else:
                    fails_by_ip.pop(ip, None)
                if len(mine) >= 12:
                    continue  # this IP is locked out for now
            prev = last_fail_by_ip.get(ip, 0.0)
            if prev and now - prev < 0.35:
                continue  # per-IP cooldown BEFORE crypto (never reset prev!)

            # ---- SPAKE2 PAKE (RFC 9382 P-256) keeping 6-digit PIN ----
            fb = packet[0]
            if fb == SPAKE_A and len(packet) >= 1 + 16 + 2 + 2 + 65:
                try:
                    sid = packet[1:17]
                    pos = 17
                    (dlen,) = struct.unpack_from(">H", packet, pos)
                    pos += 2
                    if dlen > 128 or pos + dlen + 2 > len(packet):
                        continue
                    cid = packet[pos:pos + dlen].decode("utf-8", "replace")
                    pos += dlen
                    (nlen,) = struct.unpack_from(">H", packet, pos)
                    pos += 2
                    if nlen > 128 or pos + nlen + 65 > len(packet):
                        continue
                    cname = packet[pos:pos + nlen].decode("utf-8", "replace")
                    pos += nlen
                    pa = packet[pos:pos + 65]
                    # The joiner sends the same request (same session id) to several addresses; answer every copy with the
                    # SAME reply, otherwise a second random answer overwrites the keys of the first one and the MAC fails.
                    known = spake_sessions.get(sid)
                    if known and now - known[4] <= 30.0:
                        self.sock.sendto(known[5], addr)
                        continue
                    rep = Spake2Host(self.raw_pin).respond(pa)
                    if rep is None:
                        record_fail(ip, now)
                        continue
                    pb, keys = rep
                    if len(spake_sessions) > 64:
                        spake_sessions = {k: v for k, v in spake_sessions.items() if now - v[4] <= 30.0}
                    my_id = self.device.encode("utf-8")
                    my_name = self.name.encode("utf-8", "replace")
                    reply = (bytes([SPAKE_B]) + sid + struct.pack(">H", len(my_id)) + my_id
                             + struct.pack(">H", len(my_name)) + my_name
                             + struct.pack(">H", self.sync_port) + pb + keys.mac("host", sid))
                    spake_sessions[sid] = (cid, cname, ip, keys, now, reply)
                    self.sock.sendto(reply, addr)
                except OSError:
                    continue
                continue
            if fb == SPAKE_FIN and len(packet) == 1 + 16 + 32:
                sid, mac_a = packet[1:17], packet[17:49]
                # The secret session id + MAC authenticate the joiner. The source address is NOT compared: with several
                # network interfaces (Wi-Fi + mobile data, hotspot, VPN) the phone's broadcast and its answer can leave
                # from different addresses, and a strict check made SPAKE2 pairing fail and fall back to legacy.
                sess = spake_sessions.get(sid)
                if not sess or now - sess[4] > 30.0:
                    spake_sessions.pop(sid, None)
                    continue
                cid, cname, _, keys = sess[0], sess[1], sess[2], sess[3]
                if not hmac.compare_digest(mac_a, keys.mac("client", sid)):
                    record_fail(ip, now)
                    continue
                spake_sessions.pop(sid, None)
                last_fail_by_ip.pop(ip, None)
                fresh_key = secrets.token_bytes(32) if self.on_paired_key else self.group_key
                reply = bytes([SPAKE_OK]) + sid + keys.seal_key(fresh_key)
                try:
                    self.sock.sendto(reply, addr)
                except OSError:
                    continue
                self.stop()  # close immediately so this PIN cannot be reused
                if self.on_paired_key:
                    self.on_paired_key(cid, cname, ip, fresh_key)
                else:
                    self.on_paired(cname, ip)
                return

            # ---- Legacy UDP pairing fallback ----
            if len(packet) <= 28:
                continue
            msg = unseal(self.pin, packet)
            if not msg or msg[0] != PAIR_REQ or not fresh(msg[1]):
                record_fail(ip, now)
                continue
            last_fail_by_ip.pop(ip, None)
            try:
                self.sock.sendto(seal(self.pin, PAIR_OK, self.device, self.name, self.sync_port, "", self.group_key), addr)
            except OSError:
                continue
            self.stop()  # close immediately so this PIN cannot be reused
            if self.on_paired_id:
                self.on_paired_id(msg[3])
            self.on_paired(msg[4], ip)
            return


def _join_spake2(pin, device, name, hosts=(), pair_port=PAIR_PORT, timeout=6):
    client = Spake2Client(pin)
    sid = os.urandom(16)
    db = device.encode("utf-8")
    nb = name.encode("utf-8", "replace")
    msg_a = bytes([SPAKE_A]) + sid + struct.pack(">H", len(db)) + db + struct.pack(">H", len(nb)) + nb + client.pA
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    s.settimeout(0.3)
    end, next_send = time.time() + timeout, 0
    keys = msg_fin = host_addr = host_id = host_name = host_ip = None
    try:
        while time.time() < end:
            if time.time() >= next_send:
                next_send = time.time() + 0.65
                if msg_fin is None:
                    for target in broadcast_targets(hosts):
                        try:
                            s.sendto(msg_a, (target, pair_port))
                        except OSError:
                            pass
                elif host_addr is not None:
                    try:
                        s.sendto(msg_fin, host_addr)
                    except OSError:
                        pass
            try:
                packet, addr = s.recvfrom(2048)
            except (socket.timeout, OSError):
                continue
            if len(packet) < 17 or packet[1:17] != sid:
                continue
            if packet[0] == SPAKE_B and keys is None:
                pos = 17
                if pos + 2 > len(packet):
                    continue
                (dlen,) = struct.unpack_from(">H", packet, pos)
                pos += 2
                if dlen > 128 or pos + dlen + 2 > len(packet):
                    continue
                host_id = packet[pos:pos + dlen].decode("utf-8", "replace")
                pos += dlen
                (nlen,) = struct.unpack_from(">H", packet, pos)
                pos += 2
                if nlen > 128 or pos + nlen + 2 + 65 + 32 > len(packet):
                    continue
                host_name = packet[pos:pos + nlen].decode("utf-8", "replace")
                pos += nlen + 2  # skip syncPort
                pb, mac_b = packet[pos:pos + 65], packet[pos + 65:pos + 97]
                cand = client.finish(pb)
                if cand is None:
                    continue
                if not hmac.compare_digest(mac_b, cand.mac("host", sid)):
                    return None  # wrong PIN
                keys, host_addr, host_ip = cand, addr, addr[0]
                msg_fin = bytes([SPAKE_FIN]) + sid + keys.mac("client", sid)
                try:
                    s.sendto(msg_fin, host_addr)
                except OSError:
                    pass
            elif packet[0] == SPAKE_OK and keys is not None:
                peer_key = keys.open_key(packet[17:])
                if peer_key is not None:
                    return peer_key, host_name, host_ip, host_id, True
    finally:
        s.close()
    return None


def join(pin, device, name, hosts=(), pair_port=PAIR_PORT, timeout=12):
    """Looks for a host showing this PIN. Prefers SPAKE2 PAKE, falls back to legacy UDP PIN."""
    sp = _join_spake2(pin, device, name, hosts, pair_port, max(2.5, timeout / 2))
    if sp is not None:
        return sp
    pk = pin_key(pin)
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    s.settimeout(0.3)
    end, next_send = time.time() + max(2.0, timeout / 2), 0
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
            except socket.timeout:
                continue
            except OSError:
                continue
            msg = unseal(pk, packet)
            if msg and msg[0] == PAIR_OK and fresh(msg[1]) and len(msg[7]) == 32:
                return msg[7], msg[4], addr[0], msg[3]
    finally:
        s.close()
    return None


class SessionChannel:
    """Encrypted records of one live session: u32 length + AES-GCM, one key and counter per direction."""

    def __init__(self, conn, base_key, msg_id):
        def key(direction):
            return hmac.new(base_key, b"crossclip-session-" + direction + msg_id.encode(), hashlib.sha256).digest()
        self.conn = conn
        self._in, self._out = AESGCM(key(b"c2s")), AESGCM(key(b"s2c"))
        self._received = self._sent = 0
        self._send_lock = threading.Lock()

    def _read(self, n):
        data = bytearray()
        while len(data) < n:
            chunk = self.conn.recv(min(1 << 20, n - len(data)))
            if not chunk:
                raise OSError("closed")
            data += chunk
        return bytes(data)

    def receive(self):
        """(type, body) of the next record; raises OSError when the session is over."""
        (n,) = struct.unpack(">I", self._read(4))
        if not 16 < n <= MAX_PACKET:
            raise OSError("bad record")
        try:
            plain = self._in.decrypt(self._received.to_bytes(12, "big"), self._read(n), None)
        except Exception as e:
            raise OSError("bad record") from e
        self._received += 1
        return plain[0], plain[1:]

    def send(self, kind, body):
        with self._send_lock:
            sealed = self._out.encrypt(self._sent.to_bytes(12, "big"), bytes([kind]) + body, None)
            self._sent += 1
            self.conn.sendall(struct.pack(">I", len(sealed)) + sealed)

    def command(self, text):
        self.send(R_COMMAND, text.encode("utf-8"))

    def close(self):
        try:
            self.conn.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass


class SyncCore:
    def __init__(self, key, device_id, name, port=PORT, hosts=(), on_clip=print, on_image=print, on_peer=None, on_status=print,
                 on_file_open=None, on_file_done=None, on_file_progress=None, on_queue=None, on_cancel=None):
        self.on_queue = on_queue
        self.on_cancel = on_cancel
        self.on_file_open, self.on_file_done = on_file_open, on_file_done
        self.on_file_progress = on_file_progress
        self._lock = threading.Lock()
        self._active_sends = {}
        self._active_recvs = {}
        self.key, self.id, self.name, self.port, self.hosts = key, device_id, name, port, list(hosts)
        self.peer_keys = {}
        self.known_ips = {}
        self.revoked_ids = set()
        self.default_peer_id = ""
        self.clip_sync_allowed_ids = None  # None = unrestricted (legacy callers/tests)
        self.on_clip, self.on_image, self.on_peer, self.on_status = on_clip, on_image, on_peer, on_status
        self.peers = {}  # device id -> (name, ip, port, last seen)
        self.seen = {}
        self.sessions = {}  # live SessionChannel -> device id
        self.running = False

    def set_peer_key(self, peer_id, key_bytes):
        if peer_id and key_bytes and len(key_bytes) == 32:
            self.revoked_ids.discard(peer_id)
            self.peer_keys[peer_id] = key_bytes

    def revoke_device(self, peer_id):
        self.close_sessions(peer_id)
        if not peer_id:
            return
        self.peer_keys.pop(peer_id, None)
        self.revoked_ids.add(peer_id)
        self.peers.pop(peer_id, None)

    def disconnect_peer(self, peer_id, ip=""):
        """Drops a peer from the live online table without revoking its key, sending BYE first."""
        bye_target = None
        if peer_id:
            entry = self.peers.pop(peer_id, None)
            if entry:
                bye_target = (peer_id, entry[1], entry[2])
        if ip:
            for pid, (_, pip, pport, _) in list(self.peers.items()):
                if pip == ip:
                    self.peers.pop(pid, None)
                    if bye_target is None:
                        bye_target = (pid, pip, pport)
        if bye_target:
            self._send_control_async(bye_target[0], bye_target[1], bye_target[2], BYE, "")

    def send_clip_sync(self, peer_id, ip, enabled):
        if not ip:
            return
        port = next((p[2] for pid, p in list(self.peers.items()) if pid == peer_id or p[1] == ip), self.port)
        self._send_control_async(peer_id, ip, port, CLIP_SYNC, "1" if enabled else "0")

    def send_bye_to_peers(self):
        for pid, (_, pip, pport, _) in list(self.peers.items()):
            self._send_control_sync(pid, pip, pport, BYE, "")

    def _send_control_sync(self, peer_id, ip, target_port, kind, text):
        if not ip:
            return
        use_key = (self.peer_keys.get(peer_id) if peer_id else None) or self._key_for_ip(ip)
        try:
            packet = seal(use_key, kind, self.id, self.name, self.port, text, b"")
            with socket.create_connection((ip, target_port), timeout=1.0) as s:
                s.settimeout(1.0)
                s.sendall(struct.pack(">I", len(packet)) + packet)
        except OSError:
            pass

    def _send_control_async(self, peer_id, ip, target_port, kind, text):
        threading.Thread(target=self._send_control_sync, args=(peer_id, ip, target_port, kind, text), daemon=True).start()

    def send_forget(self, peer_id, ip, key_override=None, after=None):
        """Sends an authenticated encrypted FORGET notice so the remote device immediately marks us offline."""
        if not ip:
            if after:
                after()
            return
        port = next((p[2] for pid, p in list(self.peers.items()) if pid == peer_id or p[1] == ip), self.port)
        use_key = key_override or (self.peer_keys.get(peer_id) if peer_id else None) or self._key_for_ip(ip)

        def work():
            try:
                packet = seal(use_key, FORGET, self.id, self.name, self.port, peer_id or "", b"")
                with socket.create_connection((ip, port), timeout=2.5) as s:
                    s.settimeout(2.5)
                    s.sendall(struct.pack(">I", len(packet)) + packet)
            except OSError:
                pass
            finally:
                if after:
                    after()
        threading.Thread(target=work, daemon=True).start()

    def remember_address(self, peer_id, ip):
        if peer_id and ip:
            self.known_ips[ip] = peer_id

    def _key_for_ip(self, ip):
        if ip:
            pid = self.known_ips.get(ip)
            if pid and pid in self.peer_keys:
                return self.peer_keys[pid]
            # not expiry-checked on purpose: a quiet peer still has the same key
            for pid, (_, pip, _, _) in list(self.peers.items()):
                if pip == ip and pid in self.peer_keys:
                    return self.peer_keys[pid]
        return self.key

    def _open_any(self, packet):
        for pid, pkey in list(self.peer_keys.items()):
            msg = unseal(pkey, packet)
            if msg:
                if msg[3] in self.revoked_ids:
                    return None
                if msg[3] == pid:
                    return msg
        msg = unseal(self.key, packet)
        if msg and msg[3] not in self.revoked_ids and msg[3] not in self.peer_keys:
            return msg
        return None

    def peer_ip_by_name(self, name):
        if not name:
            return None
        best_ip, best_seen = None, -1.0
        for n, ip, _, seen in list(self.peers.values()):
            if n == name and seen > best_seen:
                best_ip, best_seen = ip, seen
        return best_ip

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
            targets = list(self._active_recvs.values()) + list(self._active_sends.values())
        for tx in targets:
            self._abort_tx(tx)

    def cancel_file_transfer(self, name):
        clean = self.clean_rel_path(name)
        with self._lock:
            targets = [tx for tx in self._active_recvs.values() if tx["name"] == clean]
            targets += [tx for tx in self._active_sends.values() if tx["name"] == clean]
        for tx in targets:
            self._abort_tx(tx)

    def add_dynamic_host(self, ip):
        if self.running and ip:
            self._hello(ip)

    def send_cancel(self, ip, name=None):
        """Tells the other device to cancel one file (name) or the whole transfer (None). Non-blocking."""
        if not self.running or not ip:
            return
        payload = "ALL" if name is None else f"FILE\t{self.clean_rel_path(name)}"
        port = next((p[2] for p in list(self.peers.values()) if p[1] == ip), self.port)

        def work():
            try:
                with socket.create_connection((ip, port), timeout=3) as s:
                    s.settimeout(5)
                    packet = seal(self._key_for_ip(ip), CANCEL, self.id, self.name, self.port, payload, b"")
                    s.sendall(struct.pack(">I", len(packet)) + packet)
            except OSError:
                pass
        threading.Thread(target=work, daemon=True).start()

    def start(self):
        self._tcp_slots = threading.BoundedSemaphore(32)
        self._conn_lock = threading.Lock()
        self._conn_by_ip = {}
        tcp = socket.socket()
        try:
            tcp.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR if os.name != "nt" else socket.SO_EXCLUSIVEADDRUSE, 1)
            tcp.bind(("", self.port))
            tcp.listen()
        except OSError:
            try:
                tcp.close()
            except OSError:
                pass
            raise
        udp = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        try:
            udp.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR if os.name != "nt" else socket.SO_EXCLUSIVEADDRUSE, 1)
            udp.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
            udp.bind(("", self.port))
        except OSError:
            try:
                udp.close()
            except OSError:
                pass
            try:
                tcp.close()
            except OSError:
                pass
            raise
        self.tcp = tcp
        self.udp = udp
        self.running = True
        for target in (self._accept_loop, self._udp_loop, self._announce_loop):
            threading.Thread(target=target, daemon=True).start()

    def stop(self):
        self.close_sessions()
        self.running = False
        self.tcp.close()
        self.udp.close()
        self.peers.clear()

    def online(self):
        now = time.time()
        return [(i, n, ip) for i, (n, ip, _, seen) in list(self.peers.items()) if now - seen < PEER_TTL]

    def peer_names(self):
        return sorted(f"{n} ({ip})" for _, n, ip in self.online())

    def send(self, text):
        if text and len(text) <= 500_000:
            self._broadcast(CLIP, text, b"")

    def send_image(self, mime, data):
        if data and len(data) <= MAX_DATA:
            self._broadcast(IMAGE, mime, data)

    def set_default_peer_id(self, peer_id):
        self.default_peer_id = (peer_id or "").strip()

    def set_clip_sync_allowed_ids(self, allowed_ids):
        self.clip_sync_allowed_ids = None if allowed_ids is None else set(allowed_ids)

    def _broadcast(self, kind, text, data):
        if not self.running:
            return
        targets = set()
        def_id = self.default_peer_id
        allowed = self.clip_sync_allowed_ids
        if def_id:
            if allowed is None or def_id in allowed:
                entry = self.peers.get(def_id)
                if entry and time.time() - entry[3] < PEER_TTL:
                    targets.add((entry[1], entry[2]))
                else:
                    for kip, kid in list(self.known_ips.items()):
                        if kid == def_id:
                            targets.add((kip, self.port))
                            break
        else:
            targets = {(ip, port) for pid, (_, ip, port, seen) in list(self.peers.items())
                       if time.time() - seen < PEER_TTL and (allowed is None or pid in allowed)}
            if allowed is None:
                known = {ip for ip, _ in targets}
                targets |= {(h, self.port) for h in self.hosts if h not in known}
        for target in targets:
            threading.Thread(target=self._send_one, args=(target, kind, text, data), daemon=True).start()

    def _send_one(self, target, kind, text, data):
        try:
            with socket.create_connection(target, timeout=3) as s:
                packet = seal(self._key_for_ip(target[0]), kind, self.id, self.name, self.port, text, data)
                s.settimeout(20)
                s.sendall(struct.pack(">I", len(packet)) + packet)
        except OSError as e:
            self.on_status(f"Send failed to {target[0]}: {e}")

    def send_queue(self, ip, items):
        """Tells a device which files (name, size) are coming, before the first one is sent."""
        port = next((p[2] for p in list(self.peers.values()) if p[1] == ip), self.port)
        text = "".join(f"{size}\t{name}\n" for name, size in items[:500])
        try:
            with socket.create_connection((ip, port), timeout=3) as s:
                packet = seal(self._key_for_ip(ip), QUEUE, self.id, self.name, self.port, text, b"")
                s.sendall(struct.pack(">I", len(packet)) + packet)
        except OSError:
            pass

    def close_sessions(self, peer_id=None):
        with self._lock:
            targets = [c for c, device in self.sessions.items() if peer_id is None or device == peer_id]
        for channel in targets:
            channel.close()

    def _key_that_opens(self, packet):
        for pkey in list(self.peer_keys.values()):
            if unseal(pkey, packet):
                return pkey
        return self.key

    def _file_key(self, msg_id, base_key=None):
        return hmac.new(base_key if base_key is not None else self.key, b"crossclip-file-v2" + msg_id.encode(), hashlib.sha256).digest()

    _RESERVED_NAMES = frozenset(
        {"CON", "PRN", "AUX", "NUL"}
        | {f"COM{i}" for i in range(1, 10)}
        | {f"LPT{i}" for i in range(1, 10)}
    )

    @staticmethod
    def clean_name(name):
        name = name.replace("\\", "/").rsplit("/", 1)[-1]
        name = "".join("_" if (ord(c) < 32 or ord(c) == 127 or c in ':*?"<>|') else c for c in name)
        name = name.strip().rstrip(". ")
        if len(name) > 120:
            name = name[-120:].strip().rstrip(". ")
        while len(name.encode("utf-8")) > 200 and len(name) > 1:
            name = name[1:].strip().rstrip(". ")
        if name in ("", ".", ".."):
            return "file"
        stem = name.split(".", 1)[0].strip().upper()
        if stem in SyncCore._RESERVED_NAMES:
            name = "_" + name
        return name

    @staticmethod
    def clean_rel_path(raw):
        """Sanitizes a relative path (e.g. 'Photos/2026/a.jpg') while preserving safe subfolders.
        Plain filenames return the exact same result as clean_name()."""
        if not raw:
            return "file"
        norm = str(raw).replace("\\", "/")
        if len(norm) >= 2 and norm[0].isalpha() and norm[1] == ":":
            norm = norm[2:]
        clean = []
        for p in norm.split("/"):
            t = p.strip()
            if t in ("", ".", ".."):
                continue
            clean.append(SyncCore.clean_name(t))
        if not clean:
            return "file"
        if len(clean) > 16:
            clean = clean[-16:]
        while len(clean) > 1 and len("/".join(clean).encode("utf-8")) > 480:
            clean.pop(0)
        return "/".join(clean)

    def send_file(self, ip, name, size, src, progress=None):
        """Sends one file (any object with read) and waits for the confirmation. Blocking."""
        port = next((p[2] for p in list(self.peers.values()) if p[1] == ip), self.port)
        tx = None
        clean = self.clean_rel_path(name)
        try:
            with socket.socket() as s:
                tx = {"name": clean, "conn": s, "cancelled": False}
                with self._lock:
                    self._active_sends[id(tx)] = tx
                s.settimeout(4)
                s.connect((ip, port))
                s.setsockopt(socket.SOL_SOCKET, socket.SO_SNDBUF, 1 << 20)
                s.settimeout(60)
                if tx["cancelled"]:
                    raise OSError("cancelled")
                msg_id = secrets.token_hex(8)
                pkey = self._key_for_ip(ip)
                header = seal(pkey, FILE, self.id, self.name, self.port, f"{size}\t{clean}", b"", msg_id)
                s.sendall(struct.pack(">I", len(header)) + header)
                aes = AESGCM(self._file_key(msg_id, pkey))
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
            if tx is not None:
                with self._lock:
                    self._active_sends.pop(id(tx), None)

    def send_file_resumable(self, ip, name, size, fingerprint, src, progress=None):
        """Sends one file using FILE_RESUME with byte-offset resume handshake."""
        port = next((p[2] for p in list(self.peers.values()) if p[1] == ip), self.port)
        tx = None
        clean = self.clean_rel_path(name)
        fp = fingerprint or ""
        try:
            with socket.socket() as s:
                tx = {"name": clean, "conn": s, "cancelled": False}
                with self._lock:
                    self._active_sends[id(tx)] = tx
                s.settimeout(4)
                s.connect((ip, port))
                s.setsockopt(socket.SOL_SOCKET, socket.SO_SNDBUF, 1 << 20)
                s.settimeout(60)
                if tx["cancelled"]:
                    raise OSError("cancelled")
                msg_id = secrets.token_hex(8)
                pkey = self._key_for_ip(ip)
                header = seal(pkey, FILE_RESUME, self.id, self.name, self.port, f"{size}\t{clean}\t{fp}", b"", msg_id)
                s.sendall(struct.pack(">I", len(header)) + header)
                raw_off = b""
                while len(raw_off) < 8:
                    chunk = s.recv(8 - len(raw_off))
                    if not chunk:
                        raise OSError("closed during resume handshake")
                    raw_off += chunk
                (offset,) = struct.unpack(">q", raw_off)
                if offset < 0 or offset > size:
                    return False
                if offset > 0:
                    src.seek(offset)
                    if progress and not tx["cancelled"]:
                        progress(offset, size)
                aes = AESGCM(self._file_key(msg_id, pkey))
                counter = 0
                sent = offset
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
            if tx is not None:
                with self._lock:
                    self._active_sends.pop(id(tx), None)

    def _receive_file(self, conn, read, msg, ip):
        size, _, raw = msg[6].partition("\t")
        name, sink, tx, ok = self.clean_rel_path(raw), None, None, False
        try:
            size = int(size)
            if size < 0:
                return
            if getattr(self, "on_file_open_ex", None):
                sink = self.on_file_open_ex(msg[3], msg[4], ip, name, size)
            else:
                sink = self.on_file_open(msg[4], name, size) if self.on_file_open else None
            if sink is None:
                return
            tx = {"name": name, "conn": conn, "cancelled": False}
            with self._lock:
                self._active_recvs[sink] = tx
            conn.settimeout(30)
            aes = AESGCM(self._file_key(msg[2], self.peer_keys.get(msg[3], self.key)))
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
                if not tx["cancelled"] and time.time() - shown > 0.25:
                    shown = time.time()
                    spd = got / max(shown - begin, 0.1)
                    if getattr(self, "on_file_progress_ex", None):
                        self.on_file_progress_ex(msg[4], name, got, size, spd, sink)
                    elif self.on_file_progress:
                        self.on_file_progress(msg[4], name, got, size, spd)
            if not tx["cancelled"] and got == size:
                if hasattr(sink, "flush"):
                    sink.flush()
                ok = not tx["cancelled"]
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
                    ok = False
                final_ok = ok and not (tx and tx["cancelled"])
                if final_ok and hasattr(sink, "commit"):
                    try:
                        sink.commit()
                    except OSError:
                        final_ok = False
                # Send ACK AFTER close/commit so sender never sees success if disk commit failed
                try:
                    conn.sendall(b"\x01" if final_ok else b"\x00")
                except OSError:
                    pass
                if self.on_file_done:
                    self.on_file_done(msg[4], name, size if isinstance(size, int) else 0, final_ok, sink)

    def _check(self, msg):
        if not msg or msg[3] == self.id:
            return None
        if not fresh(msg[1]):
            self.on_status(f"Ignored {msg[4]}: check date and time on both devices")
            return None
        with self._lock:
            if msg[2] in self.seen:
                return None
            self.seen[msg[2]] = True
            if len(self.seen) > 5000:
                self.seen.pop(next(iter(self.seen)))
        return msg

    def _remember(self, msg, ip):
        old = self.peers.get(msg[3])
        self.peers[msg[3]] = (msg[4], ip, msg[5], time.time())
        self.known_ips[ip] = msg[3]
        if self.on_peer and (not old or old[1] != ip or old[0] != msg[4]):
            self.on_peer(msg[3], msg[4], ip)

    def _accept_loop(self):
        while self.running:
            try:
                conn, addr = self.tcp.accept()
            except OSError:
                return
            slots = getattr(self, "_tcp_slots", None)
            ip_counts = self._conn_by_ip
            with self._conn_lock:
                over_ip = ip_counts.get(addr[0], 0) >= 6
                if not over_ip:
                    ip_counts[addr[0]] = ip_counts.get(addr[0], 0) + 1
            if over_ip or (slots is not None and not slots.acquire(blocking=False)):
                if not over_ip:  # slots were full: give back the per-IP count
                    self._release_ip(addr[0])
                try:
                    conn.close()
                except OSError:
                    pass
                continue
            threading.Thread(target=self._receive_guarded, args=(conn, addr[0]), daemon=True).start()

    def _release_ip(self, ip):
        with self._conn_lock:
            n = self._conn_by_ip.get(ip, 0) - 1
            if n <= 0:
                self._conn_by_ip.pop(ip, None)
            else:
                self._conn_by_ip[ip] = n

    def _receive_guarded(self, conn, ip):
        try:
            self._receive(conn, ip)
        finally:
            self._release_ip(ip)
            slots = getattr(self, "_tcp_slots", None)
            if slots is not None:
                slots.release()

    def _receive_file_resumable(self, conn, read, msg, ip):
        parts = msg[6].split("\t", 2)
        if len(parts) < 2:
            return
        size_s, raw = parts[0], parts[1]
        fp = parts[2] if len(parts) >= 3 else ""
        name, sink, tx, ok, got = self.clean_rel_path(raw), None, None, False, 0
        try:
            size = int(size_s)
            if size < 0:
                return
            if getattr(self, "on_file_open_resumable", None):
                res = self.on_file_open_resumable(msg[3], msg[4], ip, name, size, fp)
                sink, got = (None, 0) if res is None else res
            else:
                sink = self.on_file_open_ex(msg[3], msg[4], ip, name, size) if getattr(self, "on_file_open_ex", None) else (self.on_file_open(msg[4], name, size) if self.on_file_open else None)
                got = 0
            if sink is None:
                try:
                    conn.sendall(struct.pack(">q", -1))
                except OSError:
                    pass
                return
            got = max(0, min(int(got), size))
            tx = {"name": name, "conn": conn, "cancelled": False}
            with self._lock:
                self._active_recvs[sink] = tx
            conn.settimeout(30)
            conn.sendall(struct.pack(">q", got))
            if got > 0 and getattr(self, "on_file_progress_ex", None):
                self.on_file_progress_ex(msg[4], name, got, size, 0.0, sink)
            aes = AESGCM(self._file_key(msg[2], self.peer_keys.get(msg[3], self.key)))
            counter = 0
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
                if not tx["cancelled"] and time.time() - shown > 0.25:
                    shown = time.time()
                    spd = max(0.0, (got - 0) / max(shown - begin, 0.1))
                    if getattr(self, "on_file_progress_ex", None):
                        self.on_file_progress_ex(msg[4], name, got, size, spd, sink)
                    elif self.on_file_progress:
                        self.on_file_progress(msg[4], name, got, size, spd)
            if not tx["cancelled"] and got == size:
                if hasattr(sink, "flush"):
                    sink.flush()
                ok = not tx["cancelled"]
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
                    ok = False
                cancelled = bool(tx and tx["cancelled"])
                final_ok = ok and not cancelled
                if final_ok and hasattr(sink, "commit"):
                    try:
                        sink.commit()
                    except OSError:
                        final_ok = False
                try:
                    conn.sendall(b"\x01" if final_ok else b"\x00")
                except OSError:
                    pass
                if getattr(self, "on_file_done_resumable", None):
                    self.on_file_done_resumable(msg[4], name, size if isinstance(size, int) else 0, got, final_ok, cancelled, sink)
                elif self.on_file_done:
                    self.on_file_done(msg[4], name, size if isinstance(size, int) else 0, final_ok, sink)

    def _receive(self, conn, ip):
        deadline = [time.monotonic() + 15.0]

        def read(n, use_deadline=False):
            data = bytearray()
            while len(data) < n:
                if use_deadline:
                    rem = deadline[0] - time.monotonic()
                    if rem <= 0:
                        raise OSError("pre-auth timeout")
                    conn.settimeout(rem)
                chunk = conn.recv(min(1 << 20, n - len(data)))
                if not chunk:
                    raise OSError("closed")
                data += chunk
            return bytes(data)
        try:
            with conn:
                conn.settimeout(15)
                (n,) = struct.unpack(">I", read(4, use_deadline=True))
                if not 12 < n <= MAX_PACKET:
                    return
                packet = read(n, use_deadline=True)
                msg = self._check(self._open_any(packet))
                if msg and msg[0] == SESSION:
                    self._remember(msg, ip)
                    handler = getattr(self, "on_session", None)
                    if handler:
                        conn.settimeout(40)  # the other side pings every 10 s
                        conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
                        key = self._key_that_opens(packet)
                        channel = SessionChannel(conn, key, msg[2])
                        with self._lock:
                            self.sessions[channel] = msg[3]
                        try:
                            handler(msg[3], msg[4], ip, msg[6], channel)
                        finally:
                            with self._lock:
                                self.sessions.pop(channel, None)
                    return
                if msg and msg[0] == FILE:
                    self._remember(msg, ip)
                    self._receive_file(conn, read, msg, ip)
                    return
                if msg and msg[0] == FILE_RESUME:
                    self._remember(msg, ip)
                    self._receive_file_resumable(conn, read, msg, ip)
                    return
        except OSError:
            return
        if not msg:
            return
        if msg[0] == FORGET:
            if getattr(self, "on_forgotten", None):
                self.on_forgotten(msg[3], msg[4], ip)
            return
        if msg[0] == BYE:
            self.peers.pop(msg[3], None)
            if getattr(self, "on_peer_offline", None):
                self.on_peer_offline(msg[3], msg[4], ip)
            return
        self._remember(msg, ip)
        if msg[0] == CLIP_SYNC:
            if getattr(self, "on_clip_sync", None):
                self.on_clip_sync(msg[3], msg[4], ip, msg[6] == "1")
            return
        if msg[0] == CLIP:
            self.on_clip(msg[4], msg[6])
        elif msg[0] == IMAGE:
            self.on_image(msg[4], msg[6], msg[7])
        elif msg[0] == QUEUE and (self.on_queue or getattr(self, "on_queue_ex", None)):
            items = []
            for line in msg[6].split("\n")[:500]:
                size, _, raw = line.partition("\t")
                if size.isascii() and size.isdigit() and raw:
                    items.append((self.clean_rel_path(raw), int(size)))
            if not items:
                return
            if getattr(self, "on_queue_ex", None):
                self.on_queue_ex(msg[3], msg[4], ip, items)
            else:
                self.on_queue(msg[4], items)
        elif msg[0] == CANCEL and (self.on_cancel or getattr(self, "on_cancel_ex", None)):
            if msg[6] == "ALL":
                if getattr(self, "on_cancel_ex", None):
                    self.on_cancel_ex(msg[3], msg[4], ip, None)
                else:
                    self.cancel_all()
                    self.on_cancel(msg[4], None)
            elif msg[6].startswith("FILE\t"):
                name = self.clean_rel_path(msg[6][5:])
                if getattr(self, "on_cancel_ex", None):
                    self.on_cancel_ex(msg[3], msg[4], ip, name)
                else:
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
            msg = self._open_any(packet)
            if not msg or msg[0] != HELLO or msg[3] == self.id or not fresh(msg[1]):
                continue
            old = self.peers.get(msg[3])
            self._remember(msg, addr[0])
            if not old or time.time() - old[3] > PEER_TTL:
                self._hello(addr[0])
                self.on_status(f"Connected: {msg[4]}")

    def _hello(self, ip, try_all=False):
        try:
            k = self._key_for_ip(ip)
            self.udp.sendto(seal(k, HELLO, self.id, self.name, self.port), (ip, self.port))
            if k is self.key or try_all:
                # address unknown or probe: also hello under every paired device's own key,
                # each device can only open the one made for it
                sent_keys = {id(k)}
                if id(self.key) not in sent_keys:
                    self.udp.sendto(seal(self.key, HELLO, self.id, self.name, self.port), (ip, self.port))
                    sent_keys.add(id(self.key))
                for pk in list(self.peer_keys.values()):
                    if id(pk) not in sent_keys:
                        self.udp.sendto(seal(pk, HELLO, self.id, self.name, self.port), (ip, self.port))
                        sent_keys.add(id(pk))
        except OSError:
            pass

    def probe(self, ip, timeout=3.0):
        """Says hello to one address and waits for the answer."""
        end = time.time() + timeout
        while self.running and time.time() < end:
            if any(p[2] == ip for p in self.online()):
                return True
            self._hello(ip, try_all=True)
            time.sleep(0.4)
        return any(p[2] == ip for p in self.online())

    def _announce_loop(self):
        while self.running:
            for ip in broadcast_targets(self.hosts):
                self._hello(ip)
            time.sleep(8)


SAVE_DIR = {"path": ""}


def save_folder():
    return SAVE_DIR["path"] or os.path.join(os.path.expanduser("~"), "Downloads", "CrossClipboard")


class FileSink:
    """Writes incoming file to an exclusively created .part temp file, moved on completion."""
    _reserve_lock = threading.Lock()
    _reserved = 0

    def __init__(self, name, size=0):
        base_folder = os.path.abspath(save_folder())
        rel = SyncCore.clean_rel_path(name)
        parts = rel.split("/")
        dir_parts, fname = parts[:-1], parts[-1]
        folder = os.path.abspath(os.path.join(base_folder, *dir_parts)) if dir_parts else base_folder
        if os.path.commonpath([base_folder, folder]) != base_folder:
            raise OSError("invalid subfolder path")
        os.makedirs(folder, exist_ok=True)
        self._reserve = max(0, int(size))
        with FileSink._reserve_lock:
            if self._reserve > 0 and self._reserve + FileSink._reserved + (64 << 20) > shutil.disk_usage(folder).free:
                raise OSError("not enough free disk space")
            FileSink._reserved += self._reserve
        try:
            self._folder = folder
            self._orig_name = fname
            base, ext = os.path.splitext(fname)
            n = 0
            while True:
                target = os.path.join(folder, fname if n == 0 else f"{base} ({n}){ext}")
                n += 1
                if os.path.exists(target):
                    continue
                part = target + ".part"
                try:
                    self.file = open(part, "xb", buffering=1 << 20)
                    self.final_path = target
                    self.path = part
                    break
                except FileExistsError:
                    continue
        except Exception:
            self._release_reserve()
            raise

    @staticmethod
    def open_or_resume(name, size=0, fp=""):
        """Opens an existing matching .part/.part.meta for byte-offset resume, or creates a new one."""
        base_folder = os.path.abspath(save_folder())
        rel = SyncCore.clean_rel_path(name)
        parts = rel.split("/")
        dir_parts, fname = parts[:-1], parts[-1]
        folder = os.path.abspath(os.path.join(base_folder, *dir_parts)) if dir_parts else base_folder
        if os.path.commonpath([base_folder, folder]) != base_folder:
            raise OSError("invalid subfolder path")
        os.makedirs(folder, exist_ok=True)
        if fp:
            base, ext = os.path.splitext(fname)
            for n in range(10):
                target = os.path.join(folder, fname if n == 0 else f"{base} ({n}){ext}")
                part = target + ".part"
                meta = part + ".meta"
                if os.path.exists(part) and os.path.exists(meta):
                    try:
                        with open(meta, encoding="utf-8") as mf:
                            info = json.load(mf)
                        cur_sz = os.path.getsize(part)
                        if info.get("fp") == fp and int(info.get("size", -1)) == int(size) and 0 < cur_sz < int(size):
                            s = FileSink.__new__(FileSink)
                            s._reserve = 0
                            s._folder = folder
                            s._orig_name = fname
                            s.final_path = target
                            s.path = part
                            s.meta_path = meta
                            s.file = open(part, "ab", buffering=1 << 20)
                            return s, cur_sz
                    except Exception:
                        continue
        s = FileSink(name, size)
        s.meta_path = s.path + ".meta"
        if fp:
            try:
                with open(s.meta_path, "w", encoding="utf-8") as mf:
                    json.dump({"size": int(size), "fp": fp}, mf)
            except OSError:
                pass
        return s, 0

    def remove_meta(self):
        mp = getattr(self, "meta_path", "")
        if mp:
            try:
                os.remove(mp)
            except OSError:
                pass

    def _release_reserve(self):
        if getattr(self, "_reserve", 0) > 0:
            with FileSink._reserve_lock:
                FileSink._reserved = max(0, FileSink._reserved - self._reserve)
            self._reserve = 0

    def write(self, data):
        self.file.write(data)

    def flush(self):
        self.file.flush()

    def close(self):
        try:
            self.file.close()
        finally:
            self._release_reserve()

    def commit(self):
        base, ext = os.path.splitext(self._orig_name)
        n = 0
        while True:
            cand = self.final_path if n == 0 else os.path.join(self._folder, f"{base} ({n}){ext}")
            n += 1
            if n > 1 and cand == self.final_path:
                continue
            try:
                os.link(self.path, cand)
            except FileExistsError:
                continue
            except OSError:
                try:
                    os.rename(self.path, cand)  # fails with FileExistsError on Windows if cand exists
                except FileExistsError:
                    continue
                self.remove_meta()
                self.path = cand
                return
            try:
                os.remove(self.path)
            except OSError:
                pass
            self.remove_meta()
            self.path = cand
            return


def format_size(n):
    if n >= 1 << 30:
        return f"{n / 1073741824:.1f} GB"
    if n >= 1 << 20:
        return f"{n / 1048576:.1f} MB"
    if n >= 1024:
        return f"{n // 1024} KB"
    return f"{max(0, int(n))} B"


def _dpapi_call(data, protect=True):
    if os.name != "nt":
        return None
    try:
        import ctypes
        from ctypes import wintypes as w

        class DATA_BLOB(ctypes.Structure):
            _fields_ = [("cbData", w.DWORD), ("pbData", ctypes.POINTER(ctypes.c_char))]

        crypt32 = ctypes.WinDLL("crypt32", use_last_error=True)
        kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
        kernel32.LocalFree.argtypes = [w.HLOCAL]
        kernel32.LocalFree.restype = w.HLOCAL
        crypt32.CryptProtectData.argtypes = [
            ctypes.POINTER(DATA_BLOB), w.LPCWSTR, ctypes.POINTER(DATA_BLOB),
            ctypes.c_void_p, ctypes.c_void_p, w.DWORD, ctypes.POINTER(DATA_BLOB),
        ]
        crypt32.CryptProtectData.restype = w.BOOL
        crypt32.CryptUnprotectData.argtypes = [
            ctypes.POINTER(DATA_BLOB), ctypes.POINTER(w.LPWSTR), ctypes.POINTER(DATA_BLOB),
            ctypes.c_void_p, ctypes.c_void_p, w.DWORD, ctypes.POINTER(DATA_BLOB),
        ]
        crypt32.CryptUnprotectData.restype = w.BOOL
        buf = ctypes.create_string_buffer(data, len(data))
        blob_in = DATA_BLOB(len(data), ctypes.cast(buf, ctypes.POINTER(ctypes.c_char)))
        blob_out = DATA_BLOB()
        if protect:
            ok = crypt32.CryptProtectData(ctypes.byref(blob_in), None, None, None, None, 0, ctypes.byref(blob_out))
        else:
            ok = crypt32.CryptUnprotectData(ctypes.byref(blob_in), None, None, None, None, 0, ctypes.byref(blob_out))
        if not ok:
            return None
        try:
            return ctypes.string_at(blob_out.pbData, blob_out.cbData)
        finally:
            kernel32.LocalFree(blob_out.pbData)
    except Exception:
        return None


MAX_IMAGE_BYTES = 12 * 1024 * 1024


class WindowsClipboard:
    """Text and image clipboard through the Win32 API."""
    def __init__(self):
        import ctypes
        from ctypes import wintypes as w
        self.c = ctypes
        u, k = ctypes.WinDLL("user32", use_last_error=True), ctypes.WinDLL("kernel32", use_last_error=True)
        u.OpenClipboard.argtypes, u.GetClipboardData.restype = [w.HWND], w.HANDLE
        u.GetClipboardData.argtypes = [w.UINT]
        u.SetClipboardData.argtypes, u.SetClipboardData.restype = [w.UINT, w.HANDLE], w.HANDLE
        u.RegisterClipboardFormatW.argtypes, u.RegisterClipboardFormatW.restype = [w.LPCWSTR], w.UINT
        u.IsClipboardFormatAvailable.argtypes, u.IsClipboardFormatAvailable.restype = [w.UINT], w.BOOL
        u.GetClipboardSequenceNumber.restype = w.DWORD
        k.GlobalAlloc.argtypes, k.GlobalAlloc.restype = [w.UINT, ctypes.c_size_t], w.HGLOBAL
        k.GlobalSize.argtypes, k.GlobalSize.restype = [w.HGLOBAL], ctypes.c_size_t
        k.GlobalLock.argtypes, k.GlobalLock.restype = [w.HGLOBAL], ctypes.c_void_p
        k.GlobalUnlock.argtypes = [w.HGLOBAL]
        k.GlobalFree.argtypes, k.GlobalFree.restype = [w.HGLOBAL], w.HGLOBAL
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
        self.open_failed = False
        if not self._open():
            self.open_failed = True
            return None
        try:
            if self.private():
                return None
            handle = self.u.GetClipboardData(13)  # CF_UNICODETEXT
            if not handle:
                return None
            pointer = self.k.GlobalLock(handle)
            if not pointer:
                return None
            try:
                size = int(self.k.GlobalSize(handle))
                if size <= 0:
                    return None
                # Cap decode size so huge clipboards cannot freeze the UI thread
                read_len = min(size, 500_002 * 2)
                raw = self.c.string_at(pointer, read_len)
                text = raw.decode("utf-16-le", "replace").split("\x00", 1)[0].replace("\r\n", "\n")
                return text if len(text) <= 500_000 else None
            finally:
                self.k.GlobalUnlock(handle)
        finally:
            self.u.CloseClipboard()

    def get_image(self):
        """PNG bytes of a copied picture or screenshot (capped at 12 MB), or None."""
        try:
            from PIL import ImageGrab
            if self.private():
                return None
            image = ImageGrab.grabclipboard()
            if image is None or isinstance(image, list):
                return None
            out = io.BytesIO()
            image.save(out, "PNG")
            data = out.getvalue()
            if len(data) > MAX_IMAGE_BYTES:
                self.last_error = "Picture too big to share"
                return None
            return data
        except Exception as e:
            self.last_error = str(e)
            return None

    def _put(self, fmt, data, private=False):
        if not self._open():
            return False
        try:
            self.u.EmptyClipboard()
            handle = self.k.GlobalAlloc(2, len(data))
            if not handle:
                return False
            ptr = self.k.GlobalLock(handle)
            if not ptr:
                self.k.GlobalFree(handle)
                return False
            try:
                self.c.memmove(ptr, data, len(data))
            finally:
                self.k.GlobalUnlock(handle)
            if not self.u.SetClipboardData(fmt, handle):
                self.k.GlobalFree(handle)
                return False
            if private:
                flag = self.k.GlobalAlloc(2, 4)
                if flag and not self.u.SetClipboardData(self.private_format, flag):
                    self.k.GlobalFree(flag)
            return True
        finally:
            self.u.CloseClipboard()

    def set(self, text):
        return self._put(13, (text.replace("\r\n", "\n").replace("\n", "\r\n") + "\0").encode("utf-16-le", "replace"))

    def set_private_image(self, data):
        """Like set_image, but Windows History and clipboard monitors are told to skip it."""
        return self.set_image(data, private=True)

    def clear(self):
        if self._open():
            try:
                self.u.EmptyClipboard()
            finally:
                self.u.CloseClipboard()

    def set_private(self, text):
        """Copies text marked with ExcludeClipboardContentFromMonitorProcessing so Windows History skips it."""
        if not self._open():
            return False
        try:
            data = (text.replace("\r\n", "\n").replace("\n", "\r\n") + "\0").encode("utf-16-le", "replace")
            self.u.EmptyClipboard()
            handle = self.k.GlobalAlloc(2, len(data))
            if not handle:
                return False
            ptr = self.k.GlobalLock(handle)
            if not ptr:
                self.k.GlobalFree(handle)
                return False
            try:
                self.c.memmove(ptr, data, len(data))
            finally:
                self.k.GlobalUnlock(handle)
            if not self.u.SetClipboardData(13, handle):
                self.k.GlobalFree(handle)
                return False
            flag = self.k.GlobalAlloc(2, 4)
            if flag:
                fp = self.k.GlobalLock(flag)
                if fp:
                    try:
                        self.c.memmove(fp, b"\x01\x00\x00\x00", 4)
                    finally:
                        self.k.GlobalUnlock(flag)
                    if not self.u.SetClipboardData(self.private_format, flag):
                        self.k.GlobalFree(flag)
                else:
                    self.k.GlobalFree(flag)
            return True
        finally:
            self.u.CloseClipboard()

    def set_image(self, data, private=False):
        from PIL import Image
        Image.MAX_IMAGE_PIXELS = 40_000_000  # guard against decompression bombs
        with Image.open(io.BytesIO(data)) as img:
            w, h = img.size
            if w <= 0 or h <= 0 or w * h > 40_000_000:
                return False
            out = io.BytesIO()
            img.convert("RGB").save(out, "BMP")
        # CF_DIB is a BMP without its file header
        return self._put(8, out.getvalue()[14:], private)


# ---------------------------------------------------------------- app

APP = "CrossClipboard"
RUN_KEY = r"Software\Microsoft\Windows\CurrentVersion\Run"
CTX_FILE_KEY = r"Software\Classes\*\shell\CrossClipboardSend"
CTX_DIR_KEY = r"Software\Classes\Directory\shell\CrossClipboardSend"


def install_dir():
    return os.path.join(os.environ.get("LOCALAPPDATA", os.path.expanduser("~")), APP)


def ipc_path():
    return os.path.join(install_dir(), "ipc.json")


def _app_launch_cmd():
    exe = sys.executable
    if getattr(sys, "frozen", False):
        return f'"{exe}"', exe
    script = os.path.abspath(__file__)
    return f'"{exe}" "{script}"', exe


def set_context_menu(on):
    if os.name != "nt":
        return
    import winreg
    base_cmd, icon_path = _app_launch_cmd()
    for sub in (CTX_FILE_KEY, CTX_DIR_KEY):
        if on:
            with winreg.CreateKey(winreg.HKEY_CURRENT_USER, sub) as k:
                winreg.SetValueEx(k, "", 0, winreg.REG_SZ, "Send to Phone (Cross Clipboard)")
                winreg.SetValueEx(k, "Icon", 0, winreg.REG_SZ, icon_path)
            with winreg.CreateKey(winreg.HKEY_CURRENT_USER, sub + r"\command") as ck:
                winreg.SetValueEx(ck, "", 0, winreg.REG_SZ, f'{base_cmd} --send "%1"')
        else:
            for key_path in (sub + r"\command", sub):
                try:
                    winreg.DeleteKey(winreg.HKEY_CURRENT_USER, key_path)
                except OSError:
                    pass


def context_menu_enabled():
    if os.name != "nt":
        return False
    import winreg
    try:
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, CTX_FILE_KEY):
            return True
    except OSError:
        return False


def _parse_send_args(argv):
    paths = []
    i = 1
    while i < len(argv):
        if argv[i] == "--send":
            # "Send to" passes every selected file after --send; the context menu passes one
            i += 1
            while i < len(argv) and not argv[i].startswith("--"):
                paths.append(argv[i])
                i += 1
        else:
            i += 1
    return paths


def _send_ipc(paths):
    try:
        with open(ipc_path(), encoding="utf-8") as f:
            info = json.load(f)
        port = int(info["port"])
        token = str(info["token"])
        payload = (json.dumps({"token": token, "cmd": "send", "paths": list(paths)}) + "\n").encode("utf-8")
        with socket.create_connection(("127.0.0.1", port), timeout=2.0) as s:
            s.sendall(payload)
        return True
    except Exception:
        return False


def _start_ipc_server(events):
    token = secrets.token_hex(16)
    srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    srv.bind(("127.0.0.1", 0))
    srv.listen(4)
    port = srv.getsockname()[1]
    os.makedirs(install_dir(), exist_ok=True)
    tmp = ipc_path() + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump({"port": port, "token": token}, f)
    os.replace(tmp, ipc_path())

    def loop():
        while True:
            try:
                conn, _ = srv.accept()
            except OSError:
                return
            try:
                with conn:
                    conn.settimeout(2.0)
                    raw = b""
                    while len(raw) < 65536:
                        chunk = conn.recv(4096)
                        if not chunk:
                            break
                        raw += chunk
                        if b"\n" in raw:
                            break
                    msg = json.loads(raw.decode("utf-8", "ignore"))
                    if not isinstance(msg, dict):
                        continue
                    got_tok = str(msg.get("token", ""))
                    if not hmac.compare_digest(got_tok, token):
                        continue
                    if msg.get("cmd") == "send":
                        paths = [str(p) for p in msg.get("paths", []) if isinstance(p, str) and p]
                        if paths:
                            events.put(("ipc_send", paths[:500]))
            except Exception:
                continue

    threading.Thread(target=loop, daemon=True).start()
    return srv


def collect_paths_for_send(raw_paths, max_files=500):
    """Expands files and folders into (full_path, clean_rel_path) entries."""
    out = []
    seen = set()
    for raw in raw_paths:
        if len(out) >= max_files:
            break
        if not raw or not os.path.exists(raw):
            continue
        if os.path.isfile(raw):
            norm = os.path.normcase(os.path.abspath(raw))
            if norm not in seen:
                seen.add(norm)
                out.append((raw, SyncCore.clean_name(os.path.basename(raw))))
        elif os.path.isdir(raw):
            root_abs = os.path.abspath(raw)
            root_name = SyncCore.clean_name(os.path.basename(root_abs.rstrip("\\/")) or "folder")
            for cur, dirs, files in os.walk(root_abs, followlinks=False):
                dirs[:] = [d for d in sorted(dirs) if not os.path.islink(os.path.join(cur, d))]
                for fn in sorted(files):
                    if len(out) >= max_files:
                        break
                    full = os.path.join(cur, fn)
                    if os.path.islink(full):
                        continue
                    norm = os.path.normcase(os.path.abspath(full))
                    if norm in seen:
                        continue
                    seen.add(norm)
                    rel = os.path.relpath(full, root_abs).replace("\\", "/")
                    out.append((full, SyncCore.clean_rel_path(f"{root_name}/{rel}")))
    return out


def _open_file_path(path):
    if not path or not os.path.exists(path):
        return False
    try:
        os.startfile(path)
        return True
    except OSError:
        return False


def _reveal_in_folder(path):
    if not path:
        return False
    import subprocess
    norm = os.path.normpath(path)
    try:
        if os.path.exists(norm):
            subprocess.Popen(["explorer", f"/select,{norm}"])
            return True
        folder = os.path.dirname(norm)
        if folder and os.path.isdir(folder):
            os.startfile(folder)
            return True
    except OSError:
        pass
    return False


def _show_win_file_toast(title, body, file_path, fallback=None):
    """Shows a Windows 10/11 toast with Open file / Open folder buttons.
    FILE TRANSFER ONLY — never used for clipboard sync."""
    if os.name != "nt" or not file_path:
        if fallback:
            fallback()
        return

    def work():
        import subprocess
        ps_script = r"""
$ErrorActionPreference = 'Stop'
$title = [System.Security.SecurityElement]::Escape($env:CROSSCLIP_TOAST_TITLE)
$body  = [System.Security.SecurityElement]::Escape($env:CROSSCLIP_TOAST_BODY)
[Windows.UI.Notifications.ToastNotificationManager, Windows.UI.Notifications, ContentType = WindowsRuntime] | Out-Null
[Windows.Data.Xml.Dom.XmlDocument, Windows.Data.Xml.Dom.XmlDocument, ContentType = WindowsRuntime] | Out-Null
$xmlText = @"
<toast>
  <visual>
    <binding template="ToastGeneric">
      <text>$title</text>
      <text>$body</text>
    </binding>
  </visual>
  <actions>
    <action content="Open file" arguments="open" activationType="foreground"/>
    <action content="Open folder" arguments="folder" activationType="foreground"/>
  </actions>
</toast>
"@
$xml = New-Object Windows.Data.Xml.Dom.XmlDocument
$xml.LoadXml($xmlText)
$toast = New-Object Windows.UI.Notifications.ToastNotification $xml
$appId = '{1AC14E77-02E7-4E5D-B744-2EB1AE5198B7}\WindowsPowerShell\v1.0\powershell.exe'
$global:ccAction = ''
Register-ObjectEvent -InputObject $toast -EventName Activated -Action {
    try {
        $arg = ([Windows.UI.Notifications.ToastActivatedEventArgs]$EventArgs).Arguments
        $global:ccAction = $arg
    } catch { }
} | Out-Null
$notifier = [Windows.UI.Notifications.ToastNotificationManager]::CreateToastNotifier($appId)
$notifier.Show($toast)
$deadline = [DateTime]::UtcNow.AddSeconds(45)
while ([DateTime]::UtcNow -lt $deadline -and $global:ccAction -eq '') {
    Start-Sleep -Milliseconds 250
}
if ($global:ccAction -ne '') {
    Write-Output ("ACT:" + $global:ccAction)
}
"""
        env = dict(os.environ)
        env["CROSSCLIP_TOAST_TITLE"] = str(title)[:120]
        env["CROSSCLIP_TOAST_BODY"] = str(body)[:240]
        creationflags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
        try:
            proc = subprocess.run(
                ["powershell", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command", ps_script],
                env=env, capture_output=True, text=True, timeout=55, creationflags=creationflags
            )
            if proc.returncode != 0:
                if fallback:
                    fallback()
                return
            out = (proc.stdout or "").strip()
            if "ACT:open" in out:
                _open_file_path(file_path)
            elif "ACT:folder" in out:
                _reveal_in_folder(file_path)
        except Exception:
            if fallback:
                fallback()

    threading.Thread(target=work, daemon=True).start()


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
    from ctypes import wintypes as w
    k = ctypes.WinDLL("kernel32", use_last_error=True)
    k.CreateMutexW.argtypes = [ctypes.c_void_p, w.BOOL, w.LPCWSTR]
    k.CreateMutexW.restype = w.HANDLE
    handle = k.CreateMutexW(None, False, "CrossClipboardSingleInstance")
    return ctypes.get_last_error() != 183, handle  # 183 = already exists


def enable_hidpi():
    """Turn on Windows HiDPI awareness so Tkinter renders crisp native pixels instead of blurry bitmap scaling."""
    if os.name != "nt":
        return
    import ctypes
    try:
        ctypes.windll.shcore.SetProcessDpiAwareness(2)  # Per-monitor DPI aware
    except Exception:
        try:
            ctypes.windll.shcore.SetProcessDpiAwareness(1)  # System DPI aware
        except Exception:
            try:
                ctypes.windll.user32.SetProcessDPIAware()
            except Exception:
                pass


def _resample():
    from PIL import Image
    return getattr(Image, "Resampling", Image).LANCZOS


def _hex_rgb(c):
    c = c.lstrip("#")
    return int(c[0:2], 16), int(c[2:4], 16), int(c[4:6], 16)


def _hex_rgba(c, a=255):
    r, g, b = _hex_rgb(c)
    return (r, g, b, a)


def _mix_rgb(c1, c2, t):
    t = max(0.0, min(1.0, t))
    r1, g1, b1 = _hex_rgb(c1)
    r2, g2, b2 = _hex_rgb(c2)
    return (int(r1 + (r2 - r1) * t), int(g1 + (g2 - g1) * t), int(b1 + (b2 - b1) * t))


def tray_image():
    from PIL import Image, ImageDraw
    s = 256
    img = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    # Diagonal indigo -> blue -> cyan rounded squircle matching crossclip.ico & Android icon
    grad = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    gd = ImageDraw.Draw(grad)
    for i in range(2 * s):
        t = i / max(2 * s - 1, 1)
        col = _mix_rgb("#6240f2", "#247ef4", t * 2) if t < 0.5 else _mix_rgb("#247ef4", "#12d4f4", (t - 0.5) * 2)
        gd.line([(0, i), (i, 0)], fill=(*col, 255), width=2)
    mask = Image.new("L", (s, s), 0)
    ImageDraw.Draw(mask).rounded_rectangle((10, 10, s - 10, s - 10), 58, fill=255)
    img.paste(grad, (0, 0), mask)
    d = ImageDraw.Draw(img)
    # White clipboard card + clip pill
    d.rounded_rectangle((64, 70, 192, 208), 22, fill=(252, 255, 255, 255))
    d.rounded_rectangle((96, 51, 160, 82), 15, fill=(255, 255, 255, 255), outline=(52, 118, 244, 255), width=6)
    d.ellipse((122, 60, 134, 72), fill=(58, 118, 246, 255))
    # Sync arrows (top -> indigo, bottom <- cyan)
    d.line([(91, 121), (165, 121)], fill=(82, 72, 238, 255), width=14)
    d.line([(148, 104), (165, 121), (148, 138)], fill=(82, 72, 238, 255), width=14, joint="curve")
    d.line([(165, 161), (91, 161)], fill=(14, 182, 230, 255), width=14)
    d.line([(108, 144), (91, 161), (108, 178)], fill=(14, 182, 230, 255), width=14, joint="curve")
    return img.resize((64, 64), _resample())


# ---------------------------------------------------------------- UI theme and HD widgets
BG1, BG2 = "#0b1524", "#081120"          # deep navy gradient (matches Android)
BG, CARD, CARD2 = "#0a1322", "#131e2f", "#1b2940"
CARD_TOP = "#afcdf2"                     # the light on the upper rim of the glass
BORDER, ACCENT, INDIGO = "#46658c", "#2fd8f5", "#6d5df6"
GREEN, AMBER, RED = "#3ce08e", "#f6bd41", "#f45562"
FG, DIM, TRACK, NAVBG = "#f5f8ff", "#98aed2", "#1c2a44", "#0d1728"
EMOJI = "Segoe UI Emoji"


def font(size, bold=False):
    return ("Segoe UI Semibold", size) if bold else ("Segoe UI", size)


def mix(c1, c2, t):
    return "#%02x%02x%02x" % _mix_rgb(c1, c2, t)


def make_widgets(tk, ttk, scale=1.0):
    """HD anti-aliased custom widgets drawn with Pillow supersampling."""
    import math
    from types import SimpleNamespace
    from PIL import Image, ImageDraw, ImageTk

    RS = _resample()

    def sc(v):
        return max(1, int(round(v * scale)))

    _cache = {}

    def _keep(key, fn):
        if key in _cache:
            return _cache[key]
        if len(_cache) > 400:
            _cache.clear()
        val = fn()
        _cache[key] = val
        return val

    def _to_photo(img, bg=None):
        if bg is not None:
            base = Image.new("RGBA", img.size, _hex_rgba(bg))
            img = Image.alpha_composite(base, img).convert("RGB")
        return ImageTk.PhotoImage(img)

    def _hgrad_rgba(w, h, c1, c2, alpha=255):
        strip = Image.new("RGBA", (max(w, 1), 1))
        px = strip.load()
        denom = max(w - 1, 1)
        for x in range(max(w, 1)):
            r, g, b = _mix_rgb(c1, c2, x / denom)
            px[x, 0] = (r, g, b, alpha)
        return strip.resize((max(w, 1), max(h, 1)), Image.NEAREST)

    def _vgrad_rgb(w, h, c1, c2, c_mid=None):
        strip = Image.new("RGB", (1, max(h, 1)))
        px = strip.load()
        denom = max(h - 1, 1)
        for y in range(max(h, 1)):
            t = y / denom
            if c_mid:
                col = _mix_rgb(c1, c_mid, t * 2) if t < 0.5 else _mix_rgb(c_mid, c2, (t - 0.5) * 2)
            else:
                col = _mix_rgb(c1, c2, t)
            px[0, y] = col
        return strip.resize((max(w, 1), max(h, 1)), Image.NEAREST)

    def _draw_vector_icon(draw, name, cx, cy, s, color, stroke=None):
        """Crisp anti-aliased vector icon centered at (cx, cy) with size s."""
        w = max(2, int(round(stroke if stroke is not None else s * 0.11)))
        col = _hex_rgba(color) if isinstance(color, str) else color
        r = s * 0.5
        if name == "swap":
            y1, y2 = cy - s * 0.19, cy + s * 0.19
            x0, x1 = cx - s * 0.34, cx + s * 0.34
            draw.line([(x0, y1), (x1, y1)], fill=col, width=w)
            draw.line([(x1 - s * 0.16, y1 - s * 0.14), (x1, y1), (x1 - s * 0.16, y1 + s * 0.14)], fill=col, width=w, joint="curve")
            draw.line([(x1, y2), (x0, y2)], fill=col, width=w)
            draw.line([(x0 + s * 0.16, y2 - s * 0.14), (x0, y2), (x0 + s * 0.16, y2 + s * 0.14)], fill=col, width=w, joint="curve")
        elif name == "clipboard":
            bx0, by0, bx1, by1 = cx - s * 0.28, cy - s * 0.28, cx + s * 0.28, cy + s * 0.38
            draw.rounded_rectangle((bx0, by0, bx1, by1), s * 0.08, outline=col, width=w)
            draw.rounded_rectangle((cx - s * 0.14, cy - s * 0.38, cx + s * 0.14, cy - s * 0.20), s * 0.06, fill=col)
            draw.line([(cx - s * 0.14, cy + s * 0.02), (cx + s * 0.14, cy + s * 0.02)], fill=col, width=max(2, w - 1))
            draw.line([(cx - s * 0.14, cy + s * 0.18), (cx + s * 0.08, cy + s * 0.18)], fill=col, width=max(2, w - 1))
        elif name == "settings":
            ro = s * 0.28
            ri = s * 0.12
            teeth = 8
            pts = []
            for i in range(teeth * 2):
                ang = math.pi * i / teeth
                rad = s * 0.38 if i % 2 == 0 else ro
                pts.append((cx + math.cos(ang) * rad, cy + math.sin(ang) * rad))
            draw.polygon(pts, fill=col)
            draw.ellipse((cx - ri, cy - ri, cx + ri, cy + ri), fill=(0, 0, 0, 0))
        elif name == "refresh":
            rr = s * 0.30
            draw.arc((cx - rr, cy - rr, cx + rr, cy + rr), start=35, end=325, fill=col, width=w)
            ang = math.radians(35)
            ax, ay = cx + math.cos(ang) * rr, cy + math.sin(ang) * rr
            draw.polygon([(ax + s * 0.02, ay - s * 0.14), (ax + s * 0.14, ay + s * 0.06), (ax - s * 0.10, ay + s * 0.04)], fill=col)
        elif name == "copy":
            draw.rounded_rectangle((cx - s * 0.16, cy - s * 0.32, cx + s * 0.30, cy + s * 0.16), s * 0.07, outline=col, width=w)
            draw.rounded_rectangle((cx - s * 0.30, cy - s * 0.14, cx + s * 0.14, cy + s * 0.34), s * 0.07, fill=_hex_rgba(CARD2), outline=col, width=w)
        elif name == "link":
            rw, rh = s * 0.22, s * 0.14
            draw.arc((cx - s * 0.36, cy - rh, cx + s * 0.04, cy + rh), 90, 270, fill=col, width=w)
            draw.arc((cx - s * 0.04, cy - rh, cx + s * 0.36, cy + rh), -90, 90, fill=col, width=w)
            draw.line([(cx - s * 0.16, cy - rh), (cx + s * 0.02, cy - rh)], fill=col, width=w)
            draw.line([(cx - s * 0.02, cy + rh), (cx + s * 0.16, cy + rh)], fill=col, width=w)
            draw.line([(cx - s * 0.14, cy), (cx + s * 0.14, cy)], fill=col, width=w)
        elif name == "screenshot":
            x0, y0, x1, y1 = cx - s * 0.30, cy - s * 0.28, cx + s * 0.30, cy + s * 0.28
            ln = s * 0.16
            draw.line([(x0, y0 + ln), (x0, y0), (x0 + ln, y0)], fill=col, width=w, joint="curve")
            draw.line([(x1 - ln, y0), (x1, y0), (x1, y0 + ln)], fill=col, width=w, joint="curve")
            draw.line([(x0, y1 - ln), (x0, y1), (x0 + ln, y1)], fill=col, width=w, joint="curve")
            draw.line([(x1 - ln, y1), (x1, y1), (x1, y1 - ln)], fill=col, width=w, joint="curve")
            draw.ellipse((cx - s * 0.07, cy - s * 0.07, cx + s * 0.07, cy + s * 0.07), fill=col)
        elif name == "phone":
            draw.rounded_rectangle((cx - s * 0.20, cy - s * 0.34, cx + s * 0.20, cy + s * 0.34), s * 0.07, outline=col, width=w)
            draw.line([(cx - s * 0.07, cy + s * 0.22), (cx + s * 0.07, cy + s * 0.22)], fill=col, width=max(2, w - 1))
        elif name == "laptop":
            draw.rounded_rectangle((cx - s * 0.28, cy - s * 0.24, cx + s * 0.28, cy + s * 0.14), s * 0.06, outline=col, width=w)
            draw.line([(cx - s * 0.36, cy + s * 0.24), (cx + s * 0.36, cy + s * 0.24)], fill=col, width=w + 1)
        elif name == "folder":
            draw.polygon([
                (cx - s * 0.34, cy - s * 0.20),
                (cx - s * 0.08, cy - s * 0.20),
                (cx + s * 0.02, cy - s * 0.09),
                (cx + s * 0.34, cy - s * 0.09),
                (cx + s * 0.34, cy + s * 0.26),
                (cx - s * 0.34, cy + s * 0.26),
            ], fill=col)
        elif name == "video":
            draw.rounded_rectangle((cx - s * 0.34, cy - s * 0.22, cx + s * 0.10, cy + s * 0.22), s * 0.08, fill=col)
            draw.polygon([(cx + s * 0.12, cy - s * 0.08), (cx + s * 0.36, cy - s * 0.21),
                          (cx + s * 0.36, cy + s * 0.21), (cx + s * 0.12, cy + s * 0.08)], fill=col)
        elif name == "image":
            draw.rounded_rectangle((cx - s * 0.32, cy - s * 0.24, cx + s * 0.32, cy + s * 0.24), s * 0.07, outline=col, width=w)
            draw.ellipse((cx - s * 0.19, cy - s * 0.13, cx - s * 0.07, cy - s * 0.01), fill=col)
            draw.polygon([(cx - s * 0.22, cy + s * 0.16), (cx - s * 0.02, cy - s * 0.02),
                          (cx + s * 0.08, cy + s * 0.08), (cx + s * 0.16, cy + s * 0.01),
                          (cx + s * 0.24, cy + s * 0.16)], fill=col)
        elif name == "file":
            x0, y0, x1, y1 = cx - s * 0.24, cy - s * 0.32, cx + s * 0.24, cy + s * 0.32
            fold = s * 0.14
            draw.polygon([(x0, y0), (x1 - fold, y0), (x1, y0 + fold), (x1, y1), (x0, y1)], outline=col, width=w)
            draw.line([(cx - s * 0.12, cy + s * 0.02), (cx + s * 0.12, cy + s * 0.02)], fill=col, width=max(2, w - 1))
            draw.line([(cx - s * 0.12, cy + s * 0.16), (cx + s * 0.08, cy + s * 0.16)], fill=col, width=max(2, w - 1))
        elif name == "plus":
            ln = s * 0.26
            draw.line([(cx - ln, cy), (cx + ln, cy)], fill=col, width=w)
            draw.line([(cx, cy - ln), (cx, cy + ln)], fill=col, width=w)
        elif name == "send":
            draw.polygon([(cx - s * 0.30, cy - s * 0.28), (cx + s * 0.34, cy),
                          (cx - s * 0.30, cy + s * 0.28), (cx - s * 0.14, cy)], fill=col)
        elif name == "cancel":
            # Clean crisp vector X inside a subtle rounded ring
            rr = s * 0.34
            draw.ellipse((cx - rr, cy - rr, cx + rr, cy + rr), outline=col, width=max(2, w - 1))
            d = s * 0.145
            draw.line([(cx - d, cy - d), (cx + d, cy + d)], fill=col, width=w)
            draw.line([(cx - d, cy + d), (cx + d, cy - d)], fill=col, width=w)
        elif name == "trash":
            # Clean vector trash can icon for Forget all devices
            draw.line([(cx - s * 0.28, cy - s * 0.18), (cx + s * 0.28, cy - s * 0.18)], fill=col, width=w)
            draw.line([(cx - s * 0.10, cy - s * 0.28), (cx + s * 0.10, cy - s * 0.28)], fill=col, width=w)
            draw.rounded_rectangle((cx - s * 0.21, cy - s * 0.12, cx + s * 0.21, cy + s * 0.30),
                                   radius=max(2, int(s * 0.06)), outline=col, width=w)
            draw.line([(cx - s * 0.07, cy - s * 0.02), (cx - s * 0.07, cy + s * 0.18)], fill=col, width=max(2, w - 1))
            draw.line([(cx + s * 0.07, cy - s * 0.02), (cx + s * 0.07, cy + s * 0.18)], fill=col, width=max(2, w - 1))
        elif name == "check":
            draw.line([(cx - s * 0.24, cy + s * 0.02), (cx - s * 0.06, cy + s * 0.20),
                       (cx + s * 0.26, cy - s * 0.18)], fill=col, width=w, joint="curve")
        elif name == "arrow_right":
            draw.line([(cx - s * 0.26, cy), (cx + s * 0.24, cy)], fill=col, width=w)
            draw.line([(cx + s * 0.04, cy - s * 0.18), (cx + s * 0.24, cy), (cx + s * 0.04, cy + s * 0.18)], fill=col, width=w, joint="curve")
        elif name == "chevron_down":
            draw.line([(cx - s * 0.22, cy - s * 0.10), (cx, cy + s * 0.14), (cx + s * 0.22, cy - s * 0.10)], fill=col, width=w, joint="curve")
        elif name == "chevron_up":
            draw.line([(cx - s * 0.22, cy + s * 0.12), (cx, cy - s * 0.12), (cx + s * 0.22, cy + s * 0.12)], fill=col, width=w, joint="curve")
        elif name == "dots":
            dr = max(2, s * 0.075)
            for dy in (-s * 0.22, 0, s * 0.22):
                draw.ellipse((cx - dr, cy + dy - dr, cx + dr, cy + dy + dr), fill=col)

    def make_icon(name, size=20, color=FG, bg=None, tile_bg=None, tile_border=None, round_tile=True):
        ps = sc(size)
        key = ("icon", name, ps, color, bg, tile_bg, tile_border, round_tile)

        def build():
            aa = 3
            s = ps * aa
            img = Image.new("RGBA", (s, s), (0, 0, 0, 0))
            d = ImageDraw.Draw(img)
            icon_sz = s
            if tile_bg:
                pad = max(2, aa)
                if round_tile:
                    d.ellipse((pad, pad, s - pad, s - pad), fill=_hex_rgba(tile_bg),
                              outline=_hex_rgba(tile_border) if tile_border else None, width=aa if tile_border else 0)
                else:
                    d.rounded_rectangle((pad, pad, s - pad, s - pad), int(s * 0.28), fill=_hex_rgba(tile_bg),
                                        outline=_hex_rgba(tile_border) if tile_border else None, width=aa if tile_border else 0)
                icon_sz = s * 0.62
            _draw_vector_icon(d, name, s / 2, s / 2, icon_sz, color, stroke=max(aa, icon_sz * 0.105))
            return _to_photo(img.resize((ps, ps), RS), bg=bg)
        return _keep(key, build)

    def icon_widget(parent, name, size=20, color=FG, tile_bg=None, tile_border=None, round_tile=True, bg=None):
        pbg = bg or parent["bg"]
        img = make_icon(name, size, color, bg=pbg, tile_bg=tile_bg, tile_border=tile_border, round_tile=round_tile)
        lbl = tk.Label(parent, image=img, bg=pbg, bd=0, highlightthickness=0)
        lbl._img = img
        return lbl

    def _rim(size, box, r, width, top, middle, bottom):
        """An outline that catches the light: bright above, dim at the sides, brighter again below."""
        w, h = size
        mask = Image.new("L", size, 0)
        ImageDraw.Draw(mask).rounded_rectangle(box, r, outline=255, width=width)
        light = _vgrad_rgb(w, h, top, bottom, c_mid=middle).convert("RGBA")
        light.putalpha(mask)
        return light

    def _gloss(img, box, r, height, strength):
        """A shine that fades out downwards, kept inside the rounded shape [box]."""
        x0, y0, x1, y1 = box
        height = max(1, int(min(height, y1 - y0)))
        fade = Image.linear_gradient("L").resize((img.width, height)).point(lambda v: (255 - v) * strength // 255)
        alpha = Image.new("L", img.size, 0)
        alpha.paste(fade, (0, y0))
        shape = Image.new("L", img.size, 0)
        ImageDraw.Draw(shape).rounded_rectangle(box, r, fill=255)
        shine = Image.new("RGBA", img.size, (255, 255, 255, 0))
        shine.putalpha(Image.composite(alpha, Image.new("L", img.size, 0), shape))
        img.alpha_composite(shine)

    def _rounded_card_photo(w, h, r, fill, outline, bg, sheen=0):
        key = ("card", w, h, r, fill, outline, bg, sheen)

        def build():
            aa = 2
            W_, H_, R_ = w * aa, h * aa, max(2, int(r * aa))
            box = (aa, aa, W_ - aa - 1, H_ - aa - 1)
            img = Image.new("RGBA", (W_, H_), (0, 0, 0, 0))
            ImageDraw.Draw(img).rounded_rectangle(box, R_, fill=_hex_rgba(fill))
            # the shine stays in the padding: the widgets inside have the flat colour
            if sheen:
                _gloss(img, box, R_, sheen * aa, 24)
            if outline:
                img.alpha_composite(_rim((W_, H_), box, R_, aa + 1, mix(outline, CARD_TOP, 0.75),
                                         mix(outline, bg, 0.3), outline))
            return _to_photo(img.resize((w, h), RS), bg=bg)
        return _keep(key, build)

    def _pill_photo(w, h, r, fill, c1, c2, outline, bg, lit=False):
        key = ("pill", w, h, r, fill, c1, c2, outline, bg, lit)

        def build():
            aa = 2
            W_, H_ = w * aa, h * aa
            R_ = max(min(int(r * aa), H_ // 2 - 1, W_ // 2 - 1), 2)
            box = (aa, aa, W_ - aa - 1, H_ - aa - 1)
            shape = Image.new("L", (W_, H_), 0)
            ImageDraw.Draw(shape).rounded_rectangle(box, R_, fill=255)
            if c1 and c2:  # top and bottom of the glass, with its darker middle
                body = _vgrad_rgb(W_, H_, c1, c2, c_mid=fill)
            else:
                body = _vgrad_rgb(W_, H_, mix(fill, "#ffffff", 0.13), mix(fill, "#ffffff", 0.05),
                                  c_mid=mix(fill, "#000000", 0.2))
            img = Image.new("RGBA", (W_, H_), (0, 0, 0, 0))
            img.paste(body.convert("RGBA"), (0, 0), shape)
            side = min(int((H_ - 2 * aa) * 0.2), 7 * aa)
            _gloss(img, (box[0] + side, box[1] + aa, box[2] - side, box[1] + int(H_ * 0.5)),
                   max(2, R_ - side), H_ * 0.5, 80 if lit else 52)
            edge = outline or "#5f86b8"
            img.alpha_composite(_rim((W_, H_), box, R_, aa + 1, "#d6ecff" if lit else mix(edge, "#afcdf2", 0.7),
                                     mix(edge, bg, 0.3), "#8ccbff" if lit else mix(edge, "#7fb2ea", 0.5)))
            return _to_photo(img.resize((w, h), RS), bg=bg)
        return _keep(key, build)

    class Card(tk.Canvas):
        """Anti-aliased rounded glass card. Put content into .body."""
        def __init__(self, parent, pad=14, fill=CARD, outline=BORDER, radius=18, fill_height=False):
            self.pbg = parent["bg"]
            self.pad = sc(pad)
            self.fill, self.outline, self.radius = fill, outline, sc(radius)
            self.fill_height = fill_height
            tk.Canvas.__init__(self, parent, bg=self.pbg, highlightthickness=0, bd=0, height=sc(24))
            self.body = tk.Frame(self, bg=fill)
            self.win = self.create_window(self.pad, self.pad, window=self.body, anchor="nw")
            self.bg_item = None
            self._img = None
            self._last_wh = (0, 0)
            self._draw_job = None
            self.bind("<Configure>", self._on_size)
            self.body.bind("<Configure>", self._on_body)
            if fill_height:
                self.configure(height=sc(110))

        def _render_bg(self, w, h):
            self._draw_job = None
            if not self.winfo_exists():
                return
            self._img = _rounded_card_photo(w, h, self.radius, self.fill, self.outline, self.pbg, sheen=self.pad)
            if self.bg_item is None:
                self.bg_item = self.create_image(0, 0, image=self._img, anchor="nw", tags="frame")
            else:
                self.itemconfigure(self.bg_item, image=self._img)
            self.tag_lower("frame")

        def _on_size(self, e):
            w, h = max(e.width, 8), max(e.height, 8)
            opts = {"width": max(w - 2 * self.pad, 1)}
            if self.fill_height:
                opts["height"] = max(h - 2 * self.pad, 1)
            self.itemconfigure(self.win, **opts)
            if (w, h) != self._last_wh:
                self._last_wh = (w, h)
                if self._draw_job is not None:
                    try:
                        self.after_cancel(self._draw_job)
                    except Exception:
                        pass
                # Immediate first paint (prevents blank card on modal open); debounced during resize
                if self.bg_item is None:
                    self._render_bg(w, h)
                else:
                    self._draw_job = self.after(18, lambda ww=w, hh=h: self._render_bg(ww, hh))

        def _on_body(self, e):
            if self.fill_height:
                return
            want = self.body.winfo_reqheight() + 2 * self.pad
            if want != self.winfo_reqheight():
                self.configure(height=want)

    class Chip(tk.Canvas):
        """HD rounded status pill with glowing indicator dot."""
        def __init__(self, parent, pad_x=14, height=28, size=9, anchor="center"):
            self.pbg = parent["bg"]
            self.pad_x, self.h, self.size, self.anchor = sc(pad_x), sc(height), size, anchor
            self.text, self.kind, self.w = "", "off", sc(160)
            self._img = None
            tk.Canvas.__init__(self, parent, bg=self.pbg, highlightthickness=0, bd=0, height=self.h, width=self.w)
            self.bind("<Configure>", self._on_size)

        def _on_size(self, e):
            self.w = max(e.width, 16)
            self.draw()

        def set(self, text, kind="off"):
            if text != self.text or kind != self.kind:
                self.text, self.kind = text, kind
                self.draw()

        def fit_width(self):
            est = int(len(self.text) * sc(6.8) + self.pad_x * 2 + sc(22))
            self.configure(width=max(est, sc(90)))
            self.w = max(est, sc(90))
            self.draw()

        def draw(self):
            self.delete("all")
            fg, fill, border, dot = {
                "ok": (GREEN, "#0c3528", "#229665", GREEN),
                "warn": (AMBER, "#35260a", "#c98b1e", AMBER),
                "off": (DIM, "#132344", "#2a4372", DIM),
                "badge": ("#a6c4f8", "#18305e", "#2d4e89", None),
            }[self.kind]
            w, h = max(self.w, 12), max(self.h, 12)
            self._img = _pill_photo(w, h, h // 2, fill, None, None, border, self.pbg)
            self.create_image(0, 0, image=self._img, anchor="nw")
            if self.anchor == "w":
                tx = self.pad_x
                if dot:
                    r = sc(4)
                    self.create_oval(tx, h // 2 - r, tx + r * 2, h // 2 + r, fill=dot, outline="")
                    tx += r * 2 + sc(9)
                self.create_text(tx, h // 2, text=self.text, fill=fg, font=font(self.size, True), anchor="w")
            else:
                if dot:
                    r = sc(4)
                    tw = len(self.text) * sc(6.2)
                    sx = max(sc(10), (w - tw - r * 2 - sc(8)) / 2)
                    self.create_oval(sx, h // 2 - r, sx + r * 2, h // 2 + r, fill=dot, outline="")
                    self.create_text(sx + r * 2 + sc(8), h // 2, text=self.text, fill=fg, font=font(self.size, True), anchor="w")
                else:
                    self.create_text(w // 2, h // 2, text=self.text, fill=fg, font=font(self.size, True))

    class Btn(tk.Canvas):
        KINDS = {
            "grad": (INDIGO, "#ffffff", ACCENT, None),
            "ghost": (CARD2, FG, "#1f396f", BORDER),
            "danger": ("#24111e", "#ff8d96", "#3d182b", "#d64555"),
            "pill": ("#13264c", DIM, "#1d386d", BORDER),
            "pill_on": ("#173f7a", "#ffffff", "#1e5199", ACCENT),
        }

        def __init__(self, parent, text, command, kind="ghost", height=40, width=100, size=10, radius=20, icon=None):
            self.pbg = parent["bg"]
            self.text, self.command, self.kind = text, command, kind
            self.size, self.radius, self.icon = size, sc(radius), icon
            self.w, self.h, self.hover, self.enabled = sc(width), sc(height), False, True
            self._img = None
            self._icon_img = None
            tk.Canvas.__init__(self, parent, bg=self.pbg, highlightthickness=0, bd=0,
                               height=self.h, width=self.w, cursor="hand2")
            self.bind("<Configure>", self._on_size)
            self.bind("<Enter>", lambda e: self._set_hover(True))
            self.bind("<Leave>", lambda e: self._set_hover(False))
            self.bind("<ButtonRelease-1>", self._release)
            self.draw()

        def _on_size(self, e):
            self.w, self.h = max(e.width, 8), max(e.height, 8)
            self.draw()

        def _set_hover(self, value):
            if value != self.hover and self.enabled:
                self.hover = value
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
            w, h = max(self.w, 8), max(self.h, 8)
            if not self.enabled:
                self._img = _pill_photo(w, h, self.radius, "#131d36", None, None, "#223357", self.pbg)
                fg = "#53688d"
            elif self.kind in ("grad", "pill_on"):  # lit glass: the main button, or the chosen one
                lift = 0.1 if self.hover else 0
                self._img = _pill_photo(w, h, self.radius, mix("#1d3f64", "#ffffff", lift),
                                        mix("#4a76a6", "#ffffff", lift), mix("#336092", "#ffffff", lift),
                                        None, self.pbg, lit=True)
            else:
                now = hover if self.hover else fill
                if self.kind == "danger" and self.hover:
                    fg = "#ffb5bc"
                self._img = _pill_photo(w, h, self.radius, now, None, None, border, self.pbg)
            self.create_image(0, 0, image=self._img, anchor="nw")
            if self.icon:
                isz = max(14, int(h * 0.42 / scale))
                icon_px = sc(isz)
                self._icon_img = make_icon(self.icon, isz, fg, bg=None)
                if self.text:
                    tw = len(self.text) * sc(self.size * 0.64)
                    gap = sc(7)
                    total = icon_px + gap + tw
                    sx = max(sc(8), (w - total) / 2)
                    self.create_image(sx + icon_px / 2, h / 2, image=self._icon_img)
                    self.create_text(sx + icon_px + gap, h / 2, text=self.text, fill=fg, font=font(self.size, True), anchor="w")
                else:
                    self.create_image(w / 2, h / 2, image=self._icon_img)
            else:
                self.create_text(w / 2, h / 2, text=self.text, fill=fg, font=font(self.size, True))

    class Toggle(tk.Canvas):
        def __init__(self, parent, value, command):
            self.pbg = parent["bg"]
            self.w, self.h = sc(52), sc(28)
            self.value, self.command = bool(value), command
            self.enabled = True
            self._img = None
            tk.Canvas.__init__(self, parent, width=self.w, height=self.h, bg=self.pbg,
                               highlightthickness=0, bd=0, cursor="hand2")
            self.bind("<Button-1>", self._click)
            self.draw()

        def draw(self):
            key = ("toggle", self.w, self.h, self.value, self.enabled, self.pbg)

            def build():
                aa = 3
                W_, H_ = self.w * aa, self.h * aa
                pad = 2 * aa
                img = Image.new("RGBA", (W_, H_), (0, 0, 0, 0))
                box = (pad, pad, W_ - pad - 1, H_ - pad - 1)
                r = (H_ - pad * 2) // 2
                # the same glass as the buttons: blue and lit when on, a dark well when off
                lit = self.value and self.enabled
                body = (_vgrad_rgb(W_, H_, "#3a8af0", "#2262c0", c_mid="#2870d8") if lit
                        else _vgrad_rgb(W_, H_, "#090f19", "#172842", c_mid="#0f1a2c"))
                mask = Image.new("L", (W_, H_), 0)
                ImageDraw.Draw(mask).rounded_rectangle(box, r, fill=255)
                img.paste(body.convert("RGBA"), (0, 0), mask)
                img.alpha_composite(_rim((W_, H_), box, r, aa + 1, "#d6ecff" if lit else "#7b9cc8",
                                         "#4a90e2" if lit else "#2d4568", "#8ccbff" if lit else "#54779f"))
                # a raised knob with its own light
                d = ImageDraw.Draw(img)
                tr = r - 3 * aa
                cx = (W_ - pad - r) if self.value else (pad + r)
                cy = H_ // 2
                d.ellipse((cx - tr, cy - tr + 2 * aa, cx + tr, cy + tr + 2 * aa), fill=(0, 0, 0, 90))
                knob = (_vgrad_rgb(W_, H_, "#ffffff", "#b9d4f5") if self.enabled
                        else _vgrad_rgb(W_, H_, "#7d8fae", "#566987"))
                if not self.value and self.enabled:
                    knob = _vgrad_rgb(W_, H_, "#8fa9d0", "#46618c")
                mask = Image.new("L", (W_, H_), 0)
                ImageDraw.Draw(mask).ellipse((cx - tr, cy - tr, cx + tr, cy + tr), fill=255)
                img.paste(knob.convert("RGBA"), (0, 0), mask)
                return _to_photo(img.resize((self.w, self.h), RS), bg=self.pbg)
            self._img = _keep(key, build)
            self.delete("all")
            self.create_image(0, 0, image=self._img, anchor="nw")

        def set_enabled(self, enabled):
            self.enabled = bool(enabled)
            self.configure(cursor="hand2" if self.enabled else "arrow")
            self.draw()

        def set(self, value):
            if bool(value) != self.value:
                self.value = bool(value)
                self.draw()

        def _click(self, e):
            if not self.enabled:
                return
            self.value = not self.value
            self.draw()
            self.command(self.value)

    class Bar(tk.Canvas):
        def __init__(self, parent, height=7):
            self.pbg = parent["bg"]
            self.color, self.frac, self.w, self.h = None, 0.0, sc(120), sc(height)
            self._img = None
            tk.Canvas.__init__(self, parent, bg=self.pbg, highlightthickness=0, bd=0, height=self.h)
            self.bind("<Configure>", self._on_size)

        def _on_size(self, e):
            self.w, self.h = max(e.width, 8), max(e.height, 4)
            self.draw()

        def set(self, frac, color=None):
            frac = max(0.0, min(1.0, frac))
            if abs(frac - self.frac) > 0.002 or color != self.color:
                self.frac, self.color = frac, color
                self.draw()

        def draw(self):
            w, h = max(self.w, 8), max(self.h, 4)
            f = round(self.frac, 3)
            key = ("bar", w, h, f, self.color, self.pbg)

            def build():
                aa = 2
                W_, H_ = w * aa, h * aa
                r = H_ // 2
                img = Image.new("RGBA", (W_, H_), (0, 0, 0, 0))
                ImageDraw.Draw(img).rounded_rectangle((0, 0, W_ - 1, H_ - 1), r, fill=_hex_rgba(TRACK))
                if f > 0:
                    right = max(int(W_ * f), H_)
                    if self.color:
                        ImageDraw.Draw(img).rounded_rectangle((0, 0, right - 1, H_ - 1), r, fill=_hex_rgba(self.color))
                    else:
                        grad = _hgrad_rgba(right, H_, INDIGO, ACCENT)
                        mask = Image.new("L", (right, H_), 0)
                        ImageDraw.Draw(mask).rounded_rectangle((0, 0, right - 1, H_ - 1), r, fill=255)
                        img.paste(grad, (0, 0), mask)
                return _to_photo(img.resize((w, h), RS), bg=self.pbg)
            self._img = _keep(key, build)
            self.delete("all")
            self.create_image(0, 0, image=self._img, anchor="nw")

    class Ring(tk.Canvas):
        """HD anti-aliased gradient progress ring with true round end-caps."""
        def __init__(self, parent, size=240):
            self.pbg = parent["bg"]
            self.size = sc(size)
            self.pct, self.shown = -1.0, 0.0
            self._img = None
            tk.Canvas.__init__(self, parent, width=self.size, height=self.size,
                               bg=self.pbg, highlightthickness=0, bd=0)
            self.set(0)

        def resize(self, size):
            size = max(sc(72), int(size))
            if abs(size - self.size) >= 2:
                self.size, self.pct = size, -1.0
                self.configure(width=size, height=size)
                self.set(self.shown)

        def set(self, pct):
            pct = max(0.0, min(100.0, pct))
            self.shown = pct
            bucket = int(round(pct * 2))
            if bucket == int(round(self.pct * 2)):
                return
            self.pct = pct
            s = self.size
            key = ("ring", s, bucket, self.pbg)

            def build():
                aa = 2
                S = s * aa
                cx = cy = S / 2.0
                thick = max(int(S * 0.072), 14)
                pad = int(S * 0.065)
                box = (pad, pad, S - pad, S - pad)
                rad = (S - 2 * pad - thick) / 2.0
                img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
                d = ImageDraw.Draw(img)
                # Subtle outer halo ring
                hp = max(2, pad - int(S * 0.032))
                d.ellipse((hp, hp, S - hp, S - hp), outline=_hex_rgba("#1e3564", 150), width=aa)
                # Background track
                d.ellipse(box, outline=_hex_rgba("#233252"), width=thick)
                # Gradient sweep arc with round end-caps
                sweep = (bucket / 2.0) * 3.6
                if sweep > 0.3:
                    step = 1.5
                    a = 0.0
                    while a < sweep:
                        b = min(a + step, sweep)
                        col = (*_mix_rgb(INDIGO, ACCENT, min(1.0, a / 240.0)), 255)
                        d.arc(box, start=-90 + a, end=-90 + b + 0.9, fill=col, width=thick)
                        a = b
                    # Round start cap
                    cr = thick / 2.0 - 0.5
                    sc_x, sc_y = cx, cy - rad
                    d.ellipse((sc_x - cr, sc_y - cr, sc_x + cr, sc_y + cr), fill=(*_hex_rgb(INDIGO), 255))
                    # Round end cap
                    end_rad = math.radians(-90 + sweep)
                    ec_x = cx + math.cos(end_rad) * rad
                    ec_y = cy + math.sin(end_rad) * rad
                    ec_col = (*_mix_rgb(INDIGO, ACCENT, min(1.0, sweep / 240.0)), 255)
                    d.ellipse((ec_x - cr, ec_y - cr, ec_x + cr, ec_y + cr), fill=ec_col)
                return _to_photo(img.resize((s, s), RS), bg=self.pbg)
            self._img = _keep(key, build)
            self.delete("all")
            self.create_image(0, 0, image=self._img, anchor="nw")
            fsize = max(14, int(s * 0.175 / scale))
            self.create_text(s // 2, s // 2, text=f"{int(pct)}%", fill=FG, font=("Segoe UI", fsize, "bold"))

    class Wave(tk.Canvas):
        """Smooth ~30 FPS dual ribbon wave between cached vector device badges."""
        def __init__(self, parent, width=380):
            self.pbg = parent["bg"]
            self.w, self.h = sc(width), sc(76)
            self.last = None
            self._badges_key = None
            self._left_item = None
            self._right_item = None
            self._wave_item = None
            self._badge_l = None
            self._badge_r = None
            self._wave_img = None
            self._bilin = getattr(Image, "Resampling", Image).BILINEAR
            tk.Canvas.__init__(self, parent, height=self.h, width=self.w,
                               bg=self.pbg, highlightthickness=0, bd=0)
            self.bind("<Configure>", self._on_size)

        def _on_size(self, e):
            nw = max(e.width, sc(120))
            if nw != self.w:
                self.w = nw
                self._badges_key = None
                if self.last:
                    self.draw(*self.last)

        def _badge_photo(self, icon_name, diam, active):
            key = ("wbadge", icon_name, diam, active, self.pbg)

            def build():
                aa = 2
                S = diam * aa
                img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
                d = ImageDraw.Draw(img)
                pad = max(2, aa)
                d.ellipse((pad, pad, S - pad, S - pad), fill=_hex_rgba("#12244c"),
                          outline=_hex_rgba(ACCENT if active else "#45688e", 225), width=max(2, int(1.6 * aa)))
                _draw_vector_icon(d, icon_name, S / 2.0, S / 2.0, S * 0.56,
                                  "#59c6ff" if active else "#6f9bd8", stroke=max(2, int(1.7 * aa)))
                return _to_photo(img.resize((diam, diam), RS), bg=self.pbg)
            return _keep(key, build)

        def draw(self, phase, sending, active):
            self.last = (phase, sending, active)
            w, h = max(self.w, sc(120)), self.h
            diam = int(h * 0.76)
            r = diam // 2
            pad = sc(6)
            x0 = pad + diam + sc(12)
            x1 = w - pad - diam - sc(12)
            bkey = (w, h, sending, active)
            if bkey != self._badges_key:
                self._badges_key = bkey
                icons = ("laptop", "phone") if sending else ("phone", "laptop")
                self._badge_l = self._badge_photo(icons[0], diam, active)
                self._badge_r = self._badge_photo(icons[1], diam, active)
                if self._left_item is None:
                    self._left_item = self.create_image(pad + r, h // 2, image=self._badge_l)
                    self._right_item = self.create_image(w - pad - r, h // 2, image=self._badge_r)
                else:
                    self.itemconfigure(self._left_item, image=self._badge_l)
                    self.coords(self._left_item, pad + r, h // 2)
                    self.itemconfigure(self._right_item, image=self._badge_r)
                    self.coords(self._right_item, w - pad - r, h // 2)
            if x1 <= x0 + 8:
                return
            ww = x1 - x0
            aa = 2
            W_, H_ = ww * aa, h * aa
            cy = H_ / 2.0
            bg_rgb = _hex_rgb(self.pbg)
            img = Image.new("RGB", (W_, H_), bg_rgb)
            d = ImageDraw.Draw(img)
            if active:
                segs = 44
                for amp_f, ph_off, width_f, blend in (
                    (0.18, 1.55, 1.8, 0.55),
                    (0.28, 0.0, 2.8, 1.0),
                ):
                    prev = None
                    for i in range(segs + 1):
                        t = i / segs
                        x = W_ * t
                        env = math.sin(math.pi * t)
                        y = cy + (H_ * amp_f) * env * math.sin(t * 12.5 - phase + ph_off)
                        if prev is not None:
                            base = _mix_rgb(INDIGO, ACCENT, t)
                            col = (
                                int(bg_rgb[0] + (base[0] - bg_rgb[0]) * blend),
                                int(bg_rgb[1] + (base[1] - bg_rgb[1]) * blend),
                                int(bg_rgb[2] + (base[2] - bg_rgb[2]) * blend),
                            )
                            d.line([prev, (x, y)], fill=col, width=max(2, int(width_f * aa)))
                        prev = (x, y)
            else:
                segs = 32
                for i in range(segs):
                    t0, t1 = i / segs, (i + 1) / segs
                    col = _mix_rgb("#4848aa", "#217da8", t0)
                    d.line([(W_ * t0, cy), (W_ * t1, cy)], fill=col, width=max(2, int(2.2 * aa)))
            self._wave_img = ImageTk.PhotoImage(img.resize((ww, h), self._bilin))
            if self._wave_item is None:
                self._wave_item = self.create_image(x0, 0, image=self._wave_img, anchor="nw")
            else:
                self.itemconfigure(self._wave_item, image=self._wave_img)
                self.coords(self._wave_item, x0, 0)

    class NavBar(tk.Canvas):
        """Full-width bottom tab bar; the gradient highlight covers the whole tab (icon and text)."""
        def __init__(self, parent, items, command):
            self.pbg = BG1
            self.items, self.command, self.active = items, command, items[0][0]
            self.w, self.h = sc(680), sc(56)
            self._img = None
            tk.Canvas.__init__(self, parent, height=self.h, bg=self.pbg, highlightthickness=0, bd=0, cursor="hand2")
            self.bind("<Configure>", self._on_size)
            self.bind("<ButtonRelease-1>", self._click)

        def _geometry(self):
            return 0, max(self.w, sc(240))

        def _on_size(self, e):
            self.w = max(e.width, sc(240))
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
            w, h = max(self.w, sc(240)), self.h
            left, width = self._geometry()
            key = ("nav", w, h, self.active)

            def build():
                aa = 2
                W_, H_ = w * aa, h * aa
                y0, y1 = 4 * aa, H_ - 5 * aa
                img = Image.new("RGBA", (W_, H_), _hex_rgba(NAVBG))
                d = ImageDraw.Draw(img)
                d.line([(0, 0), (W_, 0)], fill=_hex_rgba("#33496b"), width=aa * 2)
                seg = W_ / len(self.items)
                for i, (item_key, icon_name, label) in enumerate(self.items):
                    x0 = seg * i
                    cx = x0 + seg / 2
                    on = item_key == self.active
                    if on:
                        px0, py0, px1, py1 = int(x0 + 6 * aa), y0 + aa, int(x0 + seg - 6 * aa), y1 + aa
                        # light, see-through "water drop": tinted body, bright rim, soft shine on top
                        pw, ph, r = px1 - px0, py1 - py0, int(sc(14) * aa)
                        mask = Image.new("L", (pw, ph), 0)
                        ImageDraw.Draw(mask).rounded_rectangle((0, 0, pw - 1, ph - 1), r, fill=255)
                        drop = _hgrad_rgba(pw, ph, "#8c9cff", "#6fe0ff").convert("RGBA")
                        drop.putalpha(mask.point(lambda v: v * 105 // 255))
                        ImageDraw.Draw(drop).rounded_rectangle((0, 0, pw - 1, ph - 1), r, outline=(191, 227, 255, 150), width=aa)
                        fade = Image.linear_gradient("L").resize((pw, max(1, ph // 2)))
                        inset = min(r, pw // 4)
                        shine = Image.new("RGBA", (pw - inset * 2, fade.height), (255, 255, 255, 0))
                        smask = Image.new("L", shine.size, 0)
                        ImageDraw.Draw(smask).rounded_rectangle((0, 0, shine.width - 1, shine.height - 1), shine.height // 2, fill=255)
                        alpha = Image.new("L", shine.size, 0)
                        alpha.paste(fade.crop((0, 0, shine.width, fade.height)).point(lambda v: (255 - v) * 70 // 255), (0, 0), smask)
                        shine.putalpha(alpha)
                        drop.alpha_composite(shine, (inset, 2 * aa))
                        img.alpha_composite(drop, (px0, py0))
                    _draw_vector_icon(d, icon_name, cx, y0 + (y1 - y0) * 0.34, 17 * aa * scale,
                                      "#ffffff" if on else "#8ea6cc", stroke=max(2, int(1.8 * aa * scale)))
                return _to_photo(img.resize((w, h), RS), bg=self.pbg)
            self._img = _keep(key, build)
            self.delete("all")
            self.create_image(0, 0, image=self._img, anchor="nw")
            y0, y1 = sc(4), h - sc(5)
            seg = width / len(self.items)
            for i, (item_key, _icon, label) in enumerate(self.items):
                cx = left + seg * (i + 0.5)
                on = item_key == self.active
                self.create_text(cx, y0 + (y1 - y0) * 0.74, text=label, fill=FG if on else DIM, font=font(8, on))

    class DigitBoxes(tk.Canvas):
        """HD rounded 6-digit pairing input matching Android's connected pill slots."""
        def __init__(self, parent, focus):
            self.pbg = parent["bg"]
            self.h = sc(48)
            self.text, self.focused, self.w = "", False, sc(300)
            self._img = None
            tk.Canvas.__init__(self, parent, height=self.h, bg=self.pbg,
                               highlightthickness=0, bd=0, cursor="xterm")
            self.bind("<Configure>", self._on_size)
            self.bind("<Button-1>", lambda e: focus())

        def _on_size(self, e):
            self.w = max(e.width, sc(120))
            self.draw()

        def set(self, text, focused):
            self.text, self.focused = text, focused
            self.draw()

        def draw(self):
            w, h = max(self.w, sc(120)), self.h
            gap = sc(6)
            size = max(min((w - gap * 5) / 6, sc(42)), sc(20))
            sx = (w - (size * 6 + gap * 5)) / 2
            cur_idx = min(len(self.text), 5) if self.focused else -1
            key = ("digits", w, h, cur_idx, self.pbg)

            def build():
                aa = 2
                img = Image.new("RGBA", (w * aa, h * aa), (0, 0, 0, 0))
                d = ImageDraw.Draw(img)
                x = sx * aa
                sz = size * aa
                y = (h - size) * aa / 2
                for i in range(6):
                    active = i == cur_idx
                    d.rounded_rectangle((x, y, x + sz, y + sz), int(sz * 0.28),
                                        fill=_hex_rgba("#0b1320"),
                                        outline=_hex_rgba(ACCENT if active else "#45688e"),
                                        width=max(aa, int((2.0 if active else 1.2) * aa)))
                    x += sz + gap * aa
                return _to_photo(img.resize((w, h), RS), bg=self.pbg)
            self._img = _keep(key, build)
            self.delete("all")
            self.create_image(0, 0, image=self._img, anchor="nw")
            x = sx
            for i in range(min(len(self.text), 6)):
                self.create_text(x + size / 2, h / 2, text=self.text[i], fill=FG, font=("Consolas", 16, "bold"))
                x += size + gap

    class Page(tk.Canvas):
        """A page on a smooth midnight navy gradient (or solid_bg). Content (.body) fits the window."""
        def __init__(self, parent, maxw=1080, solid_bg=None):
            tk.Canvas.__init__(self, parent, bg=solid_bg or BG1, highlightthickness=0, bd=0)
            self.maxw = sc(maxw)
            self.solid_bg = solid_bg
            self.size, self.resized = (0, 0), None
            self.body = tk.Frame(self, bg=solid_bg or BG)
            self.win = self.create_window(0, 0, window=self.body, anchor="n")
            self.bg_item = None
            self._bg_img = None
            self._bg_wh = (0, 0)
            self._bg_job = None
            self.bind("<Configure>", self._fit)

        def _render_bg(self, pw, ph):
            self._bg_job = None
            if not self.winfo_exists():
                return
            strip = _vgrad_rgb(4, ph, BG1, BG2, c_mid="#0a1222")
            self._bg_img = ImageTk.PhotoImage(strip.resize((pw, ph), Image.NEAREST))
            if self.bg_item is None:
                self.bg_item = self.create_image(0, 0, image=self._bg_img, anchor="nw", tags="bg")
            else:
                self.itemconfigure(self.bg_item, image=self._bg_img)
            self.tag_lower("bg")

        def _fit(self, e):
            pw, ph = max(e.width, 8), max(e.height, 8)
            pad_x, pad_y = (0, 0) if self.solid_bg else (sc(20), sc(10))
            w = min(max(pw - pad_x * 2, sc(240)), self.maxw)
            h = max(ph - pad_y * 2, sc(120))
            if not self.solid_bg and (pw, ph) != self._bg_wh:
                self._bg_wh = (pw, ph)
                if self._bg_job is not None:
                    try:
                        self.after_cancel(self._bg_job)
                    except Exception:
                        pass
                if self.bg_item is None:
                    self._render_bg(pw, ph)
                else:
                    self._bg_job = self.after(18, lambda ww=pw, hh=ph: self._render_bg(ww, hh))
            self.itemconfigure(self.win, width=w, height=h)
            self.coords(self.win, pw // 2, pad_y)
            if (w, h) != self.size:
                self.size = (w, h)
                if self.resized:
                    self.resized(w, h)

    class Scroller(tk.Frame):
        """A slim list area that scrolls (and shows its scrollbar) only when needed."""
        def __init__(self, parent):
            tk.Frame.__init__(self, parent, bg=parent["bg"])
            self.canvas = tk.Canvas(self, bg=parent["bg"], highlightthickness=0, bd=0, height=sc(40))
            self.scroll = ttk.Scrollbar(self, orient="vertical", command=self.canvas.yview, style="Dark.Vertical.TScrollbar")
            self.canvas.configure(yscrollcommand=self._yview)
            self._scroll_shown = False
            self.canvas.pack(side="left", fill="both", expand=True)
            self.inner = tk.Frame(self.canvas, bg=parent["bg"])
            self.win = self.canvas.create_window(0, 0, window=self.inner, anchor="nw")
            self.canvas.bind("<Configure>", self._fit)
            self.inner.bind("<Configure>", self._region)
            self._smooth_target = 0.0
            self._smooth_cur = 0.0
            self._smooth_job = None

        def _max_scroll(self):
            return max(0.0, float(self.inner.winfo_reqheight() - self.canvas.winfo_height()))

        def _yview(self, first, last):
            self.scroll.set(first, last)
            need = float(first) > 0.0 or float(last) < 1.0
            if need != self._scroll_shown:
                self._scroll_shown = need
                if need:
                    self.scroll.pack(side="right", fill="y", padx=(sc(4), 0))
                else:
                    self.scroll.pack_forget()
            if self._smooth_job is None:
                ih = max(float(self.inner.winfo_reqheight()), 1.0)
                self._smooth_cur = float(first) * ih
                self._smooth_target = self._smooth_cur

        def _fit(self, e):
            self.canvas.itemconfigure(self.win, width=e.width)
            self._region(None)

        def _region(self, e):
            ch = max(self.canvas.winfo_height(), 1)
            ih = self.inner.winfo_reqheight()
            self.canvas.configure(scrollregion=(0, 0, max(self.canvas.winfo_width(), 1), ih))
            ms = max(0.0, float(ih - ch))
            if self._smooth_target > ms:
                self._smooth_target = ms
            if self._smooth_cur > ms:
                self._smooth_cur = ms
            if ih <= ch and self._scroll_shown:
                self._scroll_shown = False
                self.scroll.pack_forget()

        def _smooth_step(self):
            self._smooth_job = None
            ih = float(self.inner.winfo_reqheight())
            ms = self._max_scroll()
            if ih <= 0 or ms <= 0:
                return
            diff = self._smooth_target - self._smooth_cur
            if abs(diff) < 0.75:
                self._smooth_cur = self._smooth_target
            else:
                self._smooth_cur += diff * 0.28
                self._smooth_job = self.canvas.after(12, self._smooth_step)
            self.canvas.yview_moveto(max(0.0, min(1.0, self._smooth_cur / ih)))

        def wheel(self, delta):
            ms = self._max_scroll()
            if ms <= 0:
                return
            if self._smooth_job is None:
                ih = max(float(self.inner.winfo_reqheight()), 1.0)
                self._smooth_cur = float(self.canvas.yview()[0]) * ih
                self._smooth_target = self._smooth_cur
            # Smooth pixel step (~56px per standard 120-unit wheel notch)
            step = (-delta / 120.0) * sc(56)
            self._smooth_target = max(0.0, min(ms, self._smooth_target + step))
            if self._smooth_job is None:
                self._smooth_step()

    return SimpleNamespace(Card=Card, Chip=Chip, Btn=Btn, Toggle=Toggle, Bar=Bar, Ring=Ring, Wave=Wave,
                           NavBar=NavBar, DigitBoxes=DigitBoxes, Page=Page, Scroller=Scroller,
                           make_icon=make_icon, icon_widget=icon_widget, sc=sc)


def file_icon(file_name):
    ext = os.path.splitext(file_name)[1].lower()
    if ext in (".mp4", ".mkv", ".avi", ".mov", ".webm"):
        return "video"
    if ext in (".png", ".jpg", ".jpeg", ".gif", ".webp", ".bmp"):
        return "image"
    return "file"


def shorten(file_name, limit=30):
    if len(file_name) <= limit:
        return file_name
    base, ext = os.path.splitext(file_name)
    return base[:max(limit - len(ext) - 1, 8)] + "…" + ext


def my_ip():
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("10.255.255.255", 1))
            cand = s.getsockname()[0]
            if _is_lan_ipv4(cand):
                return cand
    except OSError:
        pass
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ip = info[4][0]
            if _is_lan_ipv4(ip):
                return ip
    except OSError:
        pass
    return "unknown"


def main():
    import tkinter as tk
    from tkinter import ttk
    send_args = _parse_send_args(sys.argv)
    first, _mutex = single_instance()
    if not first:
        if send_args:
            _send_ipc(send_args)
        return

    folder = install_dir()
    os.makedirs(folder, exist_ok=True)
    path = os.path.join(folder, "config.json")
    try:
        with open(path, encoding="utf-8") as f:
            loaded = json.load(f)
            config = loaded if isinstance(loaded, dict) else {}
    except (OSError, ValueError):
        config = {}
    config.setdefault("id", uuid.uuid4().hex)
    config.setdefault("hosts", "")
    config.setdefault("devices", [])  # saved devices: {id, name, ip, seen}
    config.setdefault("default_device", "")  # optional default peer id for clipboard & files
    config.setdefault("peer_keys", {})  # per-device keys: device_id -> dpapi:...
    config.setdefault("revoked_ids", [])  # forgotten device IDs (blocked immediately)
    config.setdefault("last_ip", "")
    config.setdefault("save_dir", "")
    config.setdefault("remote_allowed", {})  # device id -> name: may control this PC
    config.setdefault("watch_shots", True)   # Win+PrtSc screenshots from Pictures\Screenshots
    config.setdefault("sync_on", True)       # master switch
    config.setdefault("sync_text", True)     # text and links
    config.setdefault("sync_images", True)   # clipboard pictures and screenshots
    config.setdefault("clip_history", [])    # recent non-sensitive text clips
    config.setdefault("snippets", [])        # custom snippet shortcuts
    config.setdefault("hidden_snippets", []) # built-in emoji/kaomoji hidden by the user
    SAVE_DIR["path"] = config["save_dir"]
    if os.name == "nt" and not config.get("ctx_menu_init"):
        # first run of this version: make sure the Explorer "Send to Phone" entry exists (can be switched off in Settings)
        config["ctx_menu_init"] = True
        try:
            if not context_menu_enabled():
                set_context_menu(True)
        except Exception:
            pass

    DEFAULT_KAOMOJI = [
        "¯\\_(ツ)_/¯", "(╯°□°)╯︵ ┻━┻", "ಠ_ಠ", "(づ｡◕‿‿◕｡)づ",
        "(^_^)", "(っ˘̩╭╮˘̩)っ", "♪~ ᕕ(ᐛ)ᕗ", "(☞ﾟヮﾟ)☞", "ʕ•ᴥ•ʔ", "✓ Done!", "🙏 Thanks!"
    ]
    DEFAULT_EMOJIS = [
        "👍", "🔥", "❤️", "😂", "🎉", "🙏", "✅", "⚡", "🚀", "👀", "💯", "🤝", "📎", "📁", "🔗", "✨"
    ]

    def _record_clip_history(source, text):
        if not text or len(text) > 4000:
            return
        hist = [h for h in config.get("clip_history", []) if isinstance(h, dict) and h.get("t") != text]
        hist.insert(0, {"t": text, "f": str(source)[:40], "ts": int(time.time())})
        config["clip_history"] = hist[:40]
        save()

    def _store_group_key(raw_bytes):
        enc = _dpapi_call(raw_bytes, protect=True)
        if not enc and os.name == "nt":
            enc = _dpapi_call(raw_bytes, protect=True)  # retry once on transient DPAPI glitch
        if enc:
            config["key"] = f"dpapi:{enc.hex()}"
            return True
        if os.name != "nt":
            config["key"] = raw_bytes.hex()
            return True
        return False

    def _load_group_key():
        stored = config.get("key", "")
        if isinstance(stored, str) and stored.startswith("dpapi:"):
            try:
                dec = _dpapi_call(bytes.fromhex(stored[6:]), protect=False)
                if dec and len(dec) == 32:
                    return dec
            except ValueError:
                pass
            # Do NOT overwrite an existing dpapi: key on transient DPAPI failure
            return secrets.token_bytes(32)
        elif isinstance(stored, str) and len(stored) == 64:
            try:
                raw = bytes.fromhex(stored)
                _store_group_key(raw)  # migrate plaintext hex to DPAPI
                return raw
            except ValueError:
                pass
        raw = secrets.token_bytes(32)
        _store_group_key(raw)
        return raw

    def _wrap_secret(raw_bytes):
        enc = _dpapi_call(raw_bytes, protect=True)
        if not enc and os.name == "nt":
            enc = _dpapi_call(raw_bytes, protect=True)
        if enc:
            return f"dpapi:{enc.hex()}"
        if os.name != "nt":
            return raw_bytes.hex()
        return None

    def _unwrap_secret(stored):
        if isinstance(stored, str) and stored.startswith("dpapi:"):
            try:
                dec = _dpapi_call(bytes.fromhex(stored[6:]), protect=False)
                return dec if dec and len(dec) == 32 else None
            except ValueError:
                return None
        if isinstance(stored, str) and len(stored) == 64:
            try:
                return bytes.fromhex(stored)
            except ValueError:
                return None
        return None

    def _save_peer_key(peer_id, raw_bytes):
        if not peer_id or not raw_bytes or len(raw_bytes) != 32:
            return
        wrapped = _wrap_secret(raw_bytes)
        if wrapped:
            config.setdefault("peer_keys", {})[peer_id] = wrapped
        rev = config.setdefault("revoked_ids", [])
        if peer_id in rev:
            rev.remove(peer_id)
        save()
        if state["core"]:
            state["core"].set_peer_key(peer_id, raw_bytes)

    def _allow_device(dev_id):
        """A device that was forgotten earlier and is paired again on purpose must not stay blocked."""
        if not dev_id:
            return
        rev = config.setdefault("revoked_ids", [])
        if dev_id in rev:
            rev.remove(dev_id)
            save()
        if state["core"]:
            state["core"].revoked_ids.discard(dev_id)

    def _apply_peer_keys(core_obj):
        for rid in list(config.get("revoked_ids", [])):
            core_obj.revoke_device(rid)
        for pid, blob in list(config.get("peer_keys", {}).items()):
            dec = _unwrap_secret(blob)
            if dec:
                core_obj.set_peer_key(pid, dec)
        for d in list(config.get("devices", [])):
            core_obj.remember_address(d.get("id", ""), d.get("ip", ""))
        core_obj.set_default_peer_id(config.get("default_device", ""))
        allowed = {d.get("id", "") for d in config.get("devices", []) if d.get("id") and bool(d.get("clip_sync", False))}
        core_obj.set_clip_sync_allowed_ids(allowed)

    group_key = {"raw": _load_group_key()}

    def save():
        try:
            tmp = path + ".tmp"
            with open(tmp, "w", encoding="utf-8") as f:
                json.dump(config, f)
                f.flush()
                try:
                    os.fsync(f.fileno())
                except OSError:
                    pass
            os.replace(tmp, path)
        except OSError as e:
            sys.stderr.write(f"config save failed: {e}\n")
    save()

    clipboard = WindowsClipboard()
    events = queue.Queue()
    osd_events = queue.Queue()
    refuse_lock = threading.Lock()
    state = {"core": None, "host": None, "pin": "", "pair_gen": 0, "send_gen": 0,
             "sequence": clipboard.sequence(), "last": None, "last_img_hash": "", "skip_next_img": False,
             "visible": True, "target": None, "cancel": False, "page": "files", "skip": set(), "refuse_until": 0.0}
    refused = set()  # names of incoming files the user cancelled before they started
    enable_hidpi()
    host_name = socket.gethostname()
    root = tk.Tk()
    dpi = root.winfo_fpixels("1i")
    ui_scale = max(1.0, min(2.0, dpi / 96.0))
    W = make_widgets(tk, ttk, ui_scale)
    S = W.sc
    root.title("Cross Clipboard")
    _sw, _sh = root.winfo_screenwidth(), root.winfo_screenheight()
    _rw = min(S(980), max(S(740), int(_sw * 0.88)))
    _rh = min(S(670), max(S(520), int(_sh * 0.84)))
    _rx = max(0, (_sw - _rw) // 2)
    _ry = max(S(8), (_sh - _rh) // 2 - S(12))
    root.geometry(f"{_rw}x{_rh}+{_rx}+{_ry}")
    root.minsize(min(S(760), _rw), min(S(540), _rh))
    active_modal = {"win": None}
    modal_scrollers = []

    def _apply_dark_titlebar(win):
        """Sets Windows 10/11 OS title bar to dark midnight navy with crisp light text/icons."""
        if os.name != "nt":
            return
        try:
            import ctypes
            win.update_idletasks()
            hwnd = ctypes.windll.user32.GetParent(win.winfo_id()) or win.winfo_id()
            if not hwnd:
                return
            one = ctypes.c_int(1)
            for attr in (20, 19):  # DWMWA_USE_IMMERSIVE_DARK_MODE (Win11 / Win10)
                ctypes.windll.dwmapi.DwmSetWindowAttribute(hwnd, attr, ctypes.byref(one), ctypes.sizeof(one))
            caption_bgr = ctypes.c_int(0x00140804)  # #040814 in BGR
            text_bgr = ctypes.c_int(0x00FFF6F2)     # #F2F6FF in BGR
            ctypes.windll.dwmapi.DwmSetWindowAttribute(hwnd, 35, ctypes.byref(caption_bgr), ctypes.sizeof(caption_bgr))
            ctypes.windll.dwmapi.DwmSetWindowAttribute(hwnd, 36, ctypes.byref(text_bgr), ctypes.sizeof(text_bgr))
        except Exception:
            pass

    def _round_window(win):
        """Applies native Windows 11 rounded corners (DWMWCP_ROUND) safely to any Toplevel popup."""
        if os.name != "nt":
            return
        try:
            if not win.winfo_exists():
                return
            import ctypes
            hwnd = ctypes.windll.user32.GetParent(win.winfo_id())
            if not hwnd:
                return
            val = ctypes.c_int(2)  # DWMWCP_ROUND
            ctypes.windll.dwmapi.DwmSetWindowAttribute(hwnd, 33, ctypes.byref(val), ctypes.sizeof(val))
        except Exception:
            pass

    def close_modal():
        old = active_modal.get("win")
        active_modal["win"] = None
        modal_scrollers.clear()
        if old is not None:
            try:
                old.destroy()
            except Exception:
                pass

    def make_modal(parent=root):
        """Creates a centered rounded dialog positioned ONLY after measuring so it never flashes small then grows."""
        close_modal()
        card_wrap = W.Card(root, pad=9, fill=CARD, outline="#7fb2ea", radius=18)

        class _ModalHandle(tk.Frame):
            def __init__(self, master):
                tk.Frame.__init__(self, master, bg=CARD)
                tk.Frame.pack(self, fill="both", expand=True)
                self._on_close = None
                self._closed = False
                self._placed = False
                root.bind("<Escape>", lambda _e: self.destroy(), add="+")

            def protocol(self, name, func):
                if name == "WM_DELETE_WINDOW":
                    self._on_close = func

            def geometry(self, spec="", *_a, **_kw):
                try:
                    w, h = (int(v) for v in spec.split("+")[0].split("x"))
                    self._fit(w, h)
                except ValueError:
                    pass
                return ""

            def _fit(self, w=0, h=0):
                if self._closed:
                    return
                edge = 2 * card_wrap.pad
                w = max(w, self.winfo_reqwidth()) + edge
                h = max(h, self.winfo_reqheight()) + edge
                fw = min(w, max(S(260), root.winfo_width() - S(16)))
                fh = min(h, max(S(160), root.winfo_height() - S(16)))
                card_wrap.configure(width=fw, height=fh)
                card_wrap._render_bg(fw, fh)

            def show(self):
                if self._closed:
                    return
                self.update_idletasks()
                self._fit()
                if not self._placed:
                    self._placed = True
                    card_wrap.place(relx=0.5, rely=0.5, anchor="center")
                tk.Misc.tkraise(card_wrap)
                try:
                    card_wrap.grab_set()
                except tk.TclError:
                    root.after(40, self.show)

            def destroy(self):
                if self._closed:
                    return
                self._closed = True
                modal_scrollers.clear()
                if active_modal.get("win") is self:
                    active_modal["win"] = None
                cb = self._on_close
                self._on_close = None
                try:
                    card_wrap.destroy()
                except Exception:
                    pass
                if cb:
                    try:
                        cb()
                    except Exception:
                        pass

        handle = _ModalHandle(card_wrap.body)
        active_modal["win"] = handle
        root.after_idle(handle.show)
        return handle
    root.after(40, lambda: _apply_dark_titlebar(root))
    root.configure(bg=BG1)
    try:
        from PIL import ImageTk as _ImageTk
        _app_icon = _ImageTk.PhotoImage(tray_image())
        root.iconphoto(True, _app_icon)
        root._app_icon = _app_icon
    except Exception:
        pass
    style = ttk.Style()
    style.theme_use("clam")
    style.layout("Dark.Vertical.TScrollbar", [
        ("Vertical.Scrollbar.trough", {
            "children": [("Vertical.Scrollbar.thumb", {"expand": "1", "sticky": "nswe"})],
            "sticky": "ns",
        })
    ])
    style.configure("Dark.Vertical.TScrollbar", background="#3b5a84", troughcolor=CARD,
                    bordercolor=CARD, lightcolor="#3b5a84", darkcolor="#3b5a84",
                    relief="flat", borderwidth=0, width=S(6))
    style.map("Dark.Vertical.TScrollbar", background=[("active", "#3f6bb3"), ("pressed", "#4f7ec9")])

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

    def chip(parent, pad_x=14, height=28, size=9, anchor="center"):
        return W.Chip(parent, pad_x=pad_x, height=height, size=size, anchor=anchor)

    def set_chip(widget, text, kind):
        widget.set(text, kind)
        if widget.anchor == "center":
            widget.fit_width()

    def entry_box(parent, var, **kw):
        return tk.Entry(parent, textvariable=var, bg="#0b1320", fg=FG, insertbackground=FG, relief="flat", font=font(11),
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

    def file_toast(text, file_path=None):
        hint.set(text)
        window_away = not state["visible"]
        if not window_away:
            try:
                window_away = root.focus_displayof() is None
            except Exception:
                window_away = False
        if window_away:
            def _fallback():
                if tray["icon"]:
                    try:
                        tray["icon"].notify(text, "Cross Clipboard")
                    except Exception:
                        pass
            if file_path and os.path.exists(file_path):
                _show_win_file_toast("Cross Clipboard — File received", text, file_path, fallback=_fallback)
            else:
                _fallback()

    def known_ips():
        return [d["ip"] for d in config["devices"] if d.get("ip")]

    def hosts():
        manual = [h for h in hosts_var.get().replace(",", " ").split() if h]
        manual_set = set(manual)
        last_ip = config.get("last_ip", "")
        ordered = []
        if last_ip:
            ordered.append(last_ip)
        for ip in manual:
            if ip not in ordered:
                ordered.append(ip)
        for ip in known_ips():
            if ip not in manual_set and ip not in ordered:
                ordered.append(ip)
        return ordered

    def save_device(dev_id, dev_name, ip, update_last_ip=False):
        clean_name = "".join(" " if c in "\t\r\n" else c for c in str(dev_name)).strip() or "Device"
        prev_auto = False
        prev_clip = False
        for d in config["devices"]:
            if (dev_id and d.get("id") == dev_id) or (ip and d.get("ip") == ip):
                prev_auto = bool(d.get("auto_save", False))
                prev_clip = bool(d.get("clip_sync", False))
                break
        config["devices"] = [d for d in config["devices"] if d["id"] != dev_id and d["ip"] != ip]
        config["devices"].append({"id": dev_id, "name": clean_name, "ip": ip, "seen": time.time(),
                                  "auto_save": prev_auto, "clip_sync": prev_clip})
        if update_last_ip and ip:
            config["last_ip"] = ip
        if not config.get("default_device") and dev_id:
            config["default_device"] = dev_id
            if state["core"]:
                state["core"].set_default_peer_id(dev_id)
        save()
        if state["core"]:
            state["core"].hosts = hosts()
            state["core"].remember_address(dev_id, ip)
            allowed = {d.get("id", "") for d in config.get("devices", []) if d.get("id") and bool(d.get("clip_sync", False))}
            state["core"].set_clip_sync_allowed_ids(allowed)

    def _set_clip_sync(device, value, notify_peer=True):
        device["clip_sync"] = bool(value)
        save()
        if state["core"]:
            allowed = {d.get("id", "") for d in config.get("devices", []) if d.get("id") and bool(d.get("clip_sync", False))}
            state["core"].set_clip_sync_allowed_ids(allowed)
            if notify_peer:
                state["core"].send_clip_sync(device.get("id", ""), device.get("ip", ""), bool(value))
        saved_sig["v"] = None
        toast(f"Clipboard sync {'on' if value else 'off'} for {device['name']}")

    batch_approved_ip = {"ip": ""}

    def _is_auto_save(dev_id, ip):
        for d in config["devices"]:
            if (dev_id and d.get("id") == dev_id) or (ip and d.get("ip") == ip):
                return bool(d.get("auto_save", False))
        return False

    def _set_auto_save(device, value):
        device["auto_save"] = bool(value)
        save()
        saved_sig["v"] = None

    def _await_approval(dev_id, sender, ip, fname, size):
        if _is_auto_save(dev_id, ip):
            return True
        if ip and batch_approved_ip["ip"] == ip:
            return True
        ev = threading.Event()
        decision = {"ok": False}
        events.put(("ask_approve", dev_id, sender, ip, fname, size, ev, decision))
        ev.wait(timeout=60.0)
        return bool(decision["ok"])

    def open_incoming(dev_id, sender, ip, file_name, size):
        res = open_incoming_resumable(dev_id, sender, ip, file_name, size, "")
        return None if res is None else res[0]

    def open_incoming_resumable(dev_id, sender, ip, file_name, size, fp):
        clean = SyncCore.clean_rel_path(file_name)
        if xf["mode"] == "send" and xf["state"] == "active":
            return None
        with refuse_lock:
            if clean in refused or time.time() < state["refuse_until"]:
                refused.discard(clean)
                events.put(("rskip", clean))
                return None
        if not _await_approval(dev_id, sender, ip, clean, size):
            events.put(("rskip", clean))
            return None
        try:
            sink, offset = FileSink.open_or_resume(clean, size, fp)
            sink._peer_ip = ip
        except OSError as e:
            events.put(("status", f"Could not save {clean}: {e}"))
            return None
        events.put(("rstart", dev_id, sender, ip, clean, size, sink))
        return sink, offset

    def on_queue_incoming(dev_id, sender, ip, items):
        with refuse_lock:
            # Never clear active refuse_until (8s after Cancel all) or active per-file cancels
            if xf["state"] != "active" and time.time() >= state["refuse_until"]:
                refused.clear()
        events.put(("rqueue", dev_id, sender, ip, items))

    def on_session(dev_id, name, ip, kind, channel):
        """A phone opened remote control or camera share (runs on a network thread until it ends)."""
        try:
            if kind not in ("input", "camera"):
                return
            if dev_id not in config.get("remote_allowed", {}):
                ev, decision = threading.Event(), {"ok": False}
                channel.command("wait")
                events.put(("ask_remote", dev_id, name, ev, decision))
                ev.wait(timeout=60.0)
                if not decision["ok"]:
                    channel.command("denied")
                    return
            channel.command("ok")

            def notify(tool):  # the phone asks for this only when its setting is on
                events.put(("remote_notice", f"{name} opened {tool}"))

            def osd(title, value, percent=None):
                osd_events.put((title, value, percent))

            if kind == "input":
                remote.serve_input(channel, notify, osd, lambda data: events.put(("paste_image", data)))
            else:
                feed = remote.CameraFeed(channel, save_folder, lambda path, error: events.put(("camera_photo", path, error)), notify)
                events.put(("camera_open", feed, name))
                feed.run()
        except OSError:
            pass

    def start_core():
        if state["core"]:
            try:
                state["core"].send_bye_to_peers()
            except Exception:
                pass
            try:
                state["core"].cancel_all()
            except Exception:
                pass
            state["core"].stop()
            state["core"] = None
        if not config["sync_on"]:
            status.set("Sync is off")
            return
        core = SyncCore(group_key["raw"], config["id"], host_name, hosts=hosts(),
                        on_clip=lambda n, t: events.put(("clip", n, t)),
                        on_image=lambda n, m, d: events.put(("image", n, d)),
                        on_peer=lambda i, n, ip: events.put(("peer", i, n, ip)),
                        on_status=lambda s: events.put(("status", s)),
                        on_queue=lambda f, items: on_queue_incoming("", f, "", items),
                        on_cancel=lambda f, n: events.put(("rcancel", "", f, "", n)),
                        on_file_open=lambda f, n, size: open_incoming("", f, "", n, size),
                        on_file_progress=lambda f, n, got, size, speed: events.put(("rprog", f, n, got, size, speed, None)),
                        on_file_done=lambda f, n, size, ok, sink: events.put(("filedone", f, n, size, ok, sink.path, sink)))
        core.on_file_open_ex = open_incoming
        core.on_file_open_resumable = open_incoming_resumable
        core.on_file_progress_ex = lambda f, n, got, size, speed, sink: events.put(("rprog", f, n, got, size, speed, sink))
        core.on_queue_ex = on_queue_incoming
        core.on_cancel_ex = lambda did, f, ip, n: events.put(("rcancel", did, f, ip, n))
        core.on_forgotten = lambda did, name, ip: events.put(("forgotten", did, name, ip))
        core.on_clip_sync = lambda did, name, ip, en: events.put(("clip_sync_remote", did, name, ip, en))
        core.on_session = on_session
        core.on_peer_offline = lambda did, name, ip: events.put(("peer_offline", did, name, ip))
        core.on_file_done_resumable = lambda f, n, size, got, ok, cancelled, sink: events.put(("filedone", f, n, size, ok, sink.path, sink, got, cancelled))
        _apply_peer_keys(core)
        try:
            core.start()
        except OSError as e:
            state["core"] = None
            status.set(f"Could not start: {e}")
            return
        state["core"] = core
        try:
            if state.get("mdns"):
                state["mdns"].stop()
            mdns = MdnsFallback(host_name, PORT, lambda ip: core.add_dynamic_host(ip))
            mdns.start()
            state["mdns"] = mdns
        except Exception:
            pass
        status.set("Searching for devices...")

    def stop_core():
        if state.get("mdns"):
            try:
                state["mdns"].stop()
            except Exception:
                pass
            state["mdns"] = None
        if state["core"]:
            try:
                state["core"].send_bye_to_peers()
            except Exception:
                pass
            try:
                state["core"].cancel_all()
            except Exception:
                pass
            state["core"].stop()
            state["core"] = None
        status.set("Sync is off")

    def stop_pairing():
        state["pair_gen"] += 1
        if state["host"]:
            try:
                state["host"].stop()
            except OSError:
                pass
            state["host"] = None
        state["pin"] = ""
        pin_var.set("··· ···")

    def new_pairing():
        stop_pairing()
        if not state["visible"] or state["page"] != "devices":
            return
        gen = state["pair_gen"]
        pin = new_pin()
        state["pin"] = pin
        pin_var.set(fmt_pin(pin))
        raw_key = group_key["raw"]
        dev_id = config["id"]

        def start_host():
            try:
                host = PairHost(pin, raw_key, dev_id, host_name,
                                on_paired=lambda n, ip, g=gen: events.put(("paired", n, ip, g)),
                                on_paired_id=lambda i: events.put(("unrevoke", i)),
                                on_locked=lambda g=gen: events.put(("locked", g)),
                                on_paired_key=lambda cid, n, ip, pk, g=gen: events.put(("paired_key", cid, n, ip, pk, g)))
                if gen != state["pair_gen"] or not state["visible"] or state["page"] != "devices":
                    return
                host.start()
                if gen != state["pair_gen"]:
                    host.stop()
                    return
                state["host"] = host
            except OSError:
                if gen == state["pair_gen"]:
                    state["host"] = None
                    state["pin"] = ""
                    events.put(("pair_clear", gen))
        threading.Thread(target=start_host, daemon=True).start()

    def copy_pin():
        pin = state["pin"]
        if not pin:
            return
        state["last"] = pin  # prevent Cross Clipboard echo-back
        if not clipboard.set_private(pin):
            root.clipboard_clear()
            root.clipboard_append(pin)
            root.update_idletasks()
        state["sequence"] = clipboard.sequence()
        toast("Code copied")

    join_gen = {"n": 0, "done": True}
    join_err_var = tk.StringVar(value="")

    def do_join():
        pin = "".join(c for c in join_var.get() if c.isdigit())
        if len(pin) != 6:
            join_err_var.set("Enter the 6-digit code first.")
            status.set("Enter the 6 digit code")
            toast("Enter the 6 digit code")
            return
        join_err_var.set("")
        join_gen["n"] += 1
        join_gen["done"] = False
        gen = join_gen["n"]
        manual_hosts = hosts_var.get().replace(",", " ").split()  # read Tk var on main thread
        status.set("Looking for the device...")
        toast("Looking for the device...")

        def on_timeout(g=gen):
            if g == join_gen["n"] and not join_gen["done"]:
                join_gen["done"] = True
                join_var.set("")
                join_err_var.set("No device responded in 5s. Check code & WiFi.")
                status.set("Pairing timed out")
                toast("Pairing timed out — no device responded. Check code & WiFi.")
        root.after(5000, on_timeout)

        def work():
            try:
                result = join(pin, config["id"], host_name, manual_hosts, timeout=5)
            except Exception:
                result = None
            events.put(("joined", result, gen))
        threading.Thread(target=work, daemon=True).start()

    def connect_device(device):
        state["target"] = device["ip"]
        target_sig["v"] = None
        status.set(f"Connecting to {device['name']}...")

        def work():
            core = state["core"]
            try:
                ok = bool(core and core.probe(device["ip"], 3.5))
            except Exception:
                ok = False
            events.put(("probe", device["name"], ok))
        threading.Thread(target=work, daemon=True).start()

    def disconnect_device(device):
        dev_id = device.get("id", "")
        ip = device.get("ip", "")
        if state["core"]:
            state["core"].disconnect_peer(dev_id, ip)
        if state["target"] == ip:
            state["target"] = None
        saved_sig["v"] = target_sig["v"] = None
        toast(f"Disconnected from {device['name']}")

    def forget_device(device):
        # Send encrypted FORGET notice using peer key before revoking locally
        dev_id = device.get("id", "")
        ip = device.get("ip", "")
        core = state["core"]
        key_copy = None
        if core and dev_id and dev_id in core.peer_keys:
            key_copy = core.peer_keys[dev_id]
        config["devices"] = [d for d in config["devices"] if d is not device]
        if dev_id:
            config.get("peer_keys", {}).pop(dev_id, None)
            config.get("remote_allowed", {}).pop(dev_id, None)
            rev = config.setdefault("revoked_ids", [])
            if dev_id not in rev:
                rev.append(dev_id)
        if state["target"] == ip:
            state["target"] = None
        if config.get("last_ip") == ip:
            config["last_ip"] = ""
        if dev_id and config.get("default_device") == dev_id:
            config["default_device"] = ""
            if core:
                core.set_default_peer_id("")
        save()
        if core:
            if ip:
                core.send_forget(dev_id, ip, key_override=key_copy)
            if dev_id:
                core.revoke_device(dev_id)
            else:
                core.disconnect_peer("", ip)
            core.hosts = hosts()
        saved_sig["v"] = target_sig["v"] = None
        toast(f"{device['name']} forgotten")

    def retry(report=False):
        if xf["state"] != "active":
            start_core()
        core = state["core"]
        if core:
            devices = list(config["devices"])
            results = []

            def check(c, d):
                ok = bool(c.probe(d["ip"], 3.5))
                events.put(("probe", d["name"], ok))
                results.append(ok)
                if report and len(results) == len(devices):
                    events.put(("refreshed", sum(results), len(devices)))
            for d in devices:
                threading.Thread(target=check, args=(core, d), daemon=True).start()

    popup_toast = {"label": None, "after": None}

    def show_popup(text):
        """Short message above the tab bar, so a click visibly did something."""
        if popup_toast["label"] is None:
            popup_toast["label"] = tk.Label(root, bg="#1c3a6e", fg=FG, font=font(9, True), padx=S(18), pady=S(9),
                                            highlightthickness=1, highlightbackground="#7fb2ea")
        label = popup_toast["label"]
        label.configure(text=text)
        label.place(relx=0.5, rely=1.0, y=-S(72), anchor="s")
        label.lift()
        if popup_toast["after"]:
            root.after_cancel(popup_toast["after"])
        popup_toast["after"] = root.after(3000, label.place_forget)

    def refresh_devices():
        show_popup("Refreshing devices...")
        retry(report=True)
        if not state["core"]:
            show_popup("Could not refresh - check your network")
        elif not config["devices"]:
            show_popup("Refreshed - no saved devices yet")

    def save_hosts(*_):
        config["hosts"] = hosts_var.get()
        save()
        if state["core"]:
            state["core"].hosts = hosts()
    hosts_var.trace_add("write", save_hosts)

    def save_ip_and_connect():
        save_hosts()
        if not config["sync_on"]:
            config["sync_on"] = True
            save()
        if not state["core"]:
            start_core()
        raw_ips = [h for h in hosts_var.get().replace(",", " ").split() if h]
        if not raw_ips:
            toast("Enter the other device's IP address")
            return
        toast(f"Looking for {', '.join(raw_ips)}...")

        def probe_work():
            # Wait briefly if start_core() just bound the sockets
            core = state["core"]
            for _ in range(10):
                if core and getattr(core, "running", False):
                    break
                time.sleep(0.15)
                core = state["core"]
            found = False
            for ip in raw_ips:
                try:
                    if core and core.probe(ip, 6.0):
                        events.put(("probe", ip, True))
                        found = True
                except Exception:
                    pass
            if not found:
                events.put(("probe_miss", ", ".join(raw_ips)))
        threading.Thread(target=probe_work, daemon=True).start()

    def pair_via_ip(ip_text, pin_text):
        ips = [h for h in ip_text.replace(",", " ").split() if h]
        pin = "".join(c for c in pin_text if c.isdigit())
        if not ips or len(pin) != 6:
            status.set("Enter both IP address and 6-digit code")
            return
        hosts_var.set(" ".join(ips))
        save_hosts()
        status.set(f"Pairing with {ips[0]}...")

        def work():
            try:
                result = join(pin, config["id"], host_name, ips)
            except Exception:
                result = None
            events.put(("joined", result))
        threading.Thread(target=work, daemon=True).start()

    # ------------------------------------------------------------------ files: choose, append, send, retry, cancel
    send_lock = threading.Lock()
    send_queue = []
    send_state = {"alive": False}

    def pick_target(core):
        # During an active send, keep live-append/retry targeting the active transfer peer
        if xf["mode"] == "send" and xf["state"] == "active" and xf.get("peer_ip"):
            return xf["peer_ip"]
        target = state["target"] or xf.get("peer_ip")
        if target:
            return target
        online = core.online()
        if len(online) == 1:
            return online[0][2]
        return None

    def launch_sender(core, target, announce_items):
        peer = next((n for _, n, ip in core.online() if ip == target), xf.get("peer", ""))
        state["send_gen"] += 1
        gen = state["send_gen"]
        xf.update(mode="send", state="active", peer=peer, peer_ip=target, speed=0.0, touch=time.time())
        state["cancel"] = False
        with refuse_lock:
            refused.clear()
            state["refuse_until"] = 0.0
        with send_lock:
            send_state["alive"] = True

        def work():
            sent = [0]
            attempted = [0]
            cnt_lock = threading.Lock()
            active_small = [0]
            active_large = [False]
            cond = threading.Condition(send_lock)
            workers = []

            if announce_items:
                core.send_queue(target, announce_items)  # the other device shows the list straight away

            def run_one(f, is_small):
                try:
                    idx = f["idx"]
                    p = f.get("path", "")
                    if idx in state["skip"] or f["state"] == "cancelled" or not p:
                        return
                    with cnt_lock:
                        attempted[0] += 1
                    events.put(("sbegin", idx, gen))
                    begin = time.time()
                    last_prog = [0.0]

                    def progress(done, total, idx=idx, begin=begin, lp=last_prog):
                        now = time.time()
                        if done < total and now - lp[0] < 0.2:
                            return
                        lp[0] = now
                        events.put(("sprog", idx, done, total, done / max(now - begin, 0.1), gen))
                    ok = False
                    try:
                        sz = os.path.getsize(p)
                        fp = file_fingerprint(p, sz)
                        with open(p, "rb", buffering=1 << 20) as src:
                            ok = core.send_file_resumable(target, f["name"], sz, fp, src, progress)
                    except Exception as e:  # any failure must end this file, never kill the sender thread
                        events.put(("status", f"Could not send {f['name']}: {e}"))
                    if state["cancel"] or idx in state["skip"] or f.get("abort"):
                        ok = False
                    if ok:
                        with cnt_lock:
                            sent[0] += 1
                    events.put(("send_end", idx, ok, gen, target if ok else ""))
                finally:
                    with cond:
                        if is_small:
                            active_small[0] -= 1
                        else:
                            active_large[0] = False
                        cond.notify_all()

            while True:
                pending_q = []
                f_next = None
                is_small_next = True
                with cond:
                    if state["cancel"]:
                        send_state["alive"] = False
                        break
                    if not send_queue:
                        if active_small[0] == 0 and not active_large[0]:
                            send_state["alive"] = False
                            break
                        cond.wait(timeout=0.25)
                        continue
                    peek = send_queue[0]
                    is_small_cand = peek.get("size", 0) < SMALL_FILE_THRESHOLD
                    if is_small_cand and not active_large[0] and active_small[0] < MAX_PARALLEL_SMALL:
                        f_next = send_queue.pop(0)
                        is_small_next = True
                        active_small[0] += 1
                    elif not is_small_cand and active_small[0] == 0 and not active_large[0]:
                        f_next = send_queue.pop(0)
                        is_small_next = False
                        active_large[0] = True
                    else:
                        cond.wait(timeout=0.25)
                        continue
                    if f_next.pop("_need_announce", False):
                        pending_q.append((f_next["name"], f_next["size"]))
                if pending_q:
                    core.send_queue(target, pending_q)  # guaranteed BEFORE FILE header!
                t = threading.Thread(target=run_one, args=(f_next, is_small_next), daemon=True)
                workers.append(t)
                t.start()
            for t in workers:
                t.join(timeout=300)
            events.put(("sent", sent[0], attempted[0], state["cancel"], gen))
        threading.Thread(target=work, daemon=True).start()

    def enqueue_paths(entries):
        if not entries:
            return
        if xf["state"] == "active" and xf["mode"] == "recv":
            hint.set("Wait for receiving to finish before sending")
            return
        if xf["state"] in ("idle", "done", "cancelled"):
            xf.update(mode="send", state="ready", peer="", peer_ip="", speed=0.0, paths=[], files=[])
            state["skip"] = set()
            state["cancel"] = False
        existing_active = {f.get("path") for f in xf["files"] if f["state"] in ("queued", "active")}
        added = []
        for p, rel_name in entries:
            if p in existing_active:
                continue
            existing_active.add(p)
            try:
                size = os.path.getsize(p)
            except OSError:
                size = 0
            f = {"name": SyncCore.clean_rel_path(rel_name), "size": size, "done": 0, "state": "queued",
                 "idx": len(xf["files"]), "path": p, "abort": False}
            xf["paths"].append(p)
            xf["files"].append(f)
            added.append(f)
        if not added:
            hint.set("Selected file(s) are already in the queue")
            return
        if xf["state"] == "active" and xf["mode"] == "send":
            core = state["core"]
            target = pick_target(core) if core else None
            announce = [(f["name"], f["size"]) for f in added]
            state["cancel"] = False
            with send_lock:
                if send_state["alive"]:
                    for f in added:
                        f["_need_announce"] = True
                    send_queue.extend(added)
                    hint.set(f"Added {len(added)} file(s) to queue")
                    return
                send_queue.extend(added)
            if core and target:
                launch_sender(core, target, announce)
                hint.set(f"Added {len(added)} file(s) to queue")
            else:
                with send_lock:
                    for f in added:
                        if f in send_queue:
                            send_queue.remove(f)
                xf["state"] = "ready"
                hint.set(f"{len(xf['files'])} file(s) ready, press Send")
        else:
            xf["state"] = "ready"
            hint.set(f"{len(xf['files'])} file(s) ready, press Send")

    def choose_files():
        from tkinter import filedialog
        if xf["state"] == "active" and xf["mode"] == "recv":
            hint.set("Wait for receiving to finish before sending")
            return
        chosen = filedialog.askopenfilenames(title="Choose files to send")
        if not chosen:
            return
        enqueue_paths([(p, os.path.basename(p)) for p in chosen])

    def choose_folder_to_send():
        from tkinter import filedialog
        if xf["state"] == "active" and xf["mode"] == "recv":
            hint.set("Wait for receiving to finish before sending")
            return
        chosen = filedialog.askdirectory(title="Choose folder to send")
        if not chosen:
            return
        entries = collect_paths_for_send([chosen])
        if not entries:
            hint.set("No files found in selected folder")
            return
        enqueue_paths(entries)

    def send_files():
        core = state["core"]
        if xf["state"] == "active":
            hint.set("A transfer is already running")
            return
        queued = [f for f in xf["files"] if f["state"] == "queued" and f.get("path")]
        if not queued:
            hint.set("Choose files first")
            return
        if not core:
            hint.set("Sync is not running")
            return
        target = pick_target(core)
        if not target:
            hint.set("Pick the device to send to first")
            return
        state["skip"] = set()
        for f in queued:
            f["done"], f["abort"] = 0, False
        with send_lock:
            send_queue.clear()
            send_queue.extend(queued)
        announce = [(f["name"], f["size"]) for f in queued]
        hint.set(f"Sending {len(queued)} file(s)...")
        launch_sender(core, target, announce)

    def retry_one(f):
        if xf["mode"] == "recv" and xf["state"] == "active":
            hint.set("Wait for receiving to finish before retrying")
            return
        p = f.get("path", "")
        if not p or not os.path.exists(p):
            hint.set(f"File not found: {f['name']}")
            return
        core = state["core"]
        if not core:
            hint.set("Sync is not running")
            return
        target = pick_target(core)
        if not target:
            hint.set("Pick the device to send to first")
            return
        try:
            f["size"] = os.path.getsize(p)
        except OSError:
            hint.set(f"Could not read {f['name']}")
            return
        f["state"], f["done"], f["abort"] = "queued", 0, False
        state["skip"].discard(f["idx"])
        state["cancel"] = False
        announce = [(f["name"], f["size"])]
        with send_lock:
            if send_state["alive"]:
                f["_need_announce"] = True
                send_queue.append(f)
                hint.set(f"Retrying {f['name']}...")
                return
            send_queue.clear()
            send_queue.append(f)
        hint.set(f"Retrying {f['name']}...")
        launch_sender(core, target, announce)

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
        with send_lock:
            send_queue.clear()
        for f in xf["files"]:
            if f["state"] == "queued":
                f["state"] = "cancelled"
                if xf["mode"] == "recv":
                    refused.add(SyncCore.clean_rel_path(f["name"]))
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
        clean = SyncCore.clean_rel_path(f["name"])
        ip = current_peer_ip() if notify else None
        core = state["core"]
        if f["state"] == "queued":
            f["state"] = "cancelled"
            if xf["mode"] == "recv":
                refused.add(clean)      # refused when its header arrives
            else:
                state["skip"].add(f["idx"])
                with send_lock:
                    if f in send_queue:
                        send_queue.remove(f)
            if core and ip and xf["state"] == "active":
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
            was_cancelled = any(f["state"] == "cancelled" for f in xf["files"])
            xf["state"] = "cancelled" if was_cancelled else "done"
            xf["end"] = time.time()
            xf["speed"] = 0.0
            batch_approved_ip["ip"] = ""
            if was_cancelled and hint.get() == "Cancelling...":
                hint.set("Transfer cancelled")

    active_menu = {"win": None}

    def close_menu(_e=None):
        win = active_menu["win"]
        if win is not None:
            active_menu["win"] = None
            try:
                win.destroy()
            except Exception:
                pass

    def row_menu(event, f):
        close_menu()
        can_cancel = f["state"] in ("queued", "active")
        can_retry = f["state"] == "failed" and bool(f.get("path"))
        target_path = f.get("saved_path") or f.get("path") or ""
        can_open = f["state"] == "done" and bool(target_path) and os.path.exists(target_path)
        menu_items = []
        if can_open:
            menu_items.append(("open", "Open file", "file", FG, "#ffffff", "#27405f", True))
            menu_items.append(("reveal", "Show in folder", "folder", ACCENT, "#ffffff", "#27405f", True))
        elif can_retry:
            menu_items.append(("retry", "Retry", "refresh", ACCENT, "#ffffff", "#27405f", True))
        elif can_cancel:
            menu_items.append(("cancel", "Cancel", "cancel", "#ff7582", "#ffb0b8", "#3d1a2c", True))
        else:
            menu_items.append((None, ("Cancelled" if f["state"] == "cancelled" else "Cancel"), "cancel",
                               "#5c7094", "#5c7094", "#131e2f", False))
        win = tk.Toplevel(root)
        active_menu["win"] = win
        win.overrideredirect(True)
        win.attributes("-topmost", True)
        win.configure(bg="#6a90bf")
        body = tk.Frame(win, bg="#131e2f", padx=S(4), pady=S(3))
        body.pack(fill="both", expand=True, padx=1, pady=1)
        item_w, item_h = S(142 if can_open else 112), S(32)
        for index, (action, label, icon_name, fg_norm, fg_hov, bg_hov, enabled) in enumerate(menu_items):
            if index:
                tk.Frame(body, height=1, bg="#2b3f5e").pack(fill="x", padx=S(8))
            item = tk.Canvas(body, width=item_w, height=item_h, bg="#131e2f",
                             highlightthickness=0, bd=0, cursor="hand2" if enabled else "arrow")
            item.pack(fill="x")
            item._icon = W.make_icon(icon_name, 15, fg_norm, bg=None)
            item._hover = False

            def draw_item(cv=item, lb=label, fn=fg_norm, fh=fg_hov, bh=bg_hov, en=enabled):
                cv.delete("all")
                if en and cv._hover:
                    cv.create_rectangle(0, 0, item_w, item_h, fill=bh, outline="")
                    fg = fh
                else:
                    fg = fn
                cv.create_image(S(16), item_h // 2, image=cv._icon)
                cv.create_text(S(32), item_h // 2, text=lb, fill=fg, font=font(9, True if en else False), anchor="w")

            def on_click(_e, act=action, en=enabled):
                if not en:
                    return
                close_menu()
                if act == "retry":
                    retry_one(f)
                elif act == "open":
                    _open_file_path(target_path)
                elif act == "reveal":
                    _reveal_in_folder(target_path)
                else:
                    cancel_one(f)

            if enabled:
                item.bind("<Enter>", lambda e, cv=item, dr=draw_item: (setattr(cv, "_hover", True), dr()))
                item.bind("<Leave>", lambda e, cv=item, dr=draw_item: (setattr(cv, "_hover", False), dr()))
                item.bind("<ButtonRelease-1>", on_click)
            draw_item()
        win.update_idletasks()
        sw, sh = root.winfo_screenwidth(), root.winfo_screenheight()
        mw, mh = win.winfo_reqwidth(), win.winfo_reqheight()
        # Sit cleanly to the left of the 3-dot icon, vertically centered on that row
        x = min(event.x_root - mw - S(6), sw - mw - S(8))
        y = min(event.y_root - mh // 2, sh - mh - S(8))
        win.geometry(f"+{max(S(8), x)}+{max(S(8), y)}")
        win.after(10, lambda: _round_window(win))
        win.bind("<FocusOut>", close_menu)
        win.bind("<Escape>", close_menu)
        win.focus_force()

    def open_received():
        target = save_folder()
        try:
            os.makedirs(target, exist_ok=True)
            os.startfile(target)
        except OSError as e:
            hint.set(f"Could not open folder: {e}")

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
        pct = (got * 100 / total) if total else (100 if (counted and all(f["state"] == "done" for f in counted)) else 0)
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
        if layout["wave"] and state["visible"] and state["page"] == "files":
            if not active and (not wave.last or wave.last[1:] != (xf["mode"] != "recv", False)):
                wave.draw(xf["phase"], xf["mode"] != "recv", False)
            elif active and wave.last and wave.last[1:] != (xf["mode"] != "recv", True):
                wave.draw(xf["phase"], xf["mode"] != "recv", True)
        name = connected_name()
        set_chip(files_chip, f"Connected to {name}" if name else "No device connected", "ok" if name else "off")
        folder_var.set(save_folder())
        send_btn.set_enabled(st == "ready")
        if files and not active:
            remove_all_btn.pack(side="right")
        else:
            remove_all_btn.pack_forget()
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
        active_or_queued = [f for f in xf["files"] if f["state"] in ("active", "queued")]
        if len(xf["files"]) <= 60:
            files = xf["files"]
        elif active_or_queued:
            files = (active_or_queued + [f for f in reversed(xf["files"]) if f["state"] not in ("active", "queued")])[:60]
        else:
            files = xf["files"][-60:]
        sig = tuple((f["name"], f["state"]) for f in files)
        if sig != row_sig["v"]:
            close_menu()
            row_sig["v"] = sig
            for child in rows_frame.winfo_children():
                child.destroy()
            del rows[:]
            total_count = len(xf["files"])
            count_chip.set(f"{total_count} file{'s' if total_count != 1 else ''}", "badge")
            count_chip.fit_width()
            if not files:
                lab(rows_frame, "Nothing here yet. Tap Choose Files.", 10, DIM, bg=CARD).pack(fill="x", pady=S(8))
            for f in files:
                line = tk.Frame(rows_frame, bg=CARD)
                line.pack(fill="x", pady=S(5))
                W.icon_widget(line, file_icon(f["name"]), size=38, color="#6cb8ff",
                              tile_bg="#1d2e47", tile_border="#45688e", round_tile=False, bg=CARD).pack(side="left", padx=(0, S(10)))
                menu_button = W.icon_widget(line, "dots", size=22, color=DIM, bg=CARD)
                menu_button.configure(cursor="hand2")
                menu_button.pack(side="right", padx=(S(4), 0))
                menu_button.bind("<Button-1>", lambda e, f=f: row_menu(e, f))
                if f["state"] == "failed" and f.get("path"):
                    W.Btn(line, "Retry", lambda f=f: retry_one(f), kind="pill_on",
                          height=26, width=68, size=8, radius=13, icon="refresh").pack(side="right", padx=(S(6), 0))
                elif f["state"] == "done" and (f.get("saved_path") or f.get("path")):
                    tp = f.get("saved_path") or f.get("path")
                    W.Btn(line, "Open", lambda p=tp: _open_file_path(p), kind="pill",
                          height=26, width=62, size=8, radius=13).pack(side="right", padx=(S(6), 0))
                mid = tk.Frame(line, bg=CARD)
                mid.pack(side="left", fill="x", expand=True)
                top = tk.Frame(mid, bg=CARD)
                top.pack(fill="x")
                lab(top, shorten(f["name"], 32), 10, FG, True, bg=CARD).pack(side="left")
                pct_box = tk.Frame(top, bg=CARD)
                pct_box.pack(side="right")
                check_lbl = W.icon_widget(pct_box, "check", size=14, color=GREEN, bg=CARD)
                pct_label = lab(pct_box, "", 9, ACCENT, True, bg=CARD, anchor="e")
                pct_label.pack(side="right")
                bottom = tk.Frame(mid, bg=CARD)
                bottom.pack(fill="x", pady=(S(3), 0))
                sub = lab(bottom, "", 8, DIM, bg=CARD)
                sub.pack(side="left")
                bar = W.Bar(bottom, height=6)
                bar.pack(side="left", fill="x", expand=True, padx=(S(10), 0))
                rows.append({"file": f, "pct": pct_label, "check": check_lbl, "sub": sub, "bar": bar})
        for r in rows:
            f = r["file"]
            frac = 1.0 if f["state"] == "done" else (f["done"] / f["size"] if f["size"] else 0)
            word = {"queued": "Queued", "active": "In progress", "done": "Completed", "failed": "Failed", "cancelled": "Cancelled"}[f["state"]]
            r["sub"].configure(text=f"{format_size(f['size'])}  ·  {word}",
                               fg=RED if f["state"] == "failed" else DIM)
            r["bar"].set(frac, RED if f["state"] in ("failed", "cancelled") else None)
            if f["state"] == "done":
                r["check"].pack(side="left", padx=(0, S(3)))
                r["pct"].configure(text="100%", fg=GREEN)
            elif f["state"] == "active":
                r["check"].pack_forget()
                r["pct"].configure(text=f"{int(frac * 100)}%", fg=ACCENT)
            else:
                r["check"].pack_forget()
                r["pct"].configure(text="")

    def _set_default_device(device):
        dev_id = device.get("id", "")
        cur = config.get("default_device", "")
        next_id = "" if (cur and cur == dev_id) else dev_id
        config["default_device"] = next_id
        save()
        if state["core"]:
            state["core"].set_default_peer_id(next_id)
        if next_id:
            state["target"] = device.get("ip")
        saved_sig["v"] = target_sig["v"] = None
        toast(f"{device['name']} set as default" if next_id else "Default device cleared (syncs to all)")

    def render_targets():
        core = state["core"]
        online = {ip for _, _, ip in core.online()} if core else set()
        devs = sorted(config["devices"], key=lambda d: d["name"].lower())
        def_id = config.get("default_device", "")
        if state["target"] not in [d["ip"] for d in devs]:
            state["target"] = None
        if state["target"] is None and def_id:
            def_dev = next((d for d in devs if d.get("id") == def_id), None)
            if def_dev:
                state["target"] = def_dev["ip"]
        if state["target"] is None and len(online) == 1:
            state["target"] = next(iter(online))
        sig = (tuple((d["ip"], d["name"], d["ip"] in online, d.get("id") == def_id) for d in devs), state["target"])
        if sig == target_sig["v"]:
            return
        target_sig["v"] = sig
        for child in targets_frame.winfo_children():
            child.destroy()
        if not devs:
            lab(targets_frame, "No saved devices yet. Pair one on the Clipboard sync page.", 9, DIM, bg=CARD).pack(fill="x")
            return
        cur = next((d for d in devs if d["ip"] == state["target"]), devs[0])
        is_on = cur["ip"] in online
        is_def = bool(def_id and cur.get("id") == def_id)
        cur_label = f"{'●' if is_on else '○'}  {cur['name']}{'  ★' if is_def else ''}   ▾"

        def open_target_dropdown():
            close_menu()
            win = tk.Toplevel(root)
            active_menu["win"] = win
            win.overrideredirect(True)
            win.attributes("-topmost", True)
            win.configure(bg="#6a90bf")
            body = tk.Frame(win, bg="#131e2f", padx=S(3), pady=S(3))
            body.pack(fill="both", expand=True, padx=1, pady=1)
            for index, d in enumerate(devs):
                if index:
                    tk.Frame(body, height=1, bg="#2b3f5e").pack(fill="x", padx=S(8))
                d_on = d["ip"] in online
                d_def = bool(def_id and d.get("id") == def_id)
                d_txt = f"{'●' if d_on else '○'}  {d['name']}{'  (Default)' if d_def else ''}"
                iw, ih = S(230), S(30)
                cv = tk.Canvas(body, width=iw, height=ih, bg="#131e2f", highlightthickness=0, bd=0, cursor="hand2")
                cv.pack(fill="x")
                cv._hover = False

                def draw(cv=cv, t=d_txt, sel=(d["ip"] == state["target"])):
                    cv.delete("all")
                    if cv._hover or sel:
                        cv.create_rectangle(0, 0, iw, ih, fill="#27405f" if cv._hover else "#22344e", outline="")
                    cv.create_text(S(12), ih // 2, text=t, fill=FG, font=font(9, sel), anchor="w")

                cv.bind("<Enter>", lambda e, cv=cv, dr=draw: (setattr(cv, "_hover", True), dr()))
                cv.bind("<Leave>", lambda e, cv=cv, dr=draw: (setattr(cv, "_hover", False), dr()))
                cv.bind("<ButtonRelease-1>", lambda e, ip=d["ip"]: (close_menu(), state.__setitem__("target", ip), target_sig.__setitem__("v", None), render_targets()))
                draw()
            win.update_idletasks()
            sw, sh = root.winfo_screenwidth(), root.winfo_screenheight()
            mw, mh = win.winfo_reqwidth(), win.winfo_reqheight()
            ax = min(dd_btn.winfo_rootx(), sw - mw - S(8))
            ay = min(dd_btn.winfo_rooty() + dd_btn.winfo_height() + S(4), sh - mh - S(8))
            win.geometry(f"+{max(S(8), ax)}+{max(S(8), ay)}")
            win.after(10, lambda: _round_window(win))
            win.bind("<FocusOut>", close_menu)
            win.bind("<Escape>", close_menu)
            win.focus_force()

        dd_btn = W.Btn(targets_frame, cur_label, open_target_dropdown, kind="pill_on" if is_def else "pill",
                       height=30, width=max(len(cur_label) * 8 + 30, 148), size=9, radius=15)
        dd_btn.pack(side="left")

    # ------------------------------------------------------------------ screenshots from Pictures\Screenshots
    raw_shot_dirs = [os.path.join(os.path.expanduser("~"), "Pictures", "Screenshots")]
    _onedrive = os.environ.get("OneDrive", "").strip()
    if _onedrive:
        raw_shot_dirs.append(os.path.join(_onedrive, "Pictures", "Screenshots"))
    shot_dirs = []
    _seen_dirs = set()
    for _sd in raw_shot_dirs:
        _norm = os.path.normcase(os.path.realpath(_sd))
        if _norm not in _seen_dirs:
            _seen_dirs.add(_norm)
            shot_dirs.append(_sd)
    shots = {"mark": time.time(), "tick": 0, "was_on": bool(config["watch_shots"] and config["sync_images"]), "seen": {}}

    def look_for_screenshots(core):
        shots["tick"] += 1
        enabled = bool(core and config["watch_shots"] and config["sync_images"])
        if enabled and not shots["was_on"]:
            shots["mark"] = time.time()  # skip screenshots taken while disabled
            shots["seen"].clear()
        shots["was_on"] = enabled
        if shots["tick"] % 4 or not enabled:
            return
        prev_mark = shots["mark"]
        new_mark = prev_mark
        failed_mark = None
        seen_map = shots["seen"]
        for shot_dir in shot_dirs:
            try:
                names = [n for n in os.listdir(shot_dir) if n.lower().endswith((".png", ".jpg", ".jpeg"))]
            except OSError:
                continue
            for n in names:
                full = os.path.join(shot_dir, n)
                try:
                    modified = os.path.getmtime(full)
                except OSError:
                    continue
                if modified <= prev_mark or time.time() - modified < 0.8:
                    continue
                if seen_map.get(full) == modified:
                    continue
                try:
                    with open(full, "rb") as f:
                        data = f.read(MAX_IMAGE_BYTES + 1)
                except OSError:
                    failed_mark = modified if failed_mark is None else min(failed_mark, modified)
                    continue
                seen_map[full] = modified
                new_mark = max(new_mark, modified)
                if 0 < len(data) <= MAX_IMAGE_BYTES:
                    digest = hashlib.sha256(data).hexdigest()
                    if digest == state["last_img_hash"]:
                        continue
                    state["last_img_hash"] = digest
                    core.send_image("image/jpeg" if n.lower().endswith((".jpg", ".jpeg")) else "image/png", data)
                    status.set(f"Screenshot sent ({format_size(len(data))})")
        if failed_mark is not None:
            # Never rewind shots["mark"] behind prev_mark; seen_map prevents re-sending newer files
            shots["mark"] = max(prev_mark, min(new_mark, failed_mark - 0.001))
        else:
            shots["mark"] = new_mark
        if len(seen_map) > 200:
            # Keep the 150 most recent entries even if failed_mark pins shots["mark"]
            keep = sorted(seen_map.items(), key=lambda kv: kv[1], reverse=True)[:150]
            shots["seen"] = dict(keep)

    # ------------------------------------------------------------------ window: pages and the pill navigation
    root.rowconfigure(0, weight=1)
    root.columnconfigure(0, weight=1)
    holder = tk.Frame(root, bg=BG1)
    holder.grid(row=0, column=0, sticky="nsew")
    holder.rowconfigure(0, weight=1)
    holder.columnconfigure(0, weight=1)
    pages = {
        "files": W.Page(holder, maxw=9999),
        "devices": W.Page(holder, maxw=9999),
        "settings": W.Page(holder, maxw=9999, solid_bg="#02050c"),
    }
    for page in pages.values():
        page.grid(row=0, column=0, sticky="nsew")
    nav = W.NavBar(root, [("files", "swap", "File transfer"), ("devices", "phone", "Devices"),
                          ("settings", "settings", "Settings")],
                   lambda key: go(key))
    nav.grid(row=1, column=0, sticky="ew")

    def go(page_name):
        close_menu()
        state["page"] = page_name
        # Page subclasses tk.Canvas, where .tkraise() is aliased to tag_raise()
        tk.Misc.tkraise(pages[page_name])
        nav.set_active(page_name)
        if page_name == "settings":
            try:
                diag_var.set(build_diagnostics_text())
            except Exception:
                pass
        if page_name == "devices":
            ts_ip_label.configure(text=f"This PC's IP: {my_ip()}")
        # Pairing mode is active ONLY while the Devices screen is open & visible
        if page_name == "devices" and state["visible"]:
            new_pairing()
        else:
            stop_pairing()

    scrollers = []

    def _on_global_wheel(e):
        if modal_scrollers:
            for s in list(modal_scrollers):
                try:
                    if s.winfo_exists():
                        s.wheel(e.delta)
                except Exception:
                    pass
            return "break"
        shown = [s for s in scrollers if s.winfo_ismapped() and state["page"] in s.pages]
        if len(shown) > 1:
            under = str(root.winfo_containing(e.x_root, e.y_root) or "")
            shown = [s for s in shown if under == str(s) or under.startswith(str(s) + ".")]
        for s in shown:
            try:
                s.wheel(e.delta)
            except Exception:
                pass

    root.bind_all("<MouseWheel>", _on_global_wheel)

    # ---------------------------------------------------------- page 1: File transfer (two columns when wide)
    b = pages["files"].body
    b.columnconfigure(0, weight=0, minsize=S(420))
    b.columnconfigure(1, weight=1)
    b.rowconfigure(0, weight=0)
    b.rowconfigure(1, weight=1)
    # Compact top bar with fixed "Save location" pill on the upper-right corner (matching Android)
    files_top = tk.Frame(b, bg=BG)
    files_top.grid(row=0, column=0, columnspan=2, sticky="ew", pady=(0, S(4)))
    W.Btn(files_top, "Save location", choose_folder, kind="ghost", height=30, width=132, size=9, radius=15, icon="folder").pack(side="right")

    left = tk.Frame(b, bg=BG)
    right = tk.Frame(b, bg=BG)
    left.rowconfigure(0, weight=1)
    left.columnconfigure(0, weight=1)
    left_in = tk.Frame(left, bg=BG)
    left_in.grid(row=0, column=0, sticky="ew", padx=S(4))
    title_label = lab(left_in, size=25, bold=True, var=title_var, anchor="center", justify="center")
    title_label.pack(fill="x")
    files_chip = chip(left_in, pad_x=14, height=26, size=9, anchor="center")
    files_chip.pack(pady=(S(6), 0))
    set_chip(files_chip, "No device connected", "off")
    ring = W.Ring(left_in, 185)
    ring.pack(pady=(S(10), S(4)))
    lab(left_in, size=12, bold=True, var=stat_var, anchor="center", justify="center").pack(fill="x")
    lab(left_in, size=9, color=DIM, var=eta_var, anchor="center", justify="center").pack(fill="x", pady=(S(2), 0))
    wave = W.Wave(left_in)
    wave.pack(fill="x", pady=(S(8), S(8)))

    # Files + Folder + Send + Cancel all directly beneath the progress ring/wave
    buttons = tk.Frame(left_in, bg=BG)
    buttons.pack(fill="x", pady=(S(6), S(6)))
    buttons.columnconfigure(0, weight=1, uniform="b")
    buttons.columnconfigure(1, weight=1, uniform="b")
    buttons.columnconfigure(2, weight=1, uniform="b")
    W.Btn(buttons, "Files", choose_files, kind="grad", height=38, size=10, radius=19, icon="plus").grid(row=0, column=0, sticky="ew", padx=(0, S(4)))
    W.Btn(buttons, "Folder", choose_folder_to_send, kind="ghost", height=38, size=10, radius=19, icon="folder").grid(row=0, column=1, sticky="ew", padx=S(4))
    send_btn = W.Btn(buttons, "Send", send_files, kind="grad", height=38, size=10, radius=19, icon="send")
    send_btn.grid(row=0, column=2, sticky="ew", padx=(S(4), 0))
    send_btn.set_enabled(False)
    cancel_wrap = tk.Frame(left_in, bg=BG)
    cancel_wrap.pack(fill="x")
    cancel_wrap.columnconfigure(0, weight=1)
    cancel_btn = W.Btn(cancel_wrap, "Cancel all", cancel_all, kind="danger", height=36, size=10, radius=18, icon="cancel")
    cancel_btn.grid(row=0, column=0, sticky="ew", pady=(0, S(4)))
    cancel_btn.grid_remove()
    layout["cancel_shown"] = False
    lab(left_in, size=9, color=DIM, var=hint, anchor="center", justify="center", wraplength=S(360)).pack(fill="x", pady=(S(2), 0))

    right.columnconfigure(0, weight=1)
    right.rowconfigure(1, weight=1)
    send_card = W.Card(right, pad=10)
    send_card.grid(row=0, column=0, sticky="ew", pady=(0, S(6)))
    send_row = tk.Frame(send_card.body, bg=CARD)
    send_row.pack(fill="x")
    lab(send_row, "Send to", 10, ACCENT, True, bg=CARD).pack(side="left", padx=(0, S(10)))
    targets_frame = tk.Frame(send_row, bg=CARD)
    targets_frame.pack(side="left", fill="x", expand=True)

    list_card = W.Card(right, pad=12, fill_height=True)
    list_card.grid(row=1, column=0, sticky="nsew", pady=(S(6), 0))
    list_head = tk.Frame(list_card.body, bg=CARD)
    list_head.pack(fill="x")
    lab(list_head, "Transferring", 13, FG, True, bg=CARD).pack(side="left")
    count_chip = chip(list_head, pad_x=10, height=24, size=8, anchor="center")
    count_chip.set("0 files", "badge")
    count_chip.fit_width()
    count_chip.pack(side="left", padx=S(10))

    def remove_all():
        """Empties the list in one click (the files themselves stay). A running transfer is stopped with Cancel all first."""
        if xf["state"] == "active":
            return
        close_menu()
        send_queue.clear()
        state["skip"] = set()
        xf.update(mode=None, peer="", peer_ip="", files=[], state="idle", speed=0.0, paths=[])
        hint.set("")
        render_transfer()

    remove_all_btn = W.Btn(list_head, "Remove all", remove_all, kind="danger", height=28, width=104, size=8, radius=14)
    list_scroller = W.Scroller(list_card.body)
    list_scroller.pages = ("files",)
    scrollers.append(list_scroller)
    list_scroller.pack(fill="both", expand=True, pady=(S(6), 0))
    rows_frame = list_scroller.inner

    def layout_files(w, h):
        wide = w >= S(780)
        if layout["wide"] != wide:
            layout["wide"] = wide
            if wide:
                b.rowconfigure(1, weight=1)
                b.rowconfigure(2, weight=0)
                left.grid(row=1, column=0, columnspan=1, sticky="nsew", padx=(0, S(12)))
                right.grid(row=1, column=1, columnspan=1, sticky="nsew", padx=(S(12), 0))
            else:
                b.rowconfigure(1, weight=0)
                b.rowconfigure(2, weight=1)
                left.grid(row=1, column=0, columnspan=2, sticky="ew", padx=0)
                right.grid(row=2, column=0, columnspan=2, sticky="nsew", padx=0)
        if wide:
            size = max(S(115), min(h - S(300), S(205), w // 2 - S(70)))
            title_label.configure(font=font(25, True))
            want_wave = h >= S(460)
        else:
            size = max(S(88), min(h - S(520), S(150)))
            title_label.configure(font=font(21, True))
            want_wave = h >= S(700)
        ring.resize(size)
        if want_wave != layout["wave"]:
            layout["wave"] = want_wave
            if want_wave:
                wave.pack(before=buttons, fill="x", pady=(S(8), S(8)))
            else:
                wave.pack_forget()
    pages["files"].resized = layout_files

    # ---------------------------------------------------------- dialog helpers (used by Devices & Settings)
    def show_history_dialog():
        hist = [h for h in config.get("clip_history", []) if isinstance(h, dict) and h.get("t")]
        dlg = make_modal(root)
        body = tk.Frame(dlg, bg=CARD, padx=S(16), pady=S(14))
        body.pack(fill="both", expand=True, padx=1, pady=1)
        hdr = tk.Frame(body, bg=CARD)
        hdr.pack(fill="x", pady=(0, S(10)))
        lab(hdr, f"Clipboard History ({len(hist)})", 13, FG, True, bg=CARD).pack(side="left")

        def clear_hist():
            config["clip_history"] = []
            save()
            dlg.destroy()
            toast("Clipboard history cleared")

        W.Btn(hdr, "Clear all", clear_hist, kind="danger", height=26, width=76, size=8, radius=13).pack(side="right")

        def send_item(txt):
            state["last"] = txt
            root.clipboard_clear()
            root.clipboard_append(txt)
            root.update_idletasks()
            state["sequence"] = clipboard.sequence()
            if state["core"] and config.get("sync_on", False):
                state["core"].send(txt)
                toast("Copied & sent")
            else:
                toast("Clipboard sync is off — copied locally only")
            dlg.destroy()

        if not hist:
            lab(body, "No synced clipboard items yet.", 9, DIM, bg=CARD).pack(pady=S(20))
        else:
            sc = W.Scroller(body)
            sc.canvas.configure(bg=CARD, height=min(S(380), max(S(160), len(hist) * S(68))), width=S(480))
            sc.inner.configure(bg=CARD)
            sc.configure(bg=CARD)
            sc.pack(fill="both", expand=True)
            modal_scrollers.append(sc)
            for h in hist:
                txt = str(h["t"])
                src = str(h.get("f", "Device"))
                prev = txt.replace("\r\n", " ").replace("\n", " ").strip()
                if len(prev) > 120:
                    prev = prev[:117] + "..."
                row = tk.Frame(sc.inner, bg="#18253a", padx=S(12), pady=S(9),
                               highlightthickness=1, highlightbackground="#33496b")
                row.pack(fill="x", pady=(0, S(8)), padx=(0, S(4)))
                left = tk.Frame(row, bg="#18253a")
                left.pack(side="left", fill="x", expand=True, padx=(0, S(10)))
                lbl_txt = tk.Label(left, text=prev, bg="#18253a", fg=FG, font=font(9),
                                   anchor="w", justify="left", wraplength=S(330))
                lbl_txt.pack(fill="x", anchor="w")
                badge_row = tk.Frame(left, bg="#18253a")
                badge_row.pack(fill="x", pady=(S(4), 0))
                is_pc = src == "This PC"
                tk.Label(badge_row, text=src, bg="#1d2e47" if not is_pc else "#1a273d",
                         fg="#7cc4ff" if not is_pc else DIM, font=font(7, True),
                         padx=S(7), pady=S(1)).pack(side="left")
                W.Btn(row, "Copy", lambda t=txt: send_item(t),
                      kind="grad", height=28, width=68, size=8, radius=14).pack(side="right", anchor="center")
        W.Btn(body, "Close", dlg.destroy, kind="ghost", height=30, width=80, size=9, radius=15).pack(anchor="w", pady=(S(10), 0))
        dlg.update_idletasks()
        dw = max(S(500), dlg.winfo_reqwidth())
        dh = min(S(540), max(S(240), dlg.winfo_reqheight()))
        dlg.geometry(f"{dw}x{dh}+{max(0, root.winfo_x() + (root.winfo_width() - dw) // 2)}+{max(0, root.winfo_y() + (root.winfo_height() - dh) // 2)}")

    def show_restore_snippets_dialog(parent_dlg, hidden_list):
        rdlg = make_modal(parent_dlg)
        rbody = tk.Frame(rdlg, bg=CARD, padx=S(16), pady=S(14))
        rbody.pack(fill="both", expand=True, padx=1, pady=1)
        lab(rbody, "Select one snippet to restore", 12, FG, True, bg=CARD).pack(anchor="w", pady=(0, S(8)))
        rlb = tk.Listbox(rbody, bg="#0d1522", fg=FG, selectbackground="#2453a6", selectforeground="#ffffff",
                         relief="flat", bd=0, highlightthickness=1, highlightbackground=BORDER,
                         font=(EMOJI, 10), height=min(10, max(4, len(hidden_list))), width=38)
        rlb.pack(fill="both", expand=True)
        for item in hidden_list:
            rlb.insert("end", item)
        if hidden_list:
            rlb.selection_set(0)

        def do_restore_one():
            sel = rlb.curselection()
            if not sel:
                return
            item = hidden_list[sel[0]]
            cur_hidden = [x for x in config.get("hidden_snippets", []) if x != item]
            config["hidden_snippets"] = sorted(cur_hidden)
            save()
            rdlg.destroy()
            parent_dlg.destroy()
            toast(f"Restored: {item}")
            show_snippets_dialog()

        rbrow = tk.Frame(rbody, bg=CARD)
        rbrow.pack(fill="x", pady=(S(12), 0))
        W.Btn(rbrow, "Cancel", rdlg.destroy, kind="ghost", height=30, width=78, size=9, radius=15).pack(side="left")
        W.Btn(rbrow, "Restore", do_restore_one, kind="grad", height=32, width=96, size=9, radius=16).pack(side="right")
        rdlg.update_idletasks()
        dw, dh = max(S(360), rdlg.winfo_reqwidth()), rdlg.winfo_reqheight()
        rdlg.geometry(f"{dw}x{dh}+{max(0, parent_dlg.winfo_x() + (parent_dlg.winfo_width() - dw) // 2)}+{max(0, parent_dlg.winfo_y() + (parent_dlg.winfo_height() - dh) // 2)}")

    def show_snippets_dialog():
        custom = [s for s in config.get("snippets", []) if isinstance(s, str) and s.strip()]
        hidden = set(config.get("hidden_snippets", []))
        builtins = [s for s in (DEFAULT_KAOMOJI + DEFAULT_EMOJIS) if s not in hidden]
        combined = [(s, True) for s in custom] + [(s, False) for s in builtins]
        selected_idx = {"i": 0 if combined else -1}
        dlg = make_modal(root)
        body = tk.Frame(dlg, bg=CARD, padx=S(16), pady=S(14))
        body.pack(fill="both", expand=True, padx=1, pady=1)
        lab(body, "Emoji, Kaomoji & Snippets", 13, FG, True, bg=CARD).pack(anchor="w", pady=(0, S(8)))
        sc = W.Scroller(body)
        sc.canvas.configure(bg=CARD, height=S(290), width=S(450))
        sc.inner.configure(bg=CARD)
        sc.configure(bg=CARD)
        sc.pack(fill="both", expand=True)
        modal_scrollers.append(sc)
        row_widgets = []

        def refresh_list():
            for w in sc.inner.winfo_children():
                w.destroy()
            row_widgets.clear()
            for idx, (item, is_custom) in enumerate(combined):
                sel = idx == selected_idx["i"]
                rbg = "#204485" if sel else "#18253a"
                rbor = "#4aa8ff" if sel else "#213c6e"
                rf = tk.Frame(sc.inner, bg=rbg, padx=S(10), pady=S(6),
                              highlightthickness=1, highlightbackground=rbor, cursor="hand2")
                rf.pack(fill="x", pady=(0, S(4)), padx=(0, S(4)))
                lbl = tk.Label(rf, text=item, bg=rbg, fg=FG, font=(EMOJI, 10), anchor="w", justify="left")
                lbl.pack(side="left", fill="x", expand=True)
                if is_custom:
                    tk.Label(rf, text="Custom", bg="#1b3a70", fg="#7cc4ff", font=font(7, True), padx=S(5), pady=S(1)).pack(side="right")

                def pick(_e=None, i=idx):
                    selected_idx["i"] = i
                    refresh_list()

                for w in (rf, lbl):
                    w.bind("<Button-1>", pick)
                row_widgets.append(rf)

        refresh_list()
        add_var = tk.StringVar()
        arow = tk.Frame(body, bg=CARD)
        arow.pack(fill="x", pady=(S(10), 0))
        entry_box(arow, add_var).pack(side="left", fill="x", expand=True, ipady=S(4), padx=(0, S(8)))

        def add_snip():
            txt = add_var.get().strip()
            if not txt:
                return
            custom.insert(0, txt[:500])
            config["snippets"] = custom[:50]
            save()
            combined.insert(0, (txt[:500], True))
            selected_idx["i"] = 0
            add_var.set("")
            refresh_list()

        def delete_snip(_e=None):
            idx = selected_idx["i"]
            if idx < 0 or idx >= len(combined):
                return
            txt, is_custom = combined[idx]
            if is_custom:
                if txt in custom:
                    custom.remove(txt)
                config["snippets"] = custom[:50]
            else:
                hidden.add(txt)
                config["hidden_snippets"] = sorted(hidden)
            save()
            combined.pop(idx)
            selected_idx["i"] = min(idx, len(combined) - 1)
            refresh_list()
            toast("Snippet deleted")

        def restore_one():
            hidden_list = sorted(hidden)
            if not hidden_list:
                toast("No deleted snippets to restore")
                return
            show_restore_snippets_dialog(dlg, hidden_list)

        def use_snip():
            idx = selected_idx["i"]
            if idx < 0 or idx >= len(combined):
                return
            txt = combined[idx][0]
            state["last"] = txt
            root.clipboard_clear()
            root.clipboard_append(txt)
            root.update_idletasks()
            state["sequence"] = clipboard.sequence()
            if state["core"] and config.get("sync_on", False):
                state["core"].send(txt)
                toast(f"Copied & sent: {txt[:24]}")
            else:
                toast("Clipboard sync is off — copied locally only")
            dlg.destroy()

        W.Btn(arow, "Add", add_snip, kind="ghost", height=30, width=68, size=9, radius=15).pack(side="right")
        brow = tk.Frame(body, bg=CARD)
        brow.pack(fill="x", pady=(S(12), 0))
        W.Btn(brow, "Close", dlg.destroy, kind="ghost", height=30, width=72, size=9, radius=15).pack(side="left")
        W.Btn(brow, "Delete", delete_snip, kind="danger", height=30, width=76, size=9, radius=15).pack(side="left", padx=(S(10), 0))
        if hidden:
            W.Btn(brow, "Restore", restore_one, kind="ghost", height=30, width=78, size=9, radius=15).pack(side="left", padx=(S(10), 0))
        W.Btn(brow, "Copy & Send", use_snip, kind="grad", height=32, width=118, size=9, radius=16).pack(side="right", padx=(S(12), 0))

    # ---------------------------------------------------------- page 2: Devices (pairing + saved devices)
    bd = pages["devices"].body
    bd.columnconfigure(0, weight=0, minsize=S(420))
    bd.columnconfigure(1, weight=1)
    bd.rowconfigure(1, weight=1)

    def popup(title, text, ok="OK", on_ok=None):
        """A message or question in the glass card. With [on_ok] there is also a Back button."""
        handle = make_modal()
        tk.Label(handle, text=title, bg=CARD, fg="#5eb8ff", font=font(13, True)).pack(padx=S(28), pady=(S(14), S(8)))
        tk.Frame(handle, height=1, bg="#2b3f5e").pack(fill="x", padx=S(12))
        tk.Label(handle, text=text, bg=CARD, fg=FG, font=font(10), justify="center",
                 wraplength=S(360)).pack(padx=S(20), pady=S(14))
        buttons = tk.Frame(handle, bg=CARD)
        buttons.pack(pady=(0, S(12)))

        def done():
            handle.destroy()
            if on_ok:
                on_ok()

        if on_ok:
            W.Btn(buttons, "Back", handle.destroy, kind="pill", height=32, width=96).pack(side="left", padx=S(6))
        W.Btn(buttons, ok, done, kind="grad", height=32, width=96).pack(side="left", padx=S(6))

    def show_devices_help():
        popup(
            "How to pair",
            "1. Put both devices on the same WiFi or hotspot.\n"
            "2. Keep this Devices screen open on one device to show its 6-digit code or QR.\n"
            "3. Enter the code under \"Join Another Device\" or scan the QR code on the other device.\n\n"
            "Pairing works only while this screen is open. Paired devices reconnect automatically in the background."
        )

    def forget_all_devices():
        if not config.get("devices"):
            toast("No saved devices to forget")
            return
        def forget():
            for d in list(config.get("devices", [])):
                forget_device(d)

        popup("Forget all devices?", "Disconnect and forget every saved device on both sides?", "Forget", forget)

    def devices_menu(anchor):
        close_menu()
        win = tk.Toplevel(root)
        active_menu["win"] = win
        win.overrideredirect(True)
        win.attributes("-topmost", True)
        win.configure(bg="#6a90bf")
        body = tk.Frame(win, bg="#131e2f", padx=S(3), pady=S(3))
        body.pack(fill="both", expand=True, padx=1, pady=1)

        def add_item(label_text, icon_name, action):
            iw, ih = S(218), S(30)
            cv = tk.Canvas(body, width=iw, height=ih, bg="#131e2f", highlightthickness=0, bd=0, cursor="hand2")
            cv.pack(fill="x")
            cv._icon = W.make_icon(icon_name, 14, FG, bg=None)
            cv._hover = False

            def draw():
                cv.delete("all")
                if cv._hover:
                    cv.create_rectangle(0, 0, iw, ih, fill="#27405f", outline="")
                cv.create_image(S(14), ih // 2, image=cv._icon)
                cv.create_text(S(30), ih // 2, text=label_text, fill=FG, font=font(9, False), anchor="w")

            cv.bind("<Enter>", lambda e: (setattr(cv, "_hover", True), draw()))
            cv.bind("<Leave>", lambda e: (setattr(cv, "_hover", False), draw()))
            cv.bind("<ButtonRelease-1>", lambda e: (close_menu(), action()))
            draw()

        add_item("Forget all devices", "trash", forget_all_devices)
        win.update_idletasks()
        sw, sh = root.winfo_screenwidth(), root.winfo_screenheight()
        mw, mh = win.winfo_reqwidth(), win.winfo_reqheight()
        ax = min(anchor.winfo_rootx() + anchor.winfo_width() - mw, sw - mw - S(8))
        ay = min(anchor.winfo_rooty() + anchor.winfo_height() + S(4), sh - mh - S(8))
        win.geometry(f"+{max(S(8), ax)}+{max(S(8), ay)}")
        win.after(10, lambda: _round_window(win))
        win.bind("<FocusOut>", close_menu)
        win.bind("<Escape>", close_menu)
        win.focus_force()

    dhead = tk.Frame(bd, bg=BG)
    dhead.grid(row=0, column=0, columnspan=2, sticky="ew", pady=(S(4), S(6)))
    lab(dhead, "Devices", 23, FG, True).pack(side="left")
    dev_more_btn = W.Btn(dhead, "", lambda: devices_menu(dev_more_btn), kind="ghost", height=34, width=36, size=12, radius=17, icon="dots")
    dev_more_btn.pack(side="right", padx=(S(6), 0))
    W.Btn(dhead, "?", show_devices_help, kind="ghost", height=34, width=36, size=12, radius=17).pack(side="right", padx=(S(6), 0))
    W.Btn(dhead, "", refresh_devices, kind="ghost", height=34, width=36, size=12, radius=17, icon="refresh").pack(side="right")

    # the left column scrolls when the window is too low for all three cards
    left_scroller = W.Scroller(bd)
    left_scroller.grid(row=1, column=0, sticky="nsew", padx=(0, S(6)), pady=S(4))
    left_scroller.canvas.configure(width=S(414))
    left_scroller.pages = ("devices",)
    scrollers.append(left_scroller)
    left_col = left_scroller.inner

    pair_card = W.Card(left_col, pad=14)
    pair_card.pack(fill="x", pady=(0, S(8)))
    pair_head = tk.Frame(pair_card.body, bg=CARD)
    pair_head.pack(fill="x")
    lab(pair_head, "Your Pairing Code", 11, "#4de0ff", True, bg=CARD).pack(side="left")
    W.icon_widget(pair_head, "link", size=18, color="#4de0ff", bg=CARD).pack(side="right")

    qr_modal = {"win": None}

    def _close_qr_modal():
        w = qr_modal.get("win")
        qr_modal["win"] = None
        if w is not None:
            try:
                w.destroy()
            except Exception:
                pass

    def show_qr_dialog():
        pin = state["pin"]
        if len(pin) != 6:
            toast("Wait for pairing code first")
            return
        from urllib.parse import quote
        ip = my_ip()
        link = f"crossclip://pair?ip={quote(ip if ip != 'unknown' else '')}&port={PAIR_PORT}&pin={pin}&n={quote(host_name[:20])}"
        img = qr_image(link, S(240))
        dlg = make_modal(root)
        qr_modal["win"] = dlg
        body = tk.Frame(dlg, bg=CARD, padx=S(22), pady=S(18))
        body.pack(fill="both", expand=True, padx=1, pady=1)
        lab(body, "Scan to pair securely (SPAKE2)", 13, FG, True, bg=CARD, anchor="center").pack(fill="x", pady=(0, S(12)))
        if img is not None:
            from PIL import ImageTk as _ImageTk
            qr_photo = _ImageTk.PhotoImage(img)
            lbl = tk.Label(body, image=qr_photo, bg="#ffffff", bd=S(6), relief="flat")
            lbl._img = qr_photo
            lbl.pack()
        else:
            lab(body, "Could not generate QR code", 10, RED, bg=CARD).pack(pady=S(20))
        lab(body, f"PIN: {fmt_pin(pin)}", 15, "#52e2ff", True, bg=CARD, anchor="center").pack(fill="x", pady=(S(12), S(2)))
        lab(body, "Scan with your phone's Camera app to link with one tap.", 8, DIM, bg=CARD, anchor="center").pack(fill="x", pady=(0, S(12)))
        W.Btn(body, "Close", dlg.destroy, kind="ghost", height=34, size=9, radius=17).pack(fill="x")
        dlg.update_idletasks()
        dw, dh = max(S(320), dlg.winfo_reqwidth()), dlg.winfo_reqheight()
        rx = root.winfo_x() + (root.winfo_width() - dw) // 2
        ry = root.winfo_y() + (root.winfo_height() - dh) // 2
        dlg.geometry(f"{dw}x{dh}+{max(0, rx)}+{max(0, ry)}")

    pair_body_grid = tk.Frame(pair_card.body, bg=CARD)
    pair_body_grid.pack(fill="x", pady=(S(10), 0))
    pair_body_grid.columnconfigure(0, weight=1)
    pair_body_grid.columnconfigure(1, weight=0)

    pair_left = tk.Frame(pair_body_grid, bg=CARD)
    pair_left.grid(row=0, column=0, sticky="nsew", padx=(0, S(10)))
    pin_box = W.Card(pair_left, pad=6, fill="#0d1522", outline="#34b3f0", radius=14)
    pin_box.pack(fill="x", pady=(0, S(8)))
    tk.Label(pin_box.body, textvariable=pin_var, font=("Consolas", 22, "bold"), bg="#0d1522", fg="#52e2ff").pack(fill="x")
    pin_btns = tk.Frame(pair_left, bg=CARD)
    pin_btns.pack(fill="x")
    pin_btns.columnconfigure(0, weight=1, uniform="q")
    pin_btns.columnconfigure(1, weight=1, uniform="q")
    W.Btn(pin_btns, "New code", new_pairing, kind="ghost", height=34, size=9, radius=17, icon="refresh").grid(row=0, column=0, sticky="ew", padx=(0, S(3)))
    W.Btn(pin_btns, "Copy", copy_pin, kind="ghost", height=34, size=9, radius=17, icon="copy").grid(row=0, column=1, sticky="ew", padx=(S(3), 0))

    # Tall right QR preview tile with faint dummy QR pattern + centered "Show QR" label
    qr_size = S(96)
    qr_cv = tk.Canvas(pair_body_grid, width=qr_size, height=qr_size, bg="#0a1633",
                      highlightthickness=1, highlightbackground="#6a90bf", bd=0, cursor="hand2")
    qr_cv.grid(row=0, column=1, sticky="ns")
    _dummy_qr = qr_image("crossclip://preview/show-qr", qr_size)
    if _dummy_qr is not None:
        from PIL import Image as _QImg, ImageTk as _QITk
        _bg_rgba = _dummy_qr.convert("RGBA")
        # Dim the dummy QR pattern over dark navy so "Show QR" text pops cleanly
        _tint = _QImg.new("RGBA", _bg_rgba.size, (10, 22, 51, 200))
        _blended = _QImg.alpha_composite(_bg_rgba, _tint)
        qr_cv._img = _QITk.PhotoImage(_blended)
        qr_cv.create_image(qr_size // 2, qr_size // 2, image=qr_cv._img)
    qr_cv.create_text(qr_size // 2, qr_size // 2, text="Show QR", fill="#eaf2ff", font=font(9, True))
    qr_cv.bind("<ButtonRelease-1>", lambda _e: show_qr_dialog())

    join_card = W.Card(left_col, pad=14)
    join_card.pack(fill="x")
    join_head = tk.Frame(join_card.body, bg=CARD)
    join_head.pack(fill="x")
    lab(join_head, "Join Another Device", 11, FG, True, bg=CARD).pack(side="left")
    W.icon_widget(join_head, "link", size=18, color=DIM, bg=CARD).pack(side="right")
    lab(join_card.body, "6-digit code of the other device", 8, DIM, bg=CARD).pack(fill="x", pady=(S(3), S(8)))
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
    W.Btn(join_card.body, "Join Device", do_join, kind="grad", height=38, size=10, radius=19, icon="arrow_right").pack(fill="x", pady=(S(12), 0))
    join_err_lbl = tk.Label(join_card.body, textvariable=join_err_var, bg=CARD, fg="#ff6b6b", font=font(8, True),
                            anchor="center", wraplength=S(320))

    def _toggle_join_err(*_):
        if join_err_var.get().strip():
            if not join_err_lbl.winfo_ismapped():
                join_err_lbl.pack(fill="x", pady=(S(6), 0))
        else:
            join_err_lbl.pack_forget()
    join_err_var.trace_add("write", _toggle_join_err)

    ts_card = W.Card(left_col, pad=14)
    ts_card.pack(fill="x", pady=(S(8), 0))
    ts_head = tk.Frame(ts_card.body, bg=CARD)
    ts_head.pack(fill="x")
    lab(ts_head, "Troubleshoot / Connect via IP", 11, FG, True, bg=CARD).pack(side="left")
    W.icon_widget(ts_head, "link", size=18, color=DIM, bg=CARD).pack(side="right")
    ts_ip_label = lab(ts_card.body, f"This PC's IP: {my_ip()}", 9, ACCENT, True, bg=CARD)
    ts_ip_label.pack(fill="x", pady=(S(3), S(6)))
    ts_fields = tk.Frame(ts_card.body, bg=CARD)
    ts_fields.pack(fill="x")
    ts_fields.columnconfigure(0, weight=3, uniform="tsf")
    ts_fields.columnconfigure(1, weight=2, uniform="tsf")
    ts_ip = tk.StringVar(value=hosts_var.get())
    ts_pin = tk.StringVar()
    lab(ts_fields, "Other device's IP", 8, DIM, bg=CARD).grid(row=0, column=0, sticky="w")
    lab(ts_fields, "Code (to pair new)", 8, DIM, bg=CARD).grid(row=0, column=1, sticky="w", padx=(S(8), 0))
    entry_box(ts_fields, ts_ip, width=1).grid(row=1, column=0, sticky="ew", ipady=S(5))
    entry_box(ts_fields, ts_pin, width=1).grid(row=1, column=1, sticky="ew", ipady=S(5), padx=(S(8), 0))
    ts_msg = tk.StringVar()
    ts_watch = {"until": 0.0}

    def _ts_status(*_):
        if time.time() < ts_watch["until"]:
            ts_msg.set(status.get())
    status.trace_add("write", _ts_status)

    def ts_connect():
        ts_watch["until"] = time.time() + 20
        ip_val = ts_ip.get().strip()
        if len("".join(c for c in ts_pin.get() if c.isdigit())) == 6 and ip_val:
            pair_via_ip(ip_val, ts_pin.get())
        else:
            hosts_var.set(ip_val)
            save_ip_and_connect()

    def ts_pair():
        ts_watch["until"] = time.time() + 20
        pair_via_ip(ts_ip.get().strip(), ts_pin.get())

    ts_btns = tk.Frame(ts_card.body, bg=CARD)
    ts_btns.pack(fill="x", pady=(S(10), 0))
    ts_btns.columnconfigure(0, weight=1, uniform="tsb")
    ts_btns.columnconfigure(1, weight=1, uniform="tsb")
    W.Btn(ts_btns, "Pair via IP", ts_pair, kind="ghost", height=34, size=9, radius=17).grid(row=0, column=0, sticky="ew", padx=(0, S(3)))
    W.Btn(ts_btns, "Connect", ts_connect, kind="grad", height=34, size=9, radius=17).grid(row=0, column=1, sticky="ew", padx=(S(3), 0))
    ts_msg_lbl = tk.Label(ts_card.body, textvariable=ts_msg, bg=CARD, fg=DIM, font=font(8),
                          anchor="center", wraplength=S(360))

    def _toggle_ts_msg(*_):
        if ts_msg.get().strip():
            if not ts_msg_lbl.winfo_ismapped():
                ts_msg_lbl.pack(fill="x", pady=(S(6), 0))
        else:
            ts_msg_lbl.pack_forget()
    ts_msg.trace_add("write", _toggle_ts_msg)

    saved_card = W.Card(bd, pad=14, fill_height=True)
    saved_card.grid(row=1, column=1, sticky="nsew", padx=(S(6), 0), pady=S(4))
    lab(saved_card.body, size=12, color=FG, bold=True, var=saved_title, bg=CARD).pack(fill="x", pady=(0, S(6)))
    saved_scroller = W.Scroller(saved_card.body)
    saved_scroller.pages = ("devices",)
    scrollers.append(saved_scroller)
    saved_scroller.pack(fill="both", expand=True)
    saved_list = saved_scroller.inner

    def device_menu(anchor, d, is_on):
        close_menu()
        win = tk.Toplevel(root)
        active_menu["win"] = win
        win.overrideredirect(True)
        win.attributes("-topmost", True)
        win.configure(bg="#6a90bf")
        body = tk.Frame(win, bg="#18253a", padx=S(6), pady=S(6))
        body.pack(fill="both", expand=True, padx=1, pady=1)

        def add_action_row(label_text, action, color=FG, bold=False, toggle_val=None):
            iw, ih = S(204), S(36)
            row = tk.Frame(body, bg="#18253a", width=iw, height=ih, cursor="hand2")
            row.pack_propagate(False)
            row.pack(fill="x", pady=1)
            lbl = tk.Label(row, text=label_text, bg="#18253a",
                           fg=color, font=font(9, bold), anchor="w")
            lbl.pack(side="left", padx=(S(10), 0))
            tog = None
            if toggle_val is not None:
                from PIL import Image as _Img, ImageDraw as _IDraw, ImageTk as _ITk
                aa = 3
                tw, th = S(40), S(20)
                im = _Img.new("RGBA", (tw * aa, th * aa), (0, 0, 0, 0))
                dr = _IDraw.Draw(im)
                pill_fill = (46, 214, 245, 255) if toggle_val else (45, 62, 98, 255)
                pill_out = (94, 234, 255, 255) if toggle_val else (82, 108, 152, 255)
                dr.rounded_rectangle((1 * aa, 1 * aa, tw * aa - 2 * aa, th * aa - 2 * aa),
                                     radius=(th * aa) // 2, fill=pill_fill, outline=pill_out, width=aa)
                r = (th - 6) * aa // 2
                cx = (tw - th // 2) * aa if toggle_val else (th // 2) * aa
                cy = (th * aa) // 2
                dr.ellipse((cx - r, cy - r, cx + r, cy + r), fill=(255, 255, 255, 255))
                photo = _ITk.PhotoImage(im.resize((tw, th), _Img.LANCZOS))
                sw_lbl = tk.Label(row, image=photo, bg="#18253a", bd=0, cursor="hand2")
                sw_lbl._img = photo
                sw_lbl.pack(side="right", padx=(0, S(8)))
                tog = sw_lbl

            def on_enter(_e):
                row.configure(bg="#22344e")
                lbl.configure(bg="#22344e")
                if tog:
                    tog.configure(bg="#22344e")

            def on_leave(_e):
                row.configure(bg="#18253a")
                lbl.configure(bg="#18253a")
                if tog:
                    tog.configure(bg="#18253a")

            def on_click(_e):
                close_menu()
                action()

            for w in (row, lbl) + ((tog,) if tog else ()):
                w.bind("<Enter>", on_enter)
                w.bind("<Leave>", on_leave)
                w.bind("<ButtonRelease-1>", on_click)

        is_def = bool(config.get("default_device", "") and d.get("id") == config.get("default_device", ""))
        auto_on = bool(d.get("auto_save", False))
        clip_on = bool(d.get("clip_sync", False))
        if is_on:
            add_action_row("Disconnect", lambda d=d: disconnect_device(d), color="#5eb8ff", bold=True)
        else:
            add_action_row("Connect", lambda d=d: connect_device(d), color="#5eb8ff", bold=True)
        add_action_row("Set default", lambda d=d: _set_default_device(d), toggle_val=is_def)
        add_action_row("Auto-save", lambda d=d, v=(not auto_on): _set_auto_save(d, v), toggle_val=auto_on)
        add_action_row("Clipboard sync", lambda d=d, v=(not clip_on): _set_clip_sync(d, v), toggle_val=clip_on)
        add_action_row("Forget", lambda d=d: forget_device(d), color="#ff6b6b", bold=True)
        win.update_idletasks()
        mw, mh = win.winfo_reqwidth(), win.winfo_reqheight()
        # Clamp strictly INSIDE the main application window (never overflow above/outside)
        r_left = root.winfo_rootx() + S(8)
        r_top = root.winfo_rooty() + S(8)
        r_right = root.winfo_rootx() + root.winfo_width() - mw - S(8)
        r_bot = root.winfo_rooty() + root.winfo_height() - mh - S(8)
        ax = max(r_left, min(anchor.winfo_rootx() + anchor.winfo_width() - mw, r_right))
        ay = anchor.winfo_rooty() + anchor.winfo_height() + S(4)
        if ay > r_bot:
            ay = anchor.winfo_rooty() - mh - S(4)
        ay = max(r_top, min(ay, r_bot))
        win.geometry(f"+{ax}+{ay}")
        win.after(10, lambda: _round_window(win))
        win.bind("<FocusOut>", close_menu)
        win.bind("<Escape>", close_menu)
        win.focus_force()

    def render_saved(online):
        devs = sorted(config["devices"], key=lambda d: d["name"].lower())
        def_id = config.get("default_device", "")
        sig = tuple((d["id"], d["ip"], d["name"], d["ip"] in online, bool(d.get("auto_save", False)), bool(d.get("clip_sync", False)), d.get("id") == def_id) for d in devs)
        if sig == saved_sig["v"]:
            return
        saved_sig["v"] = sig
        saved_title.set(f"Saved Devices ({len(devs)})")
        for child in saved_list.winfo_children():
            child.destroy()
        if not devs:
            lab(saved_list, "No saved devices yet. Pair a device with a code above.", 10, DIM, bg=CARD).pack(fill="x", pady=S(6))
        for d in devs:
            line = tk.Frame(saved_list, bg=CARD)
            line.pack(fill="x", pady=S(5))
            name_low = d["name"].lower()
            dev_icon = "phone" if any(k in name_low for k in ("sm-", "pixel", "galaxy", "redmi", "poco", "oneplus", "vivo", "oppo", "cph", "rmx", "moto")) else "laptop"
            W.icon_widget(line, dev_icon, size=44, color="#6cb8ff",
                          tile_bg="#18356b", tile_border="#2c559a", round_tile=True, bg=CARD).pack(side="left", padx=(0, S(12)))
            text = tk.Frame(line, bg=CARD)
            text.pack(side="left", fill="x", expand=True)
            is_def = bool(def_id and d.get("id") == def_id)
            title_txt = f"{d['name']}  ★" if is_def else d["name"]
            lab(text, title_txt, 11, FG, True, bg=CARD).pack(fill="x")
            info = tk.Frame(text, bg=CARD)
            info.pack(fill="x", pady=(S(2), 0))
            lab(info, d["ip"], 8, DIM, bg=CARD).pack(side="left")
            is_on = d["ip"] in online
            st_chip = chip(info, pad_x=10, height=22, size=8, anchor="center")
            st_chip.set("Online" if is_on else "Offline", "ok" if is_on else "warn")
            st_chip.fit_width()
            st_chip.pack(side="left", padx=S(8))
            btn_holder = [None]
            more = W.Btn(line, "", lambda d=d, is_on=is_on, bh=btn_holder: device_menu(bh[0], d, is_on),
                         kind="ghost", height=32, width=36, size=12, radius=16, icon="dots")
            btn_holder[0] = more
            more.pack(side="right", padx=(S(6), 0))

    def render_chip():
        text = status.get()
        failed = any(text.startswith(w) for w in ("Could not", "No device", "Connection failed", "Send failed", "Too many")) or "offline" in text
        online = bool(state["core"] and state["core"].online())
        text = text if len(text) <= 80 else text[:77] + "..."
        if not config["sync_on"]:
            set_chip(sync_chip, "Sync is off", "off")
        elif failed or not state["core"]:
            set_chip(sync_chip, f"{text}  ·  Tap to retry", "warn")
        elif online:
            set_chip(sync_chip, text, "ok")
        else:
            set_chip(sync_chip, text, "off")

    # ---------------------------------------------------------- page 3: Settings (Smart Switch-style side-by-side)
    s_left_bg = "#02050c"
    s_right_bg = "#070d1f"
    pages["settings"].body.configure(bg=s_left_bg)
    settings_host = pages["settings"].body
    settings_host.rowconfigure(0, weight=1)
    settings_host.columnconfigure(0, weight=0, minsize=S(230))
    settings_host.columnconfigure(1, weight=1)

    s_sidebar = tk.Frame(settings_host, bg=s_left_bg, padx=S(14), pady=S(16))
    s_sidebar.grid(row=0, column=0, sticky="nsew")
    lab(s_sidebar, "Settings", 21, FG, True, bg=s_left_bg).pack(anchor="w")
    lab(s_sidebar, "Keeps running in the tray\nwhen closed.", 8, DIM, bg=s_left_bg, justify="left").pack(anchor="w", pady=(S(3), S(14)))
    lab(s_sidebar, "Categories", 8, "#6f8ab8", True, bg=s_left_bg).pack(anchor="w", pady=(0, S(6)))
    s_nav_box = tk.Frame(s_sidebar, bg=s_left_bg)
    s_nav_box.pack(fill="x")

    s_right = tk.Frame(settings_host, bg=s_right_bg)
    s_right.grid(row=0, column=1, sticky="nsew")
    settings_scroller = W.Scroller(s_right)
    settings_scroller.pages = ("settings",)
    settings_scroller.canvas.configure(bg=s_right_bg)
    settings_scroller.inner.configure(bg=s_right_bg)
    settings_scroller.configure(bg=s_right_bg)
    scrollers.append(settings_scroller)
    settings_scroller.pack(fill="both", expand=True, padx=S(20), pady=S(16))
    b = settings_scroller.inner
    b.columnconfigure(0, weight=1)

    s_sections = {}
    s_nav_btns = {}
    s_active = {"key": "sync"}

    def select_setting_cat(key):
        s_active["key"] = key
        for k, frame in s_sections.items():
            if k == key:
                frame.pack(fill="x", anchor="n")
            else:
                frame.pack_forget()
        for k, (row_f, lbl_w) in s_nav_btns.items():
            active = (k == key)
            row_f.configure(bg="#1a273d" if active else s_left_bg,
                            highlightbackground="#2f528f" if active else s_left_bg)
            lbl_w.configure(bg="#1a273d" if active else s_left_bg,
                            fg="#ffffff" if active else "#9db3d6")
        if key == "diagnostics":
            try:
                diag_var.set(build_diagnostics_text())
            except Exception:
                pass
        try:
            settings_scroller.canvas.yview_moveto(0.0)
        except Exception:
            pass

    def add_setting_cat(key, title_text):
        rf = tk.Frame(s_nav_box, bg=s_left_bg, padx=S(12), pady=S(9),
                      highlightthickness=1, highlightbackground=s_left_bg, cursor="hand2")
        rf.pack(fill="x", pady=S(2))
        lw = tk.Label(rf, text=title_text, bg=s_left_bg, fg="#9db3d6", font=font(9, True), anchor="w")
        lw.pack(fill="x")
        for w in (rf, lw):
            w.bind("<Button-1>", lambda _e, k=key: select_setting_cat(k))
        s_nav_btns[key] = (rf, lw)
        sec = tk.Frame(b, bg=s_right_bg)
        lab(sec, title_text, 18, FG, True, bg=s_right_bg).pack(anchor="w", pady=(0, S(10)))
        s_sections[key] = sec
        return sec

    sec_sync = add_setting_cat("sync", "Clipboard Sync")
    sec_tools = add_setting_cat("tools", "Clipboard Tools")
    sec_startup = add_setting_cat("startup", "Startup & Integration")
    sec_diag = add_setting_cat("diagnostics", "Diagnostics")
    sec_backup = add_setting_cat("backup", "Backup & Restore")
    sec_about = add_setting_cat("about", "About")

    def setting(card_body, title, sub, value, command):
        line = tk.Frame(card_body, bg=CARD)
        line.pack(fill="x", pady=S(4))
        toggle = W.Toggle(line, value, command)
        toggle.pack(side="right")
        text = tk.Frame(line, bg=CARD)
        text.pack(side="left", fill="x", expand=True)
        lab(text, title, 10, FG, True, bg=CARD).pack(fill="x")
        if sub:
            lab(text, sub, 8, DIM, bg=CARD, wraplength=S(560)).pack(fill="x")
        toggle.title_label = text.winfo_children()[0]
        return toggle

    # 1. Clipboard Sync card
    master = W.Card(sec_sync, pad=14)
    master.pack(fill="x", pady=S(4))
    mrow = tk.Frame(master.body, bg=CARD)
    mrow.pack(fill="x")
    lab(mrow, "Clipboard Sync", 13, FG, True, bg=CARD).pack(side="left")
    sync_sub_frame = tk.Frame(master.body, bg=CARD)
    sync_options = []

    def set_sync_options(enabled):
        for toggle in sync_options:
            toggle.set_enabled(enabled)
            toggle.title_label.configure(fg=FG if enabled else "#5d6f91")

    def on_master(value):
        config["sync_on"] = value
        save()
        start_core() if value else stop_core()
        set_sync_options(value)
    master_toggle = W.Toggle(mrow, config["sync_on"], on_master)
    master_toggle.pack(side="right")
    sync_chip = chip(master.body, pad_x=14, height=28, size=9, anchor="w")
    sync_chip.pack(fill="x", pady=(S(8), 0))
    sync_chip.configure(cursor="hand2")
    sync_chip.bind("<Button-1>", lambda e: retry())

    def merged_screenshots_changed(value):
        config["sync_images"] = bool(value)
        config["watch_shots"] = bool(value)
        if value:
            shots["mark"] = time.time()
        save()

    tk.Frame(sync_sub_frame, bg="#33496b", height=1).pack(fill="x", pady=(S(4), S(6)))
    sync_options.append(setting(sync_sub_frame, "Sync Text & Links", "Share copied text and URLs with enabled devices.",
            bool(config.get("sync_text", True)), lambda v: (config.__setitem__("sync_text", bool(v)), save())))
    sync_options.append(setting(sync_sub_frame, "Auto-Sync Screenshots",
            "Shares both Win+PrtSc saved screenshots and Win+Shift+S / copied pictures instantly.",
            bool(config.get("sync_images", True) or config.get("watch_shots", True)), merged_screenshots_changed))

    # 2. Clipboard Tools card
    tools_card = W.Card(sec_tools, pad=14)
    tools_card.pack(fill="x", pady=S(4))
    lab(tools_card.body, "Clipboard Tools", 12, FG, True, bg=CARD).pack(fill="x")
    tools_sub_frame = tk.Frame(tools_card.body, bg=CARD)
    tools_sub_frame.pack(fill="x")
    trow = tk.Frame(tools_sub_frame, bg=CARD)
    trow.pack(fill="x", pady=(S(8), 0))
    trow.columnconfigure(0, weight=1, uniform="ct")
    trow.columnconfigure(1, weight=1, uniform="ct")
    W.Btn(trow, "Clipboard History", show_history_dialog, kind="ghost", height=34, size=9, radius=17, icon="clipboard").grid(row=0, column=0, sticky="ew", padx=(0, S(6)))
    W.Btn(trow, "Emoji, Kaomoji & Snippets", show_snippets_dialog, kind="ghost", height=34, size=9, radius=17, icon="plus").grid(row=0, column=1, sticky="ew", padx=(S(6), 0))

    startup_card = W.Card(sec_startup, pad=14)
    startup_card.pack(fill="x", pady=S(4))
    lab(startup_card.body, "Startup & Integration", 11, ACCENT, True, bg=CARD).pack(fill="x")
    setting(startup_card.body, "Start with Windows", "Opens in the tray and connects to your saved devices.",
            autostart_enabled(), lambda v: set_autostart(v))
    setting(startup_card.body, '"Send to Phone" right-click menu', "Adds a Windows Explorer context menu item for files and folders.",
            context_menu_enabled(), lambda v: set_context_menu(v))

    def build_diagnostics_text():
        online_cnt = len(state["core"].online()) if state["core"] else 0
        devs = config.get("devices", [])
        def_id = config.get("default_device", "")
        def_name = next((d.get("name", "") for d in devs if d.get("id") == def_id), "None")
        auto_cnt = sum(1 for d in devs if d.get("auto_save", False))
        clip_cnt = sum(1 for d in devs if d.get("clip_sync", False))
        return (
            f"PC: {host_name}  ·  LAN IP: {my_ip()}  ·  Default: {def_name}\n"
            f"Ports: TCP/UDP {PORT}, Pairing UDP {PAIR_PORT}  ·  Sync: {'ON' if config.get('sync_on') else 'OFF'}\n"
            f"Devices: {len(devs)} ({online_cnt} online, {clip_cnt} clip-sync, {auto_cnt} auto-save)  ·  "
            f"Keys: {len(config.get('peer_keys', {}))}  ·  Revoked: {len(config.get('revoked_ids', []))}\n"
            f"Clipboard history: {len(config.get('clip_history', []))}  ·  Custom snippets: {len(config.get('snippets', []))}"
        )

    def copy_diagnostics():
        txt = "Cross Clipboard Windows Diagnostics\n" + build_diagnostics_text()
        root.clipboard_clear()
        root.clipboard_append(txt)
        root.update_idletasks()
        state["sequence"] = clipboard.sequence()
        toast("Diagnostics copied")

    def export_backup():
        from tkinter import filedialog
        p = filedialog.asksaveasfilename(title="Export Settings Backup", defaultextension=".json",
                                          initialfile="crossclip-backup.json", filetypes=[("JSON", "*.json")])
        if not p:
            return
        backup = {
            "format": "crossclip-backup-v2",
            "sync_text": bool(config.get("sync_text", True)),
            "sync_images": bool(config.get("sync_images", True)),
            "watch_shots": bool(config.get("watch_shots", True)),
            "hosts": config.get("hosts", ""),
            "snippets": config.get("snippets", []),
            "hidden_snippets": config.get("hidden_snippets", []),
        }
        try:
            with open(p, "w", encoding="utf-8") as f:
                json.dump(backup, f, indent=2)
            toast("Backup exported")
        except OSError as e:
            toast(f"Export failed: {e}")

    def import_backup():
        from tkinter import filedialog
        p = filedialog.askopenfilename(title="Import Settings Backup", filetypes=[("JSON", "*.json")])
        if not p:
            return
        try:
            with open(p, encoding="utf-8") as f:
                data = json.load(f)
            if not isinstance(data, dict) or data.get("format") not in ("crossclip-backup-v1", "crossclip-backup-v2"):
                toast("Invalid backup file")
                return
            for k in ("sync_text", "sync_images", "watch_shots"):
                if k in data:
                    config[k] = bool(data[k])
            if isinstance(data.get("hosts"), str):
                config["hosts"] = data["hosts"]
                hosts_var.set(data["hosts"])
            if isinstance(data.get("snippets"), list):
                config["snippets"] = [str(s)[:500] for s in data["snippets"] if str(s).strip()][:50]
            if isinstance(data.get("hidden_snippets"), list):
                config["hidden_snippets"] = sorted({str(s) for s in data["hidden_snippets"] if str(s).strip()})
            save()
            diag_var.set(build_diagnostics_text())
            saved_sig["v"] = None
            toast("Backup imported")
        except Exception as e:
            toast(f"Import failed: {e}")

    def reset_settings():
        popup("Reset settings?", "Clear manual IPs, clipboard history, and custom snippets? Paired devices stay saved.",
              "Reset", do_reset)

    def do_reset():
        config["hosts"] = ""
        config["clip_history"] = []
        config["snippets"] = []
        config["hidden_snippets"] = []
        hosts_var.set("")
        save()
        diag_var.set(build_diagnostics_text())
        toast("Settings reset")

    diag_var = tk.StringVar(value=build_diagnostics_text())
    diag_card = W.Card(sec_diag, pad=14)
    diag_card.pack(fill="x", pady=S(4))
    lab(diag_card.body, "Diagnostics", 11, ACCENT, True, bg=CARD).pack(fill="x")
    lab(diag_card.body, size=8, color=DIM, var=diag_var, bg=CARD, wraplength=S(900)).pack(fill="x", pady=(S(3), S(6)))
    db_btns = tk.Frame(diag_card.body, bg=CARD)
    db_btns.pack(fill="x")
    db_btns.columnconfigure(0, weight=1, uniform="db")
    db_btns.columnconfigure(1, weight=1, uniform="db")
    W.Btn(db_btns, "Copy diagnostics", copy_diagnostics, kind="ghost", height=32, size=8, radius=16).grid(row=0, column=0, sticky="ew", padx=(0, S(4)))
    W.Btn(db_btns, "Reset", reset_settings, kind="danger", height=32, size=8, radius=16).grid(row=0, column=1, sticky="ew", padx=(S(4), 0))

    backup_card = W.Card(sec_backup, pad=14)
    backup_card.pack(fill="x", pady=S(4))
    lab(backup_card.body, "Backup & Restore", 11, ACCENT, True, bg=CARD).pack(fill="x")
    lab(backup_card.body, "Save or restore app settings and snippets using a file dialog (saved devices, device IDs, and keys are never exported).",
        8, DIM, bg=CARD, wraplength=S(900)).pack(fill="x", pady=(S(3), S(6)))
    bk_btns = tk.Frame(backup_card.body, bg=CARD)
    bk_btns.pack(fill="x")
    bk_btns.columnconfigure(0, weight=1, uniform="bk")
    bk_btns.columnconfigure(1, weight=1, uniform="bk")
    W.Btn(bk_btns, "Export Backup...", export_backup, kind="grad", height=34, size=9, radius=17).grid(row=0, column=0, sticky="ew", padx=(0, S(4)))
    W.Btn(bk_btns, "Import Backup...", import_backup, kind="ghost", height=34, size=9, radius=17).grid(row=0, column=1, sticky="ew", padx=(S(4), 0))

    about_card = W.Card(sec_about, pad=14)
    about_card.pack(fill="x", pady=S(4))
    lab(about_card.body, "About", 11, ACCENT, True, bg=CARD).pack(fill="x")
    lab(about_card.body, f"Cross Clipboard for Windows  ·  This PC: {host_name}\nEverything is encrypted and stays on your WiFi.",
        9, FG, bg=CARD).pack(fill="x", pady=(S(4), S(10)))
    W.Btn(about_card.body, "Quit Cross Clipboard", lambda: events.put(("quit",)),
          kind="danger", height=34, width=196, size=9, radius=17).pack(anchor="center")

    sync_sub_frame.pack(fill="x", pady=(S(8), 0))
    set_sync_options(bool(config.get("sync_on", False)))
    select_setting_cat("sync")

    # ------------------------------------------------------------------ tray, show/hide, main loop
    def show():
        root.deiconify()
        root.lift()
        state["visible"] = True
        if state["page"] == "devices":
            new_pairing()

    def hide():
        close_menu()
        root.withdraw()
        state["visible"] = False
        stop_pairing()

    ipc_srv = {"sock": None}

    def quit_app():
        stop_pairing()
        if state.get("mdns"):
            try:
                state["mdns"].stop()
            except Exception:
                pass
            state["mdns"] = None
        if ipc_srv["sock"]:
            try:
                ipc_srv["sock"].close()
            except OSError:
                pass
            ipc_srv["sock"] = None
        try:
            os.remove(ipc_path())
        except OSError:
            pass
        if tray["icon"]:
            tray["icon"].stop()
        if state["core"]:
            try:
                state["core"].send_bye_to_peers()
            except Exception:
                pass
            try:
                state["core"].cancel_all()
            except Exception:
                pass
            state["core"].stop()
        root.destroy()

    def _on_unmap(e):
        if e.widget is root and root.state() == "iconic" and state["visible"]:
            close_menu()
            state["visible"] = False
            stop_pairing()

    def _on_map(e):
        if e.widget is root and root.state() in ("normal", "zoomed") and not state["visible"]:
            state["visible"] = True
            if state["page"] == "devices":
                new_pairing()

    root.bind("<Unmap>", _on_unmap)
    root.bind("<Map>", _on_map)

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

    def find_file(file_name, states, size=None, sink=None):
        if sink is not None:
            for f in xf["files"]:
                if f.get("sink") is sink and f["state"] in states:
                    return f
        if size is not None:
            for f in xf["files"]:
                if f["name"] == file_name and f["state"] in states and f["size"] == size:
                    return f
        for f in xf["files"]:
            if f["name"] == file_name and f["state"] in states:
                return f
        return None

    def begin_receiving(sender, dev_id="", ip=""):
        """Starts a new receiving list, or keeps adding to the one that is still running."""
        if xf["mode"] == "send" and xf["state"] == "active":
            return False
        if not (xf["mode"] == "recv" and xf["state"] == "active"):
            xf.update(mode="recv", state="active", files=[], paths=[], speed=0.0, peer_id="", peer_ip="")
            refused.clear()
            state["refuse_until"] = 0.0
            state["cancel"] = False
        core = state["core"]
        resolved_ip = ip or (core.peer_ip_by_name(sender) if core else None) or ""
        xf.update(peer=sender, peer_id=dev_id or xf.get("peer_id", ""),
                  peer_ip=resolved_ip or xf.get("peer_ip", ""), touch=time.time())
        return True

    def paste_picture(data):
        """Pastes a picture from the phone at the cursor and puts back what the clipboard held."""
        try:
            waiting = state.get("paste_back")
            if waiting:
                root.after_cancel(waiting[0])
                before = waiting[1]  # still the clipboard of before the first of these pictures
            else:
                text = clipboard.get()
                before = ("text", text) if text else ("image", clipboard.get_image())
            if not clipboard.set_private_image(data):
                status.set("Could not paste the picture")
                return
            state["sequence"] = clipboard.sequence()  # our own write is no new copy
            remote.press_paste()

            def put_back():
                state["paste_back"] = None
                kind, value = before
                if kind == "text":
                    clipboard.set(value)
                elif value:
                    clipboard.set_image(value)
                else:
                    clipboard.clear()
                state["sequence"] = clipboard.sequence()

            # programs read the clipboard a moment after Ctrl+V
            state["paste_back"] = (root.after(1500, put_back), before)
        except Exception as e:
            status.set(f"Could not paste the picture: {e}")

    def handle(event):
        kind = event[0]
        if kind == "clip":
            if config["sync_on"] and state["core"] and config["sync_text"]:
                if clipboard.set(event[2]):
                    state["last"] = event[2].replace("\r\n", "\n")
                    state["sequence"] = clipboard.sequence()
                    _record_clip_history(event[1], event[2])
                    status.set(f"Copied from {event[1]} ({len(event[2])} characters)")
        elif kind == "image":
            if config["sync_on"] and state["core"] and config["sync_images"]:
                try:
                    if clipboard.set_image(event[2]):
                        state["last"] = None
                        state["last_img_hash"] = hashlib.sha256(event[2]).hexdigest()
                        # state["sequence"] is updated below, so our own write is never seen as a new copy
                        state["sequence"] = clipboard.sequence()
                        status.set(f"Screenshot from {event[1]} copied")
                except Exception as e:
                    status.set(f"Could not copy the picture: {e}")
        elif kind == "paste_image":
            paste_picture(event[1])
        elif kind == "rqueue":   # the sender announced its whole list
            _, dev_id, sender, ip, items = event
            if not begin_receiving(sender, dev_id, ip):
                return False
            for n, size in items:
                n = SyncCore.clean_rel_path(n)
                xf["files"].append({"name": n, "size": size, "done": 0, "state": "queued"})
        elif kind == "rstart":
            _, dev_id, sender, ip, fname, size, sink = event
            if not begin_receiving(sender, dev_id, ip):
                return False
            f = find_file(fname, ("queued",), size=size)
            if f:
                f["state"], f["size"], f["sink"] = "active", size, sink
            else:
                xf["files"].append({"name": fname, "size": size, "done": 0, "state": "active", "sink": sink})
        elif kind == "rcancel":
            _, dev_id, sender, ip, name = event
            if xf["state"] == "active" and xf.get("peer_ip") and ip and xf["peer_ip"] != ip:
                return False  # ignore cancel from an unrelated group device
            if ip and (xf["state"] != "active" or not xf.get("peer_ip")):
                xf["peer_id"], xf["peer_ip"] = dev_id, ip
            core = state["core"]
            if name is None:
                if core:
                    core.cancel_all()
                cancel_all(notify=False)
                file_toast(f"Transfer cancelled by {sender}")
            else:
                clean = SyncCore.clean_rel_path(name)
                if core:
                    core.cancel_file_transfer(clean)
                f = find_file(clean, ("queued", "active"))
                if f:
                    cancel_one(f, notify=False)
                elif xf["mode"] == "recv":
                    with refuse_lock:
                        refused.add(clean)
                    finalize_receive()
        elif kind == "rskip":    # a file the user cancelled arrived and was refused
            f = find_file(event[1], ("queued",))
            if f:
                f["state"] = "cancelled"
            xf["touch"] = time.time()
            finalize_receive()
        elif kind == "rprog":
            sink = event[6] if len(event) > 6 else None
            f = find_file(event[2], ("active",), size=event[4], sink=sink)
            if f and not f.get("abort"):
                f["done"], f["size"] = event[3], event[4]
                xf["speed"] = event[5]
                xf["touch"] = time.time()
        elif kind == "filedone":
            sink = event[6] if len(event) > 6 else None
            got_bytes = event[7] if len(event) > 7 else 0
            cancelled_flag = bool(event[8]) if len(event) > 8 else False
            f = (find_file(event[2], ("active",), size=event[3], sink=sink)
                 or find_file(event[2], ("cancelled",), size=event[3], sink=sink))
            # If event[4] is True, SyncCore already committed the file and sent 0x01 ACK: NEVER delete it!
            if event[4]:
                if f:
                    f["state"], f["done"], f["saved_path"] = "done", f["size"], event[5]
                actual_ip = getattr(sink, "_peer_ip", "") or (xf.get("peer_ip") if xf["mode"] == "recv" else "")
                if actual_ip:
                    config["last_ip"] = actual_ip
                    save()
                file_toast(f"Received {event[2]} ({format_size(event[3])}) from {event[1]}", file_path=event[5])
            else:
                was_cancelled = bool(cancelled_flag or state["cancel"] or (f and (f.get("abort") or f["state"] == "cancelled")))
                keep_part = (not was_cancelled) and bool(getattr(sink, "meta_path", "")) and 0 < got_bytes < event[3]
                if f:
                    f["state"] = "cancelled" if was_cancelled else "failed"
                    if keep_part:
                        f["done"] = got_bytes
                if keep_part:
                    file_toast(f"Receiving {event[2]} paused ({format_size(got_bytes)} saved for resume)")
                else:
                    file_toast(f"Receiving {event[2]} {'cancelled' if was_cancelled else 'failed'}")
                    if sink and hasattr(sink, "remove_meta"):
                        sink.remove_meta()
                    try:
                        os.remove(event[5])
                    except OSError:
                        pass
            xf["touch"] = time.time()
            finalize_receive()
        elif kind == "ask_remote":
            _, dev_id, sender, ev, decision = event
            show()
            remote.bring_to_front(root)
            dlg = make_modal(root)
            body = tk.Frame(dlg, bg=CARD, padx=S(18), pady=S(16))
            body.pack(fill="both", expand=True, padx=1, pady=1)
            lab(body, f"Allow {sender} to control this PC?", 13, FG, True, bg=CARD, wraplength=S(360)).pack(anchor="w")
            lab(body, "It can use the keyboard and mouse, open programs and files, and show its camera here. "
                      "This is remembered until you forget the device.", 10, DIM, bg=CARD,
                wraplength=S(360)).pack(anchor="w", pady=(S(8), S(12)))

            def finish_remote(ok):
                if ev.is_set():
                    return  # closing the dialog calls this again; the first answer counts
                decision["ok"] = ok
                if ok:
                    config.setdefault("remote_allowed", {})[dev_id] = sender
                    save()
                ev.set()
                try:
                    dlg.destroy()
                except Exception:
                    pass

            dlg.protocol("WM_DELETE_WINDOW", lambda: finish_remote(False))
            brow = tk.Frame(body, bg=CARD)
            brow.pack(fill="x")
            brow.columnconfigure(0, weight=1, uniform="rm")
            brow.columnconfigure(1, weight=1, uniform="rm")
            W.Btn(brow, "Decline", lambda: finish_remote(False), kind="danger", height=34, size=9, radius=17).grid(row=0, column=0, sticky="ew", padx=(0, S(4)))
            W.Btn(brow, "Allow", lambda: finish_remote(True), kind="grad", height=34, size=9, radius=17).grid(row=0, column=1, sticky="ew", padx=(S(4), 0))
            dlg.update_idletasks()
            dw, dh = max(S(380), dlg.winfo_reqwidth()), dlg.winfo_reqheight()
            rx = root.winfo_x() + (root.winfo_width() - dw) // 2
            ry = root.winfo_y() + (root.winfo_height() - dh) // 2
            dlg.geometry(f"{dw}x{dh}+{max(0, rx)}+{max(0, ry)}")
        elif kind == "remote_notice":
            status.set(event[1])
            if tray["icon"]:
                try:
                    tray["icon"].notify(event[1], "Cross Clipboard")
                except Exception:
                    pass
        elif kind == "remote_osd":
            _, title, value, percent = event
            popup = state.get("osd_popup")
            if popup is None:
                popup = osd.OsdPopup(tk, root, S)
                state["osd_popup"] = popup
            popup.show(title, value, percent)
        elif kind == "camera_open":
            _, feed, sender = event
            old = state.get("camera")
            if old and old[0].winfo_exists():
                old[1].channel.close()
                old[0].destroy()
            win, status_line = remote.camera_window(
                tk, root, feed, sender, S(100) / 100, (BG, FG),
                lambda parent, text, action, primary: W.Btn(parent, text, action, kind="grad" if primary else "ghost",
                                                            height=34, size=9, radius=17))
            state["camera"] = (win, feed, status_line)
            _apply_dark_titlebar(win)
        elif kind == "camera_photo":
            _, path, error = event
            if path:
                file_toast(f"Photo saved: {os.path.basename(path)}", path)
                camera = state.get("camera")
                if camera and camera[0].winfo_exists():
                    camera[2].configure(text=f"Saved {os.path.basename(path)}")
            else:
                toast(f"Could not save the photo: {error}")
        elif kind == "ask_approve":
            _, dev_id, sender, ip, fname, fsize, ev, decision = event
            show()
            dlg = make_modal(root)
            body = tk.Frame(dlg, bg=CARD, padx=S(18), pady=S(16))
            body.pack(fill="both", expand=True, padx=1, pady=1)
            lab(body, f"{sender} wants to send a file", 13, FG, True, bg=CARD).pack(anchor="w")
            lab(body, f"{fname}  ({format_size(fsize)})", 10, ACCENT, bg=CARD, wraplength=S(360)).pack(anchor="w", pady=(S(8), S(10)))
            always_var = tk.BooleanVar(value=False)
            tk.Checkbutton(body, text=f"Always auto-save files from {sender}", variable=always_var,
                           bg=CARD, fg=FG, selectcolor=BG, activebackground=CARD, activeforeground=FG,
                           font=font(9)).pack(anchor="w", pady=(0, S(12)))

            def finish_approval(ok):
                if ev.is_set():
                    return  # closing the dialog calls this again; the first answer counts
                decision["ok"] = ok
                if ok:
                    batch_approved_ip["ip"] = ip
                    if always_var.get():
                        for d in config["devices"]:
                            if (dev_id and d.get("id") == dev_id) or (ip and d.get("ip") == ip):
                                d["auto_save"] = True
                        save()
                        saved_sig["v"] = None
                ev.set()
                try:
                    dlg.destroy()
                except Exception:
                    pass

            dlg.protocol("WM_DELETE_WINDOW", lambda: finish_approval(False))
            brow = tk.Frame(body, bg=CARD)
            brow.pack(fill="x")
            brow.columnconfigure(0, weight=1, uniform="ap")
            brow.columnconfigure(1, weight=1, uniform="ap")
            W.Btn(brow, "Decline", lambda: finish_approval(False), kind="danger", height=34, size=9, radius=17).grid(row=0, column=0, sticky="ew", padx=(0, S(4)))
            W.Btn(brow, "Accept", lambda: finish_approval(True), kind="grad", height=34, size=9, radius=17).grid(row=0, column=1, sticky="ew", padx=(S(4), 0))
            dlg.update_idletasks()
            dw, dh = max(S(380), dlg.winfo_reqwidth()), dlg.winfo_reqheight()
            rx = root.winfo_x() + (root.winfo_width() - dw) // 2
            ry = root.winfo_y() + (root.winfo_height() - dh) // 2
            dlg.geometry(f"{dw}x{dh}+{max(0, rx)}+{max(0, ry)}")
        elif kind == "sbegin":
            if len(event) > 2 and event[2] != state["send_gen"]:
                return False
            if xf["mode"] == "send" and event[1] < len(xf["files"]):
                f = xf["files"][event[1]]
                if not f.get("abort") and f["state"] != "cancelled":
                    f["state"] = "active"
        elif kind == "sprog":
            if len(event) > 5 and event[5] != state["send_gen"]:
                return False
            if xf["mode"] == "send" and event[1] < len(xf["files"]):
                f = xf["files"][event[1]]
                if not f.get("abort") and f["state"] != "cancelled":
                    f["done"] = event[2]
                    xf["speed"] = event[4]
        elif kind == "send_end":
            if len(event) > 3 and event[3] != state["send_gen"]:
                return False
            if xf["mode"] == "send" and event[1] < len(xf["files"]):
                f = xf["files"][event[1]]
                was_cancelled = bool(f.get("abort") or state["cancel"] or f["state"] == "cancelled")
                if event[2] and not was_cancelled:
                    f["state"] = "done"
                    f["done"] = f["size"]
                    if len(event) > 4 and event[4]:
                        config["last_ip"] = event[4]
                        save()
                else:
                    f["state"] = "cancelled" if was_cancelled else "failed"
        elif kind == "sent":
            if len(event) > 4 and event[4] != state["send_gen"]:
                return False
            if xf["mode"] != "send" or xf["state"] != "active":
                return False
            with send_lock:
                still_alive = send_state["alive"]
            if still_alive:
                return False
            for f in xf["files"]:
                if f["state"] in ("queued", "active"):
                    f["state"] = "cancelled"
            run_completed = (not event[3]) and event[2] > 0 and event[1] == event[2]
            any_cancelled = any(f["state"] == "cancelled" for f in xf["files"])
            is_cancelled = bool(event[3] or (any_cancelled and not run_completed))
            xf.update(state="cancelled" if is_cancelled else "done", paths=[], end=time.time(), speed=0.0)
            file_toast(f"Sent {event[1]} of {event[2]} file(s)" + (" (cancelled)" if is_cancelled else ""))
        elif kind == "forgotten":
            _, dev_id, fname, fip = event
            if dev_id:
                config.get("peer_keys", {}).pop(dev_id, None)
                config.get("remote_allowed", {}).pop(dev_id, None)
                rev = config.setdefault("revoked_ids", [])
                if dev_id not in rev:
                    rev.append(dev_id)
            if dev_id and config.get("default_device") == dev_id:
                config["default_device"] = ""
                if state["core"]:
                    state["core"].set_default_peer_id("")
            if state["target"] == fip:
                state["target"] = None
            save()
            if state["core"]:
                if dev_id:
                    state["core"].revoke_device(dev_id)
                else:
                    state["core"].disconnect_peer("", fip)
            saved_sig["v"] = target_sig["v"] = None
            toast(f"{fname or 'Device'} removed this device — marked offline")
        elif kind == "clip_sync_remote":
            _, dev_id, fname, fip, enabled = event
            changed = False
            for d in config["devices"]:
                if (dev_id and d.get("id") == dev_id) or (fip and d.get("ip") == fip):
                    d["clip_sync"] = bool(enabled)
                    changed = True
            if changed:
                save()
            if state["core"]:
                allowed = {d.get("id", "") for d in config.get("devices", []) if d.get("id") and bool(d.get("clip_sync", False))}
                state["core"].set_clip_sync_allowed_ids(allowed)
            saved_sig["v"] = None
            toast(f"Clipboard sync {'on' if enabled else 'off'} for {fname or 'device'}")
        elif kind == "peer_offline":
            _, dev_id, fname, fip = event
            saved_sig["v"] = target_sig["v"] = None
        elif kind == "peer":
            save_device(event[1], event[2], event[3], update_last_ip=False)
        elif kind == "status":
            if event[1].startswith(("File ", "Could not save ")):
                hint.set(event[1])
            else:
                status.set(event[1])
        elif kind == "pair_clear":
            if len(event) > 1 and event[1] == state["pair_gen"]:
                pin_var.set("··· ···")
        elif kind == "unrevoke":
            state["legacy_peer_id"] = event[1]
            if event[1] != config["id"]:
                _allow_device(event[1])
        elif kind == "paired":
            if len(event) > 3 and event[3] != state["pair_gen"]:
                return False
            if state.pop("legacy_peer_id", "") == config["id"]:
                return False  # our own join attempt
            save_device("pair:" + event[2], event[1], event[2], update_last_ip=True)
            _close_qr_modal()
            toast(f"{event[1]} joined")
            new_pairing()
        elif kind == "paired_key":
            _, cid, cname, cip, pkey, pgen = event
            if pgen != state["pair_gen"]:
                return False
            if cid and cid == config["id"]:
                return False  # entered our own code
            dev_id = cid or ("pair:" + cip)
            _save_peer_key(dev_id, pkey)
            save_device(dev_id, cname, cip, update_last_ip=True)
            _close_qr_modal()
            toast(f"{cname} joined (SPAKE2)")
            new_pairing()
        elif kind == "locked":
            if len(event) > 1 and event[1] != state["pair_gen"]:
                return False
            if state["visible"] and state["page"] == "devices":
                toast("Too many wrong codes, new code created")
                new_pairing()
        elif kind == "joined":
            jgen = event[2] if len(event) > 2 else join_gen["n"]
            if jgen != join_gen["n"] or join_gen["done"]:
                return False
            join_gen["done"] = True
            if event[1] and (len(event[1]) > 3 and event[1][3] == config["id"]):
                join_var.set("")
                join_err_var.set("That's this PC's own code — enter the phone's code.")
                toast("This is this device's own code - enter the code shown on the other device")
            elif event[1]:
                res = event[1]
                if len(res) >= 5 and res[4]:
                    pkey, hname, hip, hid, _ = res
                    dev_id = hid or ("pair:" + hip)
                    was_on = bool(state["core"] and any(pid == dev_id or pip == hip for pid, _, pip in state["core"].online()))
                    _save_peer_key(dev_id, pkey)
                    config["sync_on"] = True
                    save_device(dev_id, hname, hip, update_last_ip=True)
                    save()
                    start_core()
                    new_pairing()
                    join_var.set("")
                    _close_qr_modal()
                    toast("Device already connected" if was_on else f"Connected with {hname} (SPAKE2)")
                else:
                    if len(res) > 3:
                        _allow_device(res[3])
                    group_key["raw"] = res[0]
                    key_saved = _store_group_key(res[0])
                    config["sync_on"] = True
                    save_device("pair:" + res[2], res[1], res[2], update_last_ip=True)
                    save()
                    start_core()
                    new_pairing()
                    join_var.set("")
                    if key_saved:
                        toast(f"Connected with {res[1]}")
                    else:
                        toast(f"Connected with {res[1]} (warning: Windows DPAPI could not save key)")
            else:
                join_var.set("")
                join_err_var.set("No device found with this code. Check code & WiFi.")
                toast("No device found with this code")
        elif kind == "probe":
            toast(f"{event[1]} connected" if event[2] else f"{event[1]} is offline")
        elif kind == "refreshed":
            show_popup(f"Refreshed - {event[1]} of {event[2]} device(s) online")
        elif kind == "probe_miss":
            raw_miss = event[1]
            saved_match = next((d["name"] for d in config["devices"] if d.get("ip") in raw_miss), None)
            if saved_match:
                toast(f"{saved_match} ({raw_miss}) didn't answer — keep phone awake & check WiFi/firewall")
            else:
                toast(f"No response from {raw_miss} — if new, enter its 6-digit code to pair")
        elif kind == "ipc_send":
            entries = collect_paths_for_send(event[1])
            if not entries:
                file_toast("No valid files found to send")
                return False
            auto_send_in_bg(entries)
        elif kind == "ipc_auto_retry":
            entries, deadline = event[1], event[2]
            auto_send_in_bg(entries, deadline=deadline)
        elif kind == "show":
            show()
        elif kind == "quit":
            quit_app()
            return True
        return False

    def tick():
        try:
            core = state["core"]
            # sending or pairing can switch sync on by itself: keep the switch and its options in step
            if master_toggle.value != bool(config["sync_on"]):
                master_toggle.set(config["sync_on"])
                set_sync_options(bool(config["sync_on"]))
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
                text = clipboard.get()
                if getattr(clipboard, "open_failed", False):
                    pass  # retry next tick when clipboard lock clears
                else:
                    state["sequence"] = sequence
                    if core and text:
                        state["skip_next_img"] = False
                        if text != state["last"]:
                            state["last"] = text
                            if config["sync_text"]:
                                _record_clip_history("This PC", text)
                                core.send(text)
                    elif core and config["sync_images"] and not clipboard.private():
                        if state["skip_next_img"]:
                            state["skip_next_img"] = False
                        else:
                            image = clipboard.get_image()
                            if image:
                                digest = hashlib.sha256(image).hexdigest()
                                if digest != state["last_img_hash"]:
                                    state["last_img_hash"] = digest
                                    state["last"] = None
                                    core.send_image("image/png", image)
                                    status.set(f"Picture sent ({format_size(len(image))})")
            look_for_screenshots(core)
            online = {ip for _, _, ip in core.online()} if core else set()
            render_saved(online)
            render_chip()
            render_transfer()
        except Exception as e:
            sys.stderr.write(f"tick error: {e}\n")
        root.after(400, tick)

    def anim_tick():
        if state["visible"] and state["page"] == "files" and xf["state"] == "active" and layout["wave"]:
            xf["phase"] += 0.22
            wave.draw(xf["phase"], xf["mode"] != "recv", True)
            root.after(33, anim_tick)
        else:
            root.after(150, anim_tick)

    def osd_tick():
        try:
            latest = {}
            order = []
            while True:
                try:
                    title, value, percent = osd_events.get_nowait()
                except queue.Empty:
                    break
                if title not in latest:
                    order.append(title)
                latest[title] = (title, value, percent)
            if order:
                popup = state.get("osd_popup")
                if popup is None:
                    popup = osd.OsdPopup(tk, root, S)
                    state["osd_popup"] = popup
                for title in order:
                    popup.show(*latest[title])
        except Exception as e:
            sys.stderr.write(f"osd_tick error: {e}\n")
        root.after(16, osd_tick)

    def _pick_auto_target(core, online_only=True):
        if xf["mode"] == "send" and xf["state"] == "active" and xf.get("peer_ip"):
            return xf["peer_ip"]
        online = [ip for _, _, ip in core.online()] if core else []
        def_id = config.get("default_device", "")
        if def_id:
            def_dev = next((d for d in config["devices"] if d.get("id") == def_id), None)
            if def_dev and def_dev.get("ip") in online:
                return def_dev["ip"]
        if state["target"] and state["target"] in online:
            return state["target"]
        last_ip = config.get("last_ip", "")
        if last_ip and last_ip in online:
            return last_ip
        if online:
            return online[0]
        if not online_only:
            if state["target"]:
                return state["target"]
            if last_ip:
                return last_ip
        return None

    def auto_send_in_bg(entries, deadline=None):
        """Queues and immediately sends Explorer 'Send to Phone' files in the background."""
        core = state["core"]
        if not core:
            if config["sync_on"]:
                start_core()
                core = state["core"]
        now = time.time()
        dl = deadline if deadline is not None else now + 4.0
        target = _pick_auto_target(core, online_only=(now < dl)) if core else None
        if not target:
            if core and now < dl:
                root.after(400, lambda: events.put(("ipc_auto_retry", entries, dl)))
                return
            # No paired device reachable — show File transfer screen so user can pick/connect
            show()
            go("files")
            enqueue_paths(entries)
            hint.set("No phone connected — pick a device and press Send")
            return
        if xf["state"] == "active" and xf["mode"] == "recv":
            file_toast("Wait for receiving to finish before sending")
            return
        enqueue_paths(entries)
        if xf["state"] == "ready":
            queued = [f for f in xf["files"] if f["state"] == "queued" and f.get("path")]
            if queued and core:
                state["skip"] = set()
                for f in queued:
                    f["done"], f["abort"] = 0, False
                with send_lock:
                    send_queue.clear()
                    send_queue.extend(queued)
                announce = [(f["name"], f["size"]) for f in queued]
                peer_name = next((n for _, n, ip in core.online() if ip == target), target)
                file_toast(f"Sending {len(queued)} file(s) to {peer_name}...")
                launch_sender(core, target, announce)
        elif xf["state"] == "active" and xf["mode"] == "send":
            file_toast(f"Added {len(entries)} file(s) to active transfer")

    folder_var.set(save_folder())
    try:
        ipc_srv["sock"] = _start_ipc_server(events)
    except OSError:
        pass
    start_minimized = ("--minimized" in sys.argv or bool(send_args)) and tray["icon"]
    if start_minimized:
        state["visible"] = False
    go("files")
    start_core()
    remote.pcactions.warm_up()
    if send_args:
        events.put(("ipc_send", send_args))
    if start_minimized:
        hide()
    tick()
    anim_tick()
    osd_tick()
    root.mainloop()


if __name__ == "__main__":
    main()
