plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// CI が keystore を復元したときだけ release を署名する (鍵は夜間着信と同じ)
val keystorePath: String? = System.getenv("ANDROID_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }

android {
    namespace = "org.ippoan.nightdialer"
    compileSdk = 36

    defaultConfig {
        applicationId = "org.ippoan.nightdialer"
        minSdk = 26
        targetSdk = 34
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "0.1.$versionCode"
    }

    signingConfigs {
        if (keystorePath != null) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = "nightring"
                keyPassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            if (keystorePath != null) signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { buildConfig = true }
    lint { disable += setOf("OldTargetApi", "ExpiredTargetSdkVersion", "BatteryLife", "HardcodedText", "SetTextI18n") }
}

dependencies {
    implementation(project(":dial"))
    implementation("com.google.zxing:core:3.5.3")
}
