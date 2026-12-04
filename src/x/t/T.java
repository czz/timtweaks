package x.t;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;

/* The tweaks. Every operation goes through the timbreak root mailbox
 * (R.exec); file staging uses this app's files dir for writes (root cp
 * reads it fine) and /data/local/tmp for reads (dir is --x for other,
 * a 644 file is openable by absolute path).
 *
 * Drop flag files in /data/data/x.t/files/ to disable a tweak's
 * automatic behavior (the UI "auto" toggle writes/removes them):
 *   no_tel  no_cpu  no_anim  no_tvfix  no_debloat
 * Optional content files:
 *   tvowner  -> package name to own the DVB channels
 *   launcher -> "package/.Component" to make HOME */
public class T {
    static final String TVDB = "/data/data/com.android.providers.tv/databases/tv.db";
    static final String TVPKG = "com.android.providers.tv";
    static final String DTV = "com.technicolor.android.dtvinput";
    static final String PR = "/data/system/users/0/package-restrictions.xml";
    static final String TMP = "/data/local/tmp";
    static final String BOXACT = "com.canal.box.ui.boot.BoxMainActivity";

    static String owner = "com.moviango.mediaplayer";
    static String launcher = "com.moviango.mediaplayer/.HomeLauncher";

    /* Due trappole del canale, entrambe verificate sul box:
     * 1. il demone x.y gira in u:r:ampservice:s0 e servicemanager gli
     *    nega la lista (service list -> "Found 0 services"): i comandi
     *    binder (settings, dumpsys, pm, svc) vanno in dominio shell;
     * 2. il demone sostituisce $var da env prima di eseguire ->
     *    niente variabili shell/for nei comandi (solo path espliciti). */
    static final String SH = "runcon u:r:shell:s0 ";

    interface Log { void log(String s); }

    /* ---- registro tweak: hasRun = pulsante "esegui ora" in UI;
     * hasAuto = toggle "auto" in UI + esecuzione al boot-run del servizio
     * (debloat: solo manuale — un deploy riuscito riavvia il box) ---- */
    public static class Tweak {
        public final String id, flag, name, tog, desc;
        public final boolean hasRun, hasAuto;
        Tweak(String id, String flag, String name, String tog,
              boolean hasRun, boolean hasAuto, String desc) {
            this.id = id; this.flag = flag; this.name = name; this.tog = tog;
            this.desc = desc; this.hasRun = hasRun; this.hasAuto = hasAuto;
        }
    }

    public static final Tweak[] TWEAKS = {
        new Tweak("tel", "no_tel", "Telemetry block", "blocco", false, true,
            "Blocca l'upload della telemetria TIM verso Azure IoT Hub.\n\n" +
            "Come funziona: regola iptables sul box — OUTPUT drop su tcp:8883 " +
            "(MQTT dell'IoT Hub). timvision.telemetry resta ATTIVO di proposito: " +
            "la scansione canali scrive le sue 'traps' sul suo provider e se il " +
            "package e' disabled la scansione muore. Cosi' il provider vive, le " +
            "trap si accumulano nel buffer locale e gli upload falliscono.\n\n" +
            "La regola e' volatile: riapplicata a ogni boot quando il root arriva. " +
            "Il toggle abilita/disabilita l'applicazione al boot."),
        new Tweak("cpu", "no_cpu", "CPU boost", "boost", false, true,
            "Tiene la CPU sempre a 1200MHz su tutti i 4 core.\n\n" +
            "Come funziona: il chip arriva a 1.2GHz ma il governor di default " +
            "(interactive) scala la frequenza giu' quando il box e' idle. " +
            "Il tweak scrive governor=performance + scaling_max_freq=" +
            "cpuinfo_max_freq su ogni cpuN/cpufreq — la CPU non scende mai " +
            "sotto il max e non paga la latenza di rampa quando serve.\n\n" +
            "NON e' overclock: 1.2GHz e' il max hardware nella tabella DVFS " +
            "del kernel — oltre servirebbe patchare gli OPP (freq+volt), " +
            "su un box passivo e' solo instabilita' termica.\n\n" +
            "Volatile: riapplicato a ogni boot. Costo: piu' caldo a idle."),
        new Tweak("anim", "no_anim", "Animazioni", "off", false, true,
            "Azzera le animazioni di sistema: il box diventa piu' reattivo.\n\n" +
            "Come funziona: settings put global su window_animation_scale, " +
            "transition_animation_scale e animator_duration_scale = 0 — menu', " +
            "dialog e cambio activity diventano istantanei su QUALUNQUE launcher " +
            "(e' un setting del framework, non del launcher). Chi renderizza da " +
            "solo (movian in GL, giochi) non lo sente.\n\n" +
            "Persistente (settings.db): ON azzera, OFF rimette scale=1. Non e' " +
            "un boost di CPU — solo niente attese di fade."),
        new Tweak("tvfix", "no_tvfix", "Tvfix — canali DVB", "auto", true, true,
            "Rende i canali della scansione DVB leggibili da un'app a scelta.\n\n" +
            "Come funziona: il box scrive i canali nel db del TvProvider con " +
            "package_name=com.technicolor.android.dtvinput e searchable=0 — " +
            "invisibili a ogni app non privilegiata. Ma TvProvider serve le righe " +
            "al proprietario SENZA permessi: il tweak flippa package_name delle " +
            "righe DVB al package owner (default movian) dentro tv.db via sqlite, " +
            "poi kill -9 del processo provider (e' persistent: il restart vero e' " +
            "verificato sul pid prima/dopo).\n\n" +
            "Un solo owner alla volta. Con auto ON il servizio osserva il db " +
            "canali e riapplica il fix da solo quando una scansione finisce."),
        new Tweak("debloat", "no_debloat", "Debloat + launcher", "", true, false,
            "Sblocco software del box: spegne le app TIM e sostituisce il launcher.\n\n" +
            "Come funziona: edit di /data/system/users/0/package-restrictions.xml " +
            "(persistenza enabled/preferred-activities del PackageManager). " +
            "enabled=\"3\" sulle 16 foglie — updater TIM, gestione remota carrier " +
            "(movenda/ota: anti-unroot), tutto il cluster it.telecomitalia " +
            "(mai parziale: dipendenze incrociate), dazn/hayu/figc. " +
            "BoxMainActivity (la UI TIM) in disabled-components — TvMainActivity e " +
            "i middleware restano. HOME preferita sul launcher scelto.\n\n" +
            "Deploy + read-back verify + reboot IMMEDIATO (il PM riscrive il file " +
            "a ogni evento). Idempotente e persistente: solo manuale."),
    };

