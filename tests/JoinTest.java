import helium314.keyboard.cross.SyncCore;
import java.util.Arrays;

/** Java phone joins a Python PC host with SPAKE2 (must NOT fall back to legacy pairing). */
public class JoinTest {
    public static void main(String[] a) throws Exception {
        SyncCore.Joined j = SyncCore.join(a[0], "java-device", "Java phone", Arrays.asList("127.0.0.1", "127.0.0.1"), Integer.parseInt(a[1]), 15000);
        if (j == null || !j.perDevice || !"py-host".equals(j.deviceId)) { System.out.println("JOIN FAILED " + (j == null ? "null" : j.perDevice + " " + j.deviceId)); System.exit(1); }
        System.out.println("JAVA JOIN KEY " + SyncCore.toHex(j.key));
        System.exit(0);
    }
}
