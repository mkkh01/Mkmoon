import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.mkkh01.livegametranslator"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.mkkh01.livegametranslator"
        minSdk = 26
        targetSdk = 36
        versionCode = 15
        versionName = "1.0.14"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // ML Kit ships native libraries for 4 ABIs; every phone this app targets is arm64 or
        // armeabi-v7a, so the x86 variants are dropped to keep the APK small.
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
        resourceConfigurations += listOf("ar", "en")
        vectorDrawables.useSupportLibrary = true
    }

    // A stable signing key is required: an unsigned or re-signed APK is rejected by Android with
    // "package appears to be invalid" / "app not installed".
    // The key is NOT in Git (see .gitignore); CI falls back to the default debug signing.
    val keystorePropertiesFile = rootProject.file("keystore.properties")
    val keystoreProperties = Properties().apply {
        if (keystorePropertiesFile.exists()) keystorePropertiesFile.inputStream().use { load(it) }
    }
    val devKeystore = file(keystoreProperties.getProperty("storeFile") ?: "../keystore/lgt-dev.jks")

    signingConfigs {
        create("dev") {
            if (devKeystore.exists()) {
                storeFile = devKeystore
                storePassword = keystoreProperties.getProperty("storePassword") ?: "lgt-dev-pass"
                keyAlias = keystoreProperties.getProperty("keyAlias") ?: "lgt-dev"
                keyPassword = keystoreProperties.getProperty("keyPassword") ?: "lgt-dev-pass"
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            isDebuggable = true
            if (devKeystore.exists()) signingConfig = signingConfigs.getByName("dev")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // NOTE: a release APK must be signed with a private keystore that is NOT stored in
            // this repository. See docs/BUILD_AND_RELEASE.md before distributing a release build.
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
            freeCompilerArgs.add("-Xjvm-default=all")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
            )
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.datastore.preferences)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.kotlinx.coroutines.android)

    // OCR (bundled model, works offline, no Play Services required)
    implementation(libs.mlkit.text.recognition)
    // On-device neural machine translation (models downloaded once, then offline)
    implementation(libs.mlkit.translate)
    // Source language auto-detection
    implementation(libs.mlkit.language.id)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockk)

    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}

// The build machine has 2 GB of RAM: one test worker, small heap, no parallelism.
tasks.withType<Test>().configureEach {
    maxParallelForks = 1
    maxHeapSize = "512m"
    systemProperty("junit.jupiter.execution.parallel.enabled", "false")
}
