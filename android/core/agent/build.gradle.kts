plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.kitty.agent.core.agent"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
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
    implementation(project(":core:analytics"))
    implementation(project(":core:model"))
    implementation(project(":core:network"))
    implementation(project(":core:overlay"))
    implementation(project(":core:virtualdisplay"))
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
}
