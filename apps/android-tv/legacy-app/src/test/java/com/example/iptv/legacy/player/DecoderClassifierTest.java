package com.example.iptv.legacy.player;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class DecoderClassifierTest {
    @Test
    public void classifiesKnownSoftwareAndVendorDecoders() {
        assertEquals("software", DecoderClassifier.classify("OMX.google.h264.decoder"));
        assertEquals("software", DecoderClassifier.classify("c2.android.avc.decoder"));
        assertEquals("software", DecoderClassifier.classify("ffmpeg-video-decoder"));
        assertEquals("hardware", DecoderClassifier.classify("OMX.amlogic.avc.decoder.awesome"));
        assertEquals("unknown", DecoderClassifier.classify(null));
        assertEquals("unknown", DecoderClassifier.classify("  "));
    }
}
