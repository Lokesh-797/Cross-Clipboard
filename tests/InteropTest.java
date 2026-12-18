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
        w.save(f);
        LearnedWords again = new LearnedWords();
        again.load(f);
        check(again.suggest("kar", "r", 3).equals(Collections.singletonList("rahe")), "reload");

        java.util.concurrent.LinkedBlockingQueue<String> got = new java.util.concurrent.LinkedBlockingQueue<>();
        int port = Integer.parseInt(args[1]);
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
            public void onStatus(String s) { System.out.println("java status: " + s); }
        });
        core.start();
        String first = got.poll(15, java.util.concurrent.TimeUnit.SECONDS);
        check(first != null && first.startsWith("from python"), "receive: " + first);
        String image = got.poll(15, java.util.concurrent.TimeUnit.SECONDS);
        check("image:image/png:300000".equals(image), "receive image: " + image);
        core.send("reply: नमस्ते 👋\nline two");
        byte[] picture = new byte[200000];
        new java.util.Random(1).nextBytes(picture);
        core.sendImage("image/png", picture);
        Thread.sleep(3000);
        check(paired.get(), "pairing happened");
        host.stop();
        core.stop();
        System.out.println("JAVA OK");
        System.exit(0);
    }
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }
}
