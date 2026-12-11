plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.ahmet.tvkumanda"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.ahmet.tvkumanda"
        minSdk = 28
        targetSdk = 35
        versionCode = 3
        versionName = "1.2"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("jp.kshoji:ble-hid:0.0.1") {
        exclude(group = "com.android.support", module = "appcompat-v7")
    }
    implementation("com.android.support:support-annotations:28.0.0")
}
