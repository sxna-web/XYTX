package com.sxna.xytx;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String base = context.getSharedPreferences("xytx_agent", Context.MODE_PRIVATE)
                .getString("service_base", "");
        if (base != null && base.startsWith("https://")) {
            AgentService.start(context, base);
        }
    }
}
