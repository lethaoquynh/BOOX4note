
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.booxanchoredreader"
    compileSdk = 33

    defaultConfig {
        applicationId = "com.example.booxanchoredreader"
        minSdk = 29 // Android 10 trên BOOX Note 3
        targetSdk = 30
        versionCode = 1
        versionName = "1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    kotlinOptions {
        jvmTarget = "1.8"
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.10.1")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.9.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("com.google.code.gson:gson:2.10.1")

    // Thư viện cốt lõi cho bút và màn hình E-Ink BOOX
    implementation("com.onyx.android.sdk:onyxsdk-pen:1.4.11")
    implementation("com.onyx.android.sdk:onyxsdk-device:1.2.25")
}
