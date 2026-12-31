import java.util.Properties

plugins {
    id("com.android.application") version "8.5.0"
    id("org.jetbrains.kotlin.android") version "1.9.24"
    id("com.google.gms.google-services") version "4.4.2" apply false
}

// google-services.json is not in git. Without it the app builds and works, but closed apps cannot be woken for a call.
if (file("google-services.json").exists()) apply(plugin = "com.google.gms.google-services")

// The key every published version is signed with. Lost key = everybody has to reinstall; it is not in git.
val signing = file(System.getenv("FAMILIENRUF_SIGNING") ?: "${System.getProperty("user.home")}/.config/familienruf/signing.properties")

android {
    namespace = "org.bunsenbrenner.webconference.family"
    compileSdk = 34

    defaultConfig {
        applicationId = "org.bunsenbrenner.webconference.family"
        minSdk = 26
        targetSdk = 34
        versionCode = 13
        versionName = "0.7.0"
    }

    if (signing.exists()) {
        val key = Properties().apply { signing.inputStream().use(::load) }
        signingConfigs.create("family") {
            storeFile = signing.resolveSibling(key.getProperty("storeFile"))
            storePassword = key.getProperty("storePassword")
            keyAlias = key.getProperty("keyAlias")
            keyPassword = key.getProperty("storePassword")
        }
        buildTypes.getByName("release") { signingConfig = signingConfigs.getByName("family") }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.webkit:webkit:1.11.0")
    implementation("com.google.firebase:firebase-messaging:24.1.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303") // android.jar only has stubs
}
