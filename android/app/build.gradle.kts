import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        file.inputStream().use(::load)
    }
}

fun localProperty(name: String, defaultValue: String = ""): String =
    localProperties.getProperty(name) ?: defaultValue

android {
    namespace = "com.kitty.agent"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "com.kitty.agent"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 1
        versionName = "0.1.0"

        buildConfigField(
            "String",
            "KITTY_CLAUDE_PROXY_BASE_URL",
            "\"${localProperty("KITTY_CLAUDE_PROXY_BASE_URL")}\"",
        )
        buildConfigField(
            "String",
            "KITTY_POSTHOG_API_KEY",
            "\"${localProperty("KITTY_POSTHOG_API_KEY")}\"",
        )
        buildConfigField(
            "String",
            "KITTY_POSTHOG_HOST",
            "\"${localProperty("KITTY_POSTHOG_HOST", "https://us.i.posthog.com")}\"",
        )
        buildConfigField("String", "KITTY_OPENWAKEWORD_ASSET", "\"hi_kitty.onnx\"")
        buildConfigField(
            "String",
            "KITTY_REALTIME_MODEL",
            "\"${localProperty("KITTY_REALTIME_MODEL", "gpt-realtime-2")}\"",
        )
        buildConfigField(
            "String",
            "KITTY_REALTIME_VOICE",
            "\"${localProperty("KITTY_REALTIME_VOICE")}\"",
        )
        buildConfigField(
            "Boolean",
            "KITTY_REALTIME_ENABLED",
            localProperty("KITTY_REALTIME_ENABLED", "true"),
        )
        buildConfigField(
            "String",
            "KITTY_ELEVENLABS_VOICE_ID",
            "\"${localProperty("KITTY_ELEVENLABS_VOICE_ID")}\"",
        )
        buildConfigField(
            "String",
            "KITTY_ELEVENLABS_MODEL_ID",
            "\"${localProperty("KITTY_ELEVENLABS_MODEL_ID", "eleven_flash_v2_5")}\"",
        )
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        jvmToolchain(17)
    }
}

dependencies {
    implementation(project(":core:accessibility"))
    implementation(project(":core:agent"))
    implementation(project(":core:analytics"))
    implementation(project(":core:common"))
    implementation(project(":core:data"))
    implementation(project(":core:device"))
    implementation(project(":core:model"))
    implementation(project(":core:network"))
    implementation(project(":core:overlay"))
    implementation(project(":core:voice"))

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.hilt.android)

    ksp(libs.hilt.compiler)

    debugImplementation(libs.compose.ui.tooling)
}
