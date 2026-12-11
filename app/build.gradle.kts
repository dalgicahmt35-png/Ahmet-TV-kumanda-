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
        versionCode = 8
        versionName = "1.8"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation(project(":blehid"))
}
