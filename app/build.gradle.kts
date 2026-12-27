plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "fr.mirdyne.ondelle"
    compileSdk = 36
    defaultConfig {
        applicationId = "fr.mirdyne.ondelle"
        minSdk = 31
        targetSdk = 35
        versionCode = 3
        versionName = "0.1.2"
        manifestPlaceholders["mwdat_application_id"] = "1675228787710196"
        manifestPlaceholders["mwdat_client_token"] = System.getenv("MWDAT_CLIENT_TOKEN") ?: "0"
        // Canal bêta mise à jour (configurable, repo à créer)
        buildConfigField("String", "UPDATE_GITHUB_OWNER", "\"mirdyne\"")
        buildConfigField("String", "UPDATE_GITHUB_REPO", "\"ondelle\"")
    }
    buildTypes { release { isMinifyEnabled = false } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.meta.wearable:mwdat-core:1.2.0")
    implementation("com.meta.wearable:mwdat-camera:1.2.0")
    debugImplementation("com.meta.wearable:mwdat-mockdevice:1.2.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
}
