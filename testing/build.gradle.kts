plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}
android {
    namespace = "dev.channelcinema.testing"
    compileSdk = 35
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    api(project(":core:model"))
    api(project(":core:streaming"))
    api(libs.kotlinx.coroutines.core)
    api(libs.coroutines.test)
    api(libs.junit)
    api(libs.mockk)
}
