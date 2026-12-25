plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// CI が keystore を復元したときだけ release を署名する
val keystorePath: String? = System.getenv("ANDROID_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }

android {
    namespace = "org.ippoan.nightring"
    compileSdk = 36

    defaultConfig {
        applicationId = "org.ippoan.nightring"
        minSdk = 29
        // 35 以上にすると setNotificationPolicy が端末全体の設定に効かなくなる (NightController 参照)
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
    lint {
        // 自分用・APK 直接インストールなので targetSdk と Play の規約の指摘は対象外
        disable += setOf("OldTargetApi", "ExpiredTargetSdkVersion", "BatteryLife", "HardcodedText", "SetTextI18n")
    }
}

dependencies {
    implementation(project(":dial"))
    // 発信係の QR を読む。カメラの画面は Google Play 開発者サービスが出すので、カメラの許可は要らない
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    testImplementation("junit:junit:4.13.2")
    // android.jar の org.json はスタブなので、JVM テストでは本物を使う
    testImplementation("org.json:json:20240303")
}
