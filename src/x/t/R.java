package x.t;

import java.io.File;
import java.io.RandomAccessFile;

/* Root channel to the timbreak daemon (package x.y must be installed and
 * have completed its boot chain).
 *
 *   /dev/amp/m  <- fifo: write "!cmd\n". mknod'ed by the uid0 daemon and
 *                  chmod 666 — it can only appear AFTER selinux goes
 *                  permissive, so its presence IS the "root is up" signal.
 *   /dev/amp/o  <- read the command output; the daemon truncates it per
 *                  command and appends a line "END".
 *
 * NEVER write to /dev/amp/shm from here: only `9<>` non-truncating writes
 * are safe there and our commands exceed the 0x60 mailbox cap anyway.
 *
 * Stale-END protection: every command is wrapped as `cmd;echo TWxxxx` and
 * we wait for our unique token instead of the END marker — a leftover
 * END from a previous command can never produce a false completion. */
public class R {
    static final String M = "/dev/amp/m";
    static final String O = "/dev/amp/o";
    static RandomAccessFile fifo;

    public static boolean up() {
        return new File(M).exists();
    }

    /* true only when a command actually comes back from the uid0 daemon */
    public static boolean probe() {
        try {
            return exec("id", 15).contains("uid=0");
        } catch (Throwable t) {
            return false;
        }
    }

    public static synchronized String exec(String cmd, int timeoutSec) {
        cmd = cmd.replace('\n', ' ');
        String tok = "TW" + Long.toHexString(System.nanoTime());
        try {
            if (fifo == null) fifo = new RandomAccessFile(M, "rw");
            fifo.write(("!" + cmd + ";echo " + tok + "\n").getBytes());
        } catch (Throwable t) {
            fifo = null;
            return "err " + t + "\n";
        }
        long t0 = System.currentTimeMillis();
        byte[] buf = new byte[262144];
        for (;;) {
            try {
                RandomAccessFile o = new RandomAccessFile(O, "r");
                int n = (int) Math.min(o.length(), buf.length);
                o.read(buf, 0, n);
                o.close();
                String s = new String(buf, 0, n);
                int p = s.indexOf(tok);
                if (p >= 0) {
                    String out = s.substring(0, p);
                    /* drop the daemon's own "END" tail if it made it in */
                    if (out.endsWith("\nEND\n")) out = out.substring(0, out.length() - 5);
                    return out;
                }
            } catch (Throwable t) {}
            if (System.currentTimeMillis() - t0 > timeoutSec * 1000L)
                return "[timeout after " + timeoutSec + "s]\n";
            try { Thread.sleep(150); } catch (Throwable t) {}
        }
    }
}
