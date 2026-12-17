// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross;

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
 * LAN clipboard protocol, shared with windows/crossclip.py. Plain Java so it can be tested on a PC.
 * Packet = nonce(12) + AES-256-GCM(message). The key comes from the pairing code.
 * UDP carries "hello" for discovery, TCP (u32 length + packet) carries clipboard text.
 */
public final class SyncCore {
    public static final int PORT = 47821;
    private static final int MAX_PACKET = 2 * 1024 * 1024;
    private static final long MAX_AGE_MS = 15 * 60 * 1000;
    private static final long PEER_TTL_MS = 60 * 1000;
    private static final byte HELLO = 1, CLIP = 2;

    public interface Listener {
        void onClip(String fromName, String text);
        void onStatus(String status);
    }

    private static final class Peer {
        final String name;
        final InetSocketAddress address;
        final long seen = System.currentTimeMillis();
        Peer(String name, InetSocketAddress address) { this.name = name; this.address = address; }
    }

    private static final class Message {
        byte type; long time; String id; String device; String name; int port; String text;
    }

    private final SecretKeySpec key;
    private final String deviceId;
    private final String deviceName;
    private final int port;
    private final List<String> manualHosts;
    private final Listener listener;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Peer> peers = new ConcurrentHashMap<>();
    private final Map<String, Boolean> seenIds = new LinkedHashMap<String, Boolean>() {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Boolean> e) { return size() > 500; }
    };
    private ServerSocket server;
    private DatagramSocket udp;
    private ExecutorService workers;
    private ScheduledExecutorService timer;
    private volatile boolean running;

    public SyncCore(String pairingCode, String deviceId, String deviceName, int port,
                    List<String> manualHosts, Listener listener) throws GeneralSecurityException {
        this.key = new SecretKeySpec(deriveKey(pairingCode), "AES");
        this.deviceId = deviceId;
        this.deviceName = deviceName;
        this.port = port;
        this.manualHosts = manualHosts;
        this.listener = listener;
    }

    public static String normalizeCode(String code) {
        return code.toUpperCase(java.util.Locale.ROOT).replaceAll("[^A-Z0-9]", "");
    }

    /** PBKDF2-HMAC-SHA256, one block; written out because older Android lacks the factory. */
    static byte[] deriveKey(String code) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(normalizeCode(code).getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        mac.update("crossclip-v1".getBytes(StandardCharsets.UTF_8));
        byte[] u = mac.doFinal(new byte[] {0, 0, 0, 1});
        byte[] out = u.clone();
        for (int i = 1; i < 100_000; i++) {
            u = mac.doFinal(u);
            for (int j = 0; j < out.length; j++) out[j] ^= u[j];
        }
        return out;
    }

    public synchronized void start() throws IOException {
        if (running) return;
        server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(port));
        udp = new DatagramSocket(null);
        udp.setReuseAddress(true);
        udp.bind(new InetSocketAddress(port));
        udp.setBroadcast(true);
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
        peers.clear();
    }

    public List<String> peerNames() {
        List<String> names = new ArrayList<>();
        long now = System.currentTimeMillis();
        for (Peer p : peers.values())
            if (now - p.seen < PEER_TTL_MS) names.add(p.name + " (" + p.address.getAddress().getHostAddress() + ")");
        Collections.sort(names);
        return names;
    }

    /** Sends text to every discovered device and every manually entered address. */
    public void send(String text) {
        if (!running || text.isEmpty() || text.length() > 500_000) return;
        workers.execute(() -> {
            Map<String, InetSocketAddress> targets = new LinkedHashMap<>();
            long now = System.currentTimeMillis();
            for (Peer p : peers.values())
                if (now - p.seen < PEER_TTL_MS) targets.put(p.address.getAddress().getHostAddress() + ":" + p.address.getPort(), p.address);
            for (String host : manualHosts) targets.putIfAbsent(host + ":" + port, new InetSocketAddress(host, port));
            for (InetSocketAddress target : targets.values()) {
                workers.execute(() -> {
                    try (Socket socket = new Socket()) {
                        socket.connect(target, 3000);
                        byte[] packet = seal(CLIP, text);
                        DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                        out.writeInt(packet.length);
                        out.write(packet);
                        out.flush();
                    } catch (Exception e) {
                        listener.onStatus("Send failed to " + target.getHostString() + ": " + e.getMessage());
                    }
                });
            }
        });
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket socket = server.accept();
                workers.execute(() -> receive(socket));
            } catch (IOException e) {
                if (running) listener.onStatus("Receive error: " + e.getMessage());
            }
        }
    }

    private void receive(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(5000);
            DataInputStream in = new DataInputStream(s.getInputStream());
            int length = in.readInt();
            if (length <= 12 || length > MAX_PACKET) return;
            byte[] packet = new byte[length];
            in.readFully(packet);
            Message m = open(packet, length);
            if (m != null && m.type == CLIP) {
                remember(m, s.getInetAddress());
                listener.onClip(m.name, m.text);
            }
        } catch (IOException ignored) {
        }
    }

    private void udpLoop() {
        byte[] buffer = new byte[2048];
        while (running) {
            try {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                udp.receive(packet);
                Message m = open(packet.getData(), packet.getLength());
                if (m == null || m.type != HELLO) continue;
                boolean isNew = !peers.containsKey(m.device);
                remember(m, packet.getAddress());
                if (isNew) { // answer directly, in case our broadcast does not reach them
                    sendHello(packet.getAddress());
                    listener.onStatus("Connected: " + m.name);
                }
            } catch (IOException e) {
                if (running) listener.onStatus("Discovery error: " + e.getMessage());
            }
        }
    }

    private void remember(Message m, InetAddress address) {
        peers.put(m.device, new Peer(m.name, new InetSocketAddress(address, m.port)));
    }

    private void announce() {
        try {
            List<InetAddress> targets = new ArrayList<>();
            targets.add(InetAddress.getByName("255.255.255.255"));
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback()) continue;
                for (InterfaceAddress a : nif.getInterfaceAddresses())
                    if (a.getBroadcast() != null) targets.add(a.getBroadcast());
            }
            for (String host : manualHosts) targets.add(InetAddress.getByName(host));
            for (InetAddress target : targets) {
                try { sendHello(target); } catch (IOException ignored) { }
            }
        } catch (Exception e) {
            listener.onStatus("Discovery error: " + e.getMessage());
        }
    }

    private void sendHello(InetAddress target) throws IOException {
        try {
            byte[] packet = seal(HELLO, "");
            udp.send(new DatagramPacket(packet, packet.length, target, port));
        } catch (GeneralSecurityException e) {
            throw new IOException(e);
        }
    }

    private static void writeString(DataOutputStream out, String s) throws IOException {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static String readString(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > MAX_PACKET) throw new IOException("bad length");
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private byte[] seal(byte type, String text) throws IOException, GeneralSecurityException {
        ByteArrayOutputStream plain = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(plain);
        byte[] id = new byte[8];
        random.nextBytes(id);
        out.writeByte(type);
        out.writeLong(System.currentTimeMillis());
        writeString(out, new java.math.BigInteger(1, id).toString(16));
        writeString(out, deviceId);
        writeString(out, deviceName);
        out.writeShort(port);
        writeString(out, text);
        byte[] nonce = new byte[12];
        random.nextBytes(nonce);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
        byte[] body = cipher.doFinal(plain.toByteArray());
        byte[] packet = new byte[12 + body.length];
        System.arraycopy(nonce, 0, packet, 0, 12);
        System.arraycopy(body, 0, packet, 12, body.length);
        return packet;
    }

    /** Returns null for a wrong code, our own packets, old or repeated messages. */
    private Message open(byte[] packet, int length) {
        if (length <= 28) return null;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, packet, 0, 12));
            DataInputStream in = new DataInputStream(new java.io.ByteArrayInputStream(cipher.doFinal(packet, 12, length - 12)));
            Message m = new Message();
            m.type = in.readByte();
            m.time = in.readLong();
            m.id = readString(in);
            m.device = readString(in);
            m.name = readString(in);
            m.port = in.readUnsignedShort();
            m.text = readString(in);
            if (m.device.equals(deviceId)) return null;
            if (Math.abs(System.currentTimeMillis() - m.time) > MAX_AGE_MS) {
                listener.onStatus("Ignored " + m.name + ": check date and time on both devices");
                return null;
            }
            synchronized (seenIds) {
                if (seenIds.put(m.id, true) != null) return null;
            }
            return m;
        } catch (GeneralSecurityException | IOException e) {
            return null;
        }
    }
}
