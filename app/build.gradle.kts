/*
 * Copyright (c) 2026 OMEGA Song (أوميجا سونج). All rights reserved.
 * This file is part of Melodia, proprietary software.
 * Copying, modification or distribution without written permission is prohibited.
 * See the LICENSE file in the repository root. Contact: omegasong9@gmail.com
 */

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
}
android {
  namespace = "com.melodia"
  compileSdk { version = release(36) { minorApiLevel = 1 } }
  defaultConfig {
    applicationId = "com.melodia.app"
    minSdk = 24
    targetSdk = 36
    versionCode = 9
    versionName = "0.8.1"
  }
  signingConfigs {
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }
  signingConfigs {
    // Release key comes from CI secrets only. Never commit it. It is permanent: do not rotate.
    val ks = System.getenv("RELEASE_KEYSTORE")
    if (ks != null) {
      create("release") {
        storeFile = file(ks)
        storePassword = System.getenv("RELEASE_STORE_PASSWORD")
        keyAlias = System.getenv("RELEASE_KEY_ALIAS")
        keyPassword = System.getenv("RELEASE_STORE_PASSWORD")
      }
    }
  }
  buildTypes {
    debug { signingConfig = signingConfigs.getByName("debugConfig") }
    release {
      signingConfigs.findByName("release")?.let { signingConfig = it }
      ndk { abiFilters += listOf("arm64-v8a") }
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures { compose = true }
  lint { abortOnError = false }
}
dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.kotlinx.coroutines.android)
  testImplementation(libs.junit)
  testImplementation(libs.json)
}
