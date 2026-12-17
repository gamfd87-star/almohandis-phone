plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val licenseApiBaseUrl = providers.gradleProperty("LICENSE_API_BASE_URL").orElse("https://almohands-license-api.gamfd87.workers.dev").get()

android {
    buildFeatures {
        buildConfig = true
    }
    namespace = "com.almohands.smsforwarder"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.almohands.smsforwarder"
        minSdk = 23
        targetSdk = 28
        versionCode = 3
        versionName = "0.1.0"
        buildConfigField("String", "LICENSE_API_BASE_URL", "\"${licenseApiBaseUrl}\"")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("androidx.core:core-ktx:1.15.0")
}
