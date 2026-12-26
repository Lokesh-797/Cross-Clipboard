// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * LAN clipboard protocol v2, shared with windows/crossclip.py. Plain Java so it can be tested on a PC.
 * Packet = nonce(12) + AES-256-GCM(message). All devices of one group share a random 32 byte key.
 * A new device gets that key by pairing: the host shows a 6 digit PIN, the new device proves it knows
 * the PIN (the PIN only protects the key during pairing), the host answers with the group key.
 * UDP 47821 carries "hello" for discovery, TCP 47821 (u32 length + packet) carries clipboard data,
 * UDP 47822 is open only while the host shows a PIN.
 */
public final class SyncCore {
    public static final int PORT = 47821;
    public static final int PAIR_PORT = 47822;
    private static final int MAX_PACKET = 32 * 1024 * 1024;
    private static final int MAX_DATA = 28 * 1024 * 1024;
    private static final long MAX_AGE_MS = 15 * 60 * 1000;
    private static final long PEER_TTL_MS = 60 * 1000;
    private static final byte HELLO = 1, CLIP = 2, PAIR_REQ = 3, PAIR_OK = 4, IMAGE = 5, FILE = 6, QUEUE = 7, CANCEL = 8, FILE_RESUME = 9;
    private static final byte SPAKE_A = 10, SPAKE_B = 11, SPAKE_FIN = 12, SPAKE_OK = 13, FORGET = 14, CLIP_SYNC = 15, BYE = 16, SESSION = 17;
    private static final int CHUNK = 1024 * 1024;
    static final int PIN_ITERATIONS = 300_000;
    private static final int MAX_CONNECTIONS = 24, MAX_CONNECTIONS_PER_IP = 6;
    private final java.util.concurrent.atomic.AtomicInteger openConnections = new java.util.concurrent.atomic.AtomicInteger();
    private final Map<String, java.util.concurrent.atomic.AtomicInteger> connectionsByIp = new ConcurrentHashMap<>();
    private static final SecureRandom RANDOM = new SecureRandom();

    public interface Listener {
        void onClip(String fromName, String text);
        void onImage(String fromName, String mime, byte[] data);
        void onPeer(String id, String name, String ip);
        /** Where to write a file that is coming in, or null to refuse it. */
        OutputStream openFile(String fromName, String name, long size);
        void fileDone(String fromName, String name, long size, boolean ok, OutputStream stream);
        void onStatus(String status);
        /** Called now and then while a file is coming in. */
        default void fileProgress(String fromName, String name, long got, long size) { }
        /** Called with the exact output stream of the incoming file, so overlapping transfers never mix. */
        default void fileProgress(String fromName, String name, long got, long size, OutputStream stream) {
            fileProgress(fromName, name, got, size);
        }
        /** The other device announces the files it is about to send, so they can be shown as queued. */
        default void onQueue(String fromName, String[] names, long[] sizes) { }
        /** Same as onQueue, with exact sender device ID and IP so duplicate names never collide. */
        default void onQueue(String fromId, String fromName, String fromIp, String[] names, long[] sizes) {
            onQueue(fromName, names, sizes);
        }
        /** The other device cancelled one file (clean name) or the whole transfer (name == null). */
        default void onCancel(String fromName, String name) { }
        /** Same as onCancel, with exact sender device ID and IP. */
        default void onCancel(String fromId, String fromName, String fromIp, String name) {
            onCancel(fromName, name);
        }
        /** Remote device toggled per-device Clipboard sync ON/OFF. */
        default void onClipSyncChanged(String fromId, String fromName, String fromIp, boolean enabled) { }
        /** Remote device disconnected or went offline gracefully. */
        default void onPeerOffline(String fromId, String fromName, String fromIp) { }
        /** Same as openFile, with exact sender device ID and IP. */
        default OutputStream openFile(String fromId, String fromName, String fromIp, String name, long size) {
            return openFile(fromName, name, size);
        }
        /** Closes/commits the file before the receiver sends the ACK byte back to the sender. */
        default boolean fileDoneAndConfirm(String fromName, String name, long size, boolean ok, OutputStream stream) {
            fileDone(fromName, name, size, ok, stream);
            return ok;
        }
        /** Resumable receive handle containing the output stream and the already-written byte offset. */
        final class ResumeHandle {
            public final OutputStream stream;
            public final long offset;
            public ResumeHandle(OutputStream stream, long offset) { this.stream = stream; this.offset = offset; }
        }
        /** Opens or resumes an incoming file transfer; return null to refuse. */
        default ResumeHandle openFileResumable(String fromId, String fromName, String fromIp, String name, long size, String fingerprint) {
            OutputStream s = openFile(fromId, fromName, fromIp, name, size);
            return s == null ? null : new ResumeHandle(s, 0L);
        }
        /** Finishes a resumable file transfer; keepPart=true preserves .part for later resume after disconnect. */
        default boolean fileDoneResumable(String fromName, String name, long size, long got, boolean ok, boolean cancelled, OutputStream stream) {
            return fileDoneAndConfirm(fromName, name, size, ok, stream);
        }
        /** The other device pressed Forget on us; immediately mark it offline and drop its key. */
        default void onForgotten(String fromId, String fromName, String fromIp) { }
    }

    private static final class ActiveTransfer {
        final String name;
        final Socket socket;
        volatile boolean cancelled;
        ActiveTransfer(String name, Socket socket) { this.name = name; this.socket = socket; }
        void abort() {
            cancelled = true;
            try { socket.close(); } catch (IOException ignored) { }
        }
    }

    private final java.util.Set<ActiveTransfer> activeSends = java.util.Collections.newSetFromMap(new ConcurrentHashMap<ActiveTransfer, Boolean>());
    private final Map<OutputStream, ActiveTransfer> activeRecvs = new ConcurrentHashMap<>();

    /** Stops the file(s) being sent or received right now. */
    public void cancelTransfer() { cancelAll(); }

    /** Aborts all active send and receive transfers immediately. */
    public void cancelAll() {
        for (ActiveTransfer s : activeSends) s.abort();
        for (ActiveTransfer r : activeRecvs.values()) r.abort();
    }

    /** Aborts active send/receive transfer(s) matching [name]. */
    public void cancelFile(String name) {
        String clean = cleanRelPath(name);
        for (ActiveTransfer s : activeSends) if (s.name.equals(clean)) s.abort();
        for (ActiveTransfer r : activeRecvs.values()) {
            if (r.name.equals(clean)) r.abort();
        }
    }

    public static final class Peer {
        public final String id, name, ip;
        final int port;
        final long seen = System.currentTimeMillis();
        Peer(String id, String name, InetAddress address, int port) {
            this.id = id; this.name = name; this.ip = address.getHostAddress(); this.port = port;
        }
    }

    private static final class Message {
        byte type; long time; String id; String device; String name; int port; String text; byte[] data;
    }

