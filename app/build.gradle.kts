plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.bataifi"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.bataifi"
        minSdk = 24
        targetSdk = 34
        // versionCode/versionName track the GitHub release tag number
        // (workflow publishes tag v<run_number> and passes
        // -PversionCode=<run_number>).
        val vc = (findProperty("versionCode") as String?)?.toIntOrNull() ?: 1
        versionCode = vc
        versionName = vc.toString()
    }

    signingConfigs {
        // Fixed release key from the first release, so updates install
        // over the old version. The workflow decrypts the keystore from
        // signing/release.jks.enc with the KEYSTORE_PASSWORD secret and
        // passes its path/password via environment variables. The key
        // itself and its password never live in this repo in plain form.
        // Without those variables (local builds) it falls back to debug.
        create("releaseKey") {
            val ksPath = System.getenv("KEYSTORE_PATH")
            if (!ksPath.isNullOrBlank()) {
                storeFile = file(ksPath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS") ?: "bataifi"
                keyPassword = System.getenv("KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (!System.getenv("KEYSTORE_PATH").isNullOrBlank()) {
                signingConfigs.getByName("releaseKey")
            } else {
                signingConfigs.getByName("debug")
            }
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
