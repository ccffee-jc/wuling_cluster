import java.io.File
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

private fun loadPropsIfExists(file: File): Properties = Properties().apply {
    if (file.isFile && file.canRead()) {
        file.inputStream().use { load(it) }
    }
}

val rootLocalFile = rootProject.file("local.properties")
val appLocalFile = project.file("local.properties")
val rootLocalProps = loadPropsIfExists(rootLocalFile)
val appLocalProps = loadPropsIfExists(appLocalFile)

val configuredNdkVersion =
    providers.gradleProperty("cluster.ndkVersion").orNull?.trim()?.takeIf { it.isNotEmpty() }
        ?: appLocalProps.getProperty("cluster.ndkVersion")?.trim()?.takeIf { it.isNotEmpty() }
        ?: rootLocalProps.getProperty("cluster.ndkVersion")?.trim()?.takeIf { it.isNotEmpty() }
        ?: "26.1.10909125"

val configuredVersionName =
    providers.gradleProperty("clusterVersionName").orNull?.trim()?.takeIf { it.isNotEmpty() }
        ?: "1.0.4"

val configuredVersionCode =
    providers.gradleProperty("clusterVersionCode").orNull?.trim()?.toIntOrNull()
        ?: 10004

val releaseStoreFilePath = System.getenv("RELEASE_STORE_FILE")?.trim().orEmpty()
val releaseStorePassword = System.getenv("RELEASE_STORE_PASSWORD").orEmpty()
val releaseKeyAlias = System.getenv("RELEASE_KEY_ALIAS")?.trim().orEmpty()
val releaseKeyPassword = System.getenv("RELEASE_KEY_PASSWORD").orEmpty()
val hasReleaseSigning =
    releaseStoreFilePath.isNotEmpty() &&
        File(releaseStoreFilePath).isFile &&
        releaseStorePassword.isNotEmpty() &&
        releaseKeyAlias.isNotEmpty() &&
        releaseKeyPassword.isNotEmpty()

android {
    namespace = "org.wulingcluster.hub"
    compileSdk = 34
    ndkVersion = configuredNdkVersion

    defaultConfig {
        applicationId = "org.wulingcluster.hub"
        minSdk = 28
        targetSdk = 34
        versionCode = configuredVersionCode
        versionName = configuredVersionName
        ndk {
            abiFilters += if (providers.gradleProperty("emulatorAbi").isPresent) listOf("x86_64") else listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = File(releaseStoreFilePath)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    // Optional, isolated store UI tests alongside an installed head unit service.
    buildTypes {
        getByName("debug") {
            if (providers.gradleProperty("storeSandbox").isPresent) applicationIdSuffix = ".storetest"
            else if (providers.gradleProperty("studioSandbox").isPresent) applicationIdSuffix = ".studiotest"
        }
        getByName("release") {
            isDebuggable = false
            isMinifyEnabled = false
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        create("benchmark") {
            initWith(getByName("release"))
            matchingFallbacks += listOf("release")
            isDebuggable = false
            isMinifyEnabled = true
            // Installable on the same bench as debug. Never use this key for distribution.
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "benchmark-rules.pro")
        }
    }

    // Only the debug variant includes navigation fixtures and the preview controls.
    sourceSets.getByName("benchmark").java.srcDir("src/release/java")

    buildFeatures {
        compose = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20231013")
    implementation(project(":cluster-sdk"))
    implementation(project(":core-protocol"))
    implementation(project(":core-theme"))
    implementation(project(":theme-visual-nav-fullbleed"))
    implementation(project(":feature-dji-navmap"))
    implementation(project(":core-renderer"))

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.2")
    implementation(platform("androidx.compose:compose-bom:2024.06.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
}
