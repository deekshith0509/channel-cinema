// Run scripts/build-tgfast.sh first to populate libs/tgfast.aar.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "dev.channelcinema.core.botengine"
    compileSdk = 35
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    // gomobile-generated AAR — build with scripts/build-tgfast.sh
    api(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar"))))
    api(project(":core:model"))
    api(project(":core:streaming"))
    implementation(libs.kotlinx.coroutines.android)
}
