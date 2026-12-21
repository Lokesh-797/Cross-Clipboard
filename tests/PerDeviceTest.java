import helium314.keyboard.cross.SyncCore;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Per-device keys (what real pairing produces): the two sides have DIFFERENT group keys, only the peer key is shared. */
public class PerDeviceTest {
    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(args[0]);
        byte[] shared = SyncCore.fromHex(args[1]);
        Map<String, ByteArrayOutputStream> files = new ConcurrentHashMap<>();
        Map<String, Boolean> ok = new ConcurrentHashMap<>();
        SyncCore core = new SyncCore(SyncCore.newKey(), "java-device", "Java phone", port, Collections.emptyList(), new SyncCore.Listener() {
            public void onClip(String from, String text) { }
            public void onImage(String from, String mime, byte[] data) { }
            public void onPeer(String id, String name, String ip) { }
            public java.io.OutputStream openFile(String from, String name, long size) { files.put(name, new ByteArrayOutputStream()); return files.get(name); }
            public void fileDone(String from, String name, long size, boolean good, java.io.OutputStream s) { ok.put(name, good); }
            public void onStatus(String s) { System.out.println("java status: " + s); }
        });
        int exit = 1;
        try {
            core.setPeerKey("py-device", shared);
            core.rememberAddress("py-device", "127.0.0.1");
            core.start();
            Thread.sleep(7000);
            byte[] data = new byte[2_000_000];
            new java.util.Random(3).nextBytes(data);
            check(core.sendFile("127.0.0.1", "sub/dir/from-java.bin", data.length, new ByteArrayInputStream(data), null), "java sends with peer key");
            Thread.sleep(10000);
            byte[] py = new byte[1_500_000];
            for (int i = 0; i < py.length; i++) py[i] = (byte) (i * 13 + 5);
            ByteArrayOutputStream got = files.get("sub/dir/from-py.bin");
            check(got != null && java.util.Arrays.equals(got.toByteArray(), py) && Boolean.TRUE.equals(ok.get("sub/dir/from-py.bin")), "java received python file with peer key: " + files.keySet() + ok);
            System.out.println("JAVA PERDEVICE OK");
            exit = 0;
        } catch (Throwable t) {
            t.printStackTrace();
        } finally {
            core.stop();
            System.exit(exit);
        }
    }
    static void check(boolean good, String what) { if (!good) throw new AssertionError(what); }
}
