package com.example.iptv.legacy.player;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class NumericChannelEntryTest {
    @Test
    public void commitsTwoDigitChannelAfterTimeout() {
        NumericChannelEntry entry = new NumericChannelEntry(2000L);
        entry.push(1, 0L);
        entry.push(0, 200L);

        assertNull(entry.commitIfDue(2199L));
        assertEquals(Integer.valueOf(10), entry.commitIfDue(2200L));
        assertNull(entry.getPendingNumber());
    }

    @Test
    public void newDigitAfterTimeoutStartsNewEntry() {
        NumericChannelEntry entry = new NumericChannelEntry(2000L);
        entry.push(1, 0L);
        entry.push(5, 2500L);

        assertEquals(Integer.valueOf(5), entry.getPendingNumber());
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsNonDigit() {
        new NumericChannelEntry(2000L).push(10, 0L);
    }
}
