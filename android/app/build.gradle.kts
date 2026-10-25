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
            buildConfigField("String", "API_BASE_URL", "\"${providers.gradleProperty("monebankApiUrl").getOrElse("http://10.0.2.2:8000")}\"")
        }
        release {
            buildConfigField("String", "API_BASE_URL", "\"${providers.gradleProperty("monebankApiUrl").getOrElse("")}\"")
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
    implementation(platform("com.google.firebase:firebase-bom:35.0.0"))

    // Thư viện xác thực, dùng cho bài đăng nhập email/mật khẩu
    implementation("com.google.firebase:firebase-auth")
}
