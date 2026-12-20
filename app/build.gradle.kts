plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.f0uri.htmlapk"
    compileSdk = 35
    defaultConfig { minSdk = 26; targetSdk = 35 }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlin { jvmToolchain(17) }
    defaultConfig { applicationId = "com.f0uri.htmlapk"; versionCode = 1; versionName = "1.0" }
    signingConfigs { create("release") {
        storeFile = file("../keystore/release.jks"); storePassword = "htmlapk2026"
        keyAlias = "htmlapk"; keyPassword = "htmlapk2026"
    } }
    buildTypes { release { isMinifyEnabled = false; signingConfig = signingConfigs.getByName("release") } }
    packaging { resources { excludes += "META-INF/DEPENDENCIES" } }
}
dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("com.android.tools.build:apksig:8.5.2")
}
