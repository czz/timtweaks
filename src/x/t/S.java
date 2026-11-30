package x.t;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.database.ContentObserver;
import android.media.tv.TvContract;
import android.os.Handler;
import android.os.IBinder;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/* Foreground service, sempre vivo:
 *  - boot (extra "only" assente): aspetta il canale root event-driven,
 *    poi esegue i tweak marcati auto (tel+tvfix; debloat e' solo manuale)
 *  - extra "only": esegue solo quel tweak (pulsanti della UI)
 *  - watchdog scansioni: ContentObserver su TvContract.Channels — il db
 *    viene riscritto durante la scan; a 45s dall'ultima modifica la scan
 *    e' finita e riparte tvfix (se auto ON). Il servizio resta su per
 *    tenere l'observer registrato — notifica minima. */
public class S extends Service implements T.Log {
    private static boolean runBusy, bootDone;
    private static String status = "idle";
    private static File logf, fdStatic;
    private static Handler hh;
    private static Runnable deb;
    private static S self;

    @Override
    public IBinder onBind(Intent i) { return null; }

    public static String status() { return status; }

    public synchronized void log(String s) {
        status = s;
        try {
            FileOutputStream f = new FileOutputStream(logf, true);
            f.write((s + "\n").getBytes());
            f.close();
        } catch (Throwable t) {}
        android.util.Log.i("tw", s);
    }

    public static synchronized void clearLog() {
        try {
            FileOutputStream f = new FileOutputStream(logf);
            f.close();
        } catch (Throwable t) {}
    }

    public static String logTail(int max) {
        try {
            FileInputStream in = new FileInputStream(logf);
            byte[] b = new byte[(int) logf.length()];
            in.read(b);
            in.close();
            String s = new String(b);
            if (s.length() > max) s = "...\n" + s.substring(s.length() - max);
            return s;
        } catch (Throwable t) { return "(nessun log)"; }
    }

    static boolean disabled(String id) {
        return new File(fdStatic, "no_" + id).exists();
    }

    static void st(String s) {
        status = s;
        if (self != null) self.log(s);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        self = this;
        logf = new File(getFilesDir(), "tweaks.log");
        fdStatic = getFilesDir();
        hh = new Handler();

        /* watchdog scansioni: il TvProvider notifica a ogni riga scritta;
         * a 45s di quiete la scan e' finita -> tvfix riparte da solo */
        getContentResolver().registerContentObserver(
                TvContract.Channels.CONTENT_URI, true,
                new ContentObserver(hh) {
                    @Override
                    public void onChange(boolean selfChange) {
                        if (disabled("tvfix")) return;
                        st("tvfix: scrittura canali rilevata — fix fra 45s");
                        if (deb != null) hh.removeCallbacks(deb);
                        deb = new Runnable() {
                            public void run() { runOnce("tvfix"); }
                        };
                        hh.postDelayed(deb, 45000);
                    }
                });
    }

    @Override
    public int onStartCommand(Intent i, int f, int id) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel("t", "t", NotificationManager.IMPORTANCE_MIN));
        Notification nt = new Notification.Builder(this, "t")
                .setContentTitle("timtweaks")
                .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
                .build();
        startForeground(1, nt);

        String only = i != null ? i.getStringExtra("only") : null;
        if ("ensure".equals(only)) { /* solo tenere su servizio+observer */ }
        else if (only != null) runOnce(only);
        else if (!bootDone) { bootDone = true; bootRun(); }
        return START_STICKY;
    }

    /* run di un singolo tweak (pulsante UI o watchdog scansione) */
    static synchronized void runOnce(final String id) {
        if (runBusy) return;
        runBusy = true;
        new Thread(new Runnable() {
            public void run() {
                try {
                    st("attesa canale root...");
                    waitForRoot();
                    T.loadConfig(fdStatic);
                    for (T.Tweak tw : T.TWEAKS)
                        if (tw.id.equals(id)) T.run(tw.id, fdStatic, self);
                    st("idle · watch scansioni");
                } catch (Throwable t) { st("ERR " + t); }
                runBusy = false;
            }
        }).start();
    }

    /* run di boot: solo i tweak auto abilitati (debloat mai automatico) */
    void bootRun() {
        new Thread(new Runnable() {
            public void run() {
                try {
                    log("timtweaks: attesa canale root (/dev/amp/m)...");
                    waitForRoot();
                    log("root attivo (uid=0)");
                    T.loadConfig(fdStatic);
                    for (T.Tweak tw : T.TWEAKS) {
                        if (!tw.hasAuto) continue;
                        /* anim e' bidirezionale e persistente: va eseguita
                         * anche da disabilitata per riportare scale=1 —
                         * legge da sola il flag */
                        if (disabled(tw.id) && !"anim".equals(tw.id)) {
                            log(tw.name + ": skip"); continue;
                        }
                        T.run(tw.id, fdStatic, self);
                    }
                    log("tweaks boot completati — watch scansioni attivo");
                    status = "idle · watch scansioni";
                } catch (Throwable t) { log("ERR " + t); }
            }
        }).start();
    }

    /* Event-driven, nessun timeout: il fifo /dev/amp/m viene mknod'ato
     * dal demone uid0 solo DOPO il flip permissive — il suo CREATE e'
     * il segnale "boot pronto + root su". FileObserver sulla dir +
     * recheck di sicurezza ogni 10s. */
    static void waitForRoot() {
        status = "attesa root (watch /dev/amp)";
        final Object lock = new Object();
        android.os.FileObserver fo = null;
        try {
            fo = new android.os.FileObserver("/dev/amp",
                    android.os.FileObserver.CREATE | android.os.FileObserver.MOVED_TO) {
                @Override
                public void onEvent(int ev, String path) {
                    if ("m".equals(path)) synchronized (lock) { lock.notifyAll(); }
                }
            };
            fo.startWatching();
        } catch (Throwable t) { fo = null; }
        try {
            for (;;) {
                if (R.up() && R.probe()) return;
                synchronized (lock) { lock.wait(10000); }
            }
        } catch (InterruptedException e) {
        } finally {
            if (fo != null) fo.stopWatching();
        }
    }
}
