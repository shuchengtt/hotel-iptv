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
        assertTrue(gradle.contains("enableV1Signing = true"));
        assertTrue(gradle.contains("enableV2Signing = true"));
        assertTrue(gradle.contains("disable += \"ExpiredTargetSdkVersion\""));
        assertTrue(manifest.contains("android.software.leanback\" android:required=\"false"));
        assertTrue(manifest.contains("android.intent.category.LAUNCHER"));
        assertTrue(manifest.contains("android.intent.category.LEANBACK_LAUNCHER"));
        assertFalse(styles.contains("android:colorAccent"));
    }

    private static String read(String path) throws Exception {
        Path module = Paths.get(System.getProperty("legacy.module.dir"));
        return new String(Files.readAllBytes(module.resolve(path)), StandardCharsets.UTF_8);
    }
}
