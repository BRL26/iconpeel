package dev.brl.iconpeel;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Re-syncs masks at boot and after Icon Peel itself is updated/reinstalled. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        MaskJobService.schedule(context.getApplicationContext());
    }
}
