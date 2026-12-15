import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.google.services)
}

// Permanent release key (keystore/ in the project root, not shared). Every update must be signed with it.
val keystoreProperties = Properties().apply {
    rootProject.file("keystore/keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

// Google Maps key: MAPS_API_KEY in local.properties, otherwise the Firebase project's Android key (the same Cloud
// project – it needs "Maps SDK for Android" allowed). Maps keys end up in the APK anyway; restrict them to the app.
val mapsApiKey: String = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}.getProperty("MAPS_API_KEY")?.takeIf { it.isNotBlank() }
    ?: Regex(""""current_key"\s*:\s*"([^"]+)"""").find(file("google-services.json").readText())?.groupValues?.get(1).orEmpty()

android {
    namespace = "sk.libreta.app"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "sk.libreta.app"
        minSdk = 26
        targetSdk = 37
        versionCode = 34
        versionName = "1.33"

        manifestPlaceholders["mapsApiKey"] = mapsApiKey

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (!keystoreProperties.isEmpty) {
            create("release") {
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        // Same key as release, so a development build installs over a distributed one (and back) without uninstalling.
        debug {
            signingConfig = signingConfigs.findByName("release")
        }
        release {
            signingConfig = signingConfigs.findByName("release")
            optimization {
                enable = false
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.firebase.firestore)
    // Reading the photographed delivery sheet on the phone (model from Google Play services, keeps the APK small).
    implementation(libs.mlkit.text.recognition)
    // Drivers' map and the route map (Google Maps with the phone's own position).
    implementation(libs.play.services.maps)
    testImplementation(libs.junit)
    // The Android stub of org.json does nothing in unit tests (SharedPayrollTest reads JSON).
    testImplementation("org.json:json:20240303")
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}