    static void loadConfig(File fd) {
        File f = new File(fd, "tvowner");
        if (f.exists()) { String s = slurp(f); if (s != null && s.trim().length() > 0) owner = s.trim(); }
        f = new File(fd, "launcher");
        if (f.exists()) { String s = slurp(f); if (s != null && s.trim().length() > 0) launcher = s.trim(); }
    }

    static void run(String id, File fd, Log l) {
        if (id.equals("tel")) tel(l);
        else if (id.equals("cpu")) cpu(l);
        else if (id.equals("anim")) anim(fd, l);
        else if (id.equals("tvfix")) tvfix(fd, l);
        else if (id.equals("debloat")) debloat(fd, l);
    }

    /* ---------------- cpu boost ----------------
     * Il chip va a 1200MHz (cpuinfo_max_freq) ma col governor interactive
     * scala giu' quando idle. performance + scaling_max_freq=cpuinfo_max
     * tiene tutti i core piantati al max. Volatile -> ogni boot.
     * NIENTE variabili/for: il demone x.y sostituisce $var da env -> vuote
     * (tee su piu' file, cpu0-3). */
    static void cpu(Log l) {
        String out = R.exec(
            "echo performance | tee " +
            "/sys/devices/system/cpu/cpu0/cpufreq/scaling_governor " +
            "/sys/devices/system/cpu/cpu1/cpufreq/scaling_governor " +
            "/sys/devices/system/cpu/cpu2/cpufreq/scaling_governor " +
            "/sys/devices/system/cpu/cpu3/cpufreq/scaling_governor 2>/dev/null; " +
            "cat /sys/devices/system/cpu/cpu0/cpufreq/cpuinfo_max_freq | tee " +
            "/sys/devices/system/cpu/cpu0/cpufreq/scaling_max_freq " +
            "/sys/devices/system/cpu/cpu1/cpufreq/scaling_max_freq " +
            "/sys/devices/system/cpu/cpu2/cpufreq/scaling_max_freq " +
            "/sys/devices/system/cpu/cpu3/cpufreq/scaling_max_freq 2>/dev/null; " +
            "cat /sys/devices/system/cpu/cpu0/cpufreq/scaling_governor " +
            "/sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq", 15);
        if (out.contains("performance"))
            l.log("cpu: governor=performance, freq=" + out.trim().replaceAll("\\s+", " "));
        else l.log("cpu: FAIL " + out.trim());
    }

