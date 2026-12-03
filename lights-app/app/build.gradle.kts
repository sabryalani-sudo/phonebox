import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Release signing comes from ~/.gradle/gradle.properties or the environment
// (LUMEN_STORE_FILE, LUMEN_STORE_PASSWORD, LUMEN_KEY_ALIAS, LUMEN_KEY_PASSWORD).
// Without them, release builds use the debug key so the project builds anywhere.
fun signingValue(name: String): String? = (project.findProperty(name) as String?) ?: System.getenv(name)

// Optional Home Connect developer app, so a personal build arrives with it filled in. Read from the
// git-ignored lights-app/local.properties or the environment (a CI secret); never commit it.
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
fun secretValue(name: String): String = (localProps.getProperty(name) ?: System.getenv(name) ?: "").replace("\"", "")

android {
    namespace = "app.lumen"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.sabryalani.lumen"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        buildConfigField("String", "HOME_CONNECT_CLIENT_ID", "\"${secretValue("HOME_CONNECT_CLIENT_ID")}\"")
        buildConfigField("String", "HOME_CONNECT_CLIENT_SECRET", "\"${secretValue("HOME_CONNECT_CLIENT_SECRET")}\"")
    }

    signingConfigs {
        val storeFile = signingValue("LUMEN_STORE_FILE")
        if (storeFile != null && file(storeFile).exists()) {
            create("release") {
                this.storeFile = file(storeFile)
                storePassword = signingValue("LUMEN_STORE_PASSWORD")
                keyAlias = signingValue("LUMEN_KEY_ALIAS")
                keyPassword = signingValue("LUMEN_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.foundation)
    implementation(libs.compose.animation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.androidx.graphics.shapes)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
}
