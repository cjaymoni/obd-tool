import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Release signing: keystore.properties at the repo root (git-ignored), with storeFile, storePassword,
// keyAlias and keyPassword. Without it, or with the passwords left blank, the release build comes out
// unsigned: sign the bundle afterwards with jarsigner, which asks for the password.
val keystoreProps = rootProject.file("keystore.properties").takeIf { it.exists() }
    ?.let { f -> Properties().apply { f.inputStream().use { load(it) } } }
    ?.takeIf { !it.getProperty("storePassword").isNullOrBlank() }

android {
    namespace = "com.obdreader.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.obdreader.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 7
        versionName = "1.4"
    }

    signingConfigs {
        if (keystoreProps != null) create("release") {
            storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
            storePassword = keystoreProps.getProperty("storePassword")
            keyAlias = keystoreProps.getProperty("keyAlias")
            keyPassword = keystoreProps.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

// The maker fault-code lists (maker-codes/*.csv at the repo root) go into the app as Java resources under
// maker-codes/, read by DtcDescriptions with getResourceAsStream, and their plain titles (plain-titles.tsv, read by
// PlainTitles). Not the folder's README.
val makerCodesResources = layout.buildDirectory.dir("generated/makerCodes")
val syncMakerCodes = tasks.register<Sync>("syncMakerCodes") {
    from(rootProject.file("maker-codes")) { include("*.csv", "plain-titles.tsv") }
    into(makerCodesResources.map { it.dir("maker-codes") })
}
// The resource folder comes from the copy task itself, so any task reading the resources runs after the copy.
android.sourceSets.getByName("main").resources.srcDir(syncMakerCodes.map { it.destinationDir.parentFile })
tasks.named("preBuild") { dependsOn(syncMakerCodes) }

// The app uses the Android framework + Kotlin stdlib, plus one library:
dependencies {
    // USB OBD cables: drivers for their USB-serial chips (FTDI, CH340, CP210x, PL2303, CDC). MIT licence.
    // It's plain Java but declares Kotlin 2.2's standard library, which this project's Kotlin 2.0 compiler
    // can't read: keep the app's own.
    implementation("com.github.mik3y:usb-serial-for-android:3.12.0") {
        exclude(group = "org.jetbrains.kotlin")
    }
}
