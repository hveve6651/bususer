import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

// 앱의 API 키는 Git에서 제외되는 local.properties에서 읽는다.
val localProperties = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "com.example.bususer"
    compileSdk {
        version = release(37)
    }

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        listOf("JINJU_BUS_API_KEY", "KAKAO_REST_API_KEY", "TMAP_API_KEY").forEach { name ->
            val value = localProperties.getProperty(name, "").trim()
            buildConfigField("String", name,
                "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
        }
        applicationId = "com.example.bususer"
        minSdk = 24
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    implementation(files("libs/com.skt.Tmap_1.77.jar"))
    implementation("com.github.tosspayments:payment-sdk-android:0.1.15")
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}
