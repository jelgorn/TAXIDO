import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val synthetic = gradle.startParameter.projectProperties["taxido.synthetic"] == "true"
val local = Properties().apply {
    rootProject.file("local.properties").takeIf { !synthetic && it.exists() }?.inputStream()?.use { load(it) }
}
fun endpoint(name: String, defaultValue: String = ""): String {
    val value = if (synthetic && name.startsWith("taxido.debug.")) {
        if (name == "taxido.debug.baseUrl") {
            (gradle.startParameter.projectProperties["taxido.synthetic.baseUrl"] ?: "http://127.0.0.1:1").also {
                require(it.matches(Regex("http://(127[.]0[.]0[.]1|localhost|10[.]0[.]2[.]2):[0-9]{1,5}/?"))) {
                    "Synthetic backend must use a loopback or emulator host origin"
                }
            }
        } else defaultValue
    } else local.getProperty(name, defaultValue)
    require(value.none { it == '"' || it == '\\' || it.isISOControl() }) { "Invalid base URL" }
    return "\"$value\""
}
fun googleKey(variant: String): String {
    val value = local.getProperty("taxido.$variant.google.key", "").trim()
    require(value.isEmpty() || value.matches(Regex("[A-Za-z0-9_-]{20,200}"))) { "Invalid Customer Google key" }
    return if (local.getProperty("taxido.$variant.google.enabled", "false") == "true") value else ""
}
// Automated test tasks must never carry a live Google key; they run through test.ps1 with -Ptaxido.synthetic=true.
val automatedTestRequested = gradle.startParameter.taskNames.any { Regex("(?i)unittest|androidtest|^connected").containsMatchIn(it) }
// Support is e-mail only; an unset address hides the contact action instead of inventing one.
val supportEmail = (providers.gradleProperty("taxido.support.email").orNull ?: local.getProperty("taxido.support.email", "")).trim().also {
    require(it.isEmpty() || it.matches(Regex("[A-Za-z0-9._+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"))) { "Invalid support e-mail" }
}
val authLinkHost = local.getProperty("taxido.auth.linkHost", "sandbox.taxido.eu").also {
    require(it.matches(Regex("[a-z0-9]+([.-][a-z0-9]+)*\\.[a-z]{2,}"))) { "Invalid auth link host" }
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
        buildConfigField("String", "AUTH_LINK_HOST", "\"$authLinkHost\"")
        buildConfigField("String", "SUPPORT_EMAIL", "\"$supportEmail\"")
        manifestPlaceholders["authLinkHost"] = authLinkHost
        manifestPlaceholders["customerNetworkConfig"] = "@xml/network_security_config"
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            buildConfigField("boolean", "LOCAL_MEASUREMENT", "true")
            buildConfigField("String", "API_BASE_URL", endpoint("taxido.debug.baseUrl"))
            // With customer SSE on, REST tracking is off, so ride tracking would silently show nothing.
            // It therefore follows rideTracking unless the account-only mode is requested explicitly.
            val trackingSse = providers.gradleProperty("taxido.uat.customerTrackingSse").orNull
                ?: (providers.gradleProperty("taxido.uat.customerSse").orNull == "true" &&
                    providers.gradleProperty("taxido.uat.rideTracking").orNull != "false").toString()
            buildConfigField("boolean", "CUSTOMER_TRACKING_SSE_ENABLED", (trackingSse == "true").toString())
            buildConfigField("boolean", "CUSTOMER_SSE_ENABLED", (providers.gradleProperty("taxido.uat.customerSse").orNull == "true").toString())
            buildConfigField("boolean", "RIDE_TRACKING_ENABLED", (providers.gradleProperty("taxido.uat.rideTracking").orNull != "false").toString())
            buildConfigField("boolean", "CONTROLLED_PUSH", (providers.gradleProperty("taxido.uat.push").orNull == "true").toString())
            if (synthetic) manifestPlaceholders["customerNetworkConfig"] = "@xml/synthetic_network_security_config"
            // Manual debug builds use the live Maps/Places key from ignored local.properties (taxido.debug.google.enabled=true).
            val debugGoogleKey = if (synthetic) "" else googleKey("debug")
            require(debugGoogleKey.isEmpty() || !automatedTestRequested) {
                "Automated tests must not use a live Google key. Run ./test.ps1 -Suite Android (-Ptaxido.synthetic=true)."
            }
            buildConfigField("String", "GOOGLE_KEY", "\"$debugGoogleKey\"")
            manifestPlaceholders["customerGoogleKey"] = debugGoogleKey
            for (key in listOf("appId", "apiKey", "projectId", "senderId", "environment"))
                buildConfigField("String", "PUSH_" + key.uppercase(), endpoint("taxido.debug.firebase.$key", if (key == "environment") "test" else ""))
        }
        release {
            buildConfigField("boolean", "LOCAL_MEASUREMENT", "false")
            buildConfigField("String", "API_BASE_URL", endpoint("taxido.release.baseUrl"))
            buildConfigField("boolean", "CUSTOMER_SSE_ENABLED", "false")
            buildConfigField("boolean", "CUSTOMER_TRACKING_SSE_ENABLED", "false")
            buildConfigField("boolean", "RIDE_TRACKING_ENABLED", "true")
            buildConfigField("boolean", "CONTROLLED_PUSH", "false")
            buildConfigField("String", "GOOGLE_KEY", "\"${googleKey("release")}\"")
            manifestPlaceholders["customerGoogleKey"] = googleKey("release")
            for (key in listOf("appId", "apiKey", "projectId", "senderId", "environment"))
                buildConfigField("String", "PUSH_" + key.uppercase(), endpoint("taxido.release.firebase.$key"))
            // Unsigned: Customer production signing is configured independently outside Git.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    buildTypes.create("benchmark") {
        // Measurements only: release code, not debuggable, installed over the debug test app.
        initWith(buildTypes.getByName("release"))
        applicationIdSuffix = ".debug"
        signingConfig = signingConfigs.getByName("debug")
        matchingFallbacks += "release"
        buildConfigField("String", "API_BASE_URL", endpoint("taxido.debug.baseUrl"))
        // Profile rules are collected with source names; R8 rewrites them for the minified builds.
        if (providers.gradleProperty("taxido.profile").orNull == "true") {
            isMinifyEnabled = false
            isShrinkResources = false
        }
        if (synthetic) {
            // Only a synthetic build may measure signed-in screens against the local loopback backend.
            buildConfigField("boolean", "LOCAL_MEASUREMENT", "true")
            for ((field, property) in listOf("CUSTOMER_SSE_ENABLED" to "customerSse", "CUSTOMER_TRACKING_SSE_ENABLED" to "customerTrackingSse",
                    "RIDE_TRACKING_ENABLED" to "rideTracking"))
                buildConfigField("boolean", field, providers.gradleProperty("taxido.uat.$property").orNull
                    ?: (property == "rideTracking").toString())
            manifestPlaceholders["customerNetworkConfig"] = "@xml/synthetic_network_security_config"
        }
    }
    sourceSets.getByName("benchmark").res.directories += "src/debug/res"
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isReturnDefaultValues = false }
    sourceSets.getByName("test").resources.directories += rootProject.file("../../contracts/fixtures/rest").path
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
    implementation(libs.firebase.messaging)
    constraints {
        implementation("androidx.datastore:datastore-preferences:1.2.1")
    }
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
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
