plugins {
    alias(libs.plugins.android.application)

    // Áp dụng cấu hình từ google-services.json cho app
    id("com.google.gms.google-services")
}

android {
    namespace = "com.example.monebank"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.example.monebank"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        debug {
            buildConfigField("com.google.firebase.appcheck.AppCheckProviderFactory", "CHAT_ATTESTATION",
                "com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory.getInstance()")
            buildConfigField(
                "String",
                "API_BASE_URL",
                "\"${providers.gradleProperty("monebankApiUrl").getOrElse("http://10.0.2.2:8000")}\""
            )
        }
        release {
            buildConfigField("com.google.firebase.appcheck.AppCheckProviderFactory", "CHAT_ATTESTATION",
                "com.google.firebase.appcheck.playintegrity.PlayIntegrityAppCheckProviderFactory.getInstance()")
            buildConfigField(
                "String",
                "API_BASE_URL",
                "\"${providers.gradleProperty("monebankApiUrl").getOrElse("")}\""
            )
            optimization {
                enable = false
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
}

dependencies {
    implementation(libs.exifinterface)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)
    implementation(libs.mlkit.face)
    implementation(libs.lifecycle.viewmodel)
    implementation(libs.lifecycle.livedata)
    implementation(libs.navigation.fragment)
    implementation(libs.navigation.ui)
    implementation(libs.activity.ktx)
    implementation(libs.appcompat)
    implementation(libs.constraintlayout)
    implementation(libs.material)
    testImplementation(libs.junit)
    androidTestImplementation(libs.espresso.core)
    androidTestImplementation(libs.ext.junit)

    // BoM chọn các phiên bản thư viện Firebase tương thích với nhau
    implementation(platform(libs.firebase.bom))

    // Firebase Auth giữ danh tính; Firestore chỉ đọc dữ liệu được Rules cho phép.
    implementation(libs.firebase.auth)
    implementation(libs.firebase.firestore)
    implementation(libs.firebase.ai)
    implementation(libs.guava)

    debugImplementation(libs.firebase.appcheck.debug)
    implementation("com.google.firebase:firebase-appcheck")
    releaseImplementation("com.google.firebase:firebase-appcheck-playintegrity")
    implementation(libs.maplibre)
    implementation(libs.maplibre.http)
}
