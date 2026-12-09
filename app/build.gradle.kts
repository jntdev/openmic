plugins {
    id("com.android.application")
}

android {
    namespace = "app.openmic"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.openmic"
        minSdk = 26
        targetSdk = 34
        versionCode = 2
        versionName = "1.1"
    }

    // Clé de signature fixe (hors dépôt : fichier local ou secret GitHub KEYSTORE_B64),
    // pour que les mises à jour s'installent par-dessus sans désinstaller.
    val keystore = file("openmic.keystore")
    signingConfigs {
        create("openmic") {
            storeFile = keystore
            storePassword = "openmic"
            keyAlias = "openmic"
            keyPassword = "openmic"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (keystore.exists()) "openmic" else "debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}
