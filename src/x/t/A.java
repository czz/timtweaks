package x.t;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/* TV UI: per ogni tweak un pulsante run (se hasRun) e/o un toggle
 * "auto" (se hasAuto — scrive/toglie il file flag in files dir);
 * tel/cpu sono solo-toggle e abilitandoli si applicano subito.
 * Pannello "come funziona" scrollabile a fuoco, riga launcher-picker,
 * log live. Lanciarla una volta esce lo stato stopped -> BOOT_COMPLETED. */
public class A extends Activity {
    TextView status, desc, logv;
    java.util.Map<T.Tweak, Button> boots = new java.util.HashMap<T.Tweak, Button>();
    Handler h = new Handler();
    Runnable tick = new Runnable() {
        public void run() { refresh(); h.postDelayed(this, 2000); }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        T.loadConfig(getFilesDir());

        /* arma servizio+watchdog scansioni anche se l'utente apre solo
         * la UI (es. dopo un kill: senza questo l'observer resta morto
         * fino al prossimo boot o a un click su un tweak) */
        Intent es = new Intent(this, S.class);
        es.putExtra("only", "ensure");
        if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(es);
        else startService(es);

        LinearLayout lay = new LinearLayout(this);
        lay.setOrientation(LinearLayout.VERTICAL);
        lay.setPadding(48, 32, 48, 24);
        lay.setBackgroundColor(0xFF101418);

        TextView title = new TextView(this);
        title.setText("timtweaks");
        title.setTextSize(26);
        title.setTextColor(0xFFFFFFFF);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        lay.addView(title);

        status = new TextView(this);
        status.setTextSize(15);
        status.setTextColor(0xFF9CCC65);
        status.setPadding(0, 4, 0, 10);
        lay.addView(status);

        for (final T.Tweak tw : T.TWEAKS) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);

            if (tw.hasRun) {
                final Button tb = new Button(this);
                tb.setText(tw.name);
                tb.setTextSize(17);
                tb.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
                tb.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        Intent i = new Intent(A.this, S.class);
                        i.putExtra("only", tw.id);
                        if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(i);
                        else startService(i);
                    }
                });
                tb.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                    public void onFocusChange(View v, boolean has) {
                        if (has) desc.setText(tw.desc + "\n\nClick = esegui ora.");
                    }
                });
                row.addView(tb, new LinearLayout.LayoutParams(0, -2, tw.hasAuto ? 3 : 1));
            }

            if (tw.hasAuto) {
                final Button bb = new Button(this);
                bb.setTextSize(14);
                boots.put(tw, bb);
                bb.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        java.io.File f = new java.io.File(getFilesDir(), tw.flag);
                        boolean wasOff = f.exists();
                        if (wasOff) f.delete();
                        else try { f.createNewFile(); } catch (Throwable t) {}
                        /* tweak senza run-button: abilitando, applica subito;
                         * anim e' bidirezionale (anche OFF deve girare per
                         * rimettere scale=1) */
                        if (!tw.hasRun && (wasOff || "anim".equals(tw.id))) {
                            Intent i = new Intent(A.this, S.class);
                            i.putExtra("only", tw.id);
                            if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(i);
                            else startService(i);
                        }
                        refresh();
                    }
                });
                bb.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                    public void onFocusChange(View v, boolean has) {
                        if (has) desc.setText(tw.desc + "\n\n" + tw.tog +
                            ": " + bootState(tw) + " — click per cambiare.");
                    }
                });
                row.addView(bb, new LinearLayout.LayoutParams(0, -2, tw.hasRun ? 1 : 1));
            }
            lay.addView(row);
        }

        /* launcher picker: cicla sulle app che dichiarano HOME
         * (MATCH_ALL include componenti disabled, es. l'alias
         * .HomeLauncher di movian). La scelta finisce in files/launcher. */
        final java.util.List<String> cands = new java.util.ArrayList<String>();
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            for (android.content.pm.ResolveInfo ri : getPackageManager()
                    .queryIntentActivities(home, android.content.pm.PackageManager.MATCH_ALL)) {
                String c = new android.content.ComponentName(
                        ri.activityInfo.packageName, ri.activityInfo.name).flattenToShortString();
                if (!cands.contains(c)) cands.add(c);
            }
        } catch (Throwable t) {}
        if (!cands.contains(T.launcher)) cands.add(T.launcher);

        final Button lb = new Button(this);
        lb.setText("launcher debloat: " + T.launcher);
        lb.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        lb.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                int i = cands.indexOf(T.launcher);
                T.launcher = cands.get((i + 1) % cands.size());
                lb.setText("launcher debloat: " + T.launcher);
                try {
                    java.io.FileOutputStream f = new java.io.FileOutputStream(
                            new java.io.File(getFilesDir(), "launcher"));
                    f.write((T.launcher + "\n").getBytes());
                    f.close();
                } catch (Throwable t) {}
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = 8;
        lay.addView(lb, lp);

        TextView dt = new TextView(this);
        dt.setTextSize(13);
        dt.setTextColor(0xFF90A4AE);
        dt.setPadding(0, 10, 0, 2);
        dt.setText("come funziona:");
        lay.addView(dt);

        desc = new TextView(this);
        desc.setTextSize(13);
        desc.setTextColor(0xFFB0BEC5);
        desc.setPadding(20, 12, 20, 12);
        ScrollView dsv = new ScrollView(this);
        dsv.setFocusable(true);
        dsv.setBackgroundColor(0xFF1C232B);
        dsv.addView(desc);
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(-1, dp(190));
        lay.addView(dsv, dp);
        desc.setText("Focus su un tweak per la spiegazione. [nome] = esegui ora, " +
                "[label: si/no] = attiva/disattiva.");

        TextView lt = new TextView(this);
        lt.setTextSize(13);
        lt.setTextColor(0xFF90A4AE);
        lt.setPadding(0, 10, 0, 2);
        lt.setText("log:");
        lay.addView(lt);

        logv = new TextView(this);
        logv.setTextSize(12);
        logv.setTypeface(Typeface.MONOSPACE);
        logv.setTextColor(0xFF78909C);
        logv.setPadding(20, 8, 20, 8);
        ScrollView lsv = new ScrollView(this);
        lsv.setFocusable(true);
        lsv.setBackgroundColor(0xFF131A20);
        lsv.addView(logv);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, dp(140));
        lay.addView(lsv, sp);

        /* tutto dentro una ScrollView: su TV i pesi LinearLayout
         * collassano e l'ultima riga finisce fuori schermo */
        ScrollView root = new ScrollView(this);
        root.addView(lay);
        setContentView(root);
        refresh();
    }

    int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    String bootState(T.Tweak tw) {
        return new java.io.File(getFilesDir(), tw.flag).exists() ? "no" : "si";
    }

    @Override
    protected void onResume() {
        super.onResume();
        h.postDelayed(tick, 2000);
    }

    @Override
    protected void onPause() {
        super.onPause();
        h.removeCallbacks(tick);
        S.clearLog();
    }

    void refresh() {
        status.setText("root: " + (R.up() ? "canale attivo" : "assente (attesa /dev/amp/m)")
                + "  ·  " + S.status());
        for (java.util.Map.Entry<T.Tweak, Button> e : boots.entrySet()) {
            T.Tweak tw = e.getKey();
            e.getValue().setText((tw.hasRun ? tw.tog + ": "
                    : tw.name + " — " + tw.tog + ": ") + bootState(tw));
        }
        logv.setText(S.logTail(4000));
    }
}
