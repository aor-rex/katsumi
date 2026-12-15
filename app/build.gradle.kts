plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "dev.katsumi"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.katsumi"
        minSdk = 26
        targetSdk = 36
        versionCode = (project.findProperty("katsumi.versionCode") as String?)?.toInt() ?: 1
        versionName = (project.findProperty("katsumi.versionName") as String?) ?: "0.1.0-alpha"
    }

    signingConfigs {
        create("release") {
            val ksPath = System.getenv("KATSUMI_KEYSTORE_PATH")
            if (!ksPath.isNullOrBlank()) {
                storeFile = file(ksPath)
                storePassword = System.getenv("KATSUMI_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KATSUMI_KEY_ALIAS")
                keyPassword = System.getenv("KATSUMI_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (!System.getenv("KATSUMI_KEYSTORE_PATH").isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(project(":parser-core"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.datastore)
    implementation(libs.androidx.documentfile)
    implementation(libs.androidx.activity.compose)
    implementation(libs.quickjs.android)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.mpv.android)
}
