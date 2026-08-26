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
        versionName = "1.0.1-legacy"
    }

    signingConfigs.getByName("debug") {
        enableV1Signing = true
        enableV2Signing = true
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        getByName("debug") {
            buildConfigField("String", "CCTV1_DIAGNOSTIC_HLS_URL", "\"\"")
            buildConfigField("boolean", "PREFER_PUBLISHED_HLS", "false")
        }
        create("hlsDiagnostic") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".hlsdiagnostic"
            versionNameSuffix = "-hls-diagnostic"
            resValue("string", "app_name", "酒店 IPTV HLS 诊断版")
            buildConfigField(
                "String",
                "CCTV1_DIAGNOSTIC_HLS_URL",
                "\"http://10.4.1.2:8080/hls/239.3.1.129:8008.m3u8\"",
            )
            buildConfigField("boolean", "PREFER_PUBLISHED_HLS", "false")
        }
        create("localHlsDiagnostic") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".localhlsdiagnostic"
            versionNameSuffix = "-local-hls-diagnostic"
            resValue("string", "app_name", "酒店 IPTV 本地 HLS 诊断版")
            buildConfigField("String", "CCTV1_DIAGNOSTIC_HLS_URL", "\"\"")
            buildConfigField("boolean", "PREFER_PUBLISHED_HLS", "true")
        }
        getByName("release") {
            buildConfigField("String", "CCTV1_DIAGNOSTIC_HLS_URL", "\"\"")
            buildConfigField("boolean", "PREFER_PUBLISHED_HLS", "false")
        }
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
