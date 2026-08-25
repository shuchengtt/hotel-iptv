package com.example.iptv.legacy;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertFalse;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.Test;

public final class CompatibilityContractTest {
    @Test
    public void moduleTargetsAndroid44WithoutRequiredLeanback() throws Exception {
        String gradle = read("build.gradle.kts");
        String manifest = read("src/main/AndroidManifest.xml");
        String styles = read("src/main/res/values/styles.xml");

        assertTrue(gradle.contains("minSdk = 19"));
        assertTrue(gradle.contains("targetSdk = 28"));
        assertTrue(gradle.contains("versionCode = 2"));
        assertTrue(gradle.contains("versionName = \"1.0.1-legacy\""));
        assertTrue(gradle.contains("enableV1Signing = true"));
        assertTrue(gradle.contains("enableV2Signing = true"));
        assertTrue(gradle.contains("disable += \"ExpiredTargetSdkVersion\""));
        assertTrue(manifest.contains("android.software.leanback\" android:required=\"false"));
        assertTrue(manifest.contains("android.intent.category.LAUNCHER"));
        assertTrue(manifest.contains("android.intent.category.LEANBACK_LAUNCHER"));
        assertFalse(styles.contains("android:colorAccent"));
    }

    @Test
    public void playbackDiagnosticsAreWiredToPlayerAndInfoPanel() throws Exception {
        String controller = read(
                "src/main/java/com/example/iptv/legacy/player/LegacyPlayerController.java");
        String activity = read(
                "src/main/java/com/example/iptv/legacy/ui/LiveTvActivity.java");
        String layout = read("src/main/res/layout/activity_live_tv.xml");

        assertTrue(controller.contains("AnalyticsListener"));
        assertTrue(controller.contains("onVideoDecoderInitialized"));
        assertTrue(controller.contains("onDroppedVideoFrames"));
        assertTrue(controller.contains("onAudioUnderrun"));
        assertTrue(controller.contains("onRenderedFirstFrame"));
        assertTrue(controller.contains("DIAGNOSTIC_SAMPLE_MILLIS"));
        assertTrue(activity.contains("KEYCODE_INFO"));
        assertTrue(activity.contains("reportPlaybackDiagnostic"));
        assertTrue(layout.contains("@+id/live_diagnostics"));
        assertTrue(layout.contains("app:keep_content_on_player_reset=\"true\""));
        assertTrue(controller.contains("onPlayerChanged(ExoPlayer player)"));
        assertTrue(controller.contains("setBufferDurationsMs(6000, 12000, 1500, 3000)"));
        assertTrue(controller.contains("setBufferDurationsMs(3000, 8000, 1000, 2000)"));
        assertFalse(controller.contains("libx264"));
    }

    private static String read(String path) throws Exception {
        Path module = Paths.get(System.getProperty("legacy.module.dir"));
        return new String(Files.readAllBytes(module.resolve(path)), StandardCharsets.UTF_8);
    }
}
