import java.util.Properties
import java.io.FileInputStream

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.hilt.android)
    alias(libs.plugins.ksp)
}

val localProperties = Properties().apply {
    val localPropertiesFile = rootProject.file("local.properties")
    if (localPropertiesFile.exists()) {
        FileInputStream(localPropertiesFile).use { load(it) }
    }
}
fun resolveReleaseProperty(localKey: String, envKey: String): String? =
    localProperties.getProperty(localKey)?.takeIf { it.isNotBlank() }
        ?: System.getenv(envKey)?.takeIf { it.isNotBlank() }

val googleWebClientIdRaw = (resolveReleaseProperty("GOOGLE_WEB_CLIENT_ID", "CALLVAULT_GOOGLE_WEB_CLIENT_ID") ?: "")
    .trim()
val googleWebClientId = googleWebClientIdRaw
    .replace("\\", "\\\\")
    .replace("\"", "\\\"")

android {
    namespace = "com.callvault.app"
    compileSdk = 36

    defaultConfig {
        // Do not change: tied to the Google OAuth Android client
        applicationId = "com.callvault.app"
        minSdk = 29
        targetSdk = 36
        versionCode = 13
        versionName = "1.0.12"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"$googleWebClientId\"")
    }

    signingConfigs {
        create("release") {
            val keystorePath = localProperties.getProperty("KEYSTORE_PATH") ?: System.getenv("CALLVAULT_KEYSTORE_PATH")
            val keystorePassword = localProperties.getProperty("KEYSTORE_PASSWORD") ?: System.getenv("CALLVAULT_KEYSTORE_PASSWORD")
            val keyAlias = localProperties.getProperty("KEY_ALIAS") ?: System.getenv("CALLVAULT_KEY_ALIAS")
            val keyPassword = localProperties.getProperty("KEY_PASSWORD") ?: System.getenv("CALLVAULT_KEY_PASSWORD")

            if (!keystorePath.isNullOrBlank() && file(keystorePath).exists()) {
                storeFile = file(keystorePath)
                storePassword = keystorePassword
                this.keyAlias = keyAlias
                this.keyPassword = keyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            // Both debug and release must use "com.callvault.app" without a suffix
            // to match the package name registered in the Google Cloud Console OAuth 2.0 Client ID.
            isDebuggable = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
        managedDevices {
            localDevices {
                maybeCreate("pixel2Api29").apply {
                    device = "Pixel 2"
                    apiLevel = 29
                    systemImageSource = "aosp"
                }
                maybeCreate("pixel4Api31").apply {
                    device = "Pixel 4"
                    apiLevel = 31
                    systemImageSource = "aosp"
                }
                maybeCreate("pixel6Api33").apply {
                    device = "Pixel 6"
                    apiLevel = 33
                    systemImageSource = "google"
                }
                maybeCreate("pixel7Api34").apply {
                    device = "Pixel 7"
                    apiLevel = 34
                    systemImageSource = "google"
                }
                maybeCreate("pixel8Api35").apply {
                    device = "Pixel 8"
                    apiLevel = 35
                    systemImageSource = "google"
                }
                maybeCreate("pixel9Api36").apply {
                    device = "Pixel 8"
                    apiLevel = 36
                    systemImageSource = "google"
                }
            }
            groups {
                maybeCreate("allApiLevels").apply {
                    targetDevices.add(localDevices.getByName("pixel2Api29"))
                    targetDevices.add(localDevices.getByName("pixel4Api31"))
                    targetDevices.add(localDevices.getByName("pixel6Api33"))
                    targetDevices.add(localDevices.getByName("pixel7Api34"))
                    targetDevices.add(localDevices.getByName("pixel8Api35"))
                    targetDevices.add(localDevices.getByName("pixel9Api36"))
                }
            }
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
        freeCompilerArgs.addAll(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=kotlinx.coroutines.ExperimentalCoroutinesApi",
            "-Xannotation-default-target=param-property"
        )
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.ui.text.google.fonts)
    implementation(libs.haze)

    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.androidx.datastore.preferences)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.navigation.compose)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.room.paging)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.paging.runtime)
    implementation(libs.androidx.paging.compose)

    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)

    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)

    // Auth & Credential Manager
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    implementation(libs.androidx.biometric)
    implementation(libs.googleid)
    implementation(libs.play.services.auth)

    // Splash Screen
    implementation(libs.androidx.core.splashscreen)

    // Networking (Drive REST API)
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.mockk)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.androidx.work.testing)
    testImplementation(libs.androidx.test.core)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.robolectric)

    debugImplementation(platform(libs.androidx.compose.bom))
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

gradle.taskGraph.whenReady {
    val releaseSigningTasks = setOf(
        "validateSigningRelease",
        "packageRelease",
        "packageReleaseBundle",
        "signReleaseBundle",
        "assembleRelease",
        "bundleRelease",
        "installRelease"
    )
    val isReleasePackagingRequested = allTasks.any { task ->
        task.project == project && task.name in releaseSigningTasks
    }
    if (isReleasePackagingRequested) {
        val allowMissingOAuth =
            (project.findProperty("allowMissingWebClientId")?.toString()?.toBooleanStrictOrNull()) == true
        val webClientIdRegex = Regex("^[0-9]+-[A-Za-z0-9_-]+\\.apps\\.googleusercontent\\.com$")
        if (!allowMissingOAuth && !webClientIdRegex.matches(googleWebClientIdRaw)) {
            throw GradleException(
                "Release OAuth configuration is missing or invalid. Set GOOGLE_WEB_CLIENT_ID in local.properties " +
                    "(or CALLVAULT_GOOGLE_WEB_CLIENT_ID env var) to your Web application Client ID " +
                    "(*.apps.googleusercontent.com), or pass -PallowMissingWebClientId=true for an unconfigured BYO-Cloud build."
            )
        }

        val keystorePath = resolveReleaseProperty("KEYSTORE_PATH", "CALLVAULT_KEYSTORE_PATH")
        val keystorePassword = resolveReleaseProperty("KEYSTORE_PASSWORD", "CALLVAULT_KEYSTORE_PASSWORD")
        val keyAlias = resolveReleaseProperty("KEY_ALIAS", "CALLVAULT_KEY_ALIAS")
        val keyPassword = resolveReleaseProperty("KEY_PASSWORD", "CALLVAULT_KEY_PASSWORD")

        val missing = buildList {
            if (keystorePath == null) add("KEYSTORE_PATH (or env CALLVAULT_KEYSTORE_PATH)")
            if (keystorePassword == null) add("KEYSTORE_PASSWORD (or env CALLVAULT_KEYSTORE_PASSWORD)")
            if (keyAlias == null) add("KEY_ALIAS (or env CALLVAULT_KEY_ALIAS)")
            if (keyPassword == null) add("KEY_PASSWORD (or env CALLVAULT_KEY_PASSWORD)")
        }
        if (missing.isNotEmpty()) {
            throw GradleException(
                "Release signing configuration is incomplete. Missing: ${missing.joinToString(", ")}. " +
                    "Configure release keystore properties in local.properties or environment variables. " +
                    "Release builds will not fall back to the debug keystore."
            )
        }
        if (!file(keystorePath!!).exists()) {
            throw GradleException(
                "Release keystore file not found at '$keystorePath'. " +
                    "Verify KEYSTORE_PATH / CALLVAULT_KEYSTORE_PATH points to an existing keystore."
            )
        }
    }
}
