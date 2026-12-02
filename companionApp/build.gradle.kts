plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.compose.compiler)
}

val companionChannelApplicationId =
    providers
        .gradleProperty("simpmusic.companion.applicationId")
        .orElse(providers.gradleProperty("simpmusic.applicationId"))
        .get()

kotlin {
    jvmToolchain(21)
}

android {
    namespace = "com.maxrave.simpmusic.companion"
    compileSdk = 36

    defaultConfig {
        applicationId = companionChannelApplicationId
        minSdk = 26
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Companion test updates can advance independently of the installed watch app.
        versionCode = providers.gradleProperty("simpmusic.companion.versionCode")
            .orElse(libs.versions.version.code).get().toInt()
        versionName = providers.gradleProperty("simpmusic.companion.versionName")
            .orElse(libs.versions.version.name).get()
        vectorDrawables.useSupportLibrary = true
        providers.gradleProperty("simpmusic.companion.abis").orNull?.let { abis ->
            val requested = abis.split(',').filter { it.isNotBlank() }
            require(requested.isNotEmpty() && requested.all { it in setOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64") })
            ndk.abiFilters.addAll(requested)
        }
        buildConfigField("String", "COMPANION_CHANNEL_APPLICATION_ID", "\"$companionChannelApplicationId\"")
    }

    buildTypes {
        release {
            if (!providers.gradleProperty("simpmusic.companion.abis").isPresent) ndk.abiFilters.addAll(listOf("armeabi-v7a", "arm64-v8a"))
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        debug {
            applicationIdSuffix = ".dev"
            versionNameSuffix = "-companion-dev"
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
    // GitHub distributes a universal APK; compress native libraries as in the optional full phone app.
    packaging.jniLibs.useLegacyPackaging = true
    packaging.resources.excludes += listOf("META-INF/DEPENDENCIES", "META-INF/LICENSE", "META-INF/LICENSE.txt", "META-INF/NOTICE", "META-INF/NOTICE.txt", "META-INF/*.kotlin_module")
}

dependencies {
    coreLibraryDesugaring(libs.desugaring)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.espresso.core)
    val composeBom = platform(libs.compose.bom)
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation(project(":common"))
    implementation(project(":domain"))
    implementation(project(":data"))
    implementation(project(":kotlinYtmusicScraper"))
    implementation(project(":media3"))
    implementation(libs.media3.common)
    implementation(libs.work.runtime.ktx)
    implementation(platform(libs.koin.bom))
    implementation(libs.koin.core)
    implementation(libs.koin.android)
    implementation(libs.core.ktx)
    implementation(libs.appcompat)
    implementation(libs.material)
    implementation(libs.lifecycle.runtime.ktx)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.activity.compose)
    implementation(libs.compose.material3.lib)
    implementation(libs.compose.ui)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.ui.tooling.preview)
    implementation(libs.coroutines.android)
    implementation(libs.play.services.wearable)
    implementation(libs.androidx.webkit)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)

    debugImplementation(libs.ui.tooling)
    testImplementation(libs.junit)
    testImplementation(libs.org.json)
}
