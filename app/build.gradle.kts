plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Push notifications (Firebase): the project file comes from a GitHub secret at build time and is never in the repository.
// A build without it still works, without push notifications.
if (file("google-services.json").exists()) apply(plugin = "com.google.gms.google-services")

android {
    namespace = "com.avip.quotationmaker"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.avip.quotationmaker"
        minSdk = 26
        targetSdk = 34
        // GitHub Actions sets VERSION_CODE for every build, so each release is newer
        // than the last and the app can update itself.
        val buildNumber = (System.getenv("VERSION_CODE") ?: "1").toInt()
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"
    }

    // Same signing key on every build, so new versions install over old ones.
    signingConfigs {
        create("avip") {
            storeFile = file("release.keystore")
            storePassword = "avipest2026"
            keyAlias = "avipestimate"
            keyPassword = "avipest2026"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("avip")
        }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("avip")
        }
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("com.google.android.material:material:1.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    // push notifications: the office tells the phone at once when a lead is given to its person
    implementation(platform("com.google.firebase:firebase-bom:33.1.2"))
    implementation("com.google.firebase:firebase-messaging")
    // GPS camera for site photos (same as AVIP GPSCam)
    val camerax = "1.3.4"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
}
