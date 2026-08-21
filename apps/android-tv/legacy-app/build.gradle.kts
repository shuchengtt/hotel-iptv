plugins {
    id("com.android.application")
}

android {
    namespace = "com.example.iptv.legacy"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.iptv.legacy"
        minSdk = 19
        targetSdk = 28
        versionCode = 2
        versionName = "1.0.1-legacy-diagnostic"
    }

    signingConfigs.getByName("debug") {
        enableV1Signing = true
        enableV2Signing = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    testOptions.unitTests.all {
        it.systemProperty("legacy.module.dir", projectDir.absolutePath)
    }

    lint {
        disable += "ExpiredTargetSdkVersion"
    }
}

dependencies {
    implementation("com.google.android.exoplayer:exoplayer-core:2.18.7")
    implementation("com.google.android.exoplayer:exoplayer-rtsp:2.18.7")
    implementation("com.google.android.exoplayer:exoplayer-hls:2.18.7")
    implementation("com.google.android.exoplayer:exoplayer-ui:2.18.7")
    implementation("com.squareup.okhttp3:okhttp:3.12.13")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:3.12.13")
    testImplementation("org.json:json:20240303")
}
