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
            buildConfigField(
                "String",
                "API_BASE_URL",
                "\"${providers.gradleProperty("monebankApiUrl").getOrElse("http://10.0.2.2:8000")}\""
            )
        }
        release {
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
    // Opt-in native map feasibility spike. Release integration belongs to the map feature.
    debugImplementation(libs.maplibre)
    androidTestImplementation(libs.maplibre.http)
}
