import helium314.keyboard.cross.LearnedWords;
import helium314.keyboard.cross.SyncCore;
import java.io.File;
import java.util.Collections;

/** Run by tests/run.sh: talks to the Python implementation over localhost. */
public class InteropTest {
    public static void main(String[] args) throws Exception {
        LearnedWords w = new LearnedWords();
        for (int i = 0; i < 3; i++) { w.learn(null, "kya"); w.learn("kya", "kar"); w.learn("kar", "rahe"); }
        w.learn("kya", "karna"); w.learn("kya", "karna");
        w.learn(null, "typo"); w.learn(null, "1234");
        check(w.suggest("kya", "", 3).equals(java.util.Arrays.asList("kar", "karna")), "next word");
        check(w.suggest(null, "ka", 3).get(0).equals("kar"), "prefix");
        check(w.suggest(null, "ty", 3).isEmpty() && w.suggest(null, "12", 3).isEmpty(), "single typo / digits");
        File f = File.createTempFile("words", ".tsv");
        f.deleteOnExit();
        w.save(f);
        LearnedWords again = new LearnedWords();
        again.load(f);
        check(again.suggest("kar", "r", 3).equals(Collections.singletonList("rahe")), "reload");

        java.util.concurrent.LinkedBlockingQueue<String> got = new java.util.concurrent.LinkedBlockingQueue<>();
        java.util.concurrent.LinkedBlockingQueue<String> gotEvents = new java.util.concurrent.LinkedBlockingQueue<>();
        int port = Integer.parseInt(args[1]);
        java.util.Map<String, java.io.ByteArrayOutputStream> files = new java.util.concurrent.ConcurrentHashMap<>();
        java.util.Map<String, Boolean> fileOk = new java.util.concurrent.ConcurrentHashMap<>();
        byte[] key = SyncCore.newKey();
        java.util.concurrent.atomic.AtomicBoolean paired = new java.util.concurrent.atomic.AtomicBoolean();
        SyncCore.PairHost host = new SyncCore.PairHost(args[0], key, "java-device", "Java phone", port, port + 10,
                new SyncCore.PairListener() {
            public void onPaired(String name, String ip) { paired.set(true); }
            public void onLocked() { System.out.println("java: pairing locked"); }
        });
        host.start();
        SyncCore core = new SyncCore(key, "java-device", "Java phone", port,
                Collections.emptyList(), new SyncCore.Listener() {
            public void onClip(String from, String text) { got.add(text); }
            public void onImage(String from, String mime, byte[] data) { got.add("image:" + mime + ":" + data.length); }
            public void onPeer(String id, String name, String ip) { }
            public java.io.OutputStream openFile(String from, String name, long size) { files.put(name, new java.io.ByteArrayOutputStream()); return files.get(name); }
            public void fileDone(String from, String name, long size, boolean ok, java.io.OutputStream s) { fileOk.put(name, ok); }
            public void onStatus(String s) { System.out.println("java status: " + s); }
            public void onQueue(String fromId, String fromName, String fromIp, String[] names, long[] sizes) {
                if (names.length == 1) gotEvents.add("queue:" + fromId + ":" + fromIp + ":" + names[0] + ":" + sizes[0]);
            }
            public void onCancel(String fromId, String fromName, String fromIp, String name) {
                gotEvents.add("cancel:" + fromId + ":" + fromIp + ":" + (name == null ? "ALL" : name));
            }
        });
        int exitCode = 1;
        try {
            core.start();
            // Concurrent TCP receive threads can deliver initial text and image in either order
            String a = got.poll(15, java.util.concurrent.TimeUnit.SECONDS);
            String b = got.poll(15, java.util.concurrent.TimeUnit.SECONDS);
            check(a != null && b != null, "receive initial messages: " + a + ", " + b);
            String first = a.startsWith("from python") ? a : b;
            String image = a.startsWith("image:") ? a : b;
            check(first.startsWith("from python"), "receive: " + first);
            check("image:image/png:300000".equals(image), "receive image: " + image);
            core.send("reply: नमस्ते 👋\nline two");
            byte[] picture = new byte[200000];
            new java.util.Random(1).nextBytes(picture);
            core.sendImage("image/png", picture);
            Thread.sleep(3000);
            check(paired.get(), "pairing happened");
            byte[] big = new byte[5_500_000];
            new java.util.Random(7).nextBytes(big);
            boolean sentOk = core.sendFile("127.0.0.1", "from-java.bin", big.length, new java.io.ByteArrayInputStream(big), null);
            check(sentOk, "java sends file");
            Thread.sleep(500);
            check(files.get("incoming.bin") != null && java.util.Arrays.equals(files.get("incoming.bin").toByteArray(), pyFile()) && Boolean.TRUE.equals(fileOk.get("incoming.bin")), "java received python file");
            core.sendQueue("127.0.0.1", new String[]{"jqueued.bin"}, new long[]{5678L});
            core.sendCancel("127.0.0.1", "jqueued.bin");
            core.sendCancel("127.0.0.1", null);
            // Concurrent TCP receive threads can deliver these 3 events in any order
            java.util.Set<String> evs = new java.util.HashSet<>();
            for (int i = 0; i < 3; i++) {
                String ev = gotEvents.poll(10, java.util.concurrent.TimeUnit.SECONDS);
                check(ev != null, "missing event #" + (i + 1) + ", got: " + evs);
                evs.add(ev);
            }
            check(evs.contains("queue:py-device:127.0.0.1:queued.bin:1234"), "java received queue: " + evs);
            check(evs.contains("cancel:py-device:127.0.0.1:queued.bin"), "java received file cancel: " + evs);
            check(evs.contains("cancel:py-device:127.0.0.1:ALL"), "java received cancel all: " + evs);
            System.out.println("JAVA OK");
            exitCode = 0;
        } catch (Throwable t) {
            t.printStackTrace();
        } finally {
            host.stop();
            core.stop();
            System.exit(exitCode);
        }
    }
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    static byte[] pyFile() {
        byte[] b = new byte[3_300_000];
        for (int i = 0; i < b.length; i++) b[i] = (byte) (i * 31 + 7);
        return b;
    }
}
