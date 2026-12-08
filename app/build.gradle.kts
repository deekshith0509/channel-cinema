import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.about.libraries)
}

val localProps = Properties().apply { rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }

fun cred(key: String, env: String): String? =
    (localProps.getProperty(key) ?: System.getenv(env) ?: project.findProperty(key) as String?)?.takeIf { it.isNotBlank() }

android {
    namespace = "dev.channelcinema.app"
    compileSdk = 35

    signingConfigs {
        create("release") {
            val ksPath = System.getenv("SIGNING_KEYSTORE_PATH")
            val alias = System.getenv("SIGNING_KEY_ALIAS")
            val keyPass = System.getenv("SIGNING_KEY_PASSWORD")
            val storePass = System.getenv("SIGNING_STORE_PASSWORD")
            if (ksPath != null && alias != null && keyPass != null && storePass != null) {
                storeFile = file(ksPath)
                keyAlias = alias
                keyPassword = keyPass
                storePassword = storePass
            }
        }
    }

    defaultConfig {
        applicationId = "dev.channelcinema.app"
        minSdk = 26
        targetSdk = 35
        versionCode = (System.getenv("BUILD_NUMBER") ?: "1").toIntOrNull() ?: 1
        versionName = System.getenv("BUILD_VERSION") ?: "1.0.0"
        val apiId = cred("tg.apiId", "TG_API_ID")
        val apiHash = cred("tg.apiHash", "TG_API_HASH")
        if (apiId == null || apiHash == null) {
            logger.warn("Get your own api_id/api_hash at https://my.telegram.org (API development tools); set tg.apiId/tg.apiHash in local.properties. Login will not work without them.")
        }
        buildConfigField("int", "TG_API_ID", apiId ?: "0")
        buildConfigField("String", "TG_API_HASH", "\"${apiHash ?: ""}\"")
        buildConfigField("String", "APP_VERSION", "\"$versionName\"")
        buildConfigField("boolean", "USE_TEST_DC", "false")
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (System.getenv("SIGNING_KEYSTORE_PATH") != null)
                signingConfigs.getByName("release")
            else
                signingConfigs.getByName("debug")
        }
    }

    flavorDimensions += "env"
    productFlavors {
        create("prod") { dimension = "env" }
        create("dcTest") {
            dimension = "env"
            applicationIdSuffix = ".testdc"
            versionNameSuffix = "-testdc"
            buildConfigField("boolean", "USE_TEST_DC", "true")
            resValue("string", "app_name", "Channel Cinema (Test DC)")
        }
    }
    sourceSets.getByName("prod").res.srcDir("src/prod/res")

    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    packaging {
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
        jniLibs { useLegacyPackaging = false }
    }
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    lint { abortOnError = false }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:tdlib"))
    implementation(project(":core:telegram"))
    implementation(project(":core:database"))
    implementation(project(":core:streaming"))
    implementation(project(":core:transport-content"))
    implementation(project(":core:transport-http"))
    implementation(project(":core:players"))
    implementation(project(":core:playback"))
    implementation(project(":core:botengine"))
    implementation(project(":core:mediainfo"))
    implementation(project(":core:sync"))

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.work.runtime.ktx)
    implementation(libs.navigation.compose)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.foundation)
    implementation(libs.compose.animation)
    implementation("androidx.compose.material:material-icons-extended")
    implementation(libs.datastore.preferences)
    implementation(libs.media3.ui)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.zxing.core)
    implementation(libs.coil.compose)
    implementation(libs.about.libraries.compose)
    debugImplementation(libs.compose.ui.tooling)
}
