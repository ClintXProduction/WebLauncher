plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// >>> YOUR PAGE <<<
// Option A (bundled, works offline): keep file:///android_asset/index.html
//          and put your own HTML in app/src/main/assets/index.html
// Option B (online site): "https://your-site.com"
val homeUrl = "file:///android_asset/index.html"

android {
    namespace = "com.example.weblauncher"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.example.weblauncher"
        minSdk = 24
        targetSdk = 34
        versionCode = 2
        versionName = "2.0"
        buildConfigField("String", "HOME_URL", "\"$homeUrl\"")
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
