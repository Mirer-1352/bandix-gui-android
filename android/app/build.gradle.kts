plugins {
    id("com.android.application") version "9.3.0"
}
android {
    namespace = "io.github.mirer1352.bandix"
    compileSdk = 37
    defaultConfig {
        applicationId = "io.github.mirer1352.bandix"
        minSdk = 26
        targetSdk = 35
        versionCode = 9
        versionName = "1.0.1"
    }
    buildFeatures {
        buildConfig = true
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
