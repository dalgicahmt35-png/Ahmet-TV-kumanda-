plugins {
    id("com.android.library")
}
android {
    namespace = "jp.kshoji.blehid"
    compileSdk = 35
    defaultConfig { minSdk = 21 }
    dependencies { implementation("androidx.annotation:annotation:1.9.1") }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}