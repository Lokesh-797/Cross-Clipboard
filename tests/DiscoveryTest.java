import helium314.keyboard.cross.SyncCore;
import java.util.Arrays;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Two paired devices (per-device key only, different group keys, NO remembered address) must find each other. */
public class DiscoveryTest {
    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(args[0]);
        byte[] shared = SyncCore.fromHex(args[1]);
        LinkedBlockingQueue<String> peers = new LinkedBlockingQueue<>();
        SyncCore core = new SyncCore(SyncCore.newKey(), "java-device", "Java phone", port, Arrays.asList("127.0.0.2"), new SyncCore.Listener() {
            public void onClip(String from, String text) { }
            public void onImage(String from, String mime, byte[] data) { }
            public void onPeer(String id, String name, String ip) { peers.add(id + "@" + ip); }
            public java.io.OutputStream openFile(String from, String name, long size) { return null; }
            public void fileDone(String from, String name, long size, boolean ok, java.io.OutputStream s) { }
            public void onStatus(String s) { System.out.println("java status: " + s); }
        });
        int exit = 1;
        try {
            core.setPeerKey("py-device", shared);
            core.start();
            String p = peers.poll(40, TimeUnit.SECONDS);
            if (p == null || !p.startsWith("py-device@")) throw new AssertionError("java never saw the python device: " + p);
            System.out.println("JAVA DISCOVERY OK " + p);
            Thread.sleep(6000);
            exit = 0;
        } catch (Throwable t) { t.printStackTrace(); }
        finally { core.stop(); System.exit(exit); }
    }
}
