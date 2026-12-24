plugins {
    alias(libs.plugins.application)
    alias(libs.plugins.kotlin)
    alias(libs.plugins.compose)
}
android {
    namespace = "studio.galaxy.discovery"
    compileSdk = 36
    defaultConfig {
        applicationId = "studio.galaxy.discovery"
        minSdk = 31
        targetSdk = 36
        versionCode = 44
        versionName = "1.1.0-rc10"
    }
    buildTypes {
        getByName("release") {
            // Configure release signing outside this repository.

            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "rc.pro")
        }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { jvmToolchain(21); compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    implementation(project(":core:camera"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material)
    implementation(libs.activity)
    implementation(libs.lifecycle)
    implementation(libs.coroutines)
}
