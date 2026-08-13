package com.example.iptv.boot

import android.content.Intent
import com.example.iptv.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BootReceiverTest {
    @Test
    fun `boot completed creates a main activity new task command`() {
        val command = requireNotNull(BootReceiver.commandFor(Intent.ACTION_BOOT_COMPLETED))
        assertEquals(MainActivity::class.java, command.target)
        assertTrue(command.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(command.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP != 0)
    }

    @Test
    fun `unrelated broadcasts are ignored`() {
        assertNull(BootReceiver.commandFor(Intent.ACTION_TIME_CHANGED))
        assertNull(BootReceiver.commandFor(null))
    }
}
