package com.example.iptv.legacy.player;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class DiagnosticEventGateTest {
    @Test
    public void throttlesRepeatedDropAndUnderrunEventsWithoutSuppressingLifecycleEvents() {
        DiagnosticEventGate gate = new DiagnosticEventGate(10000L);

        assertTrue(gate.shouldEmit("dropped_frames", 1000L));
        assertFalse(gate.shouldEmit("dropped_frames", 5000L));
        assertTrue(gate.shouldEmit("dropped_frames", 11000L));
        assertTrue(gate.shouldEmit("audio_underrun", 2000L));
        assertFalse(gate.shouldEmit("audio_underrun", 11999L));
        assertTrue(gate.shouldEmit("buffering_start", 3000L));
        assertTrue(gate.shouldEmit("buffering_start", 3001L));

        gate.reset();
        assertTrue(gate.shouldEmit("dropped_frames", 4000L));
    }
}
