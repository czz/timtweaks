package x.t;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class B extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        Intent s = new Intent(c, S.class);
        if (android.os.Build.VERSION.SDK_INT >= 26) c.startForegroundService(s);
        else c.startService(s);
    }
}
