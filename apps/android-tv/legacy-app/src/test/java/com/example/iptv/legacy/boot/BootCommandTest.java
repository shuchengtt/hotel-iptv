package com.example.iptv.legacy.boot;

import android.content.Intent;

import com.example.iptv.legacy.LauncherActivity;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class BootCommandTest {
    @Test
    public void bootLaunchesLauncherWithRecoveryFlags() {
        BootCommand command = BootCommand.forAction(Intent.ACTION_BOOT_COMPLETED);

        assertEquals(LauncherActivity.class.getName(), command.getTargetClassName());
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP,
                command.getFlags());
    }

    @Test
    public void unrelatedBroadcastIsIgnored() {
        assertNull(BootCommand.forAction(Intent.ACTION_PACKAGE_REPLACED));
        assertNull(BootCommand.forAction(null));
    }
}
