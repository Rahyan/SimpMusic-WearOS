import com.android.build.gradle.internal.tasks.CompileArtProfileTask
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.aboutlibraries)
}

kotlin {
    jvmToolchain(21)
}

// Keep the public cache keyed to the exact APK scripts without inflating them
// a second time on the watch. Providers track the inputs for configuration caching.
val guestRuntimeDigest = MessageDigest.getInstance("SHA-256").run {
    listOf("solver-polyfill.js", "solver-lib.js", "solver-host.js", "solver-core.js").forEachIndexed { index, name ->
        if (index != 0) update(0.toByte())
        val script = layout.projectDirectory.file("src/main/assets/standalone-player/$name")
        update(providers.fileContents(script).asBytes.get())
    }
    digest().joinToString("") { "%02x".format(it) }
}

android {
    buildFeatures { buildConfig = true }
    namespace = "com.maxrave.kotlinytmusicscraper"
    compileSdk = 36
    // Exercise current background-service and network restrictions in the isolated test APK.
    testOptions.targetSdk = 36
    sourceSets.getByName("test").java.srcDir("src/sharedTest/java")
    sourceSets.getByName("androidTest").java.srcDir("src/sharedTest/java")

    defaultConfig {
        minSdk = 26
        buildConfigField("String", "GUEST_RUNTIME_SHA256", "\"$guestRuntimeDigest\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }
    kotlin {
        jvmToolchain(21)
    }
    packaging {
        jniLibs.useLegacyPackaging = true
        jniLibs.excludes +=
            listOf(
                "META-INF/META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/license.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/notice.txt",
                "META-INF/ASL2.0",
                "META-INF/asm-license.txt",
                "META-INF/notice",
                "META-INF/*.kotlin_module",
            )
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
}

dependencies {
    coreLibraryDesugaring(libs.desugaring)
    implementation(libs.core.ktx)
    implementation(libs.appcompat)
    implementation(libs.androidx.ui.text.android)
    implementation(libs.androidx.webkit)
    testImplementation(libs.junit)
    testImplementation("org.mockito:mockito-core:5.20.0")
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.okhttp3.dnsoverhttps)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.espresso.core)
    implementation(project(":j2v8"))

    implementation(project(":common"))
    implementation(libs.play.services.wearable)

    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.cio)
    implementation(libs.ktor.client.encoding)
    implementation(libs.ktor.client.okhttp)
    // The vendored provider requests older DNS/Brotli modules; align their OkHttp internals.
    implementation(platform(libs.okhttp3.bom))
    implementation("com.squareup.okhttp3:okhttp-brotli")
    implementation(libs.cronet.embedded)
    implementation(libs.cronet.okhttp)
    implementation(libs.ktor.client.logging)
    implementation(libs.ktor.serialization.kotlinx.json)
    implementation(libs.ktor.client.content.negotiation)
    implementation(libs.ktor.serialization.kotlinx.xml)
    implementation(libs.ktor.serialization.kotlinx.protobuf)

    implementation(libs.brotli.dec)

    implementation(libs.kotlin.reflect)
    implementation(libs.gson)

    implementation(libs.ksoup.html)
    implementation(libs.ksoup.entities)
    implementation(libs.smart.exception)

    implementation(project(mapOf("path" to ":youtubeapi")))
    implementation(project(mapOf("path" to ":sharedutils")))
    implementation(libs.newpipe.extractor) {
        // NewPipe calls Rhino's interpreter directly; Android has no javax.script engine API.
        exclude(group = "org.mozilla", module = "rhino-engine")
    }
    // Public request-building helpers expose nanojson types; match the extractor's runtime copy.
    implementation("com.github.TeamNewPipe:nanojson:e9d656ddb49a412a5a0a5d5ef20ca7ef09549996")

}
tasks.withType<CompileArtProfileTask> {
    enabled = false
}
