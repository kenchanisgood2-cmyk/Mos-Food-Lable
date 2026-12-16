plugins {
    id("com.android.application")
}

android {
    namespace = "com.mos.foodlabelprinter"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.mos.foodlabelprinter"
        minSdk = 24
        targetSdk = 36
        versionCode = 115
        versionName = "v1.0.15"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // 純原生 Android SDK（WebView + TCP Socket + Canvas 點陣圖 + 語音辨識），免外部依賴，編譯極速穩定
}
