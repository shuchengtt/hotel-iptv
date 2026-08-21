package com.example.iptv.legacy.player;

public final class VideoProfile {
    private final String decoderName;
    private final String decoderKind;
    private final String codec;
    private final Integer width;
    private final Integer height;
    private final Float frameRate;

    public VideoProfile(String decoderName, String decoderKind, String codec,
                        Integer width, Integer height, Float frameRate) {
        this.decoderName = decoderName;
        this.decoderKind = decoderKind;
        this.codec = codec;
        this.width = width;
        this.height = height;
        this.frameRate = frameRate;
    }

    public static VideoProfile unknown() {
        return new VideoProfile(null, "unknown", null, null, null, null);
    }

    public String getDecoderName() { return decoderName; }
    public String getDecoderKind() { return decoderKind; }
    public String getCodec() { return codec; }
    public Integer getWidth() { return width; }
    public Integer getHeight() { return height; }
    public Float getFrameRate() { return frameRate; }
}
