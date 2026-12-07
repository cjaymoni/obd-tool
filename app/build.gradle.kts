plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.obdreader.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.obdreader.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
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
    kotlinOptions {
        jvmTarget = "17"
    }
}

// The app uses the Android framework + Kotlin stdlib, plus one library:
dependencies {
    // USB OBD cables: drivers for their USB-serial chips (FTDI, CH340, CP210x, PL2303, CDC). MIT licence.
    // It's plain Java but declares Kotlin 2.2's standard library, which this project's Kotlin 2.0 compiler
    // can't read: keep the app's own.
    implementation("com.github.mik3y:usb-serial-for-android:3.12.0") {
        exclude(group = "org.jetbrains.kotlin")
    }
}
