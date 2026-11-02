import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val local = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
fun endpoint(name: String, defaultValue: String = ""): String {
    val value = local.getProperty(name, defaultValue)
    require(value.none { it == '"' || it == '\\' || it.isISOControl() }) { "Invalid base URL" }
    return "\"$value\""
}

android {
    namespace = "eu.taxido.mobile"
    compileSdk = 37
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "eu.taxido.mobile"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            buildConfigField("boolean", "RIDE_TRACKING_ENABLED", (providers.gradleProperty("taxido.uat.rideTracking").orNull == "true").toString())
            buildConfigField("String", "NAVIGATION_API_KEY", endpoint("taxido.debug.navigation.apiKey"))
            manifestPlaceholders["navigationApiKey"] = local.getProperty("taxido.debug.navigation.apiKey", "")
            buildConfigField("String", "API_BASE_URL", endpoint("taxido.debug.baseUrl"))
            for (key in listOf("appId", "apiKey", "projectId", "senderId", "environment"))
                buildConfigField("String", "PUSH_" + key.uppercase(), endpoint("taxido.debug.firebase.$key", if (key == "environment") "test" else ""))
        }
        release {
            buildConfigField("boolean", "RIDE_TRACKING_ENABLED", "false")
            buildConfigField("String", "NAVIGATION_API_KEY", endpoint("taxido.release.navigation.apiKey"))
            manifestPlaceholders["navigationApiKey"] = local.getProperty("taxido.release.navigation.apiKey", "")
            buildConfigField("String", "API_BASE_URL", endpoint("taxido.release.baseUrl"))
            for (key in listOf("appId", "apiKey", "projectId", "senderId", "environment"))
                buildConfigField("String", "PUSH_" + key.uppercase(), endpoint("taxido.release.firebase.$key"))
            // Unsigned output; signing material is supplied outside this repository.
            isMinifyEnabled = false
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isReturnDefaultValues = false }
    sourceSets.getByName("test").kotlin.directories += "src/navigationTest/java"
    sourceSets.getByName("androidTest").kotlin.directories += "src/navigationTest/java"
    sourceSets.getByName("test").kotlin.directories += "src/trackingTest/java"
    sourceSets.getByName("androidTest").kotlin.directories += "src/trackingTest/java"
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

// AGP built-in Kotlin uses this explicitly pinned KGP, shared with the Compose compiler.
buildscript { dependencies { classpath(libs.kotlin.gradle) } }

dependencyLocking { lockAllConfigurations() }

dependencies {
    coreLibraryDesugaring(libs.desugar)
    implementation(libs.google.navigation)
    implementation(libs.firebase.messaging)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.coroutines.android)
    implementation(libs.serialization.json)
    implementation(libs.okhttp)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.mockwebserver)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test)
    androidTestImplementation(libs.android.test.runner)
    androidTestImplementation(libs.android.test.junit)
    androidTestImplementation(libs.espresso.core)
    debugImplementation(libs.compose.ui.test.manifest)
}
