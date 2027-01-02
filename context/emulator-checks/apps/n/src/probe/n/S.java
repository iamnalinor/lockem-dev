package probe.n;

import android.content.Context;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/** files/state: the one alarm the application has to put back after a reboot. */
final class S {
    static final String NAME = "state";

    private S() {}

    static File ceFile(Context c) {
        return new File(c.getFilesDir(), NAME);
    }

    static void save(Context c, String line) throws Exception {
        try (FileOutputStream o = new FileOutputStream(ceFile(c))) {
            o.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            o.getFD().sync();
        }
    }

    static String load(Context c) throws Exception {
        try (FileInputStream in = new FileInputStream(ceFile(c))) {
            byte[] b = new byte[4096];
            int n = in.read(b);
            return n > 0 ? new String(b, 0, n, StandardCharsets.UTF_8).trim() : "";
        }
    }

    /** A line of `op id type at tag notif`, or null when it cannot be parsed. */
    static String[] parse(String line) {
        if (line == null) {
            return null;
        }
        String[] p = line.trim().split(" ");
        return p.length == 6 ? p : null;
    }
}
