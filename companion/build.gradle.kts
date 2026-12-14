plugins {
    id("com.android.application")
}

android {
    namespace = "dev.syed.tvpilot.companion"
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.syed.tvpilot.companion"
        minSdk = 24
        targetSdk = 34
        versionCode = 2
        versionName = "1.1"
    }

    val stableKeystore = (project.findProperty("tvpilotKeystore") as String?)?.let { file(it) }?.takeIf { it.exists() }
    signingConfigs {
        if (stableKeystore != null) create("stable") {
            storeFile = stableKeystore
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("stable") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
