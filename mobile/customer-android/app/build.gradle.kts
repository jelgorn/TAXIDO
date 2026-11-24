import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val local = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
fun endpoint(name: String): String {
    val value = local.getProperty(name, "")
    require(value.none { it == '"' || it == '\\' || it.isISOControl() }) { "Invalid base URL" }
    return "\"$value\""
}
fun googleKey(variant: String): String {
    val value = local.getProperty("taxido.$variant.google.key", "").trim()
    require(value.isEmpty() || value.matches(Regex("[A-Za-z0-9_-]{20,200}"))) { "Invalid Customer Google key" }
    return if (local.getProperty("taxido.$variant.google.enabled", "false") == "true") value else ""
}

android {
    namespace = "eu.taxido.customer"
    compileSdk = 37
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "eu.taxido.customer"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            buildConfigField("String", "API_BASE_URL", endpoint("taxido.debug.baseUrl"))
            buildConfigField("String", "GOOGLE_KEY", "\"${googleKey("debug")}\"")
            manifestPlaceholders["customerGoogleKey"] = googleKey("debug")
        }
        release {
            buildConfigField("String", "API_BASE_URL", endpoint("taxido.release.baseUrl"))
            buildConfigField("String", "GOOGLE_KEY", "\"${googleKey("release")}\"")
            manifestPlaceholders["customerGoogleKey"] = googleKey("release")
            // Unsigned: Customer production signing is configured independently outside Git.
            isMinifyEnabled = false
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isReturnDefaultValues = false }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
buildscript { dependencies { classpath(libs.kotlin.gradle) } }
dependencyLocking { lockAllConfigurations() }

dependencies {
    implementation(libs.core.splashscreen)
    implementation(libs.android.core)
    implementation(libs.android.browser)
    implementation(libs.maps.compose)
    implementation(libs.maps)
    implementation(libs.places)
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
