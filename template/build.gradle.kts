plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.htmlapk.generated"
    compileSdk = 35
    defaultConfig { minSdk = 26; targetSdk = 35 }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlin { jvmToolchain(17) }
    defaultConfig { applicationId = "com.htmlapk.generated"; versionCode = 2; versionName = "1.1" }
    buildTypes { release { isMinifyEnabled = false; isShrinkResources = false } }
    aaptOptions { noCompress += listOf("html", "json") }
}
