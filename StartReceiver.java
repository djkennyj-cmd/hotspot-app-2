package com.carhotspot.autojoin;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Starts (or nudges) the service when the head unit boots, wakes, or the phone connects over Bluetooth. */
public class StartReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Prefs.enabled(context)) return;
        HotspotService.start(context, intent.getAction());
    }
}