    /* ---------------- animazioni off ----------------
     * Persistente (settings.db) e bidirezionale: il flag decide la
     * direzione — assente = scale 0, presente = scale 1 (default). */
    static void anim(File fd, Log l) {
        boolean off = new File(fd, "no_anim").exists();
        String v = off ? "1" : "0";
        String out = R.exec(
            SH + "settings put global window_animation_scale " + v + "; " +
            SH + "settings put global transition_animation_scale " + v + "; " +
            SH + "settings put global animator_duration_scale " + v + "; " +
            SH + "settings get global animator_duration_scale", 15);
        l.log("anim: animazioni " + (off ? "riattivate" : "off") +
                " (scale=" + out.trim() + ")");
    }

    /* ---------------- telemetry egress block ---------------- */

    static void tel(Log l) {
        String out = R.exec(
            "iptables -C OUTPUT -p tcp --dport 8883 -j DROP 2>/dev/null || " +
            "iptables -I OUTPUT -p tcp --dport 8883 -j DROP", 15);
        l.log("telemetry: " + (out.contains("[timeout") || out.contains("err ") ? "FAIL " + out.trim()
                : "iot-hub :8883 blocked"));
    }

    /* ---------------- tvfix ----------------
     * Port of tvfix/tvfix.sh: snapshot tv.db+wal+shm with a uid0 cp into
     * our files dir (666 so sqlite can checkpoint), flip package_name on
     * the DVB rows, deploy back with the provider's real uid, then kill
     * the exact pre-deploy pid and verify the pid changed. */
    static void tvfix(File fd, Log l) {
        try {
            l.log("tvfix: snapshot db");
            String o = R.exec(SH + "pm force-stop " + TVPKG + " 2>/dev/null; " +
                    "cp " + TVDB + "* " + fd.getPath() + "/ 2>/dev/null; " +
                    "chmod 666 " + fd.getPath() + "/tv.db*; " +
                    "ls " + fd.getPath() + "/tv.db", 20);
            if (!o.contains("/tv.db")) { l.log("tvfix: FAIL copy\n" + o.trim()); return; }

            File dbf = new File(fd, "tv.db");
            int before, tot, mine;
            SQLiteDatabase db = SQLiteDatabase.openDatabase(dbf.getPath(), null,
                    SQLiteDatabase.OPEN_READWRITE);
            before = count(db, "SELECT COUNT(*) FROM channels WHERE package_name=?", DTV);
            db.execSQL("UPDATE channels SET package_name=? WHERE package_name=?",
                    new Object[]{owner, DTV});
            tot = count(db, "SELECT COUNT(*) FROM channels");
            mine = count(db, "SELECT COUNT(*) FROM channels WHERE package_name=?", owner);
            Cursor c = db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null);
            if (c != null) c.close();
            db.close();
            l.log("tvfix: flip " + before + " righe -> " + owner +
                    " (totale " + tot + ", possedute " + mine + ")");
            if (tot == 0) { l.log("tvfix: FAIL db vuoto — scansione mai eseguita?"); return; }

            String uid = uidOf(l);
            if (uid == null) { l.log("tvfix: FAIL uid providers.tv"); return; }
            String oldpid = pidOf();
            l.log("tvfix: uid=" + uid + " pid=" + oldpid);

            o = R.exec("cp " + dbf.getPath() + " " + TVDB + " && " +
                    "rm -f " + TVDB + "-wal " + TVDB + "-shm && " +
                    "chown " + uid + ":" + uid + " " + TVDB + " && " +
                    "chmod 660 " + TVDB + " && echo DEPLOY-OK", 20);
            if (!o.contains("DEPLOY-OK")) { l.log("tvfix: FAIL deploy\n" + o.trim()); return; }

            if (oldpid != null) R.exec("kill -9 " + oldpid, 10);
            String newpid = null;
            for (int i = 0; i < 5; i++) {
                try { Thread.sleep(2000); } catch (Throwable t) {}
                newpid = pidOf();
                if (newpid != null && !newpid.equals(oldpid)) break;
            }
            if (newpid == null) l.log("tvfix: FAIL provider non ripartito");
            else if (newpid.equals(oldpid)) l.log("tvfix: FAIL pid invariato " + oldpid);
            else l.log("tvfix: provider riavviato " + oldpid + " -> " + newpid);
        } catch (Throwable t) {
            l.log("tvfix: ERR " + t);
        } finally {
            File[] ff = fd.listFiles();
            if (ff != null) for (File f : ff)
                if (f.getName().startsWith("tv.db")) f.delete();
        }
    }

    static int count(SQLiteDatabase db, String q, String... a) {
        Cursor c = db.rawQuery(q, a);
        c.moveToFirst();
        int n = c.getInt(0);
        c.close();
        return n;
    }

    static String uidOf(Log l) {
        String o = R.exec(SH + "dumpsys package " + TVPKG, 30);
        Matcher m = Pattern.compile("userId=(\\d+)").matcher(o);
        return m.find() ? m.group(1) : null;
    }

    static String pidOf() {
        String o = R.exec("ps -A", 15);
        for (String line : o.split("\n"))
            if (line.contains("providers.tv")) {
                String[] f = line.trim().split("\\s+");
                if (f.length > 1) return f[1];
            }
        return null;
    }

    /* ---------------- debloat ----------------
     * Port of debloat/xml-surgery.py: pull package-restrictions.xml via
     * root, edit in memory, deploy + read-back verify + immediate reboot.
     * Idempotent: if the surgery is already fully applied the edited
     * text equals the input and nothing is touched. */
    static void debloat(File fd, Log l) {
        try {
            String o = R.exec("toybox cp " + PR + " " + TMP + "/twpr.xml; " +
                    "toybox chmod 644 " + TMP + "/twpr.xml", 20);
            File f = new File(TMP + "/twpr.xml");
            String xml = slurp(f);
            if (xml == null || !xml.contains("<package-restrictions")) {
                l.log("debloat: FAIL read " + PR + (o.trim().isEmpty() ? "" : "\n" + o.trim()));
                return;
            }
            List<String> fails = new ArrayList<String>();
            StringBuilder lg = new StringBuilder();
            String out = surgery(xml, lg, fails);
            for (String line : lg.toString().split("\n"))
                if (line.trim().length() > 0) l.log("debloat: " + line.trim());
            if (!fails.isEmpty()) {
                l.log("debloat: FAIL targets mancanti: " + fails + " — niente deploy");
                return;
            }
            if (out.equals(xml)) { l.log("debloat: gia' applicato — no-op"); return; }

            File nw = new File(fd, "pr-new.xml");
            write(nw, out);
            o = R.exec("toybox cp " + nw.getPath() + " " + PR + "; " +
                    "toybox chmod 660 " + PR + "; " +
                    "toybox chown system:system " + PR + "; toybox sync", 20);

            /* read-back verify — nessun reboot se non corrisponde */
            R.exec("toybox cp " + PR + " " + TMP + "/twpr-check.xml; " +
                    "toybox chmod 644 " + TMP + "/twpr-check.xml", 20);
            String back = slurp(new File(TMP + "/twpr-check.xml"));
            if (!out.equals(back)) {
                l.log("debloat: FAIL read-back diverso — NESSUN reboot, file originale attivo");
                return;
            }
            l.log("debloat: read-back OK — reboot");
            R.exec("reboot || " + SH + "svc power reboot", 10);
        } catch (Throwable t) {
            l.log("debloat: ERR " + t);
        }
    }

    /* faithful port of xml-surgery.py — returns edited xml or throws */
    static String surgery(String data, StringBuilder lg, List<String> fails) throws Exception {
        if (!launcher.contains("/")) throw new Exception("launcher non e' package/.Component: " + launcher);
        String lpkg = launcher.split("/", 2)[0];
        String lcomp = launcher.split("/", 2)[1];
        String lfull = lcomp.startsWith(".") ? lpkg + lcomp : lcomp;
        String lflat = lpkg + "/" + lcomp;
        lg.append("launcher target: ").append(launcher).append('\n');

        /* 1. HOME component of the launcher: disabled -> enabled */
        String pat = "(<pkg name=\"" + Pattern.quote(lpkg) + "\"[^>]*>)\\s*<disabled-components>\\s*" +
                "<item name=\"" + Pattern.quote(lfull) + "\" />\\s*</disabled-components>";
        Matcher m = Pattern.compile(pat).matcher(data);
        if (m.find()) {
            data = m.replaceAll(
                    "$1\n        <enabled-components>\n            <item name=\"" + lfull +
                            "\" />\n        </enabled-components>");
            lg.append("launcher: componente HOME enabled (era in disabled-components)\n");
        } else if (data.contains("<item name=\"" + lfull + "\" />"))
            lg.append("launcher: componente HOME gia' enabled — no-op\n");
        else lg.append("launcher: nessun componente da abilitare\n");

        /* 2. preferred-activity HOME -> launcher */
        String item = "<item name=\"" + lflat + "\" match=\"108000\" always=\"true\" set=\"2\">\n" +
                "            <set name=\"timvision.launcher/com.canal.box.ui.boot.BoxMainActivity\" />\n" +
                "            <set name=\"" + lflat + "\" />\n" +
                "            <filter>\n" +
                "                <action name=\"android.intent.action.MAIN\" />\n" +
                "                <cat name=\"android.intent.category.HOME\" />\n" +
                "                <cat name=\"android.intent.category.DEFAULT\" />\n" +
                "            </filter>\n" +
                "        </item>";
        if (data.contains("<preferred-activities />")) {
            data = data.replace("<preferred-activities />",
                    "<preferred-activities>\n        " + item + "\n    </preferred-activities>");
            lg.append("preferred-activities: HOME -> " + lflat + " registrata\n");
        } else if (Pattern.compile("<item name=\"" + Pattern.quote(lflat) + "[^\"]*\"[^>]*match=")
                .matcher(data).find() || data.contains(lflat)) {
            lg.append("preferred-activities: HOME " + lflat + " gia' registrata — no-op\n");
        } else {
            lg.append("preferred-activities: blocco esistente con altra HOME\n");
            fails.add("preferred-activities");
        }

        /* 2b. BoxMainActivity -> disabled-components of timvision.launcher */
        m = Pattern.compile("(<pkg name=\"timvision\\.launcher\"[^>]*>)(.*?)(\\n    </pkg>)",
                Pattern.DOTALL).matcher(data);
        if (!m.find()) {
            lg.append("timvision.launcher: pkg NON TROVATO\n");
            fails.add("timvision.launcher");
        } else if (!m.group(2).contains("<item name=\"" + BOXACT + "\" />")) {
            String body = m.group(2);
            String it = "\n            <item name=\"" + BOXACT + "\" />";
            if (body.contains("<disabled-components>"))
                body = body.replaceFirst(Pattern.quote("<disabled-components>"),
                        Matcher.quoteReplacement("<disabled-components>" + it));
            else
                body = body + "\n        <disabled-components>" + it + "\n        </disabled-components>";
            data = data.substring(0, m.start()) + m.group(1) + body + m.group(3) +
                    data.substring(m.end());
            lg.append("timvision.launcher: BoxMainActivity -> disabled-components\n");
        } else lg.append("timvision.launcher: BoxMainActivity gia' disabled — no-op\n");

        /* 3. foglie -> enabled="3" (mai timvision.launcher, mai providers.*,
         *    mai timvision.telemetry — vedi debloat/README.md) */
        String[] DISABLE = {
            "timvision.upgrade",
            "com.movenda.omadm.tv", "com.movenda.p4mcore",
            "com.technicolor.ota", "com.technicolor.app.ota", "com.technicolor.checkota",
            "it.telecomitalia.accountmanager", "it.telecomitalia.linemanager",
            "it.telecomitalia.timppapp", "it.telecomitalia.games",
            "it.telecomitalia.thefilmclub", "it.telecomitalia.timmusic_tv",
            "it.telecomitalia.digitalsupport",
            "com.dazn", "com.upst.hayu", "com.figc.vivoazzurrotv",
        };
        int ndis = 0;
        for (String pkg : DISABLE) {
            m = Pattern.compile("<pkg name=\"" + Pattern.quote(pkg) +
                    "\" ceDataInode=\"([^\"]+)\"(?![^>]*enabled=)([^>]*?)").matcher(data);
            if (m.find()) {
                data = m.replaceAll(
                        "<pkg name=\"" + pkg + "\" ceDataInode=\"$1\" enabled=\"3\"$2");
                ndis++;
                lg.append("disable: " + pkg + " enabled=3\n");
            } else if (Pattern.compile("<pkg name=\"" + Pattern.quote(pkg) +
                    "\" [^>]*enabled=\"3\"").matcher(data).find()) {
                lg.append("disable: " + pkg + " gia' enabled=3\n");
            } else {
                /* package assente = niente da disabilitare (servizio morto
                 * o non ancora provisionato) — warn soltanto: se installato
                 * dopo, si rilancia il tweak. NON deve abortire il deploy. */
                lg.append("disable: " + pkg + " assente — skip\n");
            }
        }

        /* xml ben formato? — come ET.parse(dst) nel .py */
        DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new java.io.ByteArrayInputStream(data.getBytes("UTF-8")));
        lg.append("xml valido, " + ndis + " pacchetti disabilitati\n");
        return data;
    }

    static String slurp(File f) {
        try {
            FileInputStream in = new FileInputStream(f);
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
            in.close();
            return b.toString();
        } catch (Throwable t) { return null; }
    }

    static void write(File f, String s) throws Exception {
        FileOutputStream o = new FileOutputStream(f);
        o.write(s.getBytes());
        o.close();
    }
}
