package com.example.iptv.legacy.player;

import java.util.Locale;

public final class DecoderClassifier {
    private DecoderClassifier() {
    }

    public static String classify(String decoderName) {
        if (decoderName == null || decoderName.trim().length() == 0) {
            return "unknown";
        }
        String normalized = decoderName.toLowerCase(Locale.US);
        if (normalized.contains("omx.google")
                || normalized.contains("c2.android")
                || normalized.contains("ffmpeg")
                || normalized.contains("software")
                || normalized.contains(".sw.")) {
            return "software";
        }
        return "hardware";
    }
}