    private final byte[] keyBytes;
    private final SecretKeySpec key;
    private final Map<String, byte[]> peerKeys = new ConcurrentHashMap<>();
    private final java.util.Set<String> revokedIds = java.util.Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private final String deviceId;
    private final String deviceName;
    private final int port;
    private volatile List<String> manualHosts;
    private volatile String defaultPeerId = "";
    private volatile java.util.Set<String> clipSyncAllowedIds = null; // null = unrestricted (legacy callers/tests)
    private final Listener listener;
    private final Map<String, Peer> peers = new ConcurrentHashMap<>();
    private final Map<String, Boolean> seenIds = new LinkedHashMap<String, Boolean>() {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Boolean> e) { return size() > 5000; }
    };
    private ServerSocket server;
    private DatagramSocket udp;
    private ExecutorService workers;
    private ScheduledExecutorService timer;
    private volatile boolean running;

    public SyncCore(byte[] groupKey, String deviceId, String deviceName, int port,
                    List<String> manualHosts, Listener listener) {
        this.keyBytes = groupKey;
        this.key = new SecretKeySpec(groupKey, "AES");
        this.deviceId = deviceId;
        this.deviceName = deviceName;
        this.port = port;
        this.manualHosts = manualHosts;
        this.listener = listener;
    }

    // ---- keys ----

    public void setDefaultPeerId(String peerId) {
        this.defaultPeerId = peerId == null ? "" : peerId.trim();
    }

    public void setClipSyncAllowedIds(java.util.Set<String> allowedIds) {
        this.clipSyncAllowedIds = allowedIds == null ? null : Collections.unmodifiableSet(new java.util.HashSet<>(allowedIds));
    }

    public void setPeerKey(String peerId, byte[] peerKey) {
        if (peerId == null || peerId.isEmpty() || peerKey == null || peerKey.length != 32) return;
        revokedIds.remove(peerId);
        peerKeys.put(peerId, peerKey.clone());
    }

    /** Lets a device that was forgotten earlier talk to us again (it was paired again on purpose). */
    public void allowDevice(String peerId) {
        if (peerId != null) revokedIds.remove(peerId);
    }

    public void removePeerKey(String peerId) {
        if (peerId != null) peerKeys.remove(peerId);
    }

    public void disconnectPeer(String peerId) {
        if (peerId == null || peerId.isEmpty()) return;
        Peer p = peers.remove(peerId);
        if (p != null) sendControlPacket(peerId, p.ip, p.port, BYE, "");
    }

    /** Notifies a peer that per-device Clipboard sync was toggled ON/OFF. */
    public void sendClipSync(String peerId, String ip, boolean enabled) {
        int targetPort = port;
        for (Peer p : peerList()) if (p.ip.equals(ip) || (peerId != null && p.id.equals(peerId))) targetPort = p.port;
        sendControlPacket(peerId, ip, targetPort, CLIP_SYNC, enabled ? "1" : "0");
    }

    /** Sends an immediate BYE packet to all currently online peers before stopping. */
    public void sendByeToPeers() {
        for (Peer p : peerList()) {
            sendControlPacketSync(p.id, p.ip, p.port, BYE, "");
        }
    }

    private void sendControlPacketSync(String peerId, String ip, int targetPort, byte type, String text) {
        if (ip == null || ip.isEmpty()) return;
        byte[] k = (peerId != null && peerKeys.containsKey(peerId)) ? peerKeys.get(peerId) : keyForIp(ip);
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(ip, targetPort), 1000);
            socket.setSoTimeout(1000);
            byte[] packet = seal(k, type, randomId(), deviceId, deviceName, port, text, new byte[0]);
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            out.writeInt(packet.length);
            out.write(packet);
            out.flush();
        } catch (Exception ignored) { }
    }

    private void sendControlPacket(String peerId, String ip, int targetPort, byte type, String text) {
        if (!running || ip == null || ip.isEmpty()) return;
        ExecutorService exec = workers;
        if (exec == null || exec.isShutdown()) return;
        try {
            exec.execute(() -> sendControlPacketSync(peerId, ip, targetPort, type, text));
        } catch (java.util.concurrent.RejectedExecutionException ignored) { }
    }

    /** Sends an authenticated FORGET packet to a peer before revoking it locally. */
    public void sendForget(String peerId, String ip, Runnable after) {
        if (!running || ip == null || ip.isEmpty()) {
            if (after != null) after.run();
            return;
        }
        byte[] k = (peerId != null && peerKeys.containsKey(peerId)) ? peerKeys.get(peerId) : keyForIp(ip);
        int targetPort = port;
        for (Peer p : peerList()) if (p.ip.equals(ip)) targetPort = p.port;
        int finalPort = targetPort;
        ExecutorService exec = workers;
        if (exec == null || exec.isShutdown()) {
            if (after != null) after.run();
            return;
        }
        try {
            exec.execute(() -> {
                try (Socket socket = new Socket()) {
                    socket.connect(new InetSocketAddress(ip, finalPort), 1800);
                    socket.setSoTimeout(2000);
                    byte[] packet = seal(k, FORGET, randomId(), deviceId, deviceName, port, "", new byte[0]);
                    DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                    out.writeInt(packet.length);
                    out.write(packet);
                    out.flush();
                } catch (Exception ignored) {
                } finally {
                    if (after != null) after.run();
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException e) {
            if (after != null) after.run();
        }
    }

    public void revokeDevice(String peerId) {
        if (peerId == null || peerId.isEmpty()) return;
        peerKeys.remove(peerId);
        revokedIds.add(peerId);
        peers.remove(peerId);
    }

    /** Last known address of every paired device (saved devices + anyone who said hello), never expires. */
    private final Map<String, String> knownIps = new ConcurrentHashMap<>();

    public void rememberAddress(String peerId, String ip) {
        if (peerId != null && !peerId.isEmpty() && ip != null && !ip.isEmpty()) knownIps.put(ip, peerId);
    }

    private byte[] keyForIp(String ip) {
        if (ip != null && !ip.isEmpty()) {
            String id = knownIps.get(ip);
            if (id != null) {
                byte[] pk = peerKeys.get(id);
                if (pk != null) return pk;
            }
            // not expired-checked on purpose: a peer that was quiet for a while still has the same key
            for (Peer p : peers.values()) {
                if (ip.equals(p.ip)) {
                    byte[] pk = peerKeys.get(p.id);
                    if (pk != null) return pk;
                }
            }
        }
        return keyBytes;
    }

    private Message openAny(byte[] packet, int length) {
        // Try dedicated per-device keys first, then legacy groupKey fallback (never accept revoked devices)
        for (Map.Entry<String, byte[]> e : peerKeys.entrySet()) {
            Message m = open(e.getValue(), packet, length);
            if (m != null) {
                if (revokedIds.contains(m.device)) return null;
                if (m.device.equals(e.getKey())) return m;
            }
        }
        Message m = open(keyBytes, packet, length);
        if (m != null && !revokedIds.contains(m.device) && !peerKeys.containsKey(m.device)) return m;
        return null;
    }

    public static byte[] newKey() { byte[] k = new byte[32]; RANDOM.nextBytes(k); return k; }

    public static String newPin() { return String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000)); }

    public static String toHex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format(Locale.ROOT, "%02x", x));
        return s.toString();
    }

    public static byte[] fromHex(String h) {
        byte[] b = new byte[h.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    public static String normalizePin(String pin) { return pin.replaceAll("[^0-9]", ""); }

    /** PBKDF2-HMAC-SHA256, one block; written out because older Android lacks the factory. */
    static byte[] pinKey(String pin) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(normalizePin(pin).getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        mac.update("crossclip-pair-v2".getBytes(StandardCharsets.UTF_8));
        byte[] u = mac.doFinal(new byte[] {0, 0, 0, 1});
        byte[] out = u.clone();
        for (int i = 1; i < PIN_ITERATIONS; i++) {
            u = mac.doFinal(u);
            for (int j = 0; j < out.length; j++) out[j] ^= u[j];
        }
        return out;
    }

    // ---- packets ----

    private static void writeString(DataOutputStream out, String s) throws IOException {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static byte[] readBytes(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > MAX_PACKET) throw new IOException("bad length");
        return readGrowing(in, length);
    }

    /** Reads [length] bytes but only grows the buffer as data really arrives (an unauthenticated peer cannot make us reserve MBs). */
    private static byte[] readGrowing(DataInputStream in, int length) throws IOException {
        byte[] buf = new byte[Math.min(length, 64 * 1024)];
        int got = 0;
        while (got < length) {
            if (got == buf.length) buf = java.util.Arrays.copyOf(buf, (int) Math.min((long) length, (long) buf.length * 2));
            int n = in.read(buf, got, buf.length - got);
            if (n < 0) throw new java.io.EOFException();
            got += n;
        }
        return buf;
    }

    private static byte[] seal(byte[] key, byte type, String device, String name, int port, String text, byte[] data)
            throws IOException, GeneralSecurityException {
        byte[] id = new byte[8];
        RANDOM.nextBytes(id);
        return seal(key, type, toHex(id), device, name, port, text, data);
    }

    private static byte[] seal(byte[] key, byte type, String msgId, String device, String name, int port, String text, byte[] data)
            throws IOException, GeneralSecurityException {
        ByteArrayOutputStream plain = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(plain);
        out.writeByte(type);
        out.writeLong(System.currentTimeMillis());
        writeString(out, msgId);
        writeString(out, device);
        writeString(out, name);
        out.writeShort(port);
        writeString(out, text);
        out.writeInt(data.length);
        out.write(data);
        byte[] nonce = new byte[12];
        RANDOM.nextBytes(nonce);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        byte[] body = cipher.doFinal(plain.toByteArray());
        byte[] packet = new byte[12 + body.length];
        System.arraycopy(nonce, 0, packet, 0, 12);
        System.arraycopy(body, 0, packet, 12, body.length);
        return packet;
    }

    /** Null for a wrong key or damaged packet. */
    private static Message open(byte[] key, byte[] packet, int length) {
        if (length <= 28) return null;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, packet, 0, 12));
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(cipher.doFinal(packet, 12, length - 12)));
            Message m = new Message();
            m.type = in.readByte();
            m.time = in.readLong();
            m.id = new String(readBytes(in), StandardCharsets.UTF_8);
            m.device = new String(readBytes(in), StandardCharsets.UTF_8);
            m.name = new String(readBytes(in), StandardCharsets.UTF_8);
            m.port = in.readUnsignedShort();
            m.text = new String(readBytes(in), StandardCharsets.UTF_8);
            m.data = readBytes(in);
            return m;
        } catch (GeneralSecurityException | IOException e) {
            return null;
        }
    }

    private static boolean fresh(Message m) { return Math.abs(System.currentTimeMillis() - m.time) <= MAX_AGE_MS; }

    /** Ranks real Wi-Fi/LAN/hotspot IPv4 addresses ahead of virtual/VPN adapters. */
    public static List<String> bestLocalAddresses() {
        List<String> preferred = new ArrayList<>();
        List<String> fallback = new ArrayList<>();
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback()) continue;
                String lname = nif.getName().toLowerCase(Locale.ROOT);
                boolean isVirtual = lname.startsWith("tun") || lname.startsWith("tap") || lname.startsWith("wg")
                        || lname.startsWith("ppp") || lname.startsWith("docker") || lname.startsWith("veth")
                        || lname.startsWith("vbox") || lname.startsWith("vmnet") || lname.startsWith("dummy")
                        || lname.startsWith("rmnet") || lname.startsWith("ccmni") || lname.contains("tailscale");
                for (InterfaceAddress a : nif.getInterfaceAddresses()) {
                    InetAddress addr = a.getAddress();
                    if (!(addr instanceof java.net.Inet4Address) || addr.isLoopbackAddress() || addr.isLinkLocalAddress()) continue;
                    String ip = addr.getHostAddress();
                    if (ip == null) continue;
                    if (!isVirtual && addr.isSiteLocalAddress()) preferred.add(ip);
                    else fallback.add(ip);
                }
            }
        } catch (IOException ignored) { }
        preferred.addAll(fallback);
        return preferred;
    }

    /** Adds a peer IP discovered via mDNS fallback and pokes it with a hello. */
    public void addDynamicHost(String ip) {
        if (!running || ip == null || ip.trim().isEmpty()) return;
        String clean = ip.trim();
        try {
            InetAddress addr = InetAddress.getByName(clean);
            sendHello(addr);
        } catch (IOException ignored) { }
    }

    private static List<InetAddress> broadcastTargets(List<String> hosts) {
        List<InetAddress> targets = new ArrayList<>();
        try {
            targets.add(InetAddress.getByName("255.255.255.255"));
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback()) continue;
                String lname = nif.getName().toLowerCase(Locale.ROOT);
                if (lname.startsWith("tun") || lname.startsWith("tap") || lname.startsWith("docker") || lname.startsWith("veth")) continue;
                for (InterfaceAddress a : nif.getInterfaceAddresses())
                    if (a.getBroadcast() != null) targets.add(a.getBroadcast());
            }
        } catch (IOException ignored) { }
        for (String host : hosts) {
            try {
                if (host != null && !host.trim().isEmpty()) targets.add(InetAddress.getByName(host.trim()));
            } catch (IOException ignored) { }
        }
        return targets;
    }

    // ---- pairing ----

    public interface PairListener {
        void onPaired(String name, String ip);
        void onLocked();
        default boolean supportsPerDeviceKey() { return false; }
        /** Legacy pairing only: the id of the device that was just (re)paired, so an earlier "Forget" does not keep blocking it. */
        default void onLegacyPeerId(String deviceId) { }
        default void onPairedWithKey(String deviceId, String name, String ip, byte[] peerKey) {
            onPaired(name, ip);
        }
    }

    /** Answers pairing requests for one 6-digit PIN with per-IP cooldown and sliding-window lock. */
    public static final class PairHost {
        private final byte[] pin, groupKey;
        private final String rawPin;
        private final String device, name;
        private final int syncPort, pairPort;
        private final PairListener listener;
        private DatagramSocket socket;
        private volatile boolean running;

        public PairHost(String pin, byte[] groupKey, String device, String name, int syncPort, int pairPort,
                        PairListener listener) throws GeneralSecurityException {
            this.rawPin = pin;
            this.pin = pinKey(pin);
            this.groupKey = groupKey; this.device = device; this.name = name;
            this.syncPort = syncPort; this.pairPort = pairPort; this.listener = listener;
        }

        public void start() throws IOException {
            DatagramSocket s = new DatagramSocket(null);
            try {
                s.setReuseAddress(true);
                s.bind(new InetSocketAddress(pairPort));
            } catch (IOException e) {
                s.close();
                throw e;
            }
            socket = s;
            running = true;
            Thread t = new Thread(this::loop, "pair-host");
            t.setDaemon(true);
            t.start();
        }

        public void stop() { running = false; if (socket != null) socket.close(); }

        private void loop() {
            byte[] buffer = new byte[2048];
            Map<String, Long> lastFailByIp = new ConcurrentHashMap<>();
            Map<String, List<Long>> failsByIp = new java.util.HashMap<>();
            List<Long> failTimes = new ArrayList<>();
            Map<String, SpakeSession> spakeSessions = new java.util.HashMap<>();
            while (running) {
                try {
                    DatagramPacket p = new DatagramPacket(buffer, buffer.length);
                    socket.receive(p);
                    if (p.getLength() <= 20) continue; // ignore stray tiny UDP noise
                    String ip = p.getAddress().getHostAddress();
                    long now = System.currentTimeMillis();
                    List<Long> blocked = failsByIp.get(ip);
                    if (blocked != null && blocked.size() >= 12) {
                        while (!blocked.isEmpty() && now - blocked.get(0) > 60_000) blocked.remove(0);
                        if (blocked.size() >= 12) continue; // this IP is locked out for now
                    }
                    // ---- SPAKE2 PAKE (RFC 9382 P-256) keeping 6-digit PIN ----
                    byte firstByte = p.getData()[0];
                    if (firstByte == SPAKE_A && p.getLength() >= 1 + 16 + 2 + 2 + 65) {
                        try {
                            DataInputStream dis = new DataInputStream(new ByteArrayInputStream(p.getData(), 1, p.getLength() - 1));
                            byte[] sid = new byte[16];
                            dis.readFully(sid);
                            String sidHex = toHex(sid);
                            int dLen = dis.readUnsignedShort();
                            if (dLen > 128) continue;
                            byte[] dBytes = new byte[dLen]; dis.readFully(dBytes);
                            int nLen = dis.readUnsignedShort();
                            if (nLen > 128) continue;
                            byte[] nBytes = new byte[nLen]; dis.readFully(nBytes);
                            byte[] pA = new byte[65]; dis.readFully(pA);
                            String cId = new String(dBytes, StandardCharsets.UTF_8);
                            String cName = new String(nBytes, StandardCharsets.UTF_8);
                            // The joiner broadcasts the same request (same session id) to several addresses; answer all of them
                            // with the SAME reply, otherwise a second random answer overwrites the keys of the first one.
                            SpakeSession known = spakeSessions.get(sidHex);
                            if (known != null && known.reply != null && now - known.created <= 30_000) {
                                socket.send(new DatagramPacket(known.reply, known.reply.length, p.getAddress(), p.getPort()));
                                continue;
                            }
                            Spake2.Host host = new Spake2.Host(rawPin);
                            Spake2.Host.Reply rep = host.respond(pA);
                            if (rep == null) { recordFail(ip, now, lastFailByIp, failsByIp, failTimes); continue; }
                            if (spakeSessions.size() > 64) {
                                spakeSessions.entrySet().removeIf(e -> now - e.getValue().created > 30_000);
                            }
                            SpakeSession created = new SpakeSession(cId, cName, ip, sid, rep.keys, now);
                            spakeSessions.put(sidHex, created);
                            ByteArrayOutputStream bos = new ByteArrayOutputStream();
                            DataOutputStream dos = new DataOutputStream(bos);
                            dos.writeByte(SPAKE_B);
                            dos.write(sid);
                            byte[] myId = device.getBytes(StandardCharsets.UTF_8);
                            byte[] myName = name.getBytes(StandardCharsets.UTF_8);
                            dos.writeShort(myId.length); dos.write(myId);
                            dos.writeShort(myName.length); dos.write(myName);
                            dos.writeShort(syncPort);
                            dos.write(rep.pB);
                            dos.write(rep.keys.mac("host", sid));
                            byte[] out = bos.toByteArray();
                            created.reply = out;
                            socket.send(new DatagramPacket(out, out.length, p.getAddress(), p.getPort()));
                            continue;
                        } catch (Exception ignored) { continue; }
                    } else if (firstByte == SPAKE_FIN && p.getLength() == 1 + 16 + 32) {
                        byte[] sid = java.util.Arrays.copyOfRange(p.getData(), 1, 17);
                        byte[] macA = java.util.Arrays.copyOfRange(p.getData(), 17, 49);
                        // Authenticated by the secret session id + MAC; the source address is not compared because with several
                        // interfaces (Wi-Fi + mobile data, hotspot, VPN) broadcast and answer can leave from different addresses.
                        SpakeSession sess = spakeSessions.get(toHex(sid));
                        if (sess == null || now - sess.created > 30_000) { spakeSessions.remove(toHex(sid)); continue; }
                        byte[] expected = sess.keys.mac("client", sid);
                        if (!Spake2.constantTimeEquals(macA, expected)) {
                            recordFail(ip, now, lastFailByIp, failsByIp, failTimes);
                            continue;
                        }
                        spakeSessions.remove(toHex(sid));
                        lastFailByIp.remove(ip);
                        boolean perDevice = listener.supportsPerDeviceKey();
                        byte[] keyToSend = perDevice ? newKey() : groupKey;
                        byte[] sealed = sess.keys.sealKey(keyToSend);
                        ByteArrayOutputStream bos = new ByteArrayOutputStream();
                        bos.write(SPAKE_OK);
                        bos.write(sid);
                        bos.write(sealed);
                        byte[] out = bos.toByteArray();
                        socket.send(new DatagramPacket(out, out.length, p.getAddress(), p.getPort()));
                        stop(); // close immediately so this PIN cannot be reused
                        if (perDevice) listener.onPairedWithKey(sess.deviceId, sess.name, ip, keyToSend);
                        else listener.onPaired(sess.name, ip);
                        return;
                    }
                    // ---- Legacy UDP pairing fallback (for older peers & existing interop tests) ----
                    if (p.getLength() <= 28) continue;
                    Message m = open(pin, p.getData(), p.getLength());
                    if (m == null || m.type != PAIR_REQ || !fresh(m)) {
                        if (!recordFail(ip, now, lastFailByIp, failsByIp, failTimes)) continue;
                        continue;
                    }
                    lastFailByIp.remove(ip);
                    byte[] reply = seal(pin, PAIR_OK, device, name, syncPort, "", groupKey);
                    socket.send(new DatagramPacket(reply, reply.length, p.getAddress(), p.getPort()));
                    stop(); // close immediately so this PIN cannot be reused
                    listener.onLegacyPeerId(m.device);
                    listener.onPaired(m.name, ip);
                    return;
                } catch (IOException | GeneralSecurityException e) {
                    if (!running) return;
                }
            }
        }

        private static final class SpakeSession {
            final String deviceId, name, ip;
            final byte[] sid;
            final Spake2.Keys keys;
            final long created;
            volatile byte[] reply;
            SpakeSession(String deviceId, String name, String ip, byte[] sid, Spake2.Keys keys, long created) {
                this.deviceId = deviceId; this.name = name; this.ip = ip; this.sid = sid; this.keys = keys; this.created = created;
            }
        }

        private boolean recordFail(String ip, long now, Map<String, Long> lastFailByIp,
                                   Map<String, List<Long>> failsByIp, List<Long> failTimes) {
            if (lastFailByIp.size() > 256) {
                java.util.Iterator<Map.Entry<String, Long>> it = lastFailByIp.entrySet().iterator();
                while (it.hasNext()) {
                    if (now - it.next().getValue() > 60_000) it.remove();
                }
            }
            Long prev = lastFailByIp.get(ip);
            if (prev != null && now - prev < 350) return false;
            lastFailByIp.put(ip, now);
            if (failsByIp.size() > 256) {
                java.util.Iterator<Map.Entry<String, List<Long>>> fit = failsByIp.entrySet().iterator();
                while (fit.hasNext()) {
                    List<Long> fl = fit.next().getValue();
                    while (!fl.isEmpty() && now - fl.get(0) > 60_000) fl.remove(0);
                    if (fl.isEmpty()) fit.remove();
                }
            }
            List<Long> mine = failsByIp.get(ip);
            if (mine == null) { mine = new ArrayList<>(); failsByIp.put(ip, mine); }
            while (!mine.isEmpty() && now - mine.get(0) > 60_000) mine.remove(0);
            mine.add(now);
            while (!failTimes.isEmpty() && now - failTimes.get(0) > 60_000) failTimes.remove(0);
            failTimes.add(now);
            if (failTimes.size() >= 120) { stop(); listener.onLocked(); }
            return true;
        }
    }

    public static final class Joined {
        public final byte[] key; public final String name, ip, deviceId; public final boolean perDevice;
        Joined(byte[] key, String name, String ip) { this(key, name, ip, "", false); }
        Joined(byte[] key, String name, String ip, String deviceId, boolean perDevice) {
            this.key = key; this.name = name; this.ip = ip; this.deviceId = deviceId; this.perDevice = perDevice;
        }
    }

    /** Looks for a host showing this PIN. Prefers RFC 9382 SPAKE2 PAKE, falling back to legacy UDP PIN. */
    public static Joined join(String pin, String device, String name, List<String> hosts, int pairPort, long timeoutMs)
            throws GeneralSecurityException {
        Joined spake = joinSpake2(pin, device, name, hosts, pairPort, Math.max(2500L, timeoutMs / 2));
        if (spake != null) return spake;
        byte[] pk = pinKey(pin);
        try (DatagramSocket s = new DatagramSocket()) {
            s.setBroadcast(true);
            s.setSoTimeout(300);
            long end = System.currentTimeMillis() + Math.max(2000L, timeoutMs / 2), nextSend = 0;
            byte[] buffer = new byte[2048];
            while (System.currentTimeMillis() < end) {
                if (System.currentTimeMillis() >= nextSend) {
                    nextSend = System.currentTimeMillis() + 700;
                    byte[] req = seal(pk, PAIR_REQ, device, name, PORT, "", new byte[0]);
                    for (InetAddress t : broadcastTargets(hosts)) {
                        try { s.send(new DatagramPacket(req, req.length, t, pairPort)); } catch (IOException ignored) { }
                    }
                }
                try {
                    DatagramPacket p = new DatagramPacket(buffer, buffer.length);
                    s.receive(p);
                    Message m = open(pk, p.getData(), p.getLength());
                    if (m != null && m.type == PAIR_OK && fresh(m) && m.data.length == 32)
                        return new Joined(m.data, m.name, p.getAddress().getHostAddress(), m.device, false);
                } catch (java.net.SocketTimeoutException ignored) { }
            }
        } catch (IOException e) {
            return null;
        }
        return null;
    }

    private static Joined joinSpake2(String pin, String device, String name, List<String> hosts, int pairPort, long timeoutMs)
            throws GeneralSecurityException {
        Spake2.Client client = new Spake2.Client(pin);
        byte[] sid = new byte[16];
        RANDOM.nextBytes(sid);
        String sidHex = toHex(sid);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try {
            DataOutputStream dos = new DataOutputStream(bos);
            dos.writeByte(SPAKE_A);
            dos.write(sid);
            byte[] dBytes = device.getBytes(StandardCharsets.UTF_8);
            byte[] nBytes = name.getBytes(StandardCharsets.UTF_8);
            dos.writeShort(dBytes.length); dos.write(dBytes);
            dos.writeShort(nBytes.length); dos.write(nBytes);
            dos.write(client.pA);
        } catch (IOException e) { return null; }
        byte[] msgA = bos.toByteArray();

        try (DatagramSocket s = new DatagramSocket()) {
            s.setBroadcast(true);
            s.setSoTimeout(300);
            long end = System.currentTimeMillis() + timeoutMs, nextSend = 0;
            byte[] buffer = new byte[2048];
            Spake2.Keys keys = null;
            String hostId = "", hostName = "", hostIp = "";
            InetAddress hostAddr = null;
            int hostPort = pairPort;
            byte[] msgFin = null;
            while (System.currentTimeMillis() < end) {
                if (System.currentTimeMillis() >= nextSend) {
                    nextSend = System.currentTimeMillis() + 650;
                    if (msgFin == null) {
                        for (InetAddress t : broadcastTargets(hosts)) {
                            try { s.send(new DatagramPacket(msgA, msgA.length, t, pairPort)); } catch (IOException ignored) { }
                        }
                    } else if (hostAddr != null) {
                        try { s.send(new DatagramPacket(msgFin, msgFin.length, hostAddr, hostPort)); } catch (IOException ignored) { }
                    }
                }
                try {
                    DatagramPacket p = new DatagramPacket(buffer, buffer.length);
                    s.receive(p);
                    if (p.getLength() < 17) continue;
                    byte type = p.getData()[0];
                    byte[] rsid = java.util.Arrays.copyOfRange(p.getData(), 1, 17);
                    if (!toHex(rsid).equals(sidHex)) continue;
                    if (type == SPAKE_B && keys == null) {
                        DataInputStream dis = new DataInputStream(new ByteArrayInputStream(p.getData(), 17, p.getLength() - 17));
                        int dLen = dis.readUnsignedShort();
                        if (dLen > 128) continue;
                        byte[] dB = new byte[dLen]; dis.readFully(dB);
                        int nLen = dis.readUnsignedShort();
                        if (nLen > 128) continue;
                        byte[] nB = new byte[nLen]; dis.readFully(nB);
                        dis.readUnsignedShort(); // syncPort
                        byte[] pB = new byte[65]; dis.readFully(pB);
                        byte[] macB = new byte[32]; dis.readFully(macB);
                        Spake2.Keys cand = client.finish(pB);
                        if (cand == null) continue;
                        if (!Spake2.constantTimeEquals(macB, cand.mac("host", sid))) return null; // wrong PIN!
                        keys = cand;
                        hostId = new String(dB, StandardCharsets.UTF_8);
                        hostName = new String(nB, StandardCharsets.UTF_8);
                        hostIp = p.getAddress().getHostAddress();
                        hostAddr = p.getAddress();
                        hostPort = p.getPort();
                        ByteArrayOutputStream fb = new ByteArrayOutputStream();
                        fb.write(SPAKE_FIN);
                        fb.write(sid);
                        fb.write(keys.mac("client", sid));
                        msgFin = fb.toByteArray();
                        s.send(new DatagramPacket(msgFin, msgFin.length, hostAddr, hostPort));
                    } else if (type == SPAKE_OK && keys != null) {
                        byte[] peerKey = keys.openKey(p.getData(), 17, p.getLength() - 17);
                        if (peerKey != null) return new Joined(peerKey, hostName, hostIp, hostId, true);
                    }
                } catch (java.net.SocketTimeoutException ignored) { }
            }
        } catch (IOException e) {
            return null;
        }
        return null;
    }

    // ---- sync ----

    public synchronized void start() throws IOException {
        if (running) return;
        ServerSocket srv = null;
        DatagramSocket u = null;
        try {
            srv = new ServerSocket();
            srv.setReuseAddress(true);
            srv.bind(new InetSocketAddress(port));
            u = new DatagramSocket(null);
            u.setReuseAddress(true);
            u.bind(new InetSocketAddress(port));
            u.setBroadcast(true);
        } catch (IOException e) {
            if (u != null) u.close();
            if (srv != null) try { srv.close(); } catch (IOException ignored) { }
            throw e;
        }
        server = srv;
        udp = u;
        running = true;
        workers = Executors.newCachedThreadPool();
        timer = Executors.newSingleThreadScheduledExecutor();
        workers.execute(this::acceptLoop);
        workers.execute(this::udpLoop);
        timer.scheduleWithFixedDelay(this::announce, 0, 8, TimeUnit.SECONDS);
    }

    public synchronized void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (IOException ignored) { }
        if (udp != null) udp.close();
        if (timer != null) timer.shutdownNow();
        if (workers != null) workers.shutdownNow();
        connectionsByIp.clear();
        openConnections.set(0);
        peers.clear();
    }

    public void setHosts(List<String> hosts) { manualHosts = hosts; }

    public List<Peer> peerList() {
        List<Peer> list = new ArrayList<>();
        long now = System.currentTimeMillis();
        for (Peer p : peers.values()) if (now - p.seen < PEER_TTL_MS) list.add(p);
        return list;
    }

    public String peerIpById(String id) {
        if (id == null || id.isEmpty()) return null;
        Peer p = peers.get(id);
        return (p != null && System.currentTimeMillis() - p.seen < PEER_TTL_MS) ? p.ip : null;
    }

    public String peerIpByName(String name) {
        if (name == null || name.isEmpty()) return null;
        long now = System.currentTimeMillis();
        Peer best = null;
        for (Peer p : peers.values()) {
            if (now - p.seen < PEER_TTL_MS && name.equals(p.name) && (best == null || p.seen > best.seen)) best = p;
        }
        return best != null ? best.ip : null;
    }

    public List<String> peerNames() {
        List<String> names = new ArrayList<>();
        for (Peer p : peerList()) names.add(p.name + " (" + p.ip + ")");
        Collections.sort(names);
        return names;
    }

    /** Says hello to one address and waits until it answers. Call off the main thread. */
    public boolean probe(String ip, long timeoutMs) {
        long end = System.currentTimeMillis() + timeoutMs;
        try {
            InetAddress target = InetAddress.getByName(ip);
            while (running && System.currentTimeMillis() < end) {
                for (Peer p : peerList()) if (p.ip.equals(ip)) return true;
                try { sendHello(target); } catch (IOException ignored) { }
                Thread.sleep(400);
            }
        } catch (Exception ignored) { }
        for (Peer p : peerList()) if (p.ip.equals(ip)) return true;
        return false;
    }

    public void send(String text) {
        if (text.isEmpty() || text.length() > 500_000) return;
        broadcast(CLIP, text, new byte[0]);
    }

    public void sendImage(String mime, byte[] data) {
        if (data.length == 0 || data.length > MAX_DATA) return;
        broadcast(IMAGE, mime, data);
    }

    private void broadcast(byte type, String text, byte[] data) {
        if (!running) return;
        ExecutorService exec = workers;
        if (exec == null || exec.isShutdown()) return;
        try {
            exec.execute(() -> {
                Map<String, InetSocketAddress> targets = new LinkedHashMap<>();
                String defId = defaultPeerId;
                java.util.Set<String> allowed = clipSyncAllowedIds;
                if (!defId.isEmpty()) {
                    if (allowed == null || allowed.contains(defId)) {
                        Peer defPeer = peers.get(defId);
                        if (defPeer != null && System.currentTimeMillis() - defPeer.seen < PEER_TTL_MS) {
                            targets.put(defPeer.ip, new InetSocketAddress(defPeer.ip, defPeer.port));
                        } else {
                            for (Map.Entry<String, String> e : knownIps.entrySet()) {
                                if (defId.equals(e.getValue())) {
                                    targets.put(e.getKey(), new InetSocketAddress(e.getKey(), port));
                                    break;
                                }
                            }
                        }
                    }
                } else {
                    for (Peer p : peerList()) {
                        if (allowed == null || allowed.contains(p.id)) {
                            targets.put(p.ip, new InetSocketAddress(p.ip, p.port));
                        }
                    }
                    if (allowed == null) {
                        for (String host : manualHosts) {
                            if (host == null) continue;
                            String h = host.trim();
                            if (!h.isEmpty()) targets.putIfAbsent(h, new InetSocketAddress(h, port));
                        }
                    }
                }
                for (InetSocketAddress target : targets.values()) {
                    if (!running || exec.isShutdown()) break;
                    try {
                        exec.execute(() -> {
                            try (Socket socket = new Socket()) {
                                socket.connect(target, 3000);
                                socket.setSoTimeout(10000);
                                byte[] packet = seal(keyForIp(target.getHostString()), type, deviceId, deviceName, port, text, data);
                                DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                                out.writeInt(packet.length);
                                out.write(packet);
                                out.flush();
                            } catch (Exception e) {
                                listener.onStatus("Send failed to " + target.getHostString() + ": " + e.getMessage());
                            }
                        });
                    } catch (java.util.concurrent.RejectedExecutionException ignored) { }
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) { }
    }

    private Message accept(Message m) {
        if (m == null || m.device.equals(deviceId)) return null;
        if (!fresh(m)) {
            listener.onStatus("Ignored " + m.name + ": check date and time on both devices");
            return null;
        }
        synchronized (seenIds) {
            if (seenIds.put(m.id, true) != null) return null;
        }
        return m;
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket socket = server.accept();
                ExecutorService exec = workers;
                String ip = socket.getInetAddress().getHostAddress();
                final java.util.concurrent.atomic.AtomicInteger perIp;
                final boolean accepted;
                synchronized (connectionsByIp) {
                    if (exec == null || exec.isShutdown() || openConnections.get() >= MAX_CONNECTIONS) {
                        perIp = null;
                        accepted = false;
                    } else {
                        java.util.concurrent.atomic.AtomicInteger cur = connectionsByIp.get(ip);
                        if (cur != null && cur.get() >= MAX_CONNECTIONS_PER_IP) {
                            perIp = null;
                            accepted = false;
                        } else {
                            if (cur == null) { cur = new java.util.concurrent.atomic.AtomicInteger(); connectionsByIp.put(ip, cur); }
                            cur.incrementAndGet();
                            openConnections.incrementAndGet();
                            perIp = cur;
                            accepted = true;
                        }
                    }
                }
                if (!accepted) {
                    socket.close();
                    continue;
                }
                try {
                    exec.execute(() -> {
                        try { receive(socket); }
                        finally {
                            synchronized (connectionsByIp) {
                                openConnections.decrementAndGet();
                                if (perIp.decrementAndGet() <= 0) connectionsByIp.remove(ip, perIp);
                            }
                        }
                    });
                } catch (java.util.concurrent.RejectedExecutionException e) {
                    synchronized (connectionsByIp) {
                        openConnections.decrementAndGet();
                        if (perIp.decrementAndGet() <= 0) connectionsByIp.remove(ip, perIp);
                    }
                    socket.close();
                }
            } catch (IOException e) {
                if (running) listener.onStatus("Receive error: " + e.getMessage());
            }
        }
    }

    private void receive(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(15000);
            DataInputStream in = new DataInputStream(s.getInputStream());
            int length = in.readInt();
            if (length <= 12 || length > MAX_PACKET) return;
            byte[] packet = readGrowing(in, length);
            Message m = accept(openAny(packet, length));
            if (m == null) return;
            String senderIp = s.getInetAddress().getHostAddress();
            if (m.type == CLIP) { remember(m, s.getInetAddress()); listener.onClip(m.name, m.text); }
            else if (m.type == IMAGE) { remember(m, s.getInetAddress()); listener.onImage(m.name, m.text, m.data); }
            else if (m.type == FILE) { remember(m, s.getInetAddress()); receiveFile(s, in, m, senderIp); }
            else if (m.type == FILE_RESUME) { remember(m, s.getInetAddress()); receiveFileResumable(s, in, m, senderIp); }
            else if (m.type == QUEUE) { remember(m, s.getInetAddress()); receiveQueue(m, senderIp); }
            else if (m.type == CANCEL) { remember(m, s.getInetAddress()); receiveCancel(m, senderIp); }
            else if (m.type == FORGET) { listener.onForgotten(m.device, m.name, senderIp); }
            else if (m.type == CLIP_SYNC) { remember(m, s.getInetAddress()); listener.onClipSyncChanged(m.device, m.name, senderIp, "1".equals(m.text)); }
            else if (m.type == BYE) { peers.remove(m.device); listener.onPeerOffline(m.device, m.name, senderIp); }
        } catch (IOException ignored) {
        }
    }

    // ---- files: header packet, then 1 MiB chunks, each AES-GCM sealed with a key made for this transfer ----

    private byte[] fileKey(String msgId) throws GeneralSecurityException {
        return fileKey(msgId, keyBytes);
    }

    private byte[] fileKey(String msgId, byte[] baseKey) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(baseKey, "HmacSHA256"));
        return mac.doFinal(("crossclip-file-v2" + msgId).getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] chunkNonce(long counter) {
        byte[] n = new byte[12];
        for (int i = 0; i < 8; i++) n[11 - i] = (byte) (counter >>> (8 * i));
        return n;
    }

    private static final java.util.Set<String> RESERVED_NAMES = new java.util.HashSet<>(java.util.Arrays.asList(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
    ));

    private static String stripTrailingDotsAndSpaces(String s) {
        int end = s.length();
        while (end > 0 && (s.charAt(end - 1) == '.' || s.charAt(end - 1) == ' ')) end--;
        return s.substring(0, end);
    }

    static String cleanName(String name) {
        String n = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1)
                .replaceAll("[\\p{Cntrl}:*?\"<>|]", "_").trim();
        n = stripTrailingDotsAndSpaces(n);
        if (n.length() > 120) n = stripTrailingDotsAndSpaces(n.substring(n.length() - 120).trim());
        while (n.getBytes(StandardCharsets.UTF_8).length > 200 && n.length() > 1) {
            n = stripTrailingDotsAndSpaces(n.substring(1).trim());
        }
        if (n.isEmpty() || n.equals(".") || n.equals("..")) return "file";
        int dot = n.indexOf('.');
        String stem = (dot >= 0 ? n.substring(0, dot) : n).trim().toUpperCase(Locale.ROOT);
        if (RESERVED_NAMES.contains(stem)) n = "_" + n;
        return n;
    }

    /**
     * Sanitizes a relative file path (e.g. "Photos/2026/a.jpg") while preserving safe subfolders.
     * Plain filenames produce the exact same result as {@link #cleanName(String)}.
     */
    static String cleanRelPath(String raw) {
        if (raw == null || raw.isEmpty()) return "file";
        String normalized = raw.replace('\\', '/');
        // Strip Windows drive prefix like "C:" if present
        if (normalized.length() >= 2 && Character.isLetter(normalized.charAt(0)) && normalized.charAt(1) == ':') {
            normalized = normalized.substring(2);
        }
        String[] parts = normalized.split("/");
        java.util.List<String> clean = new java.util.ArrayList<>();
        for (String p : parts) {
            String t = p.trim();
            if (t.isEmpty() || t.equals(".") || t.equals("..")) continue;
            clean.add(cleanName(t));
        }
        if (clean.isEmpty()) return "file";
        // Cap folder depth to prevent pathological nesting
        if (clean.size() > 16) {
            java.util.List<String> trimmed = new java.util.ArrayList<>();
            for (int i = clean.size() - 16; i < clean.size(); i++) trimmed.add(clean.get(i));
            clean = trimmed;
        }
        // Keep total UTF-8 length reasonable while always preserving the filename
        while (clean.size() > 1 && String.join("/", clean).getBytes(StandardCharsets.UTF_8).length > 480) {
            clean.remove(0);
        }
        return String.join("/", clean);
    }

    private void receiveQueue(Message m, String senderIp) {
        String[] lines = m.text.split("\n");
        String[] names = new String[Math.min(lines.length, 500)];
        long[] sizes = new long[names.length];
        int count = 0;
        for (String line : lines) {
            int tab = line.indexOf('\t');
            if (tab <= 0 || count >= names.length) continue;
            String rawName = line.substring(tab + 1);
            if (rawName.isEmpty()) continue;
            long sz;
            try { sz = Long.parseLong(line.substring(0, tab)); } catch (NumberFormatException e) { continue; }
            if (sz < 0) continue;
            sizes[count] = sz;
            names[count++] = cleanRelPath(rawName);
        }
        if (count == 0) return;
        listener.onQueue(m.device, m.name, senderIp, java.util.Arrays.copyOf(names, count), java.util.Arrays.copyOf(sizes, count));
    }

    /** Tells a device which files are coming, before the first one is sent. */
    public void sendQueue(String ip, String[] names, long[] sizes) {
        int targetPort = port;
        for (Peer p : peerList()) if (p.ip.equals(ip)) targetPort = p.port;
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < names.length && i < 500; i++) text.append(sizes[i]).append('\t').append(names[i]).append('\n');
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(ip, targetPort), 3000);
            socket.setSoTimeout(10000);
            byte[] packet = seal(keyForIp(ip), QUEUE, randomId(), deviceId, deviceName, port, text.toString(), new byte[0]);
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            out.writeInt(packet.length);
            out.write(packet);
            out.flush();
        } catch (Exception ignored) {
        }
    }

    private static String randomId() {
        byte[] idBytes = new byte[8];
        RANDOM.nextBytes(idBytes);
        return toHex(idBytes);
    }

    private void receiveCancel(Message m, String senderIp) {
        if ("ALL".equals(m.text)) {
            listener.onCancel(m.device, m.name, senderIp, null);
        } else if (m.text.startsWith("FILE\t")) {
            String name = cleanRelPath(m.text.substring(5));
            listener.onCancel(m.device, m.name, senderIp, name);
        }
    }

    /** Tells the other device to cancel one file (non-null name) or the whole transfer (null). Runs off the main thread. */
    public void sendCancel(String ip, String name) {
        if (!running || ip == null || ip.isEmpty()) return;
        String payload = name == null ? "ALL" : "FILE\t" + cleanRelPath(name);
        int targetPort = port;
        for (Peer p : peerList()) if (p.ip.equals(ip)) targetPort = p.port;
        int finalPort = targetPort;
        ExecutorService exec = workers;
        if (exec == null || exec.isShutdown()) return;
        try {
            exec.execute(() -> {
                try (Socket socket = new Socket()) {
                    socket.connect(new InetSocketAddress(ip, finalPort), 3000);
                    socket.setSoTimeout(5000);
                    byte[] packet = seal(keyForIp(ip), CANCEL, randomId(), deviceId, deviceName, port, payload, new byte[0]);
                    DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                    out.writeInt(packet.length);
                    out.write(packet);
                    out.flush();
                } catch (Exception ignored) {
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) { }
    }

    private void receiveFile(Socket socket, DataInputStream in, Message m, String senderIp) {
        long size = -1;
        String name = "file";
        OutputStream out = null;
        ActiveTransfer tx = null;
        boolean ok = false;
        boolean doneNotified = false;
        try {
            int tab = m.text.indexOf('\t');
            size = Long.parseLong(m.text.substring(0, tab));
            name = cleanRelPath(m.text.substring(tab + 1));
            if (size < 0) return;
            out = listener.openFile(m.device, m.name, senderIp, name, size);
            if (out == null) return;
            tx = new ActiveTransfer(name, socket);
            activeRecvs.put(out, tx);
            socket.setSoTimeout(30000);
            socket.setReceiveBufferSize(1 << 20);
            SecretKeySpec fk = new SecretKeySpec(fileKey(m.id, peerKeys.containsKey(m.device) ? peerKeys.get(m.device) : keyBytes), "AES");
            long counter = 0, got = 0;
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            byte[] buffer = new byte[CHUNK + 16];
            while (true) {
                if (tx.cancelled) throw new IOException("cancelled");
                int length = in.readInt();
                if (length == 0) break;
                if (length < 16 || length > CHUNK + 16) throw new IOException("bad chunk");
                in.readFully(buffer, 0, length);
                cipher.init(Cipher.DECRYPT_MODE, fk, new GCMParameterSpec(128, chunkNonce(counter++)));
                byte[] plain = cipher.doFinal(buffer, 0, length);
                if (tx.cancelled) throw new IOException("cancelled");
                out.write(plain);
                got += plain.length;
                if (got > size) throw new IOException("too much data");
                listener.fileProgress(m.name, name, got, size, out);
            }
            if (!tx.cancelled && got == size) {
                out.flush();
                ok = !tx.cancelled;
            }
            // Close/commit file BEFORE sending ACK byte so sender never sees success if commit fails
            activeRecvs.remove(out);
            doneNotified = true;
            boolean finalOk = listener.fileDoneAndConfirm(m.name, name, size, ok && !tx.cancelled, out);
            socket.getOutputStream().write(finalOk ? 1 : 0);
            socket.getOutputStream().flush();
        } catch (Exception e) {
            if (tx == null || !tx.cancelled) listener.onStatus("File receive failed: " + e.getMessage());
        } finally {
            if (out != null) activeRecvs.remove(out);
            if (out != null && !doneNotified) {
                boolean finalOk = ok && (tx == null || !tx.cancelled);
                listener.fileDone(m.name, name, size, finalOk, out);
            }
        }
    }

    private void receiveFileResumable(Socket socket, DataInputStream in, Message m, String senderIp) {
        long size = -1, got = 0;
        String name = "file", fp = "";
        OutputStream out = null;
        ActiveTransfer tx = null;
        boolean ok = false;
        boolean doneNotified = false;
        try {
            String[] hdr = m.text.split("\t", 3);
            if (hdr.length < 2) return;
            size = Long.parseLong(hdr[0]);
            name = cleanRelPath(hdr[1]);
            fp = hdr.length >= 3 ? hdr[2] : "";
            if (size < 0) return;
            Listener.ResumeHandle handle = listener.openFileResumable(m.device, m.name, senderIp, name, size, fp);
            DataOutputStream reply = new DataOutputStream(socket.getOutputStream());
            if (handle == null || handle.stream == null) {
                reply.writeLong(-1L);
                reply.flush();
                return;
            }
            out = handle.stream;
            got = Math.max(0L, Math.min(handle.offset, size));
            tx = new ActiveTransfer(name, socket);
            activeRecvs.put(out, tx);
            socket.setSoTimeout(30000);
            socket.setReceiveBufferSize(1 << 20);
            reply.writeLong(got);
            reply.flush();
            if (got > 0) listener.fileProgress(m.name, name, got, size, out);
            SecretKeySpec fk = new SecretKeySpec(fileKey(m.id, peerKeys.containsKey(m.device) ? peerKeys.get(m.device) : keyBytes), "AES");
            long counter = 0;
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            byte[] buffer = new byte[CHUNK + 16];
            while (true) {
                if (tx.cancelled) throw new IOException("cancelled");
                int length = in.readInt();
                if (length == 0) break;
                if (length < 16 || length > CHUNK + 16) throw new IOException("bad chunk");
                in.readFully(buffer, 0, length);
                cipher.init(Cipher.DECRYPT_MODE, fk, new GCMParameterSpec(128, chunkNonce(counter++)));
                byte[] plain = cipher.doFinal(buffer, 0, length);
                if (tx.cancelled) throw new IOException("cancelled");
                out.write(plain);
                got += plain.length;
                if (got > size) throw new IOException("too much data");
                listener.fileProgress(m.name, name, got, size, out);
            }
            if (!tx.cancelled && got == size) {
                out.flush();
                ok = !tx.cancelled;
            }
            activeRecvs.remove(out);
            doneNotified = true;
            boolean finalOk = listener.fileDoneResumable(m.name, name, size, got, ok && !tx.cancelled, tx.cancelled, out);
            socket.getOutputStream().write(finalOk ? 1 : 0);
            socket.getOutputStream().flush();
        } catch (Exception e) {
            if (tx == null || !tx.cancelled) listener.onStatus("File receive failed: " + e.getMessage());
        } finally {
            if (out != null) activeRecvs.remove(out);
            if (out != null && !doneNotified) {
                boolean cancelled = tx != null && tx.cancelled;
                boolean finalOk = ok && !cancelled;
                listener.fileDoneResumable(m.name, name, size, got, finalOk, cancelled, out);
            }
        }
    }

    public interface Progress { void onProgress(long done, long total); }

    /** Sends one file using the resumable FILE_RESUME protocol (falls back to offset 0 when no .part exists). */
    public boolean sendFileResumable(String ip, String name, long size, String fingerprint, InputStream src, Progress progress) {
        int targetPort = port;
        for (Peer p : peerList()) if (p.ip.equals(ip)) targetPort = p.port;
        ActiveTransfer tx = null;
        try (Socket socket = new Socket()) {
            String clean = cleanRelPath(name);
            tx = new ActiveTransfer(clean, socket);
            activeSends.add(tx);
            socket.setSendBufferSize(1 << 20);
            socket.connect(new InetSocketAddress(ip, targetPort), 4000);
            socket.setSoTimeout(60000);
            byte[] idBytes = new byte[8];
            RANDOM.nextBytes(idBytes);
            String msgId = toHex(idBytes);
            String fp = fingerprint == null ? "" : fingerprint;
            byte[] header = seal(keyForIp(ip), FILE_RESUME, msgId, deviceId, deviceName, port, size + "\t" + clean + "\t" + fp, new byte[0]);
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), 1 << 16));
            out.writeInt(header.length);
            out.write(header);
            out.flush();
            DataInputStream in = new DataInputStream(socket.getInputStream());
            long offset = in.readLong();
            if (offset < 0 || offset > size) return false;
            long skipped = 0;
            while (skipped < offset) {
                if (tx.cancelled) throw new IOException("cancelled");
                long s = src.skip(offset - skipped);
                if (s > 0) skipped += s;
                else {
                    int b = src.read();
                    if (b < 0) throw new java.io.EOFException("source shorter than resume offset");
                    skipped++;
                }
            }
            if (progress != null && offset > 0 && !tx.cancelled) progress.onProgress(offset, size);
            SecretKeySpec fk = new SecretKeySpec(fileKey(msgId, keyForIp(ip)), "AES");
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            byte[] block = new byte[CHUNK];
            long counter = 0, sent = offset;
            while (true) {
                if (tx.cancelled) throw new IOException("cancelled");
                int filled = 0;
                while (filled < CHUNK) {
                    int n = src.read(block, filled, CHUNK - filled);
                    if (n < 0) break;
                    filled += n;
                }
                if (filled == 0) break;
                if (tx.cancelled) throw new IOException("cancelled");
                cipher.init(Cipher.ENCRYPT_MODE, fk, new GCMParameterSpec(128, chunkNonce(counter++)));
                byte[] sealed = cipher.doFinal(block, 0, filled);
                out.writeInt(sealed.length);
                out.write(sealed);
                sent += filled;
                if (progress != null && !tx.cancelled) progress.onProgress(sent, size);
                if (filled < CHUNK) break;
            }
            if (tx.cancelled) throw new IOException("cancelled");
            out.writeInt(0);
            out.flush();
            return !tx.cancelled && in.read() == 1 && !tx.cancelled;
        } catch (Exception e) {
            if (tx == null || !tx.cancelled) listener.onStatus("File send failed: " + e.getMessage());
            return false;
        } finally {
            if (tx != null) activeSends.remove(tx);
        }
    }

    /** Sends one file to a device and waits for its confirmation. Call off the main thread. */
    public boolean sendFile(String ip, String name, long size, InputStream src, Progress progress) {
        int targetPort = port;
        for (Peer p : peerList()) if (p.ip.equals(ip)) targetPort = p.port;
        ActiveTransfer tx = null;
        try (Socket socket = new Socket()) {
            String clean = cleanRelPath(name);
            tx = new ActiveTransfer(clean, socket);
            activeSends.add(tx);
            socket.setSendBufferSize(1 << 20);
            socket.connect(new InetSocketAddress(ip, targetPort), 4000);
            socket.setSoTimeout(60000);
            byte[] idBytes = new byte[8];
            RANDOM.nextBytes(idBytes);
            String msgId = toHex(idBytes);
            byte[] header = seal(keyForIp(ip), FILE, msgId, deviceId, deviceName, port, size + "\t" + clean, new byte[0]);
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), 1 << 16));
            out.writeInt(header.length);
            out.write(header);
            SecretKeySpec fk = new SecretKeySpec(fileKey(msgId, keyForIp(ip)), "AES");
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            byte[] block = new byte[CHUNK];
            long counter = 0, sent = 0;
            while (true) {
                if (tx.cancelled) throw new IOException("cancelled");
                int filled = 0;
                while (filled < CHUNK) {
                    int n = src.read(block, filled, CHUNK - filled);
                    if (n < 0) break;
                    filled += n;
                }
                if (filled == 0) break;
                if (tx.cancelled) throw new IOException("cancelled");
                cipher.init(Cipher.ENCRYPT_MODE, fk, new GCMParameterSpec(128, chunkNonce(counter++)));
                byte[] sealed = cipher.doFinal(block, 0, filled);
                out.writeInt(sealed.length);
                out.write(sealed);
                sent += filled;
                if (progress != null && !tx.cancelled) progress.onProgress(sent, size);
                if (filled < CHUNK) break;
            }
            if (tx.cancelled) throw new IOException("cancelled");
            out.writeInt(0);
            out.flush();
            return !tx.cancelled && socket.getInputStream().read() == 1 && !tx.cancelled;
        } catch (Exception e) {
            if (tx == null || !tx.cancelled) listener.onStatus("File send failed: " + e.getMessage());
            return false;
        } finally {
            if (tx != null) activeSends.remove(tx);
        }
    }

    /**
     * A live, two way channel to one device (remote control, camera). It starts with a normal sealed header
     * packet; after that both sides send records (u32 length + AES-GCM) with their own key per direction.
     */
    public static final class Session implements java.io.Closeable {
        private final Socket socket;
        private final DataInputStream in;
        private final DataOutputStream out;
        private final SecretKeySpec sendKey, receiveKey;
        private long sendCounter, receiveCounter;

        private Session(Socket socket, byte[] c2s, byte[] s2c) throws IOException {
            this.socket = socket;
            in = new DataInputStream(new java.io.BufferedInputStream(socket.getInputStream()));
            out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), 1 << 16));
            sendKey = new SecretKeySpec(c2s, "AES");
            receiveKey = new SecretKeySpec(s2c, "AES");
        }

        public synchronized void send(byte type, byte[] body) throws IOException {
            try {
                byte[] plain = new byte[body.length + 1];
                plain[0] = type;
                System.arraycopy(body, 0, plain, 1, body.length);
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, sendKey, new GCMParameterSpec(128, chunkNonce(sendCounter++)));
                byte[] sealed = cipher.doFinal(plain);
                out.writeInt(sealed.length);
                out.write(sealed);
                out.flush();
            } catch (GeneralSecurityException e) {
                throw new IOException(e);
            }
        }

        /** The next record: first byte is the type. Blocks; call from one thread only. */
        public byte[] receive() throws IOException {
            try {
                int length = in.readInt();
                if (length <= 16 || length > MAX_PACKET) throw new IOException("bad record");
                byte[] sealed = readGrowing(in, length);
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, receiveKey, new GCMParameterSpec(128, chunkNonce(receiveCounter++)));
                return cipher.doFinal(sealed, 0, length);
            } catch (GeneralSecurityException e) {
                throw new IOException(e);
            }
        }

        @Override
        public void close() {
            try { socket.close(); } catch (IOException ignored) { }
        }
    }

    /** Opens a live channel of the given kind ("input" or "camera"). Call off the main thread. */
    public Session openSession(String ip, String kind) throws IOException {
        int targetPort = port;
        for (Peer p : peerList()) if (p.ip.equals(ip)) targetPort = p.port;
        Socket socket = new Socket();
        try {
            socket.setTcpNoDelay(true);
            socket.connect(new InetSocketAddress(ip, targetPort), 4000);
            socket.setSoTimeout(90000);
            String msgId = randomId();
            byte[] base = keyForIp(ip);
            byte[] header = seal(base, SESSION, msgId, deviceId, deviceName, port, kind, new byte[0]);
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            out.writeInt(header.length);
            out.write(header);
            out.flush();
            return new Session(socket, sessionKey(base, "c2s", msgId), sessionKey(base, "s2c", msgId));
        } catch (GeneralSecurityException e) {
            socket.close();
            throw new IOException(e);
        } catch (IOException e) {
            socket.close();
            throw e;
        }
    }

    private static byte[] sessionKey(byte[] base, String direction, String msgId) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(base, "HmacSHA256"));
        return mac.doFinal(("crossclip-session-" + direction + msgId).getBytes(StandardCharsets.UTF_8));
    }

    private void udpLoop() {
        byte[] buffer = new byte[2048];
        while (running) {
            try {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                udp.receive(packet);
                Message m = openAny(packet.getData(), packet.getLength());
                if (m == null || m.type != HELLO || m.device.equals(deviceId) || !fresh(m)) continue;
                Peer old = peers.get(m.device);
                remember(m, packet.getAddress());
                if (old == null || (System.currentTimeMillis() - old.seen) > PEER_TTL_MS) { // answer directly, in case our broadcast does not reach them
                    sendHello(packet.getAddress());
                    listener.onStatus("Connected: " + m.name);
                }
            } catch (IOException e) {
                if (running) listener.onStatus("Discovery error: " + e.getMessage());
            }
        }
    }

    private void remember(Message m, InetAddress address) {
        Peer p = new Peer(m.device, m.name, address, m.port);
        knownIps.put(p.ip, p.id);
        Peer old = peers.put(m.device, p);
        if (old == null || !old.ip.equals(p.ip) || !old.name.equals(p.name)) listener.onPeer(p.id, p.name, p.ip);
    }

    private void announce() {
        for (InetAddress target : broadcastTargets(manualHosts)) {
            try { sendHello(target); } catch (IOException ignored) { }
        }
    }

    private void sendHello(InetAddress target) throws IOException {
        try {
            byte[] k = keyForIp(target.getHostAddress());
            byte[] packet = seal(k, HELLO, deviceId, deviceName, port, "", new byte[0]);
            udp.send(new DatagramPacket(packet, packet.length, target, port));
            if (k == keyBytes) {
                // Address unknown (broadcast or first contact): also say hello once under every paired device's own key,
                // each device can only open the one made for it. Without this two paired devices never find each other.
                for (byte[] pk : peerKeys.values()) {
                    byte[] extra = seal(pk, HELLO, deviceId, deviceName, port, "", new byte[0]);
                    udp.send(new DatagramPacket(extra, extra.length, target, port));
                }
            }
        } catch (GeneralSecurityException e) {
            throw new IOException(e);
        }
    }
}
