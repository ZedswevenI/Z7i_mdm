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

// -Pname=value on the command line wins over local.properties
fun setting(name: String, default: String): String = (project.findProperty(name) as String?) ?: localProperties.getProperty(name, default)

val devServerUrl = setting("mdm.devServerUrl", "http://10.0.2.2:3000")
// Public half of the server's DEVICE_SIGNING_KEY ("npm run device-key" prints it). Not a secret, but each
// environment has its own, so a staging tablet can never take orders from production or the reverse.
val devPublicKey = setting("mdm.devPublicKey", "")
val stagingServerUrl = setting("mdm.stagingServerUrl", "https://staging.invalid")
val stagingPublicKey = setting("mdm.stagingPublicKey", "")
val productionServerUrl = setting("mdm.productionServerUrl", "https://mdmapi.z7i.in")
val productionPublicKey = setting("mdm.productionPublicKey", "")

android {
    namespace = "com.z7i.mdm"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.z7i.mdm"
        // The school's Samsung tablets run Android 11 or newer
        minSdk = 30
        targetSdk = 34
        versionCode = 32
        versionName = "2.0"
        // Without encryption only to a computer the tablet is tested from
        manifestPlaceholders["cleartext"] = "false"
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
            manifestPlaceholders["cleartext"] = "true"
            buildConfigField("String", "SERVER_URL", "\"$devServerUrl\"")
            buildConfigField("String", "POLICY_PUBLIC_KEY", "\"$devPublicKey\"")
        }
        release {
            buildConfigField("String", "SERVER_URL", "\"$productionServerUrl\"")
            buildConfigField("String", "POLICY_PUBLIC_KEY", "\"$productionPublicKey\"")
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    buildTypes {
        // Behaves like a release (USB debugging blocked, https only) but talks to the test server
        create("staging") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            versionNameSuffix = "-staging"
            buildConfigField("String", "SERVER_URL", "\"$stagingServerUrl\"")
            buildConfigField("String", "POLICY_PUBLIC_KEY", "\"$stagingPublicKey\"")
            matchingFallbacks += "release"
        }
        // For testing one real tablet by cable: the live server and the permanent key, but USB stays open. Never for students
        create("fieldtest") {
            initWith(getByName("debug"))
            manifestPlaceholders["cleartext"] = "false"
            signingConfig = signingConfigs.findByName("release")
            versionNameSuffix = "-usb-test"
            buildConfigField("String", "SERVER_URL", "\"$productionServerUrl\"")
            buildConfigField("String", "POLICY_PUBLIC_KEY", "\"$productionPublicKey\"")
            matchingFallbacks += "debug"
        }
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.maxHeapSize = "1200m"
            it.maxParallelForks = 2
            // Set by the end-to-end test of the backend
            listOf("mdm.e2e.code", "mdm.e2e.control", "mdm.screens").forEach { name -> (project.findProperty(name) as String?)?.let { v -> it.systemProperty(name, v) } }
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

// An app without the server's public key accepts no policy at all, so such a file must never be made
listOf("Release" to productionPublicKey, "Staging" to stagingPublicKey).forEach { (build, key) ->
    tasks.matching { it.name == "assemble$build" || it.name == "bundle$build" }.configureEach {
        doFirst { if (key.isBlank()) throw GradleException("Set mdm.${build.lowercase().replace("release", "production")}PublicKey in local.properties (see MDM_AUDIT/STAGING_AND_TABLET_TEST.md)") }
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.material)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.lifecycle.service)
    implementation(libs.lifecycle.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.androidx.test.core)
}
