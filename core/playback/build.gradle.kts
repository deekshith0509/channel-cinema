plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}
android {
    namespace = "dev.channelcinema.core.playback"
    compileSdk = 35
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.isReturnDefaultValues = true
    }
}
dependencies {
    api(project(":core:model"))
    api(project(":core:streaming"))
    api(project(":core:transport-content"))
    api(project(":core:transport-http"))
    api(project(":core:players"))
    api(project(":core:database"))
    api(project(":core:telegram"))
    api(libs.kotlinx.coroutines.android)
    api(libs.media3.exoplayer)
    api(libs.media3.exoplayer.hls)
    api(libs.media3.session)
    api(libs.media3.datasource)
    implementation(libs.media3.ffmpeg.decoder)
    implementation(libs.work.runtime.ktx)
    api("androidx.core:core-ktx:1.15.0")
    implementation(libs.datastore.preferences)
    testImplementation(project(":testing"))
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
