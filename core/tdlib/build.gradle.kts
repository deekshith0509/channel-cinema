plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}
android {
    namespace = "dev.channelcinema.core.tdlib"
    compileSdk = 35
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    // JNI libs are placed in src/main/jniLibs/<abi>/ by build-tdlib.sh
}
dependencies {
    implementation(libs.kotlinx.coroutines.android)
}
