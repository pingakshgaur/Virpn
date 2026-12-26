plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.virpn.android"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.virpn.android"
        minSdk = 29
        targetSdk = 35
        versionCode = 5
        versionName = "0.4.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Sign release with default debug keystore unless custom keystore is configured,
            // so the built Virpn.apk is immediately sideload-ready on OnePlus OxygenOS 15.
            signingConfig = signingConfigs.getByName("debug")
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs {
            // Required on Android 10–15 so libtor.so is extracted to nativeLibraryDir and executable
            useLegacyPackaging = true
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // Official Guardian Project Tor 0.4.8 LTS native Android engine (arm64-v8a/libtor.so)
    implementation("info.guardianproject:tor-android:0.4.8.22")

    // Official lightweight C-based TUN-to-SOCKS5 + mapdns engine (625 KB AAR)
    implementation(files("libs/hev-socks5-tunnel.aar"))

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
