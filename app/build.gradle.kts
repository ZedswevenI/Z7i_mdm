import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

val keystoreProperties = Properties()
val keystorePropertiesFile = rootProject.file("keystore.properties")

if (keystorePropertiesFile.exists()) {
    keystoreProperties.load(FileInputStream(keystorePropertiesFile))
}

// Server used by debug builds. Set mdm.devServerUrl in local.properties.
// The default, 10.0.2.2, is this computer as seen from the Android emulator.
val localProperties = Properties()
val localPropertiesFile = rootProject.file("local.properties")

if (localPropertiesFile.exists()) {
    FileInputStream(localPropertiesFile).use { localProperties.load(it) }
}

val devServerUrl = localProperties.getProperty("mdm.devServerUrl", "http://10.0.2.2:3000")

android {
    namespace = "com.suguna.mdm"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.suguna.mdm"
        minSdk = 26
        targetSdk = 34
        versionCode = 6
        versionName = "1.7"
    }

    // Without keystore.properties, debug builds work and release builds are left unsigned
    signingConfigs {
        if (keystorePropertiesFile.exists()) {
            create("release") {
                storeFile = file(keystoreProperties["storeFile"] as String)
                storePassword = keystoreProperties["storePassword"] as String
                keyAlias = keystoreProperties["keyAlias"] as String
                keyPassword = keystoreProperties["keyPassword"] as String
            }
        }
    }


    buildTypes {
        debug {
            // The development server on this computer has no HTTPS
            manifestPlaceholders["cleartext"] = "true"
            buildConfigField("String", "SERVER_URL", "\"$devServerUrl\"")
        }
        release {
            manifestPlaceholders["cleartext"] = "false"
            buildConfigField("String", "SERVER_URL", "\"https://mdmapi.z7i.in\"")
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.lifecycle.service)
    implementation(libs.lifecycle.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.gson)
}
