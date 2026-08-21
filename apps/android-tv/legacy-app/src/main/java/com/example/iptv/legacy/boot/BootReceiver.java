package com.example.iptv.legacy.boot;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        BootCommand command = BootCommand.forAction(intent == null ? null : intent.getAction());
        if (command == null) {
            return;
        }
        Intent launcher = new Intent();
        launcher.setClassName(context, command.getTargetClassName());
        if (command.hasFlag(Intent.FLAG_ACTIVITY_NEW_TASK)) {
            launcher.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        if (command.hasFlag(Intent.FLAG_ACTIVITY_CLEAR_TOP)) {
            launcher.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
        }
        context.startActivity(launcher);
    }
}
