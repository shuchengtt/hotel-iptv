package com.example.iptv.legacy.boot;

import android.content.Intent;

import com.example.iptv.legacy.LauncherActivity;

public final class BootCommand {
    private final String targetClassName;
    private final int flags;

    private BootCommand(String targetClassName, int flags) {
        this.targetClassName = targetClassName;
        this.flags = flags;
    }

    public static BootCommand forAction(String action) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)) {
            return null;
        }
        return new BootCommand(
                LauncherActivity.class.getName(),
                Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
        );
    }

    public String getTargetClassName() { return targetClassName; }
    public int getFlags() { return flags; }
    public boolean hasFlag(int flag) { return (flags & flag) == flag; }
}
