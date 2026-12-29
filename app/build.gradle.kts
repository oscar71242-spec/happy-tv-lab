plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// 簽章金鑰只由建置環境臨時提供，不存放在專案內。
val testKeystore: String? = System.getenv("HAPPYTV_KEYSTORE")

android {
    namespace = "io.github.oscar71242spec.happytv"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.oscar71242spec.happytv.lab"
        minSdk = 28
        targetSdk = 36
        versionCode = System.getenv("HAPPYTV_VERSION_CODE")?.toInt() ?: 2 // 只有演練覆蓋更新時會另外指定
        versionName = "0.2.0-stage-a2"
    }

    signingConfigs {
        if (testKeystore != null) {
            create("ephemeral") {
                storeFile = file(testKeystore)
                storePassword = System.getenv("HAPPYTV_STORE_PASSWORD")
                keyAlias = "happytv-test"
                keyPassword = System.getenv("HAPPYTV_STORE_PASSWORD")
            }
        }
    }

    buildTypes {
        // 只給雲端模擬器測試內部狀態用；套件名稱不同，不會公開。
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("ephemeral")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.10.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.tv:tv-material:1.0.1")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("com.google.zxing:core:3.5.3") // 只用來產生 QR Code
    testImplementation("junit:junit:4.13.2")
}
