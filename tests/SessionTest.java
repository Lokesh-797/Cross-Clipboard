import helium314.keyboard.cross.SyncCore;
import java.nio.charset.StandardCharsets;
import java.util.Collections;

/** The phone side of a live session (remote control / camera) against the Python implementation. */
public class SessionTest {
    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(args[0]);
        SyncCore core = new SyncCore(SyncCore.fromHex(args[1]), "java-device", "Java phone", port,
                Collections.emptyList(), new SyncCore.Listener() {
            public void onClip(String from, String text) { }
            public void onImage(String from, String mime, byte[] data) { }
            public void onPeer(String id, String name, String ip) { }
            public java.io.OutputStream openFile(String from, String name, long size) { return null; }
            public void fileDone(String from, String name, long size, boolean ok, java.io.OutputStream s) { }
            public void onStatus(String s) { }
        });
        try (SyncCore.Session session = core.openSession("127.0.0.1", "input")) {
            byte[] hello = session.receive();
            check(hello[0] == 1 && "ok".equals(text(hello)), "greeting");
            for (int i = 0; i < 50; i++) session.send((byte) 1, ("m " + i + " 0").getBytes(StandardCharsets.UTF_8));
            session.send((byte) 2, new byte[2_000_000]);
            session.send((byte) 1, "done".getBytes(StandardCharsets.UTF_8));
            check("got 52 2000000".equals(text(session.receive())), "records");
        }
        System.out.println("JAVA SESSION OK");
        System.exit(0);
    }

    private static String text(byte[] record) {
        return new String(record, 1, record.length - 1, StandardCharsets.UTF_8);
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
}
