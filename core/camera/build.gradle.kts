plugins {
    alias(libs.plugins.library)
    alias(libs.plugins.kotlin)
}
android {
    namespace = "studio.galaxy.discovery.camera"
    compileSdk = 36
    defaultConfig { minSdk = 31 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { jvmToolchain(21); compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    api(project(":core:model"))
    api(libs.camera.core)
    api(libs.camera.camera2)
    api(libs.camera.video)
    api(libs.camera.lifecycle)
    api(libs.camera.view)
    implementation(libs.camera.extensions)
    implementation(libs.exif)
    implementation(libs.coroutines)
}